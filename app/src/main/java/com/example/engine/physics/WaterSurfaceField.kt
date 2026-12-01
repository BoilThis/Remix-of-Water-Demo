package com.example.engine.physics

import com.example.engine.model.RippleEvent
import com.example.engine.model.SimulationMode
import com.example.engine.model.SimulationParams
import com.example.engine.model.VesselType
import com.example.engine.model.WaterSample
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

data class WakeNode(
    var x: Float = 0f,
    var z: Float = 0f,
    var fwdX: Float = 0f,
    var fwdZ: Float = 1f,
    var startTime: Float = -100f,
    var speedNorm: Float = 0f,
    var widthScale: Float = 1f,
    var persistScale: Float = 1f
)

data class HydroWakeMetrics(
    val foamEnergy: Float,
    val widthScale: Float,
    val persistScale: Float,
    val sternStepMeters: Float,
    val gridFoamIntensity: Float,
    val gridFoamRadius: Float
)

/**
 * Multi-Cascade 2D FFT Ocean Surface Field, crescent tropical island bathymetry,
 * interactive ripple ring buffer, and 56-node downwind-drifting directional Kelvin V-wake buffer.
 *
 * Bridges FftOceanSpectrum directly to both GPU mipmapped FFT textures and exact O(1) bilinear
 * CPU buoyancy queries so vessels and props heave, pitch, and roll in 1:1 sync with FFT swells.
 */
class WaterSurfaceField {

    companion object {
        const val MAX_RIPPLES = 24
        const val MAX_WAKE_NODES = 56

        /**
         * Unified naval-hydrodynamic wake calculator shared across all vessel classes, weights,
         * speeds, planing states, and turn rates.
         * Combines length-based Froude number, displaced weight^0.75 momentum, hull mass ratio,
         * planing jet aeration, and cornering side-carve boost.
         */
        fun computeHydroWakeMetrics(
            spec: VesselHullSpec,
            speed: Float,
            weightScale: Float,
            planingFactor: Float = 0f,
            yawRate: Float = 0f
        ): HydroWakeMetrics {
            val clampedWeight = weightScale.coerceIn(0.5f, 3.0f)
            val hullLength = (spec.halfLength * 2f).coerceAtLeast(2.0f)
            val hullBeam = (spec.halfWidth * 2f).coerceAtLeast(0.8f)

            val froudeLen = speed / sqrt(9.81f * hullLength)
            val speedFlux = ((speed / 4.2f) * 0.52f + froudeLen * 0.82f).coerceIn(0.18f, 2.35f)
            val weightFactor = 0.64f + 0.36f * Math.pow(clampedWeight.toDouble(), 0.75).toFloat()
            val hullMassScale = Math.pow((spec.baseMass / 8.5f).coerceIn(0.45f, 20f).toDouble(), 0.16).toFloat()
                .coerceIn(0.86f, 1.56f)
            val jetPlaningBoost = if (spec.canPlane) (1f + planingFactor.coerceIn(0f, 1f) * 0.28f) else 1f
            val turnCarveBoost = (abs(yawRate) * hullBeam * 0.14f).coerceIn(0f, 0.38f)

            val foamEnergy = ((speedFlux * 0.68f + 0.34f) *
                weightFactor *
                (0.70f + 0.30f * spec.wakeIntensityScale) *
                jetPlaningBoost +
                turnCarveBoost).coerceIn(0.25f, 2.85f)

            val weightWidthMod = 0.86f + 0.14f * Math.pow(clampedWeight.toDouble(), 0.65).toFloat()
            val widthScale = (spec.wakeWidthScale *
                weightWidthMod *
                (1f - planingFactor.coerceIn(0f, 1f) * 0.08f + turnCarveBoost * 0.25f))
                .coerceIn(0.50f, 6.2f)

            val speedPersist = 0.88f + 0.12f * (speed / 10f).coerceIn(0f, 1.5f)
            val weightPersist = 0.76f + 0.24f * Math.pow(clampedWeight.toDouble(), 0.60).toFloat()
            val persistScale = (hullMassScale * weightPersist * speedPersist).coerceIn(0.68f, 2.60f)

            // Arc-length step spans ~4.5 to 15+ boat lengths across 56 ring-buffer nodes at any speed
            val sternStepMeters = (0.55f + hullLength * 0.055f + spec.wakeWidthScale * 0.16f).coerceIn(0.55f, 3.20f)

            val intensityCurve = (0.72f + 0.28f * spec.wakeIntensityScale).coerceIn(0.82f, 1.44f)
            val gridFoamIntensity = ((0.30f + 0.14f * speedFlux) *
                (0.80f + 0.20f * weightFactor) *
                intensityCurve *
                (0.95f + planingFactor.coerceIn(0f, 1f) * 0.08f)).coerceIn(0.24f, 0.76f)
            val gridFoamRadius = ((0.72f + 0.09f * clampedWeight) * widthScale).coerceIn(0.45f, 4.90f)

            return HydroWakeMetrics(
                foamEnergy = foamEnergy,
                widthScale = widthScale,
                persistScale = persistScale,
                sternStepMeters = sternStepMeters,
                gridFoamIntensity = gridFoamIntensity,
                gridFoamRadius = gridFoamRadius
            )
        }
    }

