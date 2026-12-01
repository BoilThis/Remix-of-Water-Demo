package com.example.engine.physics

import kotlin.math.exp
import kotlin.math.max

/**
 * Jacobian crest compression, semi-Lagrangian foam advection, and bilinear FFT field samplers.
 */
internal object FftFoamAndSampling {

    private const val N = FftOceanSpectrum.N
    private const val GRID_SIZE = FftOceanSpectrum.GRID_SIZE

    fun computeJacobianFold(
        dxGrid: FloatArray,
        dzGrid: FloatArray,
        heightGrid: FloatArray,
        tileL: Float,
        outFold: FloatArray,
        jacobianCutoff: Float,
        crestElevMin: Float,
        slopeNorm: Float,
        gain: Float
    ) {
        val invTwoStep = (N / (2f * tileL)) * slopeNorm
        val mask = N - 1
        for (iz in 0 until N) {
            val zm = ((iz - 1) and mask) * N
            val z0 = iz * N
            val zp = ((iz + 1) and mask) * N
            for (ix in 0 until N) {
                val idx = z0 + ix
                val h = heightGrid[idx]
                val crestGate = FftRadixKernels.smoothstep(crestElevMin * 0.35f, crestElevMin * 1.45f + 0.08f, h)
                if (crestGate <= 0.001f) {
                    outFold[idx] = 0f
                    continue
                }
                val xm = (ix - 1) and mask
                val xp = (ix + 1) and mask
                val dxx = (dxGrid[z0 + xp] - dxGrid[z0 + xm]) * invTwoStep
                val dzz = (dzGrid[zp + ix] - dzGrid[zm + ix]) * invTwoStep
                val dxz = (dxGrid[zp + ix] - dxGrid[zm + ix]) * invTwoStep
                val j = (1f - dxx) * (1f - dzz) - dxz * dxz
                val compress = max(0f, jacobianCutoff - j) * gain
                outFold[idx] = (compress * crestGate).coerceIn(0f, 1.0f)
            }
        }
    }

    /**
     * Semi-Lagrangian downwind foam advection + exponential persistence decay.
     */
    fun advectAndAccumulateFoam(
        persistent: FloatArray,
        instantCrest: FloatArray,
        tempFoam: FloatArray,
        tileL: Float,
        velX: Float,
        velZ: Float,
        dt: Float,
        decayTau: Float
    ) {
        val mask = N - 1
        if (dt <= 1e-5f) {
            for (i in 0 until GRID_SIZE) {
                persistent[i] = max(persistent[i], instantCrest[i]).coerceIn(0f, 1.0f)
            }
            return
        }
        val decay = exp(-dt / decayTau)
        val shiftX = (velX * dt / tileL) * N
        val shiftZ = (velZ * dt / tileL) * N

        for (iz in 0 until N) {
            var srcZ = iz - shiftZ
            srcZ = ((srcZ % N) + N) % N
            val z0 = srcZ.toInt() and mask
            val z1 = (z0 + 1) and mask
            val fz = srcZ - z0
            val row0 = z0 * N
            val row1 = z1 * N
            val outRow = iz * N
            for (ix in 0 until N) {
                var srcX = ix - shiftX
                srcX = ((srcX % N) + N) % N
                val x0 = srcX.toInt() and mask
                val x1 = (x0 + 1) and mask
                val fx = srcX - x0

                val advected = bilerp(persistent, row0 + x0, row0 + x1, row1 + x0, row1 + x1, fx, fz) * decay
                val idx = outRow + ix
                val injected = instantCrest[idx]
                val combined = max(advected, injected)
                tempFoam[idx] = combined.coerceIn(0f, 1.0f)
            }
        }
        System.arraycopy(tempFoam, 0, persistent, 0, GRID_SIZE)
    }

    fun invertDisplacement(
        dispX0: FloatArray,
        dispZ0: FloatArray,
        tileL0: Float,
        worldX: Float,
        worldZ: Float,
        dispScale: Float,
        out: FloatArray
    ) {
        var px = worldX
        var pz = worldZ
        val scale = dispScale.coerceIn(0f, 1.5f)
        if (scale > 0.02f) {
            for (iter in 0 until 4) {
                val dx = sampleDisp(dispX0, px, pz, tileL0) * scale
                val dz = sampleDisp(dispZ0, px, pz, tileL0) * scale
                val nx = worldX - dx
                val nz = worldZ - dz
                val err = kotlin.math.abs(nx - px) + kotlin.math.abs(nz - pz)
                px = nx
                pz = nz
                if (err < 0.02f) break
            }
        }
        out[0] = px
        out[1] = pz
    }

    fun sampleDisp(grid: FloatArray, x: Float, z: Float, tileL: Float): Float {
        val u = ((x / tileL) % 1f + 1f) % 1f * N
        val v = ((z / tileL) % 1f + 1f) % 1f * N
        val x0 = u.toInt() and (N - 1)
        val z0 = v.toInt() and (N - 1)
        val x1 = (x0 + 1) and (N - 1)
        val z1 = (z0 + 1) and (N - 1)
        val fx = u - x0
        val fz = v - z0
        return bilerp(grid, z0 * N + x0, z0 * N + x1, z1 * N + x0, z1 * N + x1, fx, fz)
    }

    fun bilerp(arr: FloatArray, i00: Int, i10: Int, i01: Int, i11: Int, fx: Float, fz: Float): Float {
        val top = arr[i00] + (arr[i10] - arr[i00]) * fx
        val bot = arr[i01] + (arr[i11] - arr[i01]) * fx
        return top + (bot - top) * fz
    }
}
