package com.example.engine.physics

import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * JONSWAP spectral construction, Hermitian time evolution, and chop/slope spectral packing
 * for the 64x64 ocean FFT cascades.
 */
internal object FftSpectralMath {

    private const val N = FftOceanSpectrum.N
    private const val GRID_SIZE = FftOceanSpectrum.GRID_SIZE
    private const val GRAVITY = 9.81f

    data class PeakMetrics(val peakK: Float, val crossWindEnergyRatio: Float)

    fun buildBaseSpectrum(
        h0Re: FloatArray,
        h0Im: FloatArray,
        omega: FloatArray,
        gRe: FloatArray,
        gIm: FloatArray,
        kAxis: FloatArray,
        windSpeed: Float,
        windDirRad: Float,
        ampScale: Float,
        kMin: Float,
        kMax: Float,
        swellAlignment: Float,
        crossWind: Float,
        trackPeak: Boolean
    ): PeakMetrics? {
        val wx = cos(windDirRad)
        val wz = sin(windDirRad)
        val crossWx = -wz
        val crossWz = wx
        val fetchMeters = 65_000f + windSpeed * 2_200f
        val omegaP = (22.0 * Math.pow((GRAVITY * GRAVITY / (windSpeed * fetchMeters)).toDouble(), 1.0 / 3.0)).toFloat()
            .coerceIn(0.65f, 3.2f)
        val gamma = 3.3f
        val dampL = 0.09f

        var rawEnergySum = 0.0
        var alongEnergy = 0.0
        var crossEnergy = 0.0
        var peakMag = 0.0
        var peakK = ((kMin + kMax) * 0.5f).toDouble()
        for (iz in 0 until N) {
            val kz = kAxis[iz]
            val row = iz * N
            for (ix in 0 until N) {
                val kx = kAxis[ix]
                val idx = row + ix
                val k2 = kx * kx + kz * kz
                if (k2 < 1e-6f) {
                    h0Re[idx] = 0f
                    h0Im[idx] = 0f
                    omega[idx] = 0f
                    continue
                }
                val k = sqrt(k2)
                val w = sqrt(GRAVITY * k)
                omega[idx] = w

                val lowPass = FftRadixKernels.smoothstep(kMin * 0.72f, kMin * 1.15f, k)
                val highPass = 1f - FftRadixKernels.smoothstep(kMax * 0.78f, kMax * 1.05f, k)
                val band = lowPass * highPass
                if (band < 1e-4f) {
                    h0Re[idx] = 0f
                    h0Im[idx] = 0f
                    continue
                }

                val kDotW = (kx * wx + kz * wz) / k
                val kDotC = (kx * crossWx + kz * crossWz) / k
                val dirWeight = if (kDotW > 0f) {
                    val p = Math.pow(kDotW.toDouble(), swellAlignment.toDouble()).toFloat()
                    0.14f + 0.86f * p
                } else {
                    0.07f * (kDotW * kDotW)
                }
                val crossWeight = if (kDotC > 0f) {
                    crossWind * Math.pow(kDotC.toDouble(), (swellAlignment * 0.65f).toDouble()).toFloat()
                } else {
                    0f
                }
                val spread = (dirWeight + crossWeight).coerceAtMost(1.45f)

                val ratio = omegaP / max(w, 0.05f)
                val ratio4 = ratio * ratio * ratio * ratio
                val pm = exp(-1.25f * ratio4) / max(w * w * w * w * w, 1e-4f)
                val sigma = if (w <= omegaP) 0.07f else 0.09f
                val delta = (w - omegaP) / (sigma * omegaP)
                val rExp = exp(-0.5f * delta * delta)
                val peakEnhancement = Math.pow(gamma.toDouble(), rExp.toDouble()).toFloat()

                val dwDkOverK = (GRAVITY / (2f * w)) / max(k, 1e-4f)
                val jonswap = pm * peakEnhancement * dwDkOverK * exp(-k2 * dampL * dampL) * spread * band

                val mag = sqrt(max(jonswap, 0f)) * 0.70710678f
                h0Re[idx] = gRe[idx] * mag
                h0Im[idx] = gIm[idx] * mag
                val power = (h0Re[idx] * h0Re[idx] + h0Im[idx] * h0Im[idx]).toDouble()
                rawEnergySum += power
                if (trackPeak && power > peakMag) {
                    peakMag = power
                    peakK = k.toDouble()
                }
                if (kDotW > 0.75f) alongEnergy += power
                if (kotlin.math.abs(kDotC) > 0.75f) crossEnergy += power
            }
        }

        val rms = sqrt(max(rawEnergySum * 2.0, 1e-8)).toFloat()
        val norm = ampScale / rms
        for (i in 0 until GRID_SIZE) {
            h0Re[i] *= norm
            h0Im[i] *= norm
        }
        return if (trackPeak) {
            PeakMetrics(
                peakK = peakK.toFloat(),
                crossWindEnergyRatio = (crossEnergy / (alongEnergy + 1e-8)).toFloat()
            )
        } else {
            null
        }
    }