    val fftSpectrum = FftOceanSpectrum()
    val foamField = WorldFoamField()
    val wakeField = DispersiveWakeField()
    val coastalSwash = CoastalSwashField()

    // 24-slot ring buffer of touch, rain & splashdown ripples: vec4(x, z, startTime, amplitude)
    private val ripples = Array(MAX_RIPPLES) { RippleEvent() }
    val rippleUniforms = FloatArray(MAX_RIPPLES * 4)
    private var rippleCursor = 0
    var hasActiveRipples = false
        private set

    // 56-slot ring buffer of downwind-drifting directional boat wake trail nodes
    private val wakeNodes = Array(MAX_WAKE_NODES) { WakeNode() }
    val wakePointUniforms = FloatArray(MAX_WAKE_NODES * 4) // vec4(x, z, startTime, foamEnergy)
    val wakeDirUniforms = FloatArray(MAX_WAKE_NODES * 4)   // vec4(fwdX, fwdZ, widthScale, persistScale)
    val wakeBounds = floatArrayOf(1f, 1f, -1f, -1f)        // minX, minZ, maxX, maxZ (min > max when inactive)
    private var wakeCursor = 0

    private val scratchSample = FloatArray(4)
    private val scratchWake = FloatArray(3)

    fun stepFftSpectrum(simTime: Float, params: SimulationParams, dt: Float = 0.016f): Boolean {
        return fftSpectrum.step(simTime, params, dt)
    }

    fun ensureCoastalBaked() {
        if (!coastalSwash.bakedReady) {
            coastalSwash.bakeFromHeightfield(this)
        }
    }

    fun stepCoastalSwash(dt: Float, simTime: Float, params: SimulationParams) {
        if (params.mode == SimulationMode.COASTAL_SHORE) {
            coastalSwash.step(dt, simTime, params, this)
        }
    }

    fun injectRipple(x: Float, z: Float, simTime: Float, amplitude: Float) {
        val r = ripples[rippleCursor]
        r.x = x
        r.z = z
        r.startTime = simTime
        r.amplitude = amplitude.coerceIn(0.02f, 0.28f)
        rippleCursor = (rippleCursor + 1) % MAX_RIPPLES
    }

    fun injectWakeNode(
        x: Float,
        z: Float,
        fwdX: Float,
        fwdZ: Float,
        simTime: Float,
        speedNorm: Float,
        widthScale: Float = 1.0f,
        persistScale: Float = 1.0f
    ) {
        val node = wakeNodes[wakeCursor]
        node.x = x
        node.z = z
        val len = sqrt(fwdX * fwdX + fwdZ * fwdZ).coerceAtLeast(0.001f)
        node.fwdX = fwdX / len
        node.fwdZ = fwdZ / len
        node.startTime = simTime
        node.speedNorm = speedNorm.coerceIn(0.1f, 2.95f)
        node.widthScale = widthScale.coerceIn(0.50f, 6.2f)
        node.persistScale = persistScale.coerceIn(0.65f, 2.65f)
        wakeCursor = (wakeCursor + 1) % MAX_WAKE_NODES
    }

