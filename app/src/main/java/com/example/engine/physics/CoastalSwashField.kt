package com.example.engine.physics

import com.example.engine.model.SimulationMode
import com.example.engine.model.SimulationParams
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.ShortBuffer
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Hybrid Baked Coastal SDF / Wave-Refraction Map + Real-Time Dynamic Swash & Wet-Sand Hysteresis Solver.
 *
 * 1. Baked 256x256 RGBA8 Coastal Map (`bakedCoastalBuffer`):
 *    - R: Signed distance to exact shoreline (`seabed == 0`), range [-28m..+28m] mapped to [0..1]
 *         (0.5 = shoreline, <0.5 = land, >0.5 = open ocean).
 *    - G, B: Smooth refracted inward surf propagation unit vector (`0.5 + 0.5 * dir`), bending waves
 *            naturally around crescent headlands and flanking offshore sea-stack islets.
 *    - A: Bay shelter factor [0..1] (0.25 sheltered cove interior -> 1.0 exposed outer reef/islets).
 *
 * 2. Real-Time 128x128 RGBA8 Dynamic Swash Map (`dynamicSwashBuffer`):
 *    - R: Instantaneous thin swash sheet elevation surging up the foreshore [0..1 -> 0..0.44m].
 *    - G: Persistent receding swash foam ribbon lagging behind wave retreat [0..1].
 *    - B: Drying wet-sand hysteresis [0..1] (saturates instantly on swash arrival, dries over ~9.5s).
 *    - A: Peeling shoaling breaker bore intensity in the 0.25m..2.3m surf zone [0..1].
 */
class CoastalSwashField {

    companion object {
        const val BAKE_N = 256
        const val SWASH_N = 128

        // World coverage matching main crescent island + flanking sea stacks + pier + outer surf
        const val DOMAIN_MIN_X = -96.0f
        const val DOMAIN_MAX_X = 96.0f
        const val DOMAIN_MIN_Z = -80.0f
        const val DOMAIN_MAX_Z = 56.0f

        const val DOMAIN_WIDTH = DOMAIN_MAX_X - DOMAIN_MIN_X   // 192m
        const val DOMAIN_DEPTH = DOMAIN_MAX_Z - DOMAIN_MIN_Z   // 136m
        const val SDF_RANGE_M = 28.0f
        const val SWASH_MAX_ELEV_M = 0.44f
    }

    // Baked 256x256 coastal fields
    val bakedSdfMeters = FloatArray(BAKE_N * BAKE_N)
    val bakedDirX = FloatArray(BAKE_N * BAKE_N)
    val bakedDirZ = FloatArray(BAKE_N * BAKE_N)
    val bakedShelter = FloatArray(BAKE_N * BAKE_N)

    val bakedCoastalBuffer: ByteBuffer =
        ByteBuffer.allocateDirect(BAKE_N * BAKE_N * 4).order(ByteOrder.nativeOrder())
    private val bakedCoastalBytes = ByteArray(BAKE_N * BAKE_N * 4)

    // Baked 256x256 RGBA16F bathymetry + gradient LUT: (seabedHeight, dH/dx, dH/dz, 1.0)
    val bakedBathymetryBuffer: ShortBuffer =
        ByteBuffer.allocateDirect(BAKE_N * BAKE_N * 4 * 2).order(ByteOrder.nativeOrder()).asShortBuffer()
    private val bakedBathymetryShorts = ShortArray(BAKE_N * BAKE_N * 4)

    // Dynamic 128x128 swash & hysteresis state grids
    private val swashSeabed = FloatArray(SWASH_N * SWASH_N)
    private val swashSdf = FloatArray(SWASH_N * SWASH_N)
    private val swashDirX = FloatArray(SWASH_N * SWASH_N)
    private val swashDirZ = FloatArray(SWASH_N * SWASH_N)
    private val swashShelter = FloatArray(SWASH_N * SWASH_N)
    private val swashPhaseOffset = FloatArray(SWASH_N * SWASH_N)

    val swashElev = FloatArray(SWASH_N * SWASH_N)
    val swashFoam = FloatArray(SWASH_N * SWASH_N)
    val wetSand = FloatArray(SWASH_N * SWASH_N)
    val breakerBore = FloatArray(SWASH_N * SWASH_N)

