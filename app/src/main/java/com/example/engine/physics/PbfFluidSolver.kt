package com.example.engine.physics

import com.example.engine.model.SimulationParams
import com.example.engine.model.SimulationPreset
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 3D Position-Based Fluids (PBF) solver inspired by Matthias Müller & Dan Greenheck's
 * threejs-particle-fluids. Uses flat pre-allocated primitive arrays + uniform spatial hash grid
 * for zero-GC real-time execution on Android.
 */
class PbfFluidSolver(maxCapacity: Int = 1400) {

    companion object {
        const val HALF_X = 3.2f
        const val TANK_HEIGHT = 4.4f
        const val HALF_Z = 2.0f

        private const val H = 0.42f          // Kernel support radius
        private const val H2 = H * H
        private const val REST_DENSITY = 48.0f
        private const val EPSILON = 120.0f
        private const val POLY6_COEFF = (315.0 / (64.0 * PI)).toFloat() / (H * H * H * H * H * H * H * H * H)
        private const val SPIKY_GRAD_COEFF = (-45.0 / PI).toFloat() / (H * H * H * H * H * H)
        private const val HASH_TABLE_SIZE = 4096
        private const val HASH_MASK = HASH_TABLE_SIZE - 1
    }

    val capacity = maxCapacity
    var activeCount: Int = 860
        private set

    // Flat zero-GC particle buffers
    val posX = FloatArray(capacity)
    val posY = FloatArray(capacity)
    val posZ = FloatArray(capacity)

    private val predX = FloatArray(capacity)
    private val predY = FloatArray(capacity)
    private val predZ = FloatArray(capacity)

    val velX = FloatArray(capacity)
    val velY = FloatArray(capacity)
    val velZ = FloatArray(capacity)

    private val lambda = FloatArray(capacity)
    private val deltaX = FloatArray(capacity)
    private val deltaY = FloatArray(capacity)
    private val deltaZ = FloatArray(capacity)

    // Smoothed foam intensity (0 = calm aqua, 1 = aerated white splash)
    val foam = FloatArray(capacity)

    // Instanced GPU upload buffer: vec4(x, y, z, foam) per particle
    val instanceData = FloatArray(capacity * 4)

    // Uniform 3D spatial hash linked list
    private val cellHead = IntArray(HASH_TABLE_SIZE)
    private val particleNext = IntArray(capacity)

    // Wave-chamber oscillating paddle position along X
    var paddleX: Float = -HALF_X
        private set
    private var paddlePhase: Float = 0f

    // Two interactive buoyant spheres floating inside the particle tank
    val floatBallPos = floatArrayOf(0.8f, 2.2f, -0.4f, 1.5f, 2.6f, 0.5f)
    val floatBallVel = floatArrayOf(0f, 0f, 0f, 0f, 0f, 0f)
    val floatBallRadius = 0.44f

    // Temporary external stir force applied from touch drag
    private var stirActive = false
    private var stirX = 0f
    private var stirY = 1.2f
    private var stirZ = 0f
    private var stirDirX = 0f
    private var stirDirZ = 0f
    private var stirDecay = 0f

    private var randState = 0x1234ABCD

    private fun nextRand(): Float {
        var x = randState
        x = x xor (x shl 13)
        x = x xor (x ushr 17)
        x = x xor (x shl 5)
        randState = x
        return ((x ushr 8) and 0xFFFFFF) / 16777216f
    }