    /**
     * Gently advects active Kelvin V-wake trail nodes downwind so foam ribbons curve
     * and drift naturally across the ocean surface with infinite per-pixel sharpness.
     */
    fun stepWakeDrift(dt: Float, params: SimulationParams) {
        if (dt <= 0f) return
        val windRad = Math.toRadians(params.windDirectionDeg.toDouble()).toFloat()
        val driftSpeed = 0.04f + params.windSpeed * 0.055f + params.waveHeight * params.waveHeight * 0.24f
        val dx = cos(windRad) * driftSpeed * dt
        val dz = sin(windRad) * driftSpeed * dt
        for (i in 0 until MAX_WAKE_NODES) {
            val node = wakeNodes[i]
            if (node.speedNorm > 0.01f && node.startTime > -50f) {
                node.x += dx
                node.z += dz
            }
        }
    }

    fun clearRipples() {
        for (i in 0 until MAX_RIPPLES) {
            ripples[i].startTime = -100f
            ripples[i].amplitude = 0f
        }
        fftSpectrum.resetTemporalFoam()
        foamField.clear()
        wakeField.clear()
        if (coastalSwash.bakedReady) {
            coastalSwash.resetDynamicState()
        }
        clearWakeTrail()
        syncRippleUniforms()
    }

    fun clearWakeTrail() {
        for (i in 0 until MAX_WAKE_NODES) {
            wakeNodes[i].startTime = -100f
            wakeNodes[i].speedNorm = 0f
        }
        syncWakeUniforms()
    }

    fun syncRippleUniforms() {
        var anyActive = false
        for (i in 0 until MAX_RIPPLES) {
            val r = ripples[i]
            val idx = i * 4
            rippleUniforms[idx] = r.x
            rippleUniforms[idx + 1] = r.z
            rippleUniforms[idx + 2] = r.startTime
            rippleUniforms[idx + 3] = r.amplitude
            if (r.amplitude > 0.001f && r.startTime > -50f) anyActive = true
        }
        hasActiveRipples = anyActive
    }

    fun recenterWorldFields(camX: Float, camZ: Float) {
        foamField.recenter(camX, camZ)
        wakeField.recenter(camX, camZ)
    }

