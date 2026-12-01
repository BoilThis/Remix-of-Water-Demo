package com.example.engine.physics

import java.nio.ByteBuffer
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Allocation-free 2D Radix-2 Cooley-Tukey Inverse FFT kernels (64x64 and 256x256),
 * deterministic Box-Muller Gaussian field initialization, and 256x256 capillary
 * micro-facet texture synthesis.
 */
internal class FftRadixKernels {

    private val n = FftOceanSpectrum.N
    private val microN = FftOceanSpectrum.MICRO_N
    private val microSize = FftOceanSpectrum.MICRO_SIZE

    private val bitRev64 = buildBitReversal(n, FftOceanSpectrum.LOG2_N)
    private val cosTab64 = FloatArray(n / 2) { cos(2.0 * PI * it / n).toFloat() }
    private val sinTab64 = FloatArray(n / 2) { sin(2.0 * PI * it / n).toFloat() }

    private val bitRev256 = buildBitReversal(microN, FftOceanSpectrum.MICRO_LOG2_N)
    private val cosTab256 = FloatArray(microN / 2) { cos(2.0 * PI * it / microN).toFloat() }
    private val sinTab256 = FloatArray(microN / 2) { sin(2.0 * PI * it / microN).toFloat() }

    private val tmpRe = FloatArray(n)
    private val tmpIm = FloatArray(n)
    // 256² capillary synthesis is rare (wind jumps). Keep the working set off the allocator
    // so a rebuild does not dump ~2MB of short-lived arrays into the GL frame.
    private val colRe256 = FloatArray(microN)
    private val colIm256 = FloatArray(microN)
    private val capRe = FloatArray(microSize)
    private val capIm = FloatArray(microSize)
    private val capHRe = FloatArray(microSize)
    private val capHIm = FloatArray(microSize)
    private val capKAxis = FloatArray(microN)
    private val capGRe = FloatArray(microSize)
    private val capGIm = FloatArray(microSize)
    private val capBytes = ByteArray(microSize * 4)

    fun ifft2D64(re: FloatArray, im: FloatArray) {
        for (row in 0 until n) {
            val base = row * n
            ifft1DInPlace(re, im, base, stride = 1, n = n, bitRev = bitRev64, cosTab = cosTab64, sinTab = sinTab64)
        }
        for (col in 0 until n) {
            for (r in 0 until n) {
                val idx = r * n + col
                tmpRe[r] = re[idx]
                tmpIm[r] = im[idx]
            }
            ifft1DInPlace(tmpRe, tmpIm, offset = 0, stride = 1, n = n, bitRev = bitRev64, cosTab = cosTab64, sinTab = sinTab64)
            for (r in 0 until n) {
                val idx = r * n + col
                re[idx] = tmpRe[r]
                im[idx] = tmpIm[r]
            }
        }
    }

    fun ifft2D256(re: FloatArray, im: FloatArray) {
        for (row in 0 until microN) {
            val base = row * microN
            ifft1DInPlace(re, im, base, stride = 1, n = microN, bitRev = bitRev256, cosTab = cosTab256, sinTab = sinTab256)
        }
        for (col in 0 until microN) {
            for (r in 0 until microN) {
                val idx = r * microN + col
                colRe256[r] = re[idx]
                colIm256[r] = im[idx]
            }
            ifft1DInPlace(colRe256, colIm256, offset = 0, stride = 1, n = microN, bitRev = bitRev256, cosTab = cosTab256, sinTab = sinTab256)
            for (r in 0 until microN) {
                val idx = r * microN + col
                re[idx] = colRe256[r]
                im[idx] = colIm256[r]
            }
        }
    }