    fun evaluateTimeSpectrum(
        h0Re: FloatArray,
        h0Im: FloatArray,
        omega: FloatArray,
        t: Float,
        outRe: FloatArray,
        outIm: FloatArray
    ) {
        val mask = N - 1
        for (iz in 0 until N) {
            val negZ = (N - iz) and mask
            val row = iz * N
            val negRow = negZ * N
            for (ix in 0 until N) {
                val negX = (N - ix) and mask
                val idx = row + ix
                val negIdx = negRow + negX

                val phase = -omega[idx] * t
                val c = cos(phase)
                val s = sin(phase)

                val aRe = h0Re[idx]
                val aIm = h0Im[idx]
                val bRe = h0Re[negIdx]
                val bIm = -h0Im[negIdx]

                outRe[idx] = (aRe * c - aIm * s) + (bRe * c + bIm * s)
                outIm[idx] = (aRe * s + aIm * c) + (-bRe * s + bIm * c)
            }
        }
    }

    /**
     * Packs F_Dx(k) + i * F_Dz(k) into (outRe, outIm).
     */
    fun packChopSpectrum(
        htRe: FloatArray,
        htIm: FloatArray,
        kAxis: FloatArray,
        lambda: Float,
        outRe: FloatArray,
        outIm: FloatArray
    ) {
        for (iz in 0 until N) {
            val kz = kAxis[iz]
            val row = iz * N
            for (ix in 0 until N) {
                val kx = kAxis[ix]
                val idx = row + ix
                val kLen = sqrt(kx * kx + kz * kz)
                if (kLen < 1e-5f) {
                    outRe[idx] = 0f
                    outIm[idx] = 0f
                } else {
                    val nx = (kx / kLen) * lambda
                    val nz = (kz / kLen) * lambda
                    val hr = htRe[idx]
                    val hi = htIm[idx]
                    outRe[idx] = nz * hr + nx * hi
                    outIm[idx] = nz * hi - nx * hr
                }
            }
        }
    }

    /**
     * Packs F_Sx(k) + i * F_Sz(k) into (outRe, outIm).
     */
    fun packSlopeSpectrum(
        htRe: FloatArray,
        htIm: FloatArray,
        kAxis: FloatArray,
        outRe: FloatArray,
        outIm: FloatArray
    ) {
        for (iz in 0 until N) {
            val kz = kAxis[iz]
            val row = iz * N
            for (ix in 0 until N) {
                val kx = kAxis[ix]
                val idx = row + ix
                val hr = htRe[idx]
                val hi = htIm[idx]
                outRe[idx] = -kz * hr - kx * hi
                outIm[idx] = kx * hr - kz * hi
            }
        }
    }
}