    val dynamicSwashBuffer: ByteBuffer =
        ByteBuffer.allocateDirect(SWASH_N * SWASH_N * 4).order(ByteOrder.nativeOrder())
    private val dynamicSwashBytes = ByteArray(SWASH_N * SWASH_N * 4)

    @Volatile
    var bakedReady: Boolean = false
        private set

    @Volatile
    var bakedDirty: Boolean = true
        private set

    @Volatile
    var swashDirty: Boolean = true
        private set

    fun markBakedUploaded() {
        bakedDirty = false
    }

    fun markSwashUploaded() {
        swashDirty = false
    }

    fun resetDynamicState() {
        swashElev.fill(0f)
        swashFoam.fill(0f)
        breakerBore.fill(0f)
        for (i in wetSand.indices) {
            // Initialize wet band right at waterline so first frame looks naturally damp
            wetSand[i] = if (swashSeabed[i] < 0.25f) 1.0f else smoothstep(0.95f, 0.25f, swashSeabed[i]) * 0.45f
        }
        packDynamicSwash()
    }

    /**
     * Bakes the 256x256 shoreline Signed Distance Field, refracted inward surf vector field,
     * and bay shelter factor directly from WaterSurfaceField.getSeabedHeight.
     */
    fun bakeFromHeightfield(surface: WaterSurfaceField) {
        val n = BAKE_N
        val total = n * n
        val heights = FloatArray(total)
        val distSea = FloatArray(total) { 1e6f }
        val distLand = FloatArray(total) { 1e6f }

        val cellW = DOMAIN_WIDTH / n
        val cellD = DOMAIN_DEPTH / n
        val diagStep = sqrt(cellW * cellW + cellD * cellD)

        // 1. Evaluate analytical archipelago seabed height on 256x256 grid
        for (iz in 0 until n) {
            val z = DOMAIN_MIN_Z + ((iz + 0.5f) / n) * DOMAIN_DEPTH
            val row = iz * n
            for (ix in 0 until n) {
                val x = DOMAIN_MIN_X + ((ix + 0.5f) / n) * DOMAIN_WIDTH
                val h = surface.getSeabedHeight(x, z, SimulationMode.COASTAL_SHORE)
                heights[row + ix] = h
            }
        }

        // 2. Seed sub-cell exact shoreline zero-crossings for both sea and land distance fields
        for (iz in 0 until n) {
            val row = iz * n
            for (ix in 0 until n) {
                val idx = row + ix
                val h = heights[idx]
                val isSea = h <= 0f
                var minCross = 1e6f

                if (ix + 1 < n) {
                    val hn = heights[idx + 1]
                    if ((h <= 0f) != (hn <= 0f)) {
                        val frac = abs(h) / max(abs(h - hn), 1e-4f)
                        minCross = min(minCross, frac * cellW)
                    }
                }
                if (ix > 0) {
                    val hn = heights[idx - 1]
                    if ((h <= 0f) != (hn <= 0f)) {
                        val frac = abs(h) / max(abs(h - hn), 1e-4f)
                        minCross = min(minCross, frac * cellW)
                    }
                }
                if (iz + 1 < n) {
                    val hn = heights[idx + n]
                    if ((h <= 0f) != (hn <= 0f)) {
                        val frac = abs(h) / max(abs(h - hn), 1e-4f)
                        minCross = min(minCross, frac * cellD)
                    }
                }
                if (iz > 0) {
                    val hn = heights[idx - n]
                    if ((h <= 0f) != (hn <= 0f)) {
                        val frac = abs(h) / max(abs(h - hn), 1e-4f)
                        minCross = min(minCross, frac * cellD)
                    }
                }

                if (minCross < 1e5f) {
                    if (isSea) {
                        distSea[idx] = minCross
                        distLand[idx] = 0f
                    } else {
                        distLand[idx] = minCross
                        distSea[idx] = 0f
                    }
                } else {
                    if (isSea) distLand[idx] = 0f else distSea[idx] = 0f
                }
            }
        }

        // 3. Fast 2-pass Chamfer Euclidean distance transform (forward + backward sweep)
        chamferSweep(distSea, n, cellW, cellD, diagStep)
        chamferSweep(distLand, n, cellW, cellD, diagStep)

        for (i in 0 until total) {
            bakedSdfMeters[i] = if (heights[i] <= 0f) distSea[i] else -distLand[i]
        }

        // 4. Smooth SDF gradient -> refracted inward surf unit vector + bay shelter factor
        val invTwoDx = 1f / (2f * cellW)
        val invTwoDz = 1f / (2f * cellD)
        val tmpGx = FloatArray(total)
        val tmpGz = FloatArray(total)

        for (iz in 0 until n) {
            val zm = max(iz - 1, 0) * n
            val z0 = iz * n
            val zp = min(iz + 1, n - 1) * n
            for (ix in 0 until n) {
                val xm = max(ix - 1, 0)
                val xp = min(ix + 1, n - 1)
                val idx = z0 + ix
                // Negative gradient of signed distance points strictly from sea -> land (shoreward!)
                val gx = -(bakedSdfMeters[z0 + xp] - bakedSdfMeters[z0 + xm]) * invTwoDx
                val gz = -(bakedSdfMeters[zp + ix] - bakedSdfMeters[zm + ix]) * invTwoDz
                val len = sqrt(gx * gx + gz * gz)
                if (len > 1e-4f) {
                    tmpGx[idx] = gx / len
                    tmpGz[idx] = gz / len
                } else {
                    tmpGx[idx] = 0f
                    tmpGz[idx] = -1f
                }
            }
        }

        // 2-pass box blur on vector field so wave refraction bends gracefully without kinks
        blurVectorField(tmpGx, tmpGz, bakedDirX, bakedDirZ, n)
        blurVectorField(bakedDirX, bakedDirZ, tmpGx, tmpGz, n)
        for (i in 0 until total) {
            val len = sqrt(tmpGx[i] * tmpGx[i] + tmpGz[i] * tmpGz[i]).coerceAtLeast(1e-4f)
            bakedDirX[i] = tmpGx[i] / len
            bakedDirZ[i] = tmpGz[i] / len
        }

        // 5. Compute bay shelter factor & pack 256x256 RGBA8 GPU texture
        for (iz in 0 until n) {
            val z = DOMAIN_MIN_Z + ((iz + 0.5f) / n) * DOMAIN_DEPTH
            val row = iz * n
            for (ix in 0 until n) {
                val x = DOMAIN_MIN_X + ((ix + 0.5f) / n) * DOMAIN_WIDTH
                val idx = row + ix

                // Inner crescent bay around (0, -14) is gently sheltered; outer headlands & sea stacks get stronger surf
                val bx = x / 24.0f
                val bz = (z + 13.5f) / 14.5f
                val bayMask = exp(-(bx * bx + bz * bz))
                val outerExposure = smoothstep(14f, 44f, sqrt(x * x + (z + 14f) * (z + 14f)))
                val shelter = (1.0f - bayMask * 0.58f + outerExposure * 0.16f).coerceIn(0.32f, 1.0f)
                bakedShelter[idx] = shelter

                val b = idx * 4
                val sdfNorm = ((bakedSdfMeters[idx] / SDF_RANGE_M) * 0.5f + 0.5f).coerceIn(0f, 1f)
                bakedCoastalBytes[b] = encodeUnit(sdfNorm)
                bakedCoastalBytes[b + 1] = encodeUnit(bakedDirX[idx] * 0.5f + 0.5f)
                bakedCoastalBytes[b + 2] = encodeUnit(bakedDirZ[idx] * 0.5f + 0.5f)
                bakedCoastalBytes[b + 3] = encodeUnit(shelter)
            }
        }

        bakedCoastalBuffer.clear()
        bakedCoastalBuffer.put(bakedCoastalBytes)
        bakedCoastalBuffer.position(0)

        // 5b. Pack 256x256 RGBA16F high-precision bathymetry height & gradient LUT
        for (iz in 0 until n) {
            val zm = max(iz - 1, 0) * n
            val z0 = iz * n
            val zp = min(iz + 1, n - 1) * n
            val spanZ = if (iz == 0 || iz == n - 1) cellD else 2f * cellD
            for (ix in 0 until n) {
                val xm = max(ix - 1, 0)
                val xp = min(ix + 1, n - 1)
                val spanX = if (ix == 0 || ix == n - 1) cellW else 2f * cellW
                val idx = z0 + ix
                val dhDx = (heights[z0 + xp] - heights[z0 + xm]) / spanX
                val dhDz = (heights[zp + ix] - heights[zm + ix]) / spanZ
                val s = idx * 4
                bakedBathymetryShorts[s] = floatToHalf(heights[idx])
                bakedBathymetryShorts[s + 1] = floatToHalf(dhDx)
                bakedBathymetryShorts[s + 2] = floatToHalf(dhDz)
                bakedBathymetryShorts[s + 3] = HALF_ONE
            }
        }
        bakedBathymetryBuffer.clear()
        bakedBathymetryBuffer.put(bakedBathymetryShorts)
        bakedBathymetryBuffer.position(0)

        // 6. Downsample baked metadata onto 128x128 dynamic swash solver grid
        for (iz in 0 until SWASH_N) {
            val z = DOMAIN_MIN_Z + ((iz + 0.5f) / SWASH_N) * DOMAIN_DEPTH
            val bZ = min(iz * 2, n - 1)
            val row = iz * SWASH_N
            for (ix in 0 until SWASH_N) {
                val x = DOMAIN_MIN_X + ((ix + 0.5f) / SWASH_N) * DOMAIN_WIDTH
                val bX = min(ix * 2, n - 1)
                val sIdx = row + ix
                val bIdx = bZ * n + bX
                swashSeabed[sIdx] = surface.getSeabedHeight(x, z, SimulationMode.COASTAL_SHORE)
                swashSdf[sIdx] = bakedSdfMeters[bIdx]
                swashDirX[sIdx] = bakedDirX[bIdx]
                swashDirZ[sIdx] = bakedDirZ[bIdx]
                swashShelter[sIdx] = bakedShelter[bIdx]
                // Subtle along-shore set phase variation so surf waves peel organically rather than synchronously
                swashPhaseOffset[sIdx] = sin(x * 0.085f + z * 0.045f) * 0.65f + cos(x * 0.17f - z * 0.11f) * 0.35f
            }
        }

        bakedReady = true
        bakedDirty = true
        resetDynamicState()
    }