    /**
     * Synthesizes two phase-shifted 256x256 (65,536-frequency) Phillips/JONSWAP capillary
     * slope + micro-ridge FFT maps. Uploaded with hardware mipmaps for razor-sharp Water Pro
     * liquid reflections from 1cm up close all the way to the distant horizon.
     */
    fun synthesizeCapillaryMaps256(
        windDirRad: Float,
        windSpeed: Float,
        crossWind: Float,
        microTexABuffer: ByteBuffer,
        microTexBBuffer: ByteBuffer
    ) {
        val along = 1f - 0.45f * crossWind.coerceIn(0f, 1f)
        val wx = cos(windDirRad) * along + (-sin(windDirRad)) * crossWind
        val wz = sin(windDirRad) * along + cos(windDirRad) * crossWind
        for (idx in 0 until microN) {
            val signed = if (idx < microN / 2) idx else idx - microN
            capKAxis[idx] = (2.0 * PI * signed / FftOceanSpectrum.L2).toFloat()
        }
        fillGaussianField(capGRe, capGIm, seed = 0x3C9A17E1)

        val lWind = (max(windSpeed, 6f) * max(windSpeed, 6f)) / GRAVITY
        val lWind2 = lWind * lWind

        for (phasePass in 0 until 2) {
            val phaseShift = if (phasePass == 0) 0f else 1.85f
            capHRe.fill(0f)
            capHIm.fill(0f)
            var energy = 0.0

            for (iz in 0 until microN) {
                val kz = capKAxis[iz]
                val row = iz * microN
                for (ix in 0 until microN) {
                    val kx = capKAxis[ix]
                    val idx = row + ix
                    val k2 = kx * kx + kz * kz
                    if (k2 < 1e-4f) continue
                    val k = sqrt(k2)
                    val band = smoothstep(3.8f, 6.2f, k) * (1f - smoothstep(72f, 118f, k))
                    if (band < 1e-4f) continue

                    val kDotW = (kx * wx + kz * wz) / k
                    val dirW = 0.28f + 0.72f * (kDotW * kDotW)
                    val spec = (exp(-1f / (k2 * lWind2)) / (k2 * k * 1.15f)) * dirW * band
                    val mag = sqrt(max(spec, 0f))

                    val ang = sqrt(GRAVITY * k) * phaseShift
                    val c = cos(ang)
                    val s = sin(ang)
                    val gr = capGRe[idx] * mag
                    val gi = capGIm[idx] * mag
                    capHRe[idx] = gr * c - gi * s
                    capHIm[idx] = gr * s + gi * c
                    energy += (capHRe[idx] * capHRe[idx] + capHIm[idx] * capHIm[idx]) * k2.toDouble()
                }
            }

            val slopeRms = sqrt(max(energy, 1e-8)).toFloat()
            val norm = 0.42f / slopeRms
            val mask = microN - 1
            for (iz in 0 until microN) {
                val kz = capKAxis[iz]
                val negZ = (microN - iz) and mask
                val row = iz * microN
                val negRow = negZ * microN
                for (ix in 0 until microN) {
                    val kx = capKAxis[ix]
                    val negX = (microN - ix) and mask
                    val idx = row + ix
                    val negIdx = negRow + negX

                    val hr = (capHRe[idx] + capHRe[negIdx]) * 0.5f * norm
                    val hi = (capHIm[idx] - capHIm[negIdx]) * 0.5f * norm
                    capRe[idx] = -kz * hr - kx * hi
                    capIm[idx] = kx * hr - kz * hi
                }
            }

            ifft2D256(capRe, capIm)

            for (i in 0 until microSize) {
                val sx = capRe[i]
                val sz = capIm[i]
                val slopeMag = sqrt(sx * sx + sz * sz)
                val ridge = (slopeMag * 1.45f).coerceIn(0f, 1f)
                val b = i * 4
                capBytes[b] = encodeSigned(sx, FftOceanSpectrum.MICRO_SLOPE_SCALE)
                capBytes[b + 1] = encodeSigned(sz, FftOceanSpectrum.MICRO_SLOPE_SCALE)
                capBytes[b + 2] = encodeUnit(ridge)
                capBytes[b + 3] = 255.toByte()
            }

            val dst = if (phasePass == 0) microTexABuffer else microTexBBuffer
            dst.clear()
            dst.put(capBytes)
            dst.position(0)
        }
    }

    fun fillGaussianField(re: FloatArray, im: FloatArray, seed: Int) {
        var state = seed
        fun nextUniform(): Float {
            var x = state
            x = x xor (x shl 13)
            x = x xor (x ushr 17)
            x = x xor (x shl 5)
            state = x
            return (((x ushr 8) and 0xFFFFFF) + 1f) / 16777217f
        }
        for (i in re.indices) {
            val u1 = nextUniform().coerceIn(1e-6f, 1f)
            val u2 = nextUniform()
            val mag = sqrt(-2f * ln(u1))
            val ang = (2.0 * PI * u2).toFloat()
            re[i] = mag * cos(ang)
            im[i] = mag * sin(ang)
        }
    }

    /**
     * Unnormalized Inverse 1D Cooley-Tukey Radix-2 FFT (+i exponent sign).
     * Because Parseval RMS normalization is applied directly to h0(k), we skip redundant 1/N divisions.
     */
    private fun ifft1DInPlace(
        re: FloatArray,
        im: FloatArray,
        offset: Int,
        stride: Int,
        n: Int,
        bitRev: IntArray,
        cosTab: FloatArray,
        sinTab: FloatArray
    ) {
        for (i in 0 until n) {
            val j = bitRev[i]
            if (j > i) {
                val idxI = offset + i * stride
                val idxJ = offset + j * stride
                val tr = re[idxI]; re[idxI] = re[idxJ]; re[idxJ] = tr
                val ti = im[idxI]; im[idxI] = im[idxJ]; im[idxJ] = ti
            }
        }

        var size = 2
        while (size <= n) {
            val half = size ushr 1
            val tableStep = n / size
            var start = 0
            while (start < n) {
                var k = 0
                for (j in 0 until half) {
                    val wr = cosTab[k]
                    val wi = sinTab[k]
                    k += tableStep

                    val a = offset + (start + j) * stride
                    val b = offset + (start + j + half) * stride

                    val br = re[b]
                    val bi = im[b]
                    val tr = br * wr - bi * wi
                    val ti = br * wi + bi * wr

                    re[b] = re[a] - tr
                    im[b] = im[a] - ti
                    re[a] = re[a] + tr
                    im[a] = im[a] + ti
                }
                start += size
            }
            size = size shl 1
        }
    }

    private fun buildBitReversal(n: Int, log2N: Int): IntArray {
        val out = IntArray(n)
        for (i in 0 until n) {
            var x = i
            var r = 0
            for (b in 0 until log2N) {
                r = (r shl 1) or (x and 1)
                x = x ushr 1
            }
            out[i] = r
        }
        return out
    }

    companion object {
        private const val GRAVITY = 9.81f

        fun smoothstep(edge0: Float, edge1: Float, x: Float): Float {
            val t = ((x - edge0) / max(edge1 - edge0, 1e-5f)).coerceIn(0f, 1f)
            return t * t * (3f - 2f * t)
        }

        fun encodeSigned(value: Float, maxAbs: Float): Byte {
            val norm = ((value / maxAbs) * 0.5f + 0.5f).coerceIn(0f, 1f)
            return (norm * 255f + 0.5f).toInt().coerceIn(0, 255).toByte()
        }

        fun encodeUnit(value: Float): Byte {
            return (value.coerceIn(0f, 1f) * 255f + 0.5f).toInt().coerceIn(0, 255).toByte()
        }
    }
}