    fun reset(preset: SimulationPreset, particleCount: Int) {
        activeCount = particleCount.coerceIn(200, capacity)
        paddlePhase = 0f
        paddleX = -HALF_X

        val spacing = 0.255f
        var idx = 0

        if (preset == SimulationPreset.WAVE_CHAMBER) {
            // Even calm basin ready to be pushed by the oscillating paddle
            val nx = 18
            val nz = 12
            val layers = (activeCount + nx * nz - 1) / (nx * nz)
            val startX = -HALF_X + 0.55f
            val spanX = (HALF_X * 2f - 0.9f)
            val spanZ = (HALF_Z * 2f - 0.5f)
            for (y in 0 until layers) {
                for (z in 0 until nz) {
                    for (x in 0 until nx) {
                        if (idx >= activeCount) break
                        posX[idx] = startX + (x.toFloat() / max(nx - 1, 1)) * spanX + (nextRand() - 0.5f) * 0.04f
                        posY[idx] = 0.28f + y * spacing + (nextRand() - 0.5f) * 0.03f
                        posZ[idx] = -HALF_Z + 0.25f + (z.toFloat() / max(nz - 1, 1)) * spanZ + (nextRand() - 0.5f) * 0.04f
                        velX[idx] = 0f
                        velY[idx] = 0f
                        velZ[idx] = 0f
                        foam[idx] = 0.08f
                        idx++
                    }
                }
            }
            floatBallPos[0] = 0.4f; floatBallPos[1] = 2.0f; floatBallPos[2] = -0.35f
            floatBallPos[3] = 1.6f; floatBallPos[4] = 2.1f; floatBallPos[5] = 0.45f
        } else {
            // Classic Dam Break: tall fluid block packed against left tank wall
            val nx = 9
            val nz = 11
            val layers = (activeCount + nx * nz - 1) / (nx * nz)
            for (y in 0 until layers) {
                for (z in 0 until nz) {
                    for (x in 0 until nx) {
                        if (idx >= activeCount) break
                        posX[idx] = -HALF_X + 0.28f + x * spacing + (nextRand() - 0.5f) * 0.03f
                        posY[idx] = 0.28f + y * spacing + (nextRand() - 0.5f) * 0.03f
                        posZ[idx] = -HALF_Z + 0.35f + z * spacing + (nextRand() - 0.5f) * 0.03f
                        velX[idx] = 0f
                        velY[idx] = 0f
                        velZ[idx] = 0f
                        foam[idx] = 0.12f
                        idx++
                    }
                }
            }
            floatBallPos[0] = 1.2f; floatBallPos[1] = 1.1f; floatBallPos[2] = -0.55f
            floatBallPos[3] = 2.0f; floatBallPos[4] = 1.3f; floatBallPos[5] = 0.55f
        }

        for (i in 0 until 6) floatBallVel[i] = 0f
        packInstanceData()
    }

    fun applyStirForce(worldX: Float, worldY: Float, worldZ: Float, dirX: Float, dirZ: Float) {
        stirX = worldX.coerceIn(-HALF_X, HALF_X)
        stirY = worldY.coerceIn(0.3f, TANK_HEIGHT - 0.4f)
        stirZ = worldZ.coerceIn(-HALF_Z, HALF_Z)
        stirDirX = dirX.coerceIn(-12f, 12f)
        stirDirZ = dirZ.coerceIn(-12f, 12f)
        stirActive = true
        stirDecay = 0.18f
    }