    fun stampWake(
        x: Float,
        z: Float,
        vx: Float,
        vz: Float,
        yaw: Float,
        dt: Float,
        weightScale: Float = 1.0f,
        bowSliceZ: Float = 1.12f,
        bowSliceIntensity: Float = 0f,
        vesselType: VesselType = VesselType.PATROL_CRUISER,
        planingFactor: Float = 0f,
        yawRate: Float = 0f
    ) {
        val speed = sqrt(vx * vx + vz * vz)
        if (speed < 0.35f || dt <= 0f) return
        val safeDt = dt.coerceIn(0f, 0.05f)
        val spec = BoatHullProfile.specFor(vesselType)
        val sternDist = abs(spec.sternZ)

        val keelX = sin(yaw)
        val keelZ = cos(yaw)
        val portX = cos(yaw)
        val portZ = -sin(yaw)
        val pathX = vx / speed
        val pathZ = vz / speed

        val clampedWeight = weightScale.coerceIn(0.5f, 3.0f)
        val hydro = computeHydroWakeMetrics(spec, speed, clampedWeight, planingFactor, yawRate)
        val weightBoost = (0.76f + clampedWeight * 0.24f) * spec.wakeIntensityScale
        val rate = (0.28f * speed * weightBoost).coerceIn(0.14f, 6.50f)
        val amp = (rate * safeDt).coerceAtMost(0.32f)

        // 1. Stern wave rebound crest & path-trailing dispersive Kelvin wake scaled to vessel beam/displacement
        val sternX = x - keelX * sternDist
        val sternZ = z - keelZ * sternDist
        val aftSpacing = (0.68f * hydro.widthScale).coerceIn(0.55f, 4.6f)
        val aftX = sternX - pathX * aftSpacing
        val aftZ = sternZ - pathZ * aftSpacing
        val waveRadius = ((1.35f + clampedWeight * 0.14f) * spec.wakeWidthScale).coerceIn(1.10f, 8.8f)
        wakeField.stamp(sternX, sternZ, amp * 0.96f, radiusTexels = waveRadius)
        wakeField.stamp(aftX, aftZ, amp * 0.62f, radiusTexels = waveRadius * 0.94f)

        // 2. Aerated stern prop-wash foam locked into WorldFoamField driven by unified HydroWakeMetrics
        val propFoam = hydro.gridFoamIntensity
        val foamRadius = hydro.gridFoamRadius
        foamField.stampFoam(sternX, sternZ, propFoam, radiusMeters = foamRadius)
        foamField.stampFoam(aftX, aftZ, propFoam * 0.56f, radiusMeters = foamRadius * 0.90f)
        if (spec.wakeWidthScale >= 2.1f) {
            // Broader twin-flank churning stern wash & turbulent boiling edge for Superyacht & Container Freighter
            val flankOff = spec.halfWidth * 0.64f
            val aft2X = aftX - pathX * (aftSpacing * 0.90f)
            val aft2Z = aftZ - pathZ * (aftSpacing * 0.90f)
            foamField.stampFoam(aft2X, aft2Z, propFoam * 0.44f, radiusMeters = foamRadius * 0.94f)
            for (sideSign in floatArrayOf(1f, -1f)) {
                val fx = sternX + portX * (flankOff * sideSign)
                val fz = sternZ + portZ * (flankOff * sideSign)
                foamField.stampFoam(fx, fz, propFoam * 0.58f, radiusMeters = foamRadius * 0.72f)
                wakeField.stamp(fx, fz, amp * 0.45f, radiusTexels = (waveRadius * 0.72f).coerceAtLeast(1.4f))
            }
        }

        // 3. Dipole hull-slicing physical wave forcing when underway:
        //    - Positive surging bow pressure mound & twin shoulder crests peeling off port & starboard
        //    - Negative midship-aft displacement trough carving real 3D wave trough-to-crest Kelvin energy
        if (bowSliceIntensity > 0.06f) {
            val clampedSlice = bowSliceIntensity.coerceIn(0f, 1.65f)
            val shoulderHalfW = BoatHullProfile.chineHalfBeamAt(bowSliceZ, vesselType) + 0.22f * spec.wakeWidthScale.coerceAtMost(2.5f)
            val sliceCenterX = x + keelX * bowSliceZ
            val sliceCenterZ = z + keelZ * bowSliceZ
            val sliceWaveAmp = (amp * (0.48f + clampedSlice * 0.34f)).coerceAtMost(0.28f)
            val sliceFoam = (0.36f + clampedSlice * 0.38f).coerceIn(0.30f, 0.92f)
            val sliceFoamRadius = ((0.58f + clampedWeight * 0.08f) * (0.72f + 0.48f * spec.wakeWidthScale)).coerceIn(0.54f, 4.4f)
            val sliceWaveRadius = (1.15f * spec.wakeWidthScale).coerceIn(1.0f, 7.2f)

            // Heavy bulbous-bow / plumb-bow forward surging mound on Yacht & Container Freighter
            if (spec.wakeWidthScale >= 2.2f) {
                val bowTipZ = spec.halfLength * 0.96f
                val bowTipX = x + keelX * bowTipZ
                val bowTipWorldZ = z + keelZ * bowTipZ
                wakeField.stamp(bowTipX, bowTipWorldZ, sliceWaveAmp * 1.15f, radiusTexels = (sliceWaveRadius * 0.95f).coerceAtLeast(2.2f))
                foamField.stampFoam(bowTipX, bowTipWorldZ, sliceFoam * 0.95f, radiusMeters = sliceFoamRadius * 0.92f)
            }

            // Twin outward bow-shoulder slicing crests + collar foam
            for (sideSign in floatArrayOf(1f, -1f)) {
                val sx = sliceCenterX + portX * (shoulderHalfW * sideSign)
                val sz = sliceCenterZ + portZ * (shoulderHalfW * sideSign)
                wakeField.stamp(sx, sz, sliceWaveAmp, radiusTexels = sliceWaveRadius)
                foamField.stampFoam(sx, sz, sliceFoam, radiusMeters = sliceFoamRadius)
            }

            // Negative displacement trough flanking the aft-midship hull beam (creates real 3D trough -> crest Kelvin waves!)
            val troughZ = -spec.halfLength * 0.25f
            val troughOff = spec.halfWidth * 1.08f + 0.35f
            val troughCenterX = x + keelX * troughZ
            val troughCenterZ = z + keelZ * troughZ
            val troughAmp = -(sliceWaveAmp * 0.52f).coerceAtMost(0.16f)
            for (sideSign in floatArrayOf(1f, -1f)) {
                val tx = troughCenterX + portX * (troughOff * sideSign)
                val tz = troughCenterZ + portZ * (troughOff * sideSign)
                wakeField.stamp(tx, tz, troughAmp, radiusTexels = (sliceWaveRadius * 0.85f).coerceAtLeast(1.1f))
            }
        }
    }