    /**
     * Advances the 128x128 dynamic swash sheet, receding swash foam ribbon,
     * drying wet-sand hysteresis, and shoaling peeling breaker bores.
     */
    fun step(dt: Float, simTime: Float, params: SimulationParams, surface: WaterSurfaceField) {
        if (!bakedReady) {
            bakeFromHeightfield(surface)
        }
        val safeDt = dt.coerceIn(0f, 0.08f)
        if (safeDt <= 1e-5f) return

        val waveH = params.waveHeight.coerceIn(0.12f, 2.4f)
        val chop = params.choppiness.coerceIn(0.1f, 1.35f)
        val windNorm = (params.windSpeed / 14f).coerceIn(0.25f, 1.85f)
        val windRad = Math.toRadians(params.windDirectionDeg.toDouble()).toFloat()
        val windX = cos(windRad)
        val windZ = sin(windRad)

        // Wave-set group envelope + primary surf wave frequency synced to sea state
        val surfWaveFreq = 1.18f + windNorm * 0.32f
        val groupEnv = 0.72f + 0.28f * sin(simTime * 0.24f)
        val foamDecay = exp(-safeDt / max(params.foamDecayTime * 0.85f, 2.4f))
        val wetDryDecay = exp(-safeDt / 9.5f)
        val wetRiseRate = 1f - exp(-safeDt * 12.0f)
        val swashSmoothRate = 1f - exp(-safeDt * 7.5f)

        val total = SWASH_N * SWASH_N
        for (i in 0 until total) {
            val sd = swashSdf[i]
            val h = swashSeabed[i]

            // Skip deep ocean far from coast and high dry hilltops far inland for high speed
            if (sd > 22.0f || sd < -9.5f) {
                swashElev[i] = 0f
                swashFoam[i] *= foamDecay
                wetSand[i] = if (h < 0.05f) 1.0f else wetSand[i] * wetDryDecay
                breakerBore[i] = 0f
                continue
            }

            val dirX = swashDirX[i]
            val dirZ = swashDirZ[i]
            val shelter = swashShelter[i]
            // Alignment of ambient wind/swell with local shoreward normal
            val windAlign = (0.62f + 0.38f * max(0f, dirX * windX + dirZ * windZ))
            val energy = (0.48f + 0.65f * waveH) * shelter * windAlign * groupEnv

            // Incoming refracted wave train propagating inward (decreasing sd -> shore)
            // Wavelength compresses smoothly as depth shoals (c = sqrt(g * d))
            val shoalK = 0.42f + 0.34f * (1f - smoothstep(0f, 14f, max(sd, 0f)))
            val phase1 = sd * shoalK + simTime * surfWaveFreq + swashPhaseOffset[i]
            val phase2 = sd * (shoalK * 1.62f) + simTime * (surfWaveFreq * 1.48f) - swashPhaseOffset[i] * 0.7f
            val waveCrest1 = max(0f, sin(phase1))
            val waveCrest2 = max(0f, sin(phase2))
            // Steep asymmetric sawtooth surf profile (steep leading shoreward bore, gentler backwash)
            val sharpCrest = waveCrest1 * waveCrest1 * 0.78f + waveCrest2 * waveCrest2 * 0.28f

            // 1. Shoaling peeling breaker bore in water depths 0.20m .. 2.35m (sd in 0.8m .. 15.0m)
            val depth = max(0f, -h)
            val breakDepthMask = smoothstep(0.12f, 0.55f, depth) * (1f - smoothstep(1.35f, 2.55f, depth))
            val targetBore = (breakDepthMask * sharpCrest * (0.62f + 0.45f * chop) * energy).coerceIn(0f, 1f)
            breakerBore[i] += (targetBore - breakerBore[i]) * swashSmoothRate

            // 2. Thin swash run-up sheet surging onto gentle sandy foreshore (sd in -5.5m .. +4.0m)
            val runupReach = (1.6f + 2.8f * energy).coerceIn(1.2f, 5.2f)
            val landReach = max(0f, -sd)
            val runupPulse = 0.52f + 0.48f * sin(simTime * (surfWaveFreq * 0.92f) + swashPhaseOffset[i] + sd * 0.22f)
            val activeReach = runupReach * (0.38f + 0.62f * runupPulse * runupPulse)
            val swashBand = (1f - smoothstep(activeReach * 0.55f, activeReach + 0.45f, landReach)) *
                (1f - smoothstep(2.5f, 7.5f, max(0f, sd)))
            val targetSwash = (swashBand * (0.30f + 0.70f * sharpCrest) * min(energy, 1.35f)).coerceIn(0f, 1f)
            val prevSwash = swashElev[i]
            val nextSwash = prevSwash + (targetSwash - prevSwash) * swashSmoothRate
            swashElev[i] = nextSwash

            // 3. Receding swash foam ribbon: injected at leading swash edge & breaker bore, lingers as water retreats
            val leadingEdge = smoothstep(0.06f, 0.34f, nextSwash) * (1f - smoothstep(0.55f, 0.98f, nextSwash))
            val retreatingDelta = max(0f, prevSwash - nextSwash) * 6.5f
            val foamInject = max(
                breakerBore[i] * 0.95f,
                (leadingEdge * 0.78f + retreatingDelta * 0.55f) * smoothstep(-5.5f, -0.2f, sd)
            ).coerceIn(0f, 1f)
            swashFoam[i] = max(swashFoam[i] * foamDecay, foamInject).coerceIn(0f, 1f)

            // 4. Wet-sand drying hysteresis: saturates rapidly on wave wash, dries slowly (~9.5s) between sets
            val isSubmergedOrWashed = (h <= 0.06f) || (nextSwash > 0.055f)
            if (isSubmergedOrWashed) {
                val targetWet = if (h <= 0.06f) 1.0f else smoothstep(0.04f, 0.22f, nextSwash)
                wetSand[i] = max(wetSand[i], wetSand[i] + (targetWet - wetSand[i]) * wetRiseRate).coerceIn(0f, 1f)
            } else {
                wetSand[i] = (wetSand[i] * wetDryDecay).coerceIn(0f, 1f)
            }
        }

        packDynamicSwash()
    }

