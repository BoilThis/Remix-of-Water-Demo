package com.example.engine.physics

import com.example.engine.model.SimulationParams
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Real-time Multi-Cascade 2D Fast Fourier Transform (Tessendorf / Phillips-JONSWAP) Ocean Engine.
 *
 * Orchestrates the 3+1 spatial cascades and delegates spectral synthesis, radix-2 IFFT kernels,
 * and Jacobian foam advection/sampling to focused internal helpers while preserving all public
 * buffers, constants, and query APIs.
 */
class FftOceanSpectrum {

    companion object {
        const val N = 64
        const val LOG2_N = 6
        const val GRID_SIZE = N * N

        const val MICRO_N = 256
        const val MICRO_LOG2_N = 8
        const val MICRO_SIZE = MICRO_N * MICRO_N

        const val L_MACRO = 112.0f // Cascade M tile length (meters) - macro deep-ocean swell
        const val L0 = 48.0f       // Cascade 0 tile length (meters) - primary rolling swell
        const val L1 = 13.7f       // Cascade 1 tile length (meters) - mid wind chop
        const val L2 = 3.1f        // Cascade 2 tile length (meters) - fine capillary micro-facets

        const val DISP_SCALE = 3.2f
        const val HEIGHT_SCALE = 3.2f
        const val MACRO_HEIGHT_SCALE = 2.4f
        const val MACRO_SLOPE_SCALE = 1.4f
        const val SLOPE_SCALE0 = 2.0f
        const val SLOPE_SCALE1 = 2.4f
        const val MICRO_SLOPE_SCALE = 1.8f
    }

    private val kernels = FftRadixKernels()

    // Deterministic Gaussian random seeds for reproducible spectral ocean
    private val gaussRe0 = FloatArray(GRID_SIZE)
    private val gaussIm0 = FloatArray(GRID_SIZE)
    private val gaussRe1 = FloatArray(GRID_SIZE)
    private val gaussIm1 = FloatArray(GRID_SIZE)
    private val gaussReM = FloatArray(GRID_SIZE)
    private val gaussImM = FloatArray(GRID_SIZE)

    // Base t=0 spectra h0(k) and dispersion omega(k) for Cascade 0, Cascade 1 & Cascade M (macro swell)
    private val h0Re0 = FloatArray(GRID_SIZE)
    private val h0Im0 = FloatArray(GRID_SIZE)
    private val omega0 = FloatArray(GRID_SIZE)

    private val h0Re1 = FloatArray(GRID_SIZE)
    private val h0Im1 = FloatArray(GRID_SIZE)
    private val omega1 = FloatArray(GRID_SIZE)

    private val h0ReM = FloatArray(GRID_SIZE)
    private val h0ImM = FloatArray(GRID_SIZE)
    private val omegaM = FloatArray(GRID_SIZE)

    // Precomputed wave vector components for N=64
    private val kx0 = FloatArray(N)
    private val kx1 = FloatArray(N)
    private val kxM = FloatArray(N)

    // Working complex buffers (zero allocation per frame)
    private val htRe0 = FloatArray(GRID_SIZE)
    private val htIm0 = FloatArray(GRID_SIZE)
    private val htRe1 = FloatArray(GRID_SIZE)
    private val htIm1 = FloatArray(GRID_SIZE)
    private val htReM = FloatArray(GRID_SIZE)
    private val htImM = FloatArray(GRID_SIZE)

    private val bufRe = FloatArray(GRID_SIZE)
    private val bufIm = FloatArray(GRID_SIZE)

    // Real spatial output grids (used directly for GPU packing AND exact 6-DOF CPU buoyancy!)
    val height0 = FloatArray(GRID_SIZE)
    val height1 = FloatArray(GRID_SIZE)
    val heightM = FloatArray(GRID_SIZE)
    val dispX0 = FloatArray(GRID_SIZE)
    val dispZ0 = FloatArray(GRID_SIZE)
    val slopeX0 = FloatArray(GRID_SIZE)
    val slopeZ0 = FloatArray(GRID_SIZE)
    val slopeX1 = FloatArray(GRID_SIZE)
    val slopeZ1 = FloatArray(GRID_SIZE)
    val slopeXM = FloatArray(GRID_SIZE)
    val slopeZM = FloatArray(GRID_SIZE)
    val dispX1 = FloatArray(GRID_SIZE)
    val dispZ1 = FloatArray(GRID_SIZE)
    val fold0 = FloatArray(GRID_SIZE)
    val fold1 = FloatArray(GRID_SIZE)
    val persistentFoam0 = FloatArray(GRID_SIZE)
    val persistentFoam1 = FloatArray(GRID_SIZE)
    private val tempFoam = FloatArray(GRID_SIZE)