    fun stepSurfaceFields(dt: Float, camX: Float, camZ: Float, params: SimulationParams) {
        val windRad = Math.toRadians(params.windDirectionDeg.toDouble()).toFloat()
        val windward = params.foamWindwardStrength.coerceIn(0f, 1.5f)
        val windScale = (params.windSpeed * 0.15f + params.waveHeight * params.waveHeight * 0.28f) * windward
        val wx = cos(windRad) * windScale
        val wz = sin(windRad) * windScale
        foamField.step(dt, camX, camZ, wx, wz, params) { x, z ->
            fftSpectrum.sampleInstantFold(x, z)
        }
        wakeField.recenter(camX, camZ)
        wakeField.step(dt)
    }

    fun syncWakeUniforms() {
        var minX = Float.POSITIVE_INFINITY
        var minZ = Float.POSITIVE_INFINITY
        var maxX = Float.NEGATIVE_INFINITY
        var maxZ = Float.NEGATIVE_INFINITY
        for (i in 0 until MAX_WAKE_NODES) {
            val w = wakeNodes[i]
            val idx = i * 4
            wakePointUniforms[idx] = w.x
            wakePointUniforms[idx + 1] = w.z
            wakePointUniforms[idx + 2] = w.startTime
            wakePointUniforms[idx + 3] = w.speedNorm

            wakeDirUniforms[idx] = w.fwdX
            wakeDirUniforms[idx + 1] = w.fwdZ
            wakeDirUniforms[idx + 2] = w.widthScale
            wakeDirUniforms[idx + 3] = w.persistScale

            if (w.speedNorm > 0.05f && w.startTime > -50f) {
                val r = 9.0f * max(1.0f, w.widthScale * 0.95f) + 6.0f
                if (w.x - r < minX) minX = w.x - r
                if (w.z - r < minZ) minZ = w.z - r
                if (w.x + r > maxX) maxX = w.x + r
                if (w.z + r > maxZ) maxZ = w.z + r
            }
        }
        if (minX <= maxX) {
            wakeBounds[0] = minX
            wakeBounds[1] = minZ
            wakeBounds[2] = maxX
            wakeBounds[3] = maxZ
        } else {
            wakeBounds[0] = 1f; wakeBounds[1] = 1f
            wakeBounds[2] = -1f; wakeBounds[3] = -1f
        }
    }