    /**
     * CPU query of baked coastal SDF, refracted inward surf vector, and bay shelter at world (x, z).
     * Writes `[sdfMeters, dirX, dirZ, shelter]` into `out`.
     */
    fun sampleBakedCoastal(x: Float, z: Float, out: FloatArray) {
        if (!bakedReady) {
            out[0] = 28f; out[1] = 0f; out[2] = -1f; out[3] = 1f
            return
        }
        val u = ((x - DOMAIN_MIN_X) / DOMAIN_WIDTH).coerceIn(0f, 0.999f) * (BAKE_N - 1)
        val v = ((z - DOMAIN_MIN_Z) / DOMAIN_DEPTH).coerceIn(0f, 0.999f) * (BAKE_N - 1)
        val x0 = u.toInt()
        val z0 = v.toInt()
        val x1 = min(x0 + 1, BAKE_N - 1)
        val z1 = min(z0 + 1, BAKE_N - 1)
        val fx = u - x0
        val fz = v - z0

        val i00 = z0 * BAKE_N + x0
        val i10 = z0 * BAKE_N + x1
        val i01 = z1 * BAKE_N + x0
        val i11 = z1 * BAKE_N + x1

        out[0] = bilerp(bakedSdfMeters, i00, i10, i01, i11, fx, fz)
        out[1] = bilerp(bakedDirX, i00, i10, i01, i11, fx, fz)
        out[2] = bilerp(bakedDirZ, i00, i10, i01, i11, fx, fz)
        out[3] = bilerp(bakedShelter, i00, i10, i01, i11, fx, fz)
    }

