package com.example.engine.physics

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.ShortBuffer
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * High-precision 2D dispersive wake field on a vessel-anchored patch.
 *
 * Uses an isotropic 9-point Mehrstellen Laplacian `(4*(N+S+E+W) + (NE+NW+SE+SW) - 20*C) / 6`
 * for 6th-order rotational symmetry (eliminating axis-aligned diamond stair-stepping on Kelvin V-arms)
 * and packs height + analytical central-difference slopes `[h/ENCODE_SCALE, dh/dx, dh/dz, 1.0]`
 * directly into a 16-bit half-float (`GL_RGBA16F`) texture for smooth contour-free specular reflections.
 */
class DispersiveWakeField(
    val resolution: Int = 192,
    val worldSize: Float = 120f
) {
    companion object {
        /** Max encoded vertical displacement range in meters (decoded as texture.r * ENCODE_SCALE). */
        const val ENCODE_SCALE = 3.2f
        const val MAX_CLAMP_M = 2.85f
        private const val HALF_ONE: Short = 0x3C00.toShort()
    }

    private val cellCount = resolution * resolution
    private val height = FloatArray(cellCount)
    private val velocity = FloatArray(cellCount)
    private val nextH = FloatArray(cellCount)
    private val scratchH = FloatArray(cellCount)
    private val scratchV = FloatArray(cellCount)

    /** 16-bit RGBA16F GPU upload buffer storing (h / ENCODE_SCALE, dh/dx, dh/dz, 1.0). */
    val uploadHalf: ShortBuffer =
        ByteBuffer.allocateDirect(cellCount * 4 * 2).order(ByteOrder.nativeOrder()).asShortBuffer()
    private val uploadShorts = ShortArray(cellCount * 4)

    var originX = 0f
        private set
    var originZ = 0f
        private set
    var hasOrigin = false
        private set
    @Volatile
    var uploadDirty: Boolean = true
        private set

    val texel: Float get() = worldSize / resolution

    fun markUploaded() {
        uploadDirty = false
    }

    fun heightAt(ix: Int, iz: Int): Float = height[iz * resolution + ix]

    /** Exposes packed 16-bit half-float height channel (in meters) at cell (ix, iz) for precision verification. */
    internal fun packedHeightMetersAt(ix: Int, iz: Int): Float =
        halfToFloat(uploadShorts[(iz * resolution + ix) * 4]) * ENCODE_SCALE

    fun sampleHeightWorld(worldX: Float, worldZ: Float): Float {
        if (!hasOrigin) return 0f
        val ix = ((worldX - originX) / texel).toInt()
        val iz = ((worldZ - originZ) / texel).toInt()
        if (ix !in 0 until resolution || iz !in 0 until resolution) return 0f
        return height[iz * resolution + ix]
    }

    /**
     * Bilinear physical wake height and central-difference surface slopes (dh/dx, dh/dz)
     * for two-way buoyancy coupling so floating props physically heave, tilt, and surf over ship wakes.
     * Writes [height, dhdx, dhdz] into [out]. Returns true if inside the active wake patch.
     */
    fun sampleHeightAndSlopeWorld(worldX: Float, worldZ: Float, out: FloatArray): Boolean {
        if (!hasOrigin) {
            out[0] = 0f; out[1] = 0f; out[2] = 0f
            return false
        }
        val fx = (worldX - originX) / texel - 0.5f
        val fz = (worldZ - originZ) / texel - 0.5f
        val ix = floor(fx).toInt()
        val iz = floor(fz).toInt()
        if (ix < 1 || iz < 1 || ix >= resolution - 2 || iz >= resolution - 2) {
            out[0] = 0f; out[1] = 0f; out[2] = 0f
            return false
        }
        val tx = (fx - ix).coerceIn(0f, 1f)
        val tz = (fz - iz).coerceIn(0f, 1f)

        val r0 = iz * resolution
        val r1 = (iz + 1) * resolution
        val h00 = height[r0 + ix]
        val h10 = height[r0 + ix + 1]
        val h01 = height[r1 + ix]
        val h11 = height[r1 + ix + 1]
        val hTop = h00 + (h10 - h00) * tx
        val hBot = h01 + (h11 - h01) * tx
        val h = hTop + (hBot - hTop) * tz

        val inv2Dx = 0.5f / texel
        val dhdx = (height[r0 + ix + 1] - height[r0 + ix - 1]) * inv2Dx
        val dhdz = (height[(iz + 1) * resolution + ix] - height[(iz - 1) * resolution + ix]) * inv2Dx

        // Smooth border attenuation so props never pop when crossing patch boundaries
        val edgeX = minOf(fx, (resolution - 2) - fx).coerceIn(0f, 4f) * 0.25f
        val edgeZ = minOf(fz, (resolution - 2) - fz).coerceIn(0f, 4f) * 0.25f
        val edge = edgeX * edgeZ
        out[0] = h * edge
        out[1] = dhdx * edge
        out[2] = dhdz * edge
        return true
    }

    fun clear() {
        height.fill(0f)
        velocity.fill(0f)
        nextH.fill(0f)
        hasOrigin = false
        packUpload()
        uploadDirty = true
    }

    fun recenter(camX: Float, camZ: Float, packNow: Boolean = true): Boolean {
        val targetX = floor(camX / texel) * texel - worldSize * 0.5f
        val targetZ = floor(camZ / texel) * texel - worldSize * 0.5f
        if (!hasOrigin) {
            originX = targetX
            originZ = targetZ
            hasOrigin = true
            if (packNow) {
                packUpload()
                uploadDirty = true
            }
            return true
        }
        // New cell ix covers worldX = targetX + (ix + 0.5)*texel = originX + (ix + sx + 0.5)*texel
        val sx = ((targetX - originX) / texel).roundToInt()
        val sz = ((targetZ - originZ) / texel).roundToInt()
        if (sx == 0 && sz == 0) return false
        scratchH.fill(0f)
        scratchV.fill(0f)
        for (iz in 0 until resolution) {
            val srcZ = iz + sz
            if (srcZ !in 0 until resolution) continue
            val dstRow = iz * resolution
            val srcRow = srcZ * resolution
            for (ix in 0 until resolution) {
                val srcX = ix + sx
                if (srcX !in 0 until resolution) continue
                val dst = dstRow + ix
                val src = srcRow + srcX
                scratchH[dst] = height[src]
                scratchV[dst] = velocity[src]
            }
        }
        scratchH.copyInto(height)
        scratchV.copyInto(velocity)
        originX = targetX
        originZ = targetZ
        if (packNow) {
            packUpload()
            uploadDirty = true
        }
        return true
    }

    fun stamp(worldX: Float, worldZ: Float, amplitude: Float, radiusTexels: Float = 2.0f) {
        if (!hasOrigin) return
        val cx = (worldX - originX) / texel
        val cz = (worldZ - originZ) / texel
        val radius = radiusTexels.coerceIn(1.25f, 18.0f)
        val r2 = radius * radius
        val invTwoSigma2 = 1f / (r2 * 0.42f)
        val x0 = (cx - radius).toInt().coerceIn(0, resolution - 1)
        val x1 = (cx + radius).toInt().coerceIn(0, resolution - 1)
        val z0 = (cz - radius).toInt().coerceIn(0, resolution - 1)
        val z1 = (cz + radius).toInt().coerceIn(0, resolution - 1)
        for (iz in z0..z1) {
            val row = iz * resolution
            val dz = iz + 0.5f - cz
            val dz2 = dz * dz
            for (ix in x0..x1) {
                val dx = ix + 0.5f - cx
                val d2 = dx * dx + dz2
                if (d2 > r2) continue
                val i = row + ix
                height[i] = (height[i] + amplitude * exp(-d2 * invTwoSigma2)).coerceIn(-MAX_CLAMP_M, MAX_CLAMP_M)
            }
        }
    }

    /**
     * Smooth one-sided equilibrium wake forcing toward physical Bernoulli/Havelock target elevation.
     * Prevents slow-moving long vessels from stacking overlapping hull stamps into unnatural spikes
     * while allowing larger plunge events to lift smoothly above steady cruising wakes.
     */
    fun stampRelax(
        worldX: Float,
        worldZ: Float,
        targetHeight: Float,
        blend: Float,
        radiusTexels: Float = 2.5f
    ) {
        if (!hasOrigin || blend <= 1e-5f) return
        val clampedTarget = targetHeight.coerceIn(-MAX_CLAMP_M, MAX_CLAMP_M)
        if (clampedTarget > -1e-5f && clampedTarget < 1e-5f) return
        val cx = (worldX - originX) / texel
        val cz = (worldZ - originZ) / texel
        val radius = radiusTexels.coerceIn(1.35f, 18.0f)
        val r2 = radius * radius
        // Broad smooth Gaussian bell (sigma ~ 0.52*R) avoids conical needle peaks
        val invTwoSigma2 = 1f / (r2 * 0.52f)
        val x0 = (cx - radius).toInt().coerceIn(0, resolution - 1)
        val x1 = (cx + radius).toInt().coerceIn(0, resolution - 1)
        val z0 = (cz - radius).toInt().coerceIn(0, resolution - 1)
        val z1 = (cz + radius).toInt().coerceIn(0, resolution - 1)
        val safeBlend = blend.coerceIn(0f, 0.72f)
        for (iz in z0..z1) {
            val row = iz * resolution
            val dz = iz + 0.5f - cz
            val dz2 = dz * dz
            for (ix in x0..x1) {
                val dx = ix + 0.5f - cx
                val d2 = dx * dx + dz2
                if (d2 > r2) continue
                val w = exp(-d2 * invTwoSigma2)
                val i = row + ix
                val hCur = height[i]
                val localTarget = clampedTarget * w
                val effBlend = (safeBlend * (0.35f + 0.65f * w)).coerceIn(0f, 0.72f)
                if (localTarget > 0f && localTarget > hCur) {
                    height[i] = (hCur + (localTarget - hCur) * effBlend).coerceIn(-MAX_CLAMP_M, MAX_CLAMP_M)
                } else if (localTarget < 0f && localTarget < hCur) {
                    height[i] = (hCur + (localTarget - hCur) * effBlend).coerceIn(-MAX_CLAMP_M, MAX_CLAMP_M)
                }
            }
        }
    }

    /**
     * Injects kinematic vertical free-surface velocity (dh/dt) directly from hull entry volume flux
     * or bow wave-slam plunge speed, radiating genuine dispersive waves outward without sharp height spikes.
     */
    fun stampVelocity(
        worldX: Float,
        worldZ: Float,
        velImpulse: Float,
        radiusTexels: Float = 2.6f
    ) {
        if (!hasOrigin) return
        if (velImpulse > -1e-4f && velImpulse < 1e-4f) return
        val cx = (worldX - originX) / texel
        val cz = (worldZ - originZ) / texel
        val radius = radiusTexels.coerceIn(1.35f, 18.0f)
        val r2 = radius * radius
        val invTwoSigma2 = 1f / (r2 * 0.50f)
        val x0 = (cx - radius).toInt().coerceIn(0, resolution - 1)
        val x1 = (cx + radius).toInt().coerceIn(0, resolution - 1)
        val z0 = (cz - radius).toInt().coerceIn(0, resolution - 1)
        val z1 = (cz + radius).toInt().coerceIn(0, resolution - 1)
        val clampedVel = velImpulse.coerceIn(-4.5f, 4.5f)
        for (iz in z0..z1) {
            val row = iz * resolution
            val dz = iz + 0.5f - cz
            val dz2 = dz * dz
            for (ix in x0..x1) {
                val dx = ix + 0.5f - cx
                val d2 = dx * dx + dz2
                if (d2 > r2) continue
                val i = row + ix
                velocity[i] = (velocity[i] + clampedVel * exp(-d2 * invTwoSigma2)).coerceIn(-6.5f, 6.5f)
            }
        }
    }

    fun step(dt: Float, waveSpeed: Float = 4.65f, friction: Float = 0.9968f) {
        val safeDt = dt.coerceIn(0f, 0.033f)
        if (safeDt <= 0f) return
        // Physical 2D gravity-wave PDE with isotropic 9-point Mehrstellen Laplacian,
        // Navier-Stokes viscous short-wave damping (nu * div grad v), and Stokes/Miche breaking steepness limiter.
        val maxSpeed = 0.50f * texel / safeDt
        val effC = waveSpeed.coerceIn(0.2f, maxSpeed)
        val accelScale = (effC / texel) * (effC / texel) * safeDt * (1f / 6f)
        val damp = friction.coerceIn(0.92f, 0.9995f)
        val inv2Dx = 0.5f / texel
        // Viscous short-wave smoothing scales as k^2: kills grid-scale cusps while preserving broad Kelvin swells
        val viscScale = (0.036f * safeDt / (texel * texel)).coerceAtMost(0.11f)
        val n = resolution
        val hArr = height
        val vArr = velocity
        val outH = nextH
        val nextV = scratchV
        nextV.fill(0f)
        for (iz in 1 until n - 1) {
            val row = iz * n
            val rowPrev = row - n
            val rowNext = row + n
            for (ix in 1 until n - 1) {
                val i = row + ix
                val hC = hArr[i]
                val vC = vArr[i]
                val hL = hArr[i - 1]
                val hR = hArr[i + 1]
                val hU = hArr[rowPrev + ix]
                val hD = hArr[rowNext + ix]
                val hUL = hArr[rowPrev + ix - 1]
                val hUR = hArr[rowPrev + ix + 1]
                val hDL = hArr[rowNext + ix - 1]
                val hDR = hArr[rowNext + ix + 1]
                // Fast calm-water skip: zero-energy regions stay exact zero with zero arithmetic
                if (hC == 0f && vC == 0f && hL == 0f && hR == 0f && hU == 0f && hD == 0f &&
                    hUL == 0f && hUR == 0f && hDL == 0f && hDR == 0f
                ) {
                    outH[i] = 0f
                    nextV[i] = 0f
                    continue
                }
                val cardinal = hL + hR + hU + hD
                val diagonal = hUL + hUR + hDL + hDR
                val lap6 = 4f * cardinal + diagonal - 20f * hC
                val vLap = vArr[i - 1] + vArr[i + 1] + vArr[rowPrev + ix] + vArr[rowNext + ix] - 4f * vC
                // Energy-conserving velocity-only damping: waves propagate smoothly outward without double-killing height
                var v = (vC + lap6 * accelScale + vLap * viscScale) * damp
                var hNext = hC + v * safeDt

                // Stokes/Miche deep-water wave-breaking limiter: when local slope approaches breaking steepness
                // (|grad h| > 0.24, well before Stokes limit 0.44), conservative eddy viscosity rounds sharp peaks
                // into smooth rolling crests without losing wave volume.
                val dhdx = (hR - hL) * inv2Dx
                val dhdz = (hD - hU) * inv2Dx
                val gradSq = dhdx * dhdx + dhdz * dhdz
                if (gradSq > 0.0576f) { // 0.24^2
                    val gradMag = kotlin.math.sqrt(gradSq)
                    val breakRatio = ((gradMag - 0.24f) / 0.22f).coerceIn(0f, 1f)
                    val breakDiff = 0.18f * breakRatio * breakRatio
                    hNext += (lap6 * (1f / 6f)) * breakDiff
                    v *= (1f - (0.28f * breakRatio * safeDt * 15f).coerceAtMost(0.38f))
                }

                // Flush sub-0.02mm tail noise to exact zero so calm patches re-enter the fast path
                if (hNext > -2e-5f && hNext < 2e-5f && v > -2e-5f && v < 2e-5f) {
                    v = 0f
                    hNext = 0f
                }
                nextV[i] = v
                outH[i] = hNext.coerceIn(-MAX_CLAMP_M, MAX_CLAMP_M)
            }
        }
        nextV.copyInto(vArr)
        outH.copyInto(hArr)
        packUpload()
        uploadDirty = true
    }

    private fun packUpload() {
        val n = resolution
        val invScale = 1f / ENCODE_SCALE
        val inv2Dx = 0.5f / texel
        val shorts = uploadShorts
        val hArr = height
        val zeroShort: Short = 0
        for (iz in 0 until n) {
            val row = iz * n
            val rowM = if (iz > 0) row - n else row
            val rowP = if (iz < n - 1) row + n else row
            for (ix in 0 until n) {
                val i = row + ix
                val ixM = if (ix > 0) ix - 1 else 0
                val ixP = if (ix < n - 1) ix + 1 else n - 1
                val hC = hArr[i]
                val hL = hArr[row + ixM]
                val hR = hArr[row + ixP]
                val hU = hArr[rowM + ix]
                val hD = hArr[rowP + ix]
                val o = i * 4
                if (hC == 0f && hL == 0f && hR == 0f && hU == 0f && hD == 0f) {
                    shorts[o] = zeroShort
                    shorts[o + 1] = zeroShort
                    shorts[o + 2] = zeroShort
                    shorts[o + 3] = HALF_ONE
                    continue
                }
                val hNorm = hC * invScale
                val dhdx = (hR - hL) * inv2Dx
                val dhdz = (hD - hU) * inv2Dx
                shorts[o] = floatToHalf(hNorm)
                shorts[o + 1] = floatToHalf(dhdx)
                shorts[o + 2] = floatToHalf(dhdz)
                shorts[o + 3] = HALF_ONE
            }
        }
        uploadHalf.clear()
        uploadHalf.put(shorts)
        uploadHalf.position(0)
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

    private fun halfToFloat(half: Short): Float {
        val h = half.toInt() and 0xFFFF
        val sign = (h and 0x8000) shl 16
        val exp = (h ushr 10) and 0x1F
        val mant = h and 0x03FF
        val bits = when (exp) {
            0 -> if (mant == 0) sign else {
                var m = mant
                var e = -14
                while ((m and 0x0400) == 0) {
                    m = m shl 1
                    e--
                }
                m = m and 0x03FF
                sign or ((e + 127) shl 23) or (m shl 13)
            }
            31 -> sign or 0x7F800000 or (mant shl 13)
            else -> sign or ((exp - 15 + 127) shl 23) or (mant shl 13)
        }
        return java.lang.Float.intBitsToFloat(bits)
    }
}