    /**
     * Analytical seabed height matching GLSL `getSeabedHeight` 1:1.
     * In COASTAL_SHORE mode, forms a bounded crescent tropical cove island surrounded by
     * shallow turquoise reef shelves and deep open ocean extending to the horizon.
     */
    fun getSeabedHeight(x: Float, z: Float, mode: SimulationMode): Float {
        if (mode == SimulationMode.OPEN_OCEAN) {
            return -14.5f + 1.4f * sin(x * 0.08f) * cos(z * 0.07f)
        }

        // Broad shallow reef shelf surrounding the ~115m crescent island & wide turquoise bay
        val shelfDx = x / 76.0f
        val shelfDz = (z + 24.0f) / 54.0f
        val reefShelf = 8.0f * exp(-(shelfDx * shelfDx + shelfDz * shelfDz))

        // Slow, gently sloping sandy beach berm (~7-9 degrees) rising smoothly out of the bay
        val beachDx = x / 54.0f
        val beachDz = (z + 26.0f) / 24.0f
        val beachSlope = 3.85f * exp(-(beachDx * beachDx + beachDz * beachDz))

        // Main lush tropical island crown & rolling palm ridges set well behind the wide beach
        val mainDx = x / 36.0f
        val mainDz = (z + 44.0f) / 16.5f
        val mainIsland = 5.40f * exp(-(mainDx * mainDx + mainDz * mainDz))

        // Sweeping twin crescent headlands cradling the wide coastal bay
        val leftDx = (x + 38.0f) / 19.0f
        val leftDz = (z + 17.0f) / 14.0f
        val leftHeadland = 3.60f * exp(-(leftDx * leftDx + leftDz * leftDz))

        val rightDx = (x - 39.0f) / 18.5f
        val rightDz = (z + 16.0f) / 14.0f
        val rightHeadland = 3.75f * exp(-(rightDx * rightDx + rightDz * rightDz))

        // Gentle turquoise lagoon carve so the shoreline curves naturally into the beach
        val bayDx = x / 19.0f
        val bayDz = (z + 8.0f) / 10.0f
        val bayCarve = 1.15f * exp(-(bayDx * bayDx + bayDz * bayDz))

        // Subtle submerged sandbar shoal off the bay mouth for glowing shallow caustics
        val barDx = (x - 3.0f) / 20.0f
        val barDz = (z - 2.5f) / 7.5f
        val sandbar = 0.70f * exp(-(barDx * barDx + barDz * barDz))

        // Flanking offshore irregular rocky islets framing the tropical archipelago:
        // Wide multi-lobed basalt spines, secondary headland spurs, carved turquoise pocket coves & beaches.
        // West Islet (~30m x 17m, angled -26 deg, clear of central bay & z=-90 / (-50, 34) outer corridor)
        val wx = x + 55.0f
        val wz = z - 16.0f
        val wu = wx * 0.8988f + wz * 0.4384f
        val wv = -wx * 0.4384f + wz * 0.8988f
        val wWarp = 1.65f * sin(wu * 0.24f + 0.7f) * cos(wv * 0.29f - 0.5f) + 0.95f * sin(wx * 0.37f - wz * 0.31f)
        val wApronU = (wu + wWarp * 0.55f) / 21.5f
        val wApronV = (wv - wWarp * 0.45f) / 14.5f
        val westApron = 5.6f * exp(-(wApronU * wApronU + wApronV * wApronV))
        val wSpineU = (wu - 1.2f) / 13.8f
        val wSpineV = (wv + 1.8f - 1.4f * sin(wu * 0.14f)) / 6.2f
        val westSpine = 6.4f * exp(-(wSpineU * wSpineU + wSpineV * wSpineV))
        val wSpurU = (wu - 9.8f) / 7.2f
        val wSpurV = (wv - 4.2f) / 5.4f
        val westSpur = 4.9f * exp(-(wSpurU * wSpurU + wSpurV * wSpurV))
        val wPeakU = (wu + 6.5f) / 5.6f
        val wPeakV = (wv + 2.8f) / 4.8f
        val westPeak = 3.2f * exp(-(wPeakU * wPeakU + wPeakV * wPeakV))
        val wCoveU = (wu - 3.2f) / 6.8f
        val wCoveV = (wv + 5.6f) / 4.6f
        val westCoveCarve = 3.4f * exp(-(wCoveU * wCoveU + wCoveV * wCoveV))
        val westIslet = westApron + westSpine + westSpur + westPeak - westCoveCarve

        // East Islet (~28m x 16m, angled +32 deg with distinct asymmetric silhouette, headland spur & pocket beach)
        val ex = x - 59.0f
        val ez = z - 11.0f
        val eu = ex * 0.8480f - ez * 0.5299f
        val ev = ex * 0.5299f + ez * 0.8480f
        val eWarp = 1.55f * cos(eu * 0.23f - 0.4f) * sin(ev * 0.27f + 0.8f) + 0.90f * cos(ex * 0.34f + ez * 0.29f)
        val eApronU = (eu + eWarp * 0.50f) / 20.0f
        val eApronV = (ev - eWarp * 0.45f) / 13.8f
        val eastApron = 5.4f * exp(-(eApronU * eApronU + eApronV * eApronV))
        val eSpineU = (eu + 1.5f) / 13.0f
        val eSpineV = (ev - 1.5f + 1.2f * cos(eu * 0.15f)) / 5.8f
        val eastSpine = 5.9f * exp(-(eSpineU * eSpineU + eSpineV * eSpineV))
        val eSpurU = (eu + 9.2f) / 6.8f
        val eSpurV = (ev + 4.4f) / 5.2f
        val eastSpur = 4.6f * exp(-(eSpurU * eSpurU + eSpurV * eSpurV))
        val ePeakU = (eu - 6.8f) / 5.8f
        val ePeakV = (ev - 2.4f) / 4.6f
        val eastPeak = 2.9f * exp(-(ePeakU * ePeakU + ePeakV * ePeakV))
        val eCoveU = (eu + 2.6f) / 6.4f
        val eCoveV = (ev + 5.2f) / 4.5f
        val eastCoveCarve = 3.2f * exp(-(eCoveU * eCoveU + eCoveV * eCoveV))
        val eastIslet = eastApron + eastSpine + eastSpur + eastPeak - eastCoveCarve

        // Gentle coastal dune undulations + wind-blown sand micro-ripples
        val duneUndul = 0.20f * sin(x * 0.14f + 0.6f) * cos(z * 0.16f - 0.4f)
        val microSand = 0.05f * sin(x * 0.85f + z * 0.55f) * cos(z * 0.7f)
        return -9.6f + reefShelf + beachSlope + mainIsland + leftHeadland + rightHeadland -
            bayCarve + sandbar + westIslet + eastIslet + duneUndul + microSand
    }

