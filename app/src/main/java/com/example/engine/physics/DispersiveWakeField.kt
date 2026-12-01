package com.example.engine.physics

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * 2D wave-equation wake on a camera-snapped patch.
 * Bow and stern stamps drive it. Friction damps the trail.
 * Discrete dispersion spreads a moving pressure into a V rather than a 32-node analytic wake.
 */
class DispersiveWakeField(
    val resolution: Int = 128,
    val worldSize: Float = 128f
) {
    companion object {
        /** Max encoded vertical displacement range in meters (decoded as (r - 0.5) * 2.0 * ENCODE_SCALE). */
        const val ENCODE_SCALE = 1.0f
    }

    private val cellCount = resolution * resolution
    private val height = FloatArray(cellCount)
    private val velocity = FloatArray(cellCount)
    private val nextH = FloatArray(cellCount)
    private val scratchH = FloatArray(cellCount)
    private val scratchV = FloatArray(cellCount)
    val upload = ByteBuffer.allocateDirect(cellCount * 4).order(ByteOrder.nativeOrder())

    var originX = 0f
        private set
    var originZ = 0f
        private set
    var hasOrigin = false
        private set

    val texel: Float get() = worldSize / resolution

    fun heightAt(ix: Int, iz: Int): Float = height[iz * resolution + ix]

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
    }

    fun recenter(camX: Float, camZ: Float) {
        val targetX = floor(camX / texel) * texel - worldSize * 0.5f
        val targetZ = floor(camZ / texel) * texel - worldSize * 0.5f
        if (!hasOrigin) {
            originX = targetX
            originZ = targetZ
            hasOrigin = true
            return
        }
        // New cell ix covers worldX = targetX + (ix + 0.5)*texel = originX + (ix + sx + 0.5)*texel
        val sx = ((targetX - originX) / texel).roundToInt()
        val sz = ((targetZ - originZ) / texel).roundToInt()
        if (sx == 0 && sz == 0) return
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
    }

    fun stamp(worldX: Float, worldZ: Float, amplitude: Float, radiusTexels: Float = 1.6f) {
        if (!hasOrigin) return
        val cx = (worldX - originX) / texel
        val cz = (worldZ - originZ) / texel
        val radius = radiusTexels.coerceIn(0.8f, 10.0f)
        val r2 = radius * radius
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
                height[i] = (height[i] + amplitude * exp(-d2 / (r2 * 0.45f))).coerceIn(-0.85f, 0.85f)
            }
        }
    }

    fun step(dt: Float, waveSpeed: Float = 3.15f, friction: Float = 0.9960f) {
        val safeDt = dt.coerceIn(0f, 0.033f)
        if (safeDt <= 0f) {
            packUpload()
            return
        }
        // Physical 2D wave PDE: d^2h/dt^2 = (c / dx)^2 * laplacian(h), clamped safely inside CFL limit
        val maxSpeed = 0.44f * texel / safeDt
        val effC = waveSpeed.coerceIn(0.2f, maxSpeed)
        val accelScale = (effC / texel) * (effC / texel) * safeDt
        val damp = friction.coerceIn(0.9f, 0.999f)
        for (iz in 1 until resolution - 1) {
            val row = iz * resolution
            for (ix in 1 until resolution - 1) {
                val i = row + ix
                val lap = height[i - 1] + height[i + 1] + height[i - resolution] + height[i + resolution] - 4f * height[i]
                val v = (velocity[i] + lap * accelScale) * damp
                velocity[i] = v
                val hNext = (height[i] + v * safeDt) * damp
                nextH[i] = hNext.coerceIn(-0.85f, 0.85f)
            }
        }
        nextH.copyInto(height)
        packUpload()
    }

    private fun packUpload() {
        upload.clear()
        val invScale = 1f / ENCODE_SCALE
        for (i in 0 until cellCount) {
            val n = ((height[i] * invScale) * 0.5f + 0.5f).coerceIn(0f, 1f)
            val b = (n * 255f + 0.5f).toInt().coerceIn(0, 255)
            upload.put(b.toByte())
            upload.put(b.toByte())
            upload.put(b.toByte())
            upload.put(255.toByte())
        }
        upload.position(0)
    }
}