    fun step(dt: Float, params: SimulationParams) {
        val substeps = params.pbfSubsteps.coerceIn(2, 5)
        val subDt = (dt / substeps).coerceAtMost(0.011f)
        val invSubDt = 1f / subDt
        val tensileK = 0.0005f + params.surfaceTension * 0.0022f
        val dq = 0.25f * H
        val wDq = poly6(dq * dq)
        val invWDq = if (wDq > 1e-6f) 1f / wDq else 1f
        val xsphC = params.viscosity.coerceIn(0.01f, 0.5f) * 0.22f

        for (stepIdx in 0 until substeps) {
            // Update oscillating wave-maker paddle
            if (params.paddleEnabled) {
                paddlePhase += subDt * 3.1f
                paddleX = -HALF_X + 0.55f + 0.52f * sin(paddlePhase)
            } else {
                paddleX += (-HALF_X - paddleX) * (subDt * 6f).coerceAtMost(1f)
            }

            if (stirActive) {
                stirDecay -= subDt
                if (stirDecay <= 0f) stirActive = false
            }

            // 1. Apply external forces & predict positions
            val n = activeCount
            for (i in 0 until n) {
                var vx = velX[i]
                var vy = velY[i] - 9.81f * subDt
                var vz = velZ[i]

                if (stirActive) {
                    val dx = posX[i] - stirX
                    val dy = posY[i] - stirY
                    val dz = posZ[i] - stirZ
                    val d2 = dx * dx + dy * dy + dz * dz
                    if (d2 < 2.25f) {
                        val falloff = 1f - sqrt(d2) / 1.5f
                        vx += (stirDirX * 14f + dx * 3.5f) * falloff * subDt
                        vy += (4.5f) * falloff * subDt
                        vz += (stirDirZ * 14f + dz * 3.5f) * falloff * subDt
                    }
                }

                predX[i] = posX[i] + vx * subDt
                predY[i] = posY[i] + vy * subDt
                predZ[i] = posZ[i] + vz * subDt
            }

            // 2. Build uniform 3D spatial hash
            buildSpatialHash(n)

            // 3. PBF constraint solver iterations (2 Jacobi passes per substep)
            for (iter in 0 until 2) {
                computeLambdas(n)
                computePositionCorrections(n, tensileK, invWDq)
                for (i in 0 until n) {
                    var px = predX[i] + deltaX[i]
                    var py = predY[i] + deltaY[i]
                    var pz = predZ[i] + deltaZ[i]

                    // Tank & paddle boundary constraints
                    val minX = paddleX + 0.14f
                    if (px < minX) px = minX
                    if (px > HALF_X - 0.14f) px = HALF_X - 0.14f
                    if (py < 0.14f) py = 0.14f
                    if (py > TANK_HEIGHT - 0.14f) py = TANK_HEIGHT - 0.14f
                    if (pz < -HALF_Z + 0.14f) pz = -HALF_Z + 0.14f
                    if (pz > HALF_Z - 0.14f) pz = HALF_Z - 0.14f

                    predX[i] = px
                    predY[i] = py
                    predZ[i] = pz
                }
            }

            // 4. Update velocities, apply XSPH viscosity & update foam
            for (i in 0 until n) {
                var vx = (predX[i] - posX[i]) * invSubDt
                var vy = (predY[i] - posY[i]) * invSubDt
                var vz = (predZ[i] - posZ[i]) * invSubDt

                // Clamp runaway velocities for rock-solid mobile stability
                val speedSq = vx * vx + vy * vy + vz * vz
                if (speedSq > 144f) {
                    val scale = 12f / sqrt(speedSq)
                    vx *= scale
                    vy *= scale
                    vz *= scale
                }

                velX[i] = vx
                velY[i] = vy
                velZ[i] = vz
                posX[i] = predX[i]
                posY[i] = predY[i]
                posZ[i] = predZ[i]

                val targetFoam = ((sqrt(speedSq) - 1.5f) / 4.2f).coerceIn(0f, 1f)
                foam[i] += (targetFoam - foam[i]) * (subDt * 6f).coerceAtMost(1f)
            }

            applyXsphViscosity(n, xsphC)
            stepFloatingBalls(subDt, n)
        }

        packInstanceData()
    }

    private fun hashCell(cx: Int, cy: Int, cz: Int): Int {
        val h = (cx * 73856093) xor (cy * 19349663) xor (cz * 83492791)
        return h and HASH_MASK
    }

    private fun cellCoord(v: Float): Int {
        val scaled = v / H
        val i = scaled.toInt()
        return if (scaled < i) i - 1 else i
    }

    private fun buildSpatialHash(n: Int) {
        cellHead.fill(-1)
        for (i in 0 until n) {
            val h = hashCell(cellCoord(predX[i]), cellCoord(predY[i]), cellCoord(predZ[i]))
            particleNext[i] = cellHead[h]
            cellHead[h] = i
        }
    }

    private fun poly6(r2: Float): Float {
        val diff = H2 - r2
        return if (diff > 0f) POLY6_COEFF * diff * diff * diff else 0f
    }