    /**
     * Evaluates deterministic 2D FFT surface height, surface normal, water depth, and Jacobian foam
     * with smooth coastal shoaling matching WATER_VERT 1:1.
     * When [includeWake] is true, couples the live 2D wave-equation vessel wake height and slopes
     * into buoyancy so floating buoys, crates, and nearby objects physically heave and rock in ship wakes.
     */
    fun sampleWater(
        x: Float,
        z: Float,
        simTime: Float,
        params: SimulationParams,
        includeWake: Boolean = false
    ): WaterSample {
        val seabed = getSeabedHeight(x, z, params.mode)
        val stillDepth = max(0f, -seabed)

        val shoalAtten = if (params.mode == SimulationMode.COASTAL_SHORE) {
            val t = (stillDepth / 2.8f).coerceIn(0f, 1f)
            (0.08f + 0.92f * (t * t * (3f - 2f * t)))
        } else {
            1.0f
        }

        fftSpectrum.sampleHeightSlopeFold(x, z, scratchSample, shoalAtten)
        var dispY = scratchSample[0] * shoalAtten
        var sx = scratchSample[1] * shoalAtten
        var sz = scratchSample[2] * shoalAtten
        val fold = scratchSample[3] * shoalAtten

        if (includeWake && wakeField.hasOrigin) {
            if (wakeField.sampleHeightAndSlopeWorld(x, z, scratchWake)) {
                val wakeAtten = shoalAtten
                dispY += scratchWake[0] * wakeAtten
                sx += scratchWake[1] * wakeAtten * 1.35f
                sz += scratchWake[2] * wakeAtten * 1.35f
            }
        }

        var nx = -sx
        var ny = 1f
        var nz = -sz
        val invLen = 1f / max(sqrt(nx * nx + ny * ny + nz * nz), 0.0001f)
        nx *= invLen
        ny *= invLen
        nz *= invLen

        val dynamicDepth = max(0f, dispY - seabed)
        val shoreFoam = if (params.mode == SimulationMode.COASTAL_SHORE) {
            1f - (dynamicDepth / 1.35f).coerceIn(0f, 1f)
        } else {
            0f
        }
        val foam = max(fold, shoreFoam).coerceIn(0f, 1f)

        return WaterSample(
            height = dispY,
            normalX = nx,
            normalY = ny,
            normalZ = nz,
            seabedHeight = seabed,
            waterDepth = dynamicDepth,
            foamFactor = foam
        )
    }
}
