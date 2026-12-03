package com.example.engine.physics

import com.example.engine.model.SimulationParams
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Camera-snapped world foam. Crests inject into a fixed world window, then the
 * field decays and advects downwind. The window scrolls by whole texels so foam
 * stays stuck to the water instead of popping with the FFT tile.
 */
class WorldFoamField(
    val resolution: Int = 128,
    val worldSize: Float = 128f
) {
    private val cellCount = resolution * resolution
    private val current = FloatArray(cellCount)
    private val next = FloatArray(cellCount)
    val upload = ByteBuffer.allocateDirect(cellCount * 4).order(ByteOrder.nativeOrder())
    private val uploadBytes = ByteArray(cellCount * 4)

    var originX = 0f
        private set
    var originZ = 0f
        private set
    private var hasOrigin = false
    private var phaseTime = 0f
    @Volatile
    var uploadDirty: Boolean = true
        private set

    val texel: Float get() = worldSize / resolution

    fun markUploaded() {
        uploadDirty = false
    }

    fun clear() {
        current.fill(0f)
        next.fill(0f)
        hasOrigin = false
        packUpload()
        uploadDirty = true
    }

    fun seed(x: Float, z: Float, amount: Float) {
        val ix = (((x - originX) / worldSize) * resolution).toInt()
        val iz = (((z - originZ) / worldSize) * resolution).toInt()
        if (ix !in 0 until resolution || iz !in 0 until resolution) return
        current[iz * resolution + ix] = amount.coerceIn(0f, 1f)
        uploadDirty = true
    }

    /**
     * Stamps a Gaussian-feathered aerated foam patch (such as boat stern prop-wash)
     * into the world-locked foam field so it curves smoothly along the vessel's real path.
     */
    fun stampFoam(worldX: Float, worldZ: Float, amount: Float, radiusMeters: Float = 1.05f) {
        if (!hasOrigin || amount <= 0f) return
        val cx = (worldX - originX) / texel
        val cz = (worldZ - originZ) / texel
        val radius = (radiusMeters / texel).coerceIn(0.75f, 5.2f)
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
                val add = amount * exp(-d2 / (r2 * 0.48f))
                val idx = row + ix
                current[idx] = maxOf(current[idx], add).coerceIn(0f, 1f)
            }
        }
    }

    fun valueAt(ix: Int, iz: Int): Float = current[iz * resolution + ix]

    fun sampleWorld(worldX: Float, worldZ: Float): Float {
        if (!hasOrigin) return 0f
        val ix = ((worldX - originX) / texel).toInt()
        val iz = ((worldZ - originZ) / texel).toInt()
        if (ix !in 0 until resolution || iz !in 0 until resolution) return 0f
        return current[iz * resolution + ix]
    }

    fun step(
        dt: Float,
        camX: Float,
        camZ: Float,
        windX: Float,
        windZ: Float,
        params: SimulationParams,
        sampleCrest: (Float, Float) -> Float
    ) {
        val safeDt = dt.coerceIn(0f, 0.05f)
        recenter(camX, camZ, packNow = safeDt <= 0f)
        if (safeDt <= 0f) return
        phaseTime += safeDt

        // Sea-state turbulence driven by wind speed, wave height, and choppiness:
        // calm water stays crisp & narrow; wind and swells widen, shear downwind, and dissolve foam faster
        val windExcess = (params.windSpeed - 2.2f).coerceAtLeast(0f)
        val seaTurbulence = (windExcess * 0.045f + params.waveHeight * 0.48f + params.choppiness * 0.24f)
            .coerceIn(0f, 1.65f)
        val effectiveDecayTime = (params.foamDecayTime / (1f + seaTurbulence * 0.45f)).coerceIn(0.35f, 12f)
        val decay = exp(-safeDt / effectiveDecayTime)

        val shiftX = windX * safeDt / texel
        val shiftZ = windZ * safeDt / texel
        val crestGain = params.foamCrestStrength.coerceIn(0f, 1.6f)

        val windRad = Math.toRadians(params.windDirectionDeg.toDouble()).toFloat()
        val wDirX = cos(windRad)
        val wDirZ = sin(windRad)
        val pDirX = -wDirZ
        val pDirZ = wDirX

        val diffBlend = (seaTurbulence * 3.8f * safeDt).coerceIn(0f, 0.24f)
        val useDiffusion = diffBlend > 0.008f
        val stepAlong = 0.75f + seaTurbulence * 0.25f
        val stepCross = 0.65f + params.waveHeight * 0.18f
        val meanderAmp = (params.waveHeight * (0.16f + params.choppiness * 0.12f) * safeDt * 5.0f / texel)
            .coerceAtMost(0.36f)

        for (iz in 0 until resolution) {
            val row = iz * resolution
            val wz = originZ + (iz + 0.5f) * texel
            for (ix in 0 until resolution) {
                val wx = originX + (ix + 0.5f) * texel
                var srcX = ix - shiftX
                var srcZ = iz - shiftZ
                if (meanderAmp > 0.002f) {
                    val alongWave = wx * wDirX + wz * wDirZ
                    val wobble = sin(alongWave * 0.38f - phaseTime * 2.4f) * meanderAmp
                    srcX += pDirX * wobble
                    srcZ += pDirZ * wobble
                }
                val center = bilerp(current, srcX, srcZ)
                val dispersed = if (useDiffusion) {
                    val upwind = bilerp(current, srcX - wDirX * stepAlong, srcZ - wDirZ * stepAlong)
                    val downwind = bilerp(current, srcX + wDirX * stepAlong, srcZ + wDirZ * stepAlong)
                    val crossPos = bilerp(current, srcX + pDirX * stepCross, srcZ + pDirZ * stepCross)
                    val crossNeg = bilerp(current, srcX - pDirX * stepCross, srcZ - pDirZ * stepCross)
                    val neighbors = upwind * 0.30f + downwind * 0.24f + (crossPos + crossNeg) * 0.23f
                    center * (1f - diffBlend) + neighbors * diffBlend
                } else {
                    center
                }
                val advected = dispersed * decay
                val crest = sampleCrest(wx, wz).coerceIn(0f, 1f) * crestGain
                next[row + ix] = maxOf(advected, crest).coerceIn(0f, 1f)
            }
        }
        next.copyInto(current)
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
        // New cell ix covers worldX = targetX + (ix + 0.5)*texel = originX + (ix + shiftCellsX + 0.5)*texel
        val shiftCellsX = ((targetX - originX) / texel).roundToInt()
        val shiftCellsZ = ((targetZ - originZ) / texel).roundToInt()
        if (shiftCellsX == 0 && shiftCellsZ == 0) return false
        next.fill(0f)
        for (iz in 0 until resolution) {
            val srcZ = iz + shiftCellsZ
            if (srcZ !in 0 until resolution) continue
            val dstRow = iz * resolution
            val srcRow = srcZ * resolution
            for (ix in 0 until resolution) {
                val srcX = ix + shiftCellsX
                if (srcX !in 0 until resolution) continue
                next[dstRow + ix] = current[srcRow + srcX]
            }
        }
        next.copyInto(current)
        originX = targetX
        originZ = targetZ
        if (packNow) {
            packUpload()
            uploadDirty = true
        }
        return true
    }

    private fun bilerp(src: FloatArray, x: Float, z: Float): Float {
        if (x < 0f || z < 0f || x >= resolution - 1f || z >= resolution - 1f) return 0f
        val x0 = x.toInt()
        val z0 = z.toInt()
        val fx = x - x0
        val fz = z - z0
        val i00 = z0 * resolution + x0
        val i10 = i00 + 1
        val i01 = i00 + resolution
        val i11 = i01 + 1
        val top = src[i00] + (src[i10] - src[i00]) * fx
        val bot = src[i01] + (src[i11] - src[i01]) * fx
        return top + (bot - top) * fz
    }

    private fun packUpload() {
        val bytes = uploadBytes
        val cur = current
        val fullAlpha = 255.toByte()
        for (i in 0 until cellCount) {
            val v = (cur[i].coerceIn(0f, 1f) * 255f + 0.5f).toInt().coerceIn(0, 255).toByte()
            val o = i * 4
            bytes[o] = v
            bytes[o + 1] = v
            bytes[o + 2] = v
            bytes[o + 3] = fullAlpha
        }
        upload.clear()
        upload.put(bytes)
        upload.position(0)
    }
}