    /**
     * CPU query of dynamic swash solver at world (x, z).
     * Writes `[swashElev01, swashFoam, wetSand, breakerBore]` into `out`.
     */
    fun sampleDynamicSwash(x: Float, z: Float, out: FloatArray) {
        if (!bakedReady) {
            out[0] = 0f; out[1] = 0f; out[2] = 0f; out[3] = 0f
            return
        }
        val u = ((x - DOMAIN_MIN_X) / DOMAIN_WIDTH).coerceIn(0f, 0.999f) * (SWASH_N - 1)
        val v = ((z - DOMAIN_MIN_Z) / DOMAIN_DEPTH).coerceIn(0f, 0.999f) * (SWASH_N - 1)
        val x0 = u.toInt()
        val z0 = v.toInt()
        val x1 = min(x0 + 1, SWASH_N - 1)
        val z1 = min(z0 + 1, SWASH_N - 1)
        val fx = u - x0
        val fz = v - z0

        val i00 = z0 * SWASH_N + x0
        val i10 = z0 * SWASH_N + x1
        val i01 = z1 * SWASH_N + x0
        val i11 = z1 * SWASH_N + x1

        out[0] = bilerp(swashElev, i00, i10, i01, i11, fx, fz)
        out[1] = bilerp(swashFoam, i00, i10, i01, i11, fx, fz)
        out[2] = bilerp(wetSand, i00, i10, i01, i11, fx, fz)
        out[3] = bilerp(breakerBore, i00, i10, i01, i11, fx, fz)
    }