    // Direct RGBA8 GPU texture buffers
    val dispTex0Buffer: ByteBuffer = ByteBuffer.allocateDirect(GRID_SIZE * 4).order(ByteOrder.nativeOrder())
    val normTex0Buffer: ByteBuffer = ByteBuffer.allocateDirect(GRID_SIZE * 4).order(ByteOrder.nativeOrder())
    val normTex1Buffer: ByteBuffer = ByteBuffer.allocateDirect(GRID_SIZE * 4).order(ByteOrder.nativeOrder())
    val dispTexMacroBuffer: ByteBuffer = ByteBuffer.allocateDirect(GRID_SIZE * 4).order(ByteOrder.nativeOrder())
    val microTexABuffer: ByteBuffer = ByteBuffer.allocateDirect(MICRO_SIZE * 4).order(ByteOrder.nativeOrder())
    val microTexBBuffer: ByteBuffer = ByteBuffer.allocateDirect(MICRO_SIZE * 4).order(ByteOrder.nativeOrder())

    private val dispTex0Bytes = ByteArray(GRID_SIZE * 4)
    private val normTex0Bytes = ByteArray(GRID_SIZE * 4)
    private val normTex1Bytes = ByteArray(GRID_SIZE * 4)
    private val dispTexMacroBytes = ByteArray(GRID_SIZE * 4)

    @Volatile
    var microTexturesDirty: Boolean = true
        private set

    var tileLMacro: Float = L_MACRO
        private set
    var tileL0: Float = L0
        private set
    var tileL1: Float = L1
        private set
    var tileL2: Float = L2
        private set
    var cascade0PeakK: Float = (2.0 * PI / L0).toFloat()
        private set
    var crossWindEnergyRatio: Float = 0f
        private set

    val packedHeightRe = FloatArray(GRID_SIZE)
    val packedHeightIm = FloatArray(GRID_SIZE)

    private var lastWindSpeed = -1f
    private var lastWindDir = -999f
    private var lastWaveHeight = -1f
    private var lastPeakWavelength = -1f
    private var lastCrossWind = -1f
    private var lastMicroWindDir = -999f
    private var lastMicroWindSpeed = -1f
    private var lastMicroCross = -1f

    // Pause / dt=0 replay: heights depend only on simTime + spectrum, and foam is idempotent at dt=0.
    private var steppedOnce = false
    private var lastStepTime = 0f
    private var lastChop = -1f
    private var lastFoldWaveHeight = -1f
    private var lastFoamWindward = -1f
    private var lastFoamDecay = -1f

    init {
        for (i in 0 until N) {
            val signed = if (i < N / 2) i else i - N
            kx0[i] = (2.0 * PI * signed / L0).toFloat()
            kx1[i] = (2.0 * PI * signed / L1).toFloat()
            kxM[i] = (2.0 * PI * signed / L_MACRO).toFloat()
        }
        kernels.fillGaussianField(gaussRe0, gaussIm0, seed = 0x1A2B3C4D)
        kernels.fillGaussianField(gaussRe1, gaussIm1, seed = 0x5E6F7A8B)
        kernels.fillGaussianField(gaussReM, gaussImM, seed = 0x7B4C91E3)
        synthesizeCapillaryMaps(windDirRad = 2.35f, windSpeed = 12f, crossWind = 0.15f)
    }

    fun markMicroTexturesUploaded() {
        microTexturesDirty = false
    }

    fun resetTemporalFoam() {
        persistentFoam0.fill(0f)
        persistentFoam1.fill(0f)
        steppedOnce = false
    }

    /**
     * Ensures the FFT wave grids are evaluated for [simTime] and [params] without repeating work
     * if [step] already ran for the current frame.
     */
    fun ensureStepped(simTime: Float, params: SimulationParams, dt: Float = 0.016f) {
        if (!steppedOnce || kotlin.math.abs(simTime - lastStepTime) > 1e-4f) {
            step(simTime, params, dt)
        }
    }