    private fun computeLambdas(n: Int) {
        for (i in 0 until n) {
            val xi = predX[i]
            val yi = predY[i]
            val zi = predZ[i]
            val cx = cellCoord(xi)
            val cy = cellCoord(yi)
            val cz = cellCoord(zi)

            var density = 0f
            var sumGradSq = 0f
            var gradIx = 0f
            var gradIy = 0f
            var gradIz = 0f

            for (ox in -1..1) {
                for (oy in -1..1) {
                    for (oz in -1..1) {
                        var j = cellHead[hashCell(cx + ox, cy + oy, cz + oz)]
                        while (j != -1) {
                            val dx = xi - predX[j]
                            val dy = yi - predY[j]
                            val dz = zi - predZ[j]
                            val r2 = dx * dx + dy * dy + dz * dz
                            if (r2 < H2) {
                                density += poly6(r2)
                                if (j != i && r2 > 1e-8f) {
                                    val r = sqrt(r2)
                                    val diff = H - r
                                    val factor = (SPIKY_GRAD_COEFF * diff * diff) / (r * REST_DENSITY)
                                    val gx = dx * factor
                                    val gy = dy * factor
                                    val gz = dz * factor
                                    gradIx += gx
                                    gradIy += gy
                                    gradIz += gz
                                    sumGradSq += gx * gx + gy * gy + gz * gz
                                }
                            }
                            j = particleNext[j]
                        }
                    }
                }
            }

            sumGradSq += gradIx * gradIx + gradIy * gradIy + gradIz * gradIz
            val constraint = (density / REST_DENSITY) - 1f
            lambda[i] = if (constraint > 0f) -constraint / (sumGradSq + EPSILON) else 0f
        }
    }

    private fun computePositionCorrections(n: Int, tensileK: Float, invWDq: Float) {
        for (i in 0 until n) {
            val xi = predX[i]
            val yi = predY[i]
            val zi = predZ[i]
            val li = lambda[i]
            val cx = cellCoord(xi)
            val cy = cellCoord(yi)
            val cz = cellCoord(zi)

            var sx = 0f
            var sy = 0f
            var sz = 0f

            for (ox in -1..1) {
                for (oy in -1..1) {
                    for (oz in -1..1) {
                        var j = cellHead[hashCell(cx + ox, cy + oy, cz + oz)]
                        while (j != -1) {
                            if (j != i) {
                                val dx = xi - predX[j]
                                val dy = yi - predY[j]
                                val dz = zi - predZ[j]
                                val r2 = dx * dx + dy * dy + dz * dz
                                if (r2 < H2 && r2 > 1e-8f) {
                                    val r = sqrt(r2)
                                    val diff = H - r
                                    val ratio = poly6(r2) * invWDq
                                    val ratio2 = ratio * ratio
                                    val sCorr = -tensileK * ratio2 * ratio2
                                    val coeff = (li + lambda[j] + sCorr) * (SPIKY_GRAD_COEFF * diff * diff) / (r * REST_DENSITY)
                                    sx += dx * coeff
                                    sy += dy * coeff
                                    sz += dz * coeff
                                }
                            }
                            j = particleNext[j]
                        }
                    }
                }
            }

            deltaX[i] = sx.coerceIn(-0.18f, 0.18f)
            deltaY[i] = sy.coerceIn(-0.18f, 0.18f)
            deltaZ[i] = sz.coerceIn(-0.18f, 0.18f)
        }
    }

    private fun applyXsphViscosity(n: Int, xsphC: Float) {
        for (i in 0 until n) {
            val xi = posX[i]
            val yi = posY[i]
            val zi = posZ[i]
            val cx = cellCoord(xi)
            val cy = cellCoord(yi)
            val cz = cellCoord(zi)

            var dvx = 0f
            var dvy = 0f
            var dvz = 0f

            for (ox in -1..1) {
                for (oy in -1..1) {
                    for (oz in -1..1) {
                        var j = cellHead[hashCell(cx + ox, cy + oy, cz + oz)]
                        while (j != -1) {
                            if (j != i) {
                                val dx = xi - posX[j]
                                val dy = yi - posY[j]
                                val dz = zi - posZ[j]
                                val r2 = dx * dx + dy * dy + dz * dz
                                if (r2 < H2) {
                                    val w = poly6(r2) * 0.015f
                                    dvx += (velX[j] - velX[i]) * w
                                    dvy += (velY[j] - velY[i]) * w
                                    dvz += (velZ[j] - velZ[i]) * w
                                }
                            }
                            j = particleNext[j]
                        }
                    }
                }
            }

            velX[i] += dvx * xsphC
            velY[i] += dvy * xsphC
            velZ[i] += dvz * xsphC
        }
    }