    private fun packDynamicSwash() {
        val total = SWASH_N * SWASH_N
        for (i in 0 until total) {
            val b = i * 4
            dynamicSwashBytes[b] = encodeUnit(swashElev[i])
            dynamicSwashBytes[b + 1] = encodeUnit(swashFoam[i])
            dynamicSwashBytes[b + 2] = encodeUnit(wetSand[i])
            dynamicSwashBytes[b + 3] = encodeUnit(breakerBore[i])
        }
        dynamicSwashBuffer.clear()
        dynamicSwashBuffer.put(dynamicSwashBytes)
        dynamicSwashBuffer.position(0)
        swashDirty = true
    }

    private fun chamferSweep(dist: FloatArray, n: Int, dx: Float, dz: Float, diag: Float) {
        // Forward pass
        for (iz in 0 until n) {
            val row = iz * n
            val prevRow = (iz - 1) * n
            for (ix in 0 until n) {
                val idx = row + ix
                var d = dist[idx]
                if (ix > 0) d = min(d, dist[idx - 1] + dx)
                if (iz > 0) {
                    d = min(d, dist[prevRow + ix] + dz)
                    if (ix > 0) d = min(d, dist[prevRow + ix - 1] + diag)
                    if (ix + 1 < n) d = min(d, dist[prevRow + ix + 1] + diag)
                }
                dist[idx] = d
            }
        }
        // Backward pass
        for (iz in n - 1 downTo 0) {
            val row = iz * n
            val nextRow = (iz + 1) * n
            for (ix in n - 1 downTo 0) {
                val idx = row + ix
                var d = dist[idx]
                if (ix + 1 < n) d = min(d, dist[idx + 1] + dx)
                if (iz + 1 < n) {
                    d = min(d, dist[nextRow + ix] + dz)
                    if (ix > 0) d = min(d, dist[nextRow + ix - 1] + diag)
                    if (ix + 1 < n) d = min(d, dist[nextRow + ix + 1] + diag)
                }
                dist[idx] = d
            }
        }
    }