    /**
     * Rebuilds h0(k) JONSWAP base spectra when wind speed, wind direction, or wave height changes,
     * executes packed 64x64 2D Inverse FFTs, and advances temporal persistent advected foam.
     *
     * Returns false when the call is a frozen replay (same time, dt ≈ 0, same chop/foam inputs)
     * and the GPU textures are already current. Callers should skip the texture upload.
     */
    fun step(simTime: Float, params: SimulationParams, dt: Float = 0.016f): Boolean {
        val windSpeed = params.windSpeed.coerceIn(1.5f, 32f)
        val windDirRad = Math.toRadians(params.windDirectionDeg.toDouble()).toFloat()
        val waveHeight = params.waveHeight.coerceIn(0.10f, 2.5f)
        val chop = params.choppiness.coerceIn(0.05f, 1.35f)
        val peakWavelength = params.peakWavelengthM.coerceIn(8f, 180f)
        val crossWind = params.crossWind.coerceIn(0f, 1f)
        val kp = (2.0 * PI / peakWavelength).toFloat()

        val spectrumChanged =
            kotlin.math.abs(windSpeed - lastWindSpeed) > 0.08f ||
                kotlin.math.abs(windDirRad - lastWindDir) > 0.015f ||
                kotlin.math.abs(waveHeight - lastWaveHeight) > 0.015f ||
                kotlin.math.abs(peakWavelength - lastPeakWavelength) > 0.4f ||
                kotlin.math.abs(crossWind - lastCrossWind) > 0.02f

        if (spectrumChanged) {
            lastWindSpeed = windSpeed
            lastWindDir = windDirRad
            lastWaveHeight = waveHeight
            lastPeakWavelength = peakWavelength
            lastCrossWind = crossWind

            tileL0 = (peakWavelength * 2.2f).coerceIn(24f, 220f)
            tileL1 = (tileL0 / 3.5f).coerceIn(8f, 64f)
            tileLMacro = (tileL0 * 2.41f).coerceIn(108f, 340f)
            rebuildKAxis()

            val peak = FftSpectralMath.buildBaseSpectrum(
                h0Re = h0Re0, h0Im = h0Im0, omega = omega0,
                gRe = gaussRe0, gIm = gaussIm0, kAxis = kx0,
                windSpeed = windSpeed, windDirRad = windDirRad,
                ampScale = waveHeight * 0.56f, kMin = kp * 0.28f, kMax = kp * 3.6f,
                swellAlignment = 3.2f, crossWind = crossWind, trackPeak = true
            )
            if (peak != null) {
                cascade0PeakK = peak.peakK
                crossWindEnergyRatio = peak.crossWindEnergyRatio
            }
            val chopWindScale = 0.68f + (min(windSpeed, 22f) / 26f)
            FftSpectralMath.buildBaseSpectrum(
                h0Re = h0Re1, h0Im = h0Im1, omega = omega1,
                gRe = gaussRe1, gIm = gaussIm1, kAxis = kx1,
                windSpeed = windSpeed, windDirRad = windDirRad,
                ampScale = min(waveHeight * 0.21f * chopWindScale, 0.44f),
                kMin = kp * 2.2f, kMax = kp * 14f,
                swellAlignment = 1.9f, crossWind = crossWind, trackPeak = false
            )
            FftSpectralMath.buildBaseSpectrum(
                h0Re = h0ReM, h0Im = h0ImM, omega = omegaM,
                gRe = gaussReM, gIm = gaussImM, kAxis = kxM,
                windSpeed = windSpeed, windDirRad = windDirRad,
                ampScale = waveHeight * 0.28f, kMin = kp * 0.11f, kMax = kp * 0.58f,
                swellAlignment = 4.2f, crossWind = crossWind * 0.45f, trackPeak = false
            )

            if (kotlin.math.abs(windDirRad - lastMicroWindDir) > 0.14f ||
                kotlin.math.abs(windSpeed - lastMicroWindSpeed) > 3.5f ||
                kotlin.math.abs(crossWind - lastMicroCross) > 0.08f
            ) {
                synthesizeCapillaryMaps(windDirRad, windSpeed, crossWind)
            }
        }

        val foamWindward = params.foamWindwardStrength.coerceIn(0f, 1.5f)
        val foamDecay = params.foamDecayTime.coerceIn(0.4f, 12f)
        // Playing frames always advance simTime or pass dt > 0, so this only catches pause and resets.
        if (steppedOnce &&
            !spectrumChanged &&
            dt <= 1e-5f &&
            simTime == lastStepTime &&
            chop == lastChop &&
            waveHeight == lastFoldWaveHeight &&
            foamWindward == lastFoamWindward &&
            foamDecay == lastFoamDecay
        ) {
            return false
        }
        lastStepTime = simTime
        lastChop = chop
        lastFoldWaveHeight = waveHeight
        lastFoamWindward = foamWindward
        lastFoamDecay = foamDecay
        steppedOnce = true

        FftSpectralMath.evaluateTimeSpectrum(h0Re0, h0Im0, omega0, simTime, htRe0, htIm0)
        FftSpectralMath.evaluateTimeSpectrum(h0Re1, h0Im1, omega1, simTime, htRe1, htIm1)
        FftSpectralMath.evaluateTimeSpectrum(h0ReM, h0ImM, omegaM, simTime, htReM, htImM)

        for (i in 0 until GRID_SIZE) {
            bufRe[i] = htRe0[i] - htIm1[i]
            bufIm[i] = htIm0[i] + htRe1[i]
        }
        System.arraycopy(bufRe, 0, packedHeightRe, 0, GRID_SIZE)
        System.arraycopy(bufIm, 0, packedHeightIm, 0, GRID_SIZE)
        kernels.ifft2D64(bufRe, bufIm)
        System.arraycopy(bufRe, 0, height0, 0, GRID_SIZE)
        System.arraycopy(bufIm, 0, height1, 0, GRID_SIZE)

        val lambda0 = (0.30f + chop * 0.56f).coerceIn(0.15f, 0.92f)
        FftSpectralMath.packChopSpectrum(htRe0, htIm0, kx0, lambda0, bufRe, bufIm)
        kernels.ifft2D64(bufRe, bufIm)
        System.arraycopy(bufRe, 0, dispX0, 0, GRID_SIZE)
        System.arraycopy(bufIm, 0, dispZ0, 0, GRID_SIZE)

        FftSpectralMath.packSlopeSpectrum(htRe0, htIm0, kx0, bufRe, bufIm)
        kernels.ifft2D64(bufRe, bufIm)
        System.arraycopy(bufRe, 0, slopeX0, 0, GRID_SIZE)
        System.arraycopy(bufIm, 0, slopeZ0, 0, GRID_SIZE)

        FftSpectralMath.packSlopeSpectrum(htRe1, htIm1, kx1, bufRe, bufIm)
        kernels.ifft2D64(bufRe, bufIm)
        System.arraycopy(bufRe, 0, slopeX1, 0, GRID_SIZE)
        System.arraycopy(bufIm, 0, slopeZ1, 0, GRID_SIZE)

        val lambda1 = (0.38f + chop * 0.78f).coerceIn(0.18f, 1.32f)
        FftSpectralMath.packChopSpectrum(htRe1, htIm1, kx1, lambda1, bufRe, bufIm)
        kernels.ifft2D64(bufRe, bufIm)
        System.arraycopy(bufRe, 0, dispX1, 0, GRID_SIZE)
        System.arraycopy(bufIm, 0, dispZ1, 0, GRID_SIZE)

        System.arraycopy(htReM, 0, bufRe, 0, GRID_SIZE)
        System.arraycopy(htImM, 0, bufIm, 0, GRID_SIZE)
        kernels.ifft2D64(bufRe, bufIm)
        System.arraycopy(bufRe, 0, heightM, 0, GRID_SIZE)

        FftSpectralMath.packSlopeSpectrum(htReM, htImM, kxM, bufRe, bufIm)
        kernels.ifft2D64(bufRe, bufIm)
        System.arraycopy(bufRe, 0, slopeXM, 0, GRID_SIZE)
        System.arraycopy(bufIm, 0, slopeZM, 0, GRID_SIZE)

        val stormNorm = 1f / (1f + max(0f, waveHeight - 1.05f) * 0.55f)
        FftFoamAndSampling.computeJacobianFold(
            dxGrid = dispX0, dzGrid = dispZ0, heightGrid = height0,
            tileL = tileL0, outFold = fold0,
            jacobianCutoff = 0.96f, crestElevMin = max(0.20f, waveHeight * 0.16f),
            slopeNorm = stormNorm, gain = 1.45f
        )
        FftFoamAndSampling.computeJacobianFold(
            dxGrid = dispX1, dzGrid = dispZ1, heightGrid = height1,
            tileL = tileL1, outFold = fold1,
            jacobianCutoff = 0.92f, crestElevMin = max(0.09f, waveHeight * 0.08f),
            slopeNorm = stormNorm, gain = 1.05f
        )

        val wx = cos(windDirRad)
        val wz = sin(windDirRad)
        val advectSpeed = (0.36f + windSpeed * 0.032f) * foamWindward
        val safeDt = dt.coerceIn(0f, 0.05f)
        val decayTau = foamDecay
        FftFoamAndSampling.advectAndAccumulateFoam(
            persistent = persistentFoam0, instantCrest = fold0, tempFoam = tempFoam,
            tileL = tileL0, velX = wx * advectSpeed, velZ = wz * advectSpeed,
            dt = safeDt, decayTau = decayTau
        )
        FftFoamAndSampling.advectAndAccumulateFoam(
            persistent = persistentFoam1, instantCrest = fold1, tempFoam = tempFoam,
            tileL = tileL1, velX = wx * (advectSpeed * 0.85f), velZ = wz * (advectSpeed * 0.85f),
            dt = safeDt, decayTau = decayTau * 0.7f
        )

        packGpuTextures()
        return true
    }