    private fun stepFloatingBalls(dt: Float, n: Int) {
        val rColl = floatBallRadius + 0.14f
        val rCollSq = rColl * rColl
        for (b in 0 until 2) {
            val idx = b * 3
            var bx = floatBallPos[idx]
            var by = floatBallPos[idx + 1]
            var bz = floatBallPos[idx + 2]
            var vx = floatBallVel[idx]
            var vy = floatBallVel[idx + 1] - 9.81f * dt
            var vz = floatBallVel[idx + 2]

            var submergedHits = 0
            var avgFluidVx = 0f
            var avgFluidVy = 0f
            var avgFluidVz = 0f

            for (i in 0 until n) {
                val dx = posX[i] - bx
                val dy = posY[i] - by
                val dz = posZ[i] - bz
                val d2 = dx * dx + dy * dy + dz * dz
                if (d2 < rCollSq && d2 > 1e-6f) {
                    submergedHits++
                    avgFluidVx += velX[i]
                    avgFluidVy += velY[i]
                    avgFluidVz += velZ[i]
                    // Push fluid gently around the buoyant ball
                    val dist = sqrt(d2)
                    val push = (rColl - dist) * 0.35f
                    posX[i] += (dx / dist) * push
                    posY[i] += (dy / dist) * push
                    posZ[i] += (dz / dist) * push
                }
            }

            if (submergedHits > 0) {
                val invH = 1f / submergedHits
                avgFluidVx *= invH
                avgFluidVy *= invH
                avgFluidVz *= invH
                // Buoyant lift proportional to displaced fluid neighbors
                val buoyancy = min(submergedHits * 2.1f, 22.0f)
                vy += buoyancy * dt
                vx += (avgFluidVx - vx) * (dt * 4.5f).coerceAtMost(1f)
                vy += (avgFluidVy - vy) * (dt * 3.0f).coerceAtMost(1f)
                vz += (avgFluidVz - vz) * (dt * 4.5f).coerceAtMost(1f)
            }

            bx += vx * dt
            by += vy * dt
            bz += vz * dt

            val minX = paddleX + floatBallRadius + 0.08f
            if (bx < minX) { bx = minX; vx = max(vx, 1.2f) }
            if (bx > HALF_X - floatBallRadius) { bx = HALF_X - floatBallRadius; vx = -vx * 0.4f }
            if (by < floatBallRadius) { by = floatBallRadius; vy = -vy * 0.35f }
            if (by > TANK_HEIGHT - floatBallRadius) { by = TANK_HEIGHT - floatBallRadius; vy = -vy * 0.3f }
            if (bz < -HALF_Z + floatBallRadius) { bz = -HALF_Z + floatBallRadius; vz = -vz * 0.4f }
            if (bz > HALF_Z - floatBallRadius) { bz = HALF_Z - floatBallRadius; vz = -vz * 0.4f }

            floatBallPos[idx] = bx
            floatBallPos[idx + 1] = by
            floatBallPos[idx + 2] = bz
            floatBallVel[idx] = vx * 0.992f
            floatBallVel[idx + 1] = vy * 0.992f
            floatBallVel[idx + 2] = vz * 0.992f
        }
    }

    private fun packInstanceData() {
        val n = activeCount
        for (i in 0 until n) {
            val base = i * 4
            instanceData[base] = posX[i]
            instanceData[base + 1] = posY[i]
            instanceData[base + 2] = posZ[i]
            instanceData[base + 3] = foam[i]
        }
    }
}