    private fun blurVectorField(
        srcX: FloatArray,
        srcZ: FloatArray,
        dstX: FloatArray,
        dstZ: FloatArray,
        n: Int
    ) {
        for (iz in 0 until n) {
            val zm = max(iz - 1, 0) * n
            val z0 = iz * n
            val zp = min(iz + 1, n - 1) * n
            for (ix in 0 until n) {
                val xm = max(ix - 1, 0)
                val xp = min(ix + 1, n - 1)
                val idx = z0 + ix
                dstX[idx] = (srcX[zm + xm] + srcX[zm + ix] + srcX[zm + xp] +
                    srcX[z0 + xm] + srcX[idx] * 2f + srcX[z0 + xp] +
                    srcX[zp + xm] + srcX[zp + ix] + srcX[zp + xp]) * 0.1f
                dstZ[idx] = (srcZ[zm + xm] + srcZ[zm + ix] + srcZ[zm + xp] +
                    srcZ[z0 + xm] + srcZ[idx] * 2f + srcZ[z0 + xp] +
                    srcZ[zp + xm] + srcZ[zp + ix] + srcZ[zp + xp]) * 0.1f
            }
        }
    }

    private fun bilerp(arr: FloatArray, i00: Int, i10: Int, i01: Int, i11: Int, fx: Float, fz: Float): Float {
        val top = arr[i00] + (arr[i10] - arr[i00]) * fx
        val bot = arr[i01] + (arr[i11] - arr[i01]) * fx
        return top + (bot - top) * fz
    }

    private fun smoothstep(edge0: Float, edge1: Float, x: Float): Float {
        val t = ((x - edge0) / max(edge1 - edge0, 1e-5f)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    private fun encodeUnit(value: Float): Byte {
        return (value.coerceIn(0f, 1f) * 255f + 0.5f).toInt().coerceIn(0, 255).toByte()
    }

    private fun floatToHalf(value: Float): Short {
        val clamped = value.coerceIn(-65504f, 65504f)
        val bits = java.lang.Float.floatToRawIntBits(clamped)
        val sign = (bits ushr 16) and 0x8000
        var mantissa = bits and 0x007FFFFF
        var exp = ((bits ushr 23) and 0xFF) - 127 + 15
        if (exp <= 0) {
            if (exp < -10) return sign.toShort()
            mantissa = (mantissa or 0x00800000) shr (1 - exp)
            if ((mantissa and 0x00001000) != 0) mantissa += 0x00002000
            return (sign or (mantissa shr 13)).toShort()
        } else if (exp >= 31) {
            return (sign or 0x7BFF).toShort()
        }
        if ((mantissa and 0x00001000) != 0) {
            mantissa += 0x00002000
            if ((mantissa and 0x00800000) != 0) {
                mantissa = 0
                exp += 1
            }
        }
        return (sign or (exp shl 10) or (mantissa ushr 13)).toShort()
    }

    private val HALF_ONE: Short = 0x3C00.toShort()
}