    fun invertDisplacement(worldX: Float, worldZ: Float, dispScale: Float, out: FloatArray) {
        FftFoamAndSampling.invertDisplacement(dispX0, dispZ0, tileL0, worldX, worldZ, dispScale, out)
    }

    fun sampleInstantFold(x: Float, z: Float): Float {
        val f0 = FftFoamAndSampling.sampleDisp(fold0, x, z, tileL0)
        val f1 = FftFoamAndSampling.sampleDisp(fold1, x, z, tileL1)
        return max(f0, f1)
    }

    fun sampleHeightSlopeFold(x: Float, z: Float, out: FloatArray, dispScale: Float = 1f) {
        val rest = floatArrayOf(x, z)
        invertDisplacement(x, z, dispScale, rest)
        val px = rest[0]
        val pz = rest[1]

        val u0 = ((px / tileL0) % 1f + 1f) % 1f * N
        val v0 = ((pz / tileL0) % 1f + 1f) % 1f * N
        val x0a = u0.toInt() and (N - 1)
        val z0a = v0.toInt() and (N - 1)
        val x0b = (x0a + 1) and (N - 1)
        val z0b = (z0a + 1) and (N - 1)
        val fx0 = u0 - x0a
        val fz0 = v0 - z0a
        val i00 = z0a * N + x0a
        val i10 = z0a * N + x0b
        val i01 = z0b * N + x0a
        val i11 = z0b * N + x0b

        val h0 = FftFoamAndSampling.bilerp(height0, i00, i10, i01, i11, fx0, fz0)
        val sx0 = FftFoamAndSampling.bilerp(slopeX0, i00, i10, i01, i11, fx0, fz0)
        val sz0 = FftFoamAndSampling.bilerp(slopeZ0, i00, i10, i01, i11, fx0, fz0)
        val f0 = FftFoamAndSampling.bilerp(persistentFoam0, i00, i10, i01, i11, fx0, fz0)

        val u1 = ((px / tileL1) % 1f + 1f) % 1f * N
        val v1 = ((pz / tileL1) % 1f + 1f) % 1f * N
        val x1a = u1.toInt() and (N - 1)
        val z1a = v1.toInt() and (N - 1)
        val x1b = (x1a + 1) and (N - 1)
        val z1b = (z1a + 1) and (N - 1)
        val fx1 = u1 - x1a
        val fz1 = v1 - z1a
        val j00 = z1a * N + x1a
        val j10 = z1a * N + x1b
        val j01 = z1b * N + x1a
        val j11 = z1b * N + x1b

        val h1 = FftFoamAndSampling.bilerp(height1, j00, j10, j01, j11, fx1, fz1)
        val sx1 = FftFoamAndSampling.bilerp(slopeX1, j00, j10, j01, j11, fx1, fz1)
        val sz1 = FftFoamAndSampling.bilerp(slopeZ1, j00, j10, j01, j11, fx1, fz1)
        val f1 = FftFoamAndSampling.bilerp(persistentFoam1, j00, j10, j01, j11, fx1, fz1)

        val uM = ((px / tileLMacro) % 1f + 1f) % 1f * N
        val vM = ((pz / tileLMacro) % 1f + 1f) % 1f * N
        val xMa = uM.toInt() and (N - 1)
        val zMa = vM.toInt() and (N - 1)
        val xMb = (xMa + 1) and (N - 1)
        val zMb = (zMa + 1) and (N - 1)
        val fxM = uM - xMa
        val fzM = vM - zMa
        val m00 = zMa * N + xMa
        val m10 = zMa * N + xMb
        val m01 = zMb * N + xMa
        val m11 = zMb * N + xMb
        val hM = FftFoamAndSampling.bilerp(heightM, m00, m10, m01, m11, fxM, fzM)
        val sxM = FftFoamAndSampling.bilerp(slopeXM, m00, m10, m01, m11, fxM, fzM)
        val szM = FftFoamAndSampling.bilerp(slopeZM, m00, m10, m01, m11, fxM, fzM)

        out[0] = h0 + h1 * 0.52f + hM * 0.36f
        out[1] = sx0 + sx1 * 0.65f + sxM * 0.34f
        out[2] = sz0 + sz1 * 0.65f + szM * 0.34f
        out[3] = max(f0, f1)
    }

    /** Test hook. Same unnormalized IFFT the renderer uses. */
    fun ifft64ForTest(re: FloatArray, im: FloatArray) {
        kernels.ifft2D64(re, im)
    }

    private fun synthesizeCapillaryMaps(windDirRad: Float, windSpeed: Float, crossWind: Float) {
        lastMicroWindDir = windDirRad
        lastMicroWindSpeed = windSpeed
        lastMicroCross = crossWind
        kernels.synthesizeCapillaryMaps256(
            windDirRad = windDirRad,
            windSpeed = windSpeed,
            crossWind = crossWind,
            microTexABuffer = microTexABuffer,
            microTexBBuffer = microTexBBuffer
        )
        microTexturesDirty = true
    }

    private fun rebuildKAxis() {
        for (i in 0 until N) {
            val signed = if (i < N / 2) i else i - N
            kx0[i] = (2.0 * PI * signed / tileL0).toFloat()
            kx1[i] = (2.0 * PI * signed / tileL1).toFloat()
            kxM[i] = (2.0 * PI * signed / tileLMacro).toFloat()
        }
    }

    private fun packGpuTextures() {
        for (i in 0 until GRID_SIZE) {
            val b = i * 4
            val dx0 = FftRadixKernels.encodeSigned(dispX0[i], DISP_SCALE)
            val h0 = FftRadixKernels.encodeSigned(height0[i], HEIGHT_SCALE)
            val dz0 = FftRadixKernels.encodeSigned(dispZ0[i], DISP_SCALE)
            val f0 = FftRadixKernels.encodeUnit(persistentFoam0[i])

            dispTex0Bytes[b] = dx0
            dispTex0Bytes[b + 1] = h0
            dispTex0Bytes[b + 2] = dz0
            dispTex0Bytes[b + 3] = f0

            normTex0Bytes[b] = FftRadixKernels.encodeSigned(slopeX0[i], SLOPE_SCALE0)
            normTex0Bytes[b + 1] = FftRadixKernels.encodeSigned(slopeZ0[i], SLOPE_SCALE0)
            normTex0Bytes[b + 2] = f0
            normTex0Bytes[b + 3] = h0

            normTex1Bytes[b] = FftRadixKernels.encodeSigned(slopeX1[i], SLOPE_SCALE1)
            normTex1Bytes[b + 1] = FftRadixKernels.encodeSigned(slopeZ1[i], SLOPE_SCALE1)
            normTex1Bytes[b + 2] = FftRadixKernels.encodeUnit(persistentFoam1[i])
            normTex1Bytes[b + 3] = FftRadixKernels.encodeSigned(height1[i], 1.4f)

            val mSlopeMag = sqrt(slopeXM[i] * slopeXM[i] + slopeZM[i] * slopeZM[i])
            dispTexMacroBytes[b] = FftRadixKernels.encodeSigned(heightM[i], MACRO_HEIGHT_SCALE)
            dispTexMacroBytes[b + 1] = FftRadixKernels.encodeSigned(slopeXM[i], MACRO_SLOPE_SCALE)
            dispTexMacroBytes[b + 2] = FftRadixKernels.encodeSigned(slopeZM[i], MACRO_SLOPE_SCALE)
            dispTexMacroBytes[b + 3] = FftRadixKernels.encodeUnit(mSlopeMag * 1.35f)
        }

        dispTex0Buffer.clear()
        dispTex0Buffer.put(dispTex0Bytes)
        dispTex0Buffer.position(0)

        normTex0Buffer.clear()
        normTex0Buffer.put(normTex0Bytes)
        normTex0Buffer.position(0)

        normTex1Buffer.clear()
        normTex1Buffer.put(normTex1Bytes)
        normTex1Buffer.position(0)

        dispTexMacroBuffer.clear()
        dispTexMacroBuffer.put(dispTexMacroBytes)
        dispTexMacroBuffer.position(0)
    }
}
