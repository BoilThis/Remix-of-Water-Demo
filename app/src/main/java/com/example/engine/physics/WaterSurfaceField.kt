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
    var speedMps: Float = 0f,
    var beamMeters: Float = 0.72f,
    var kelvinAmpMeters: Float = 0f
)

data class HydroWakeMetrics(
    val foamEnergy: Float,
    val widthScale: Float,
    val persistScale: Float,
    val sternStepMeters: Float,
    val gridFoamIntensity: Float,
    val gridFoamRadius: Float,
    val halfBeamMeters: Float,
    val kelvinAmpMeters: Float
)

/**
 * Multi-Cascade 2D FFT Ocean Surface Field, crescent tropical island bathymetry,
 * interactive ripple ring buffer, and 56-node downwind-drifting 3D Kelvin–Havelock wave-packet wake buffer.
 *
 * Bridges FftOceanSpectrum and Kelvin–Havelock wakes directly to both GPU shaders and exact O(1)
 * CPU buoyancy queries so vessels and props heave, pitch, and roll in 1:1 sync with ocean swells and ship wakes.
 */
class WaterSurfaceField {

    companion object {
        const val MAX_RIPPLES = 24
        const val MAX_WAKE_NODES = 56
        private const val GRAVITY = 9.81f
        private const val TWO_PI = 6.2831855f
        private const val TAN_KELVIN_CUSP = 0.35355338f // tan(arcsin(1/3)) = 1 / sqrt(8)
        private const val COS_CUSP_WAVE = 0.8164966f    // cos(35.264 deg) = sqrt(2/3)
        private const val SIN_CUSP_WAVE = 0.57735026f   // sin(35.264 deg) = sqrt(1/3)

        /**
         * Unified naval-hydrodynamic wake calculator shared across all vessel classes, weights,
         * speeds, planing states, and turn rates (zero vessel-type branches).
         * Computes Archimedes submerged draft, length-based Froude number, Havelock wave-making
         * amplitude, prop-wash turbulence, and curved-track wave-packet spacing.
         */
        fun computeHydroWakeMetrics(
            spec: VesselHullSpec,
            speed: Float,
            weightScale: Float,
            planingFactor: Float = 0f,
            yawRate: Float = 0f
        ): HydroWakeMetrics {
            val clampedWeight = weightScale.coerceIn(0.5f, 3.0f)
            val planing = planingFactor.coerceIn(0f, 1f)
            val hullLength = (spec.halfLength * 2f).coerceAtLeast(2.0f)
            val halfBeam = spec.halfWidth.coerceAtLeast(0.40f)
            val hullBeam = halfBeam * 2f

            val froudeLen = speed / sqrt(GRAVITY * hullLength)
            val speedFlux = ((speed / 4.2f) * 0.52f + froudeLen * 0.82f).coerceIn(0.18f, 2.35f)
            val weightFactor = 0.64f + 0.36f * Math.pow(clampedWeight.toDouble(), 0.75).toFloat()
            val hullMassScale = Math.pow((spec.baseMass / 8.5f).coerceIn(0.45f, 20f).toDouble(), 0.16).toFloat()
                .coerceIn(0.86f, 1.56f)
            val jetPlaningBoost = if (spec.canPlane) (1f + planing * 0.28f) else 1f
            val turnCarveBoost = (abs(yawRate) * hullBeam * 0.14f).coerceIn(0f, 0.38f)

            val foamEnergy = ((speedFlux * 0.68f + 0.34f) *
                weightFactor *
                (0.70f + 0.30f * spec.wakeIntensityScale) *
                jetPlaningBoost +
                turnCarveBoost).coerceIn(0.25f, 2.85f)

            val weightWidthMod = 0.86f + 0.14f * Math.pow(clampedWeight.toDouble(), 0.65).toFloat()
            val widthScale = (spec.wakeWidthScale *
                weightWidthMod *
                (1f - planing * 0.08f + turnCarveBoost * 0.25f))
                .coerceIn(0.50f, 6.2f)

            val speedPersist = 0.88f + 0.12f * (speed / 10f).coerceIn(0f, 1.5f)
            val weightPersist = 0.76f + 0.24f * Math.pow(clampedWeight.toDouble(), 0.60).toFloat()
            val persistScale = (hullMassScale * weightPersist * speedPersist).coerceIn(0.68f, 2.60f)

            // Beam-proportional curved-track packet spacing spans 115m (small boats) to 240m (Freighter) across 56 nodes
            val sternStepMeters = (1.55f + halfBeam * 0.78f).coerceIn(1.80f, 4.40f)

            // First-principles Havelock–Michell Kelvin wave amplitude (meters):
            // Scales smoothly with submerged Archimedes draft, beam, dynamic stagnation pressure, and Froude wave-making efficiency
            val draftFactor = (0.74f + 0.26f * Math.pow(clampedWeight.toDouble(), 0.667).toFloat()) * (1f - 0.50f * planing)
            val effDraft = (spec.draftDepth * draftFactor).coerceAtLeast(0.08f) +
                0.014f * speed.coerceIn(0f, 16f) * (1f - 0.28f * planing)
            val sRampT = (speed / 2.1f).coerceIn(0f, 1f)
            val speedRamp = sRampT * sRampT * (3f - 2f * sRampT)
            val havelockEff = (0.42f + 1.18f * froudeLen / (0.40f + froudeLen * froudeLen * 0.52f))
                .coerceIn(0.38f, 1.38f)
            val kelvinAmpMeters = (0.255f * sqrt(effDraft * (0.48f + 0.52f * halfBeam)) * havelockEff * speedRamp *
                (1f + turnCarveBoost * 0.22f)).coerceIn(0f, 0.74f)
            val effHalfBeam = (halfBeam * (0.90f + 0.10f * weightWidthMod) * (1f - 0.08f * planing)).coerceIn(0.45f, 4.5f)

            val intensityCurve = (0.72f + 0.28f * spec.wakeIntensityScale).coerceIn(0.82f, 1.44f)
            val gridFoamIntensity = ((0.30f + 0.14f * speedFlux) *
                (0.80f + 0.20f * weightFactor) *
                intensityCurve *
                (0.95f + planing * 0.08f)).coerceIn(0.24f, 0.76f)
            val gridFoamRadius = ((0.72f + 0.09f * clampedWeight) * widthScale).coerceIn(0.45f, 4.90f)

            return HydroWakeMetrics(
                foamEnergy = foamEnergy,
                widthScale = widthScale,
                persistScale = persistScale,
                sternStepMeters = sternStepMeters,
                gridFoamIntensity = gridFoamIntensity,
                gridFoamRadius = gridFoamRadius,
                halfBeamMeters = effHalfBeam,
                kelvinAmpMeters = kelvinAmpMeters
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

    // 56-slot ring buffer of downwind-drifting 3D Kelvin–Havelock wave-packet wake trail nodes
    private val wakeNodes = Array(MAX_WAKE_NODES) { WakeNode() }
    val wakePointUniforms = FloatArray(MAX_WAKE_NODES * 4) // vec4(x, z, startTime, speedMps)
    val wakeDirUniforms = FloatArray(MAX_WAKE_NODES * 4)   // vec4(fwdX, fwdZ, beamMeters, kelvinAmpMeters)
    val wakeBounds = floatArrayOf(1f, 1f, -1f, -1f)        // minX, minZ, maxX, maxZ (min > max when inactive)
    private var wakeCursor = 0

    private val scratchSample = FloatArray(4)
    private val scratchWake = FloatArray(3)
    private val scratchKelvin = FloatArray(3)

    fun stepFftSpectrum(simTime: Float, params: SimulationParams, dt: Float = 0.016f): Boolean {
        return fftSpectrum.step(simTime, params, dt)
    }

    fun ensureCoastalBaked() {
        if (!coastalSwash.bakedReady) {
            coastalSwash.bakeFromHeightfield(this)
        }
    }

    fun stepCoastalSwash(
        dt: Float,
        simTime: Float,
        params: SimulationParams,
        bodies: List<BuoyantBody> = emptyList()
    ) {
        if (params.mode == SimulationMode.COASTAL_SHORE) {
            coastalSwash.step(dt, simTime, params, this, bodies)
        }
    }

    fun sampleCoastalFlow(x: Float, z: Float, out: FloatArray) {
        coastalSwash.sampleFlowWorld(x, z, out)
    }

    fun injectRipple(x: Float, z: Float, simTime: Float, amplitude: Float) {
        val r = ripples[rippleCursor]
        r.x = x
        r.z = z
        r.startTime = simTime
        r.amplitude = amplitude.coerceIn(0.02f, 0.28f)
        rippleCursor = (rippleCursor + 1) % MAX_RIPPLES
        hasActiveRipples = true
    }

    fun injectWakeNode(
        x: Float,
        z: Float,
        fwdX: Float,
        fwdZ: Float,
        simTime: Float,
        speedNorm: Float,
        widthScale: Float = 1.0f,
        persistScale: Float = 1.0f,
        shipSpeedMps: Float = -1f,
        halfBeamMeters: Float = -1f,
        kelvinAmpMeters: Float = -1f
    ) {
        val node = wakeNodes[wakeCursor]
        node.x = x
        node.z = z
        val len = sqrt(fwdX * fwdX + fwdZ * fwdZ).coerceAtLeast(0.001f)
        node.fwdX = fwdX / len
        node.fwdZ = fwdZ / len
        node.startTime = simTime
        node.speedMps = if (shipSpeedMps > 0f) {
            shipSpeedMps.coerceIn(0.35f, 26.0f)
        } else {
            (speedNorm * 5.2f).coerceIn(0.5f, 18.0f)
        }
        node.beamMeters = if (halfBeamMeters > 0f) {
            halfBeamMeters.coerceIn(0.45f, 4.8f)
        } else {
            (widthScale * 0.82f).coerceIn(0.45f, 4.8f)
        }
        node.kelvinAmpMeters = if (kelvinAmpMeters >= 0f) {
            kelvinAmpMeters.coerceIn(0f, 0.78f)
        } else {
            (0.22f * speedNorm.coerceIn(0.1f, 2.8f) * (0.75f + 0.25f * persistScale)).coerceIn(0.04f, 0.68f)
        }
        wakeCursor = (wakeCursor + 1) % MAX_WAKE_NODES
    }

    /**
     * Gently advects active Kelvin–Havelock wake trail nodes downwind so wave trains and prop wash
     * drift naturally across the ocean surface.
     */
    fun stepWakeDrift(dt: Float, params: SimulationParams) {
        if (dt <= 0f) return
        val windRad = Math.toRadians(params.windDirectionDeg.toDouble()).toFloat()
        val driftSpeed = 0.04f + params.windSpeed * 0.055f + params.waveHeight * params.waveHeight * 0.24f
        val dx = cos(windRad) * driftSpeed * dt
        val dz = sin(windRad) * driftSpeed * dt
        for (i in 0 until MAX_WAKE_NODES) {
            val node = wakeNodes[i]
            if (node.speedMps > 0.05f && node.startTime > -50f) {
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
            wakeNodes[i].speedMps = 0f
            wakeNodes[i].kelvinAmpMeters = 0f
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

    fun recenterWorldFields(camX: Float, camZ: Float, packNow: Boolean = true) {
        foamField.recenter(camX, camZ, packNow = packNow)
        wakeField.recenter(camX, camZ, packNow = packNow)
    }

    /**
     * Unified 7-station Archimedes & Bernoulli hull-displacement wake integrator.
     *
     * Integrates directly over every lofted [HullStation] cross-section `(chineHalfW, keelY, entrySin)`
     * with zero vessel-type branches:
     * - Carves a real Bernoulli drawdown trough along the immersed hull footprint proportional to
     *   displaced cross-sectional area `A_k = beam_k * T_k` and speed.
     * - Lifts a forward bow stagnation mound (`0.5 * U^2 / g` bounded by draft) and twin outward
     *   Kelvin shoulder crests driven by both forward entry flux `Q_entry = U * sin(alpha_k) * T_k`
     *   and wave-plunge volume `Q_plunge = max(0, v_plunge) * beam_k`.
     * - Generates stern pressure-recovery crests & turbulent prop-wash foam strictly proportional
     *   to displaced transom area and Froude wave-making power.
     */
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
        yawRate: Float = 0f,
        bowPlungeSpeed: Float = 0f
    ) {
        val speed = sqrt(vx * vx + vz * vz)
        val plunge = bowPlungeSpeed.coerceIn(0f, 9.0f)
        if ((speed < 0.25f && plunge < 0.45f) || dt <= 0f) return
        val safeDt = dt.coerceIn(0f, 0.05f)
        val travelDist = speed * safeDt
        if (travelDist > 0.55f) {
            // Swept-path sub-stamping eliminates wake pulses and trailing gaps when driving fast vessels
            val steps = (travelDist / 0.48f).toInt().coerceIn(2, 4)
            val subDt = safeDt / steps
            for (stepIdx in 0 until steps) {
                val frac = (stepIdx + 1).toFloat() / steps.toFloat() - 1f
                stampWakeSingle(
                    x = x + vx * safeDt * frac,
                    z = z + vz * safeDt * frac,
                    vx = vx,
                    vz = vz,
                    yaw = yaw,
                    safeDt = subDt,
                    speed = speed,
                    plunge = plunge,
                    weightScale = weightScale,
                    bowSliceIntensity = bowSliceIntensity,
                    vesselType = vesselType,
                    planingFactor = planingFactor,
                    yawRate = yawRate
                )
            }
            return
        }
        stampWakeSingle(
            x = x,
            z = z,
            vx = vx,
            vz = vz,
            yaw = yaw,
            safeDt = safeDt,
            speed = speed,
            plunge = plunge,
            weightScale = weightScale,
            bowSliceIntensity = bowSliceIntensity,
            vesselType = vesselType,
            planingFactor = planingFactor,
            yawRate = yawRate
        )
    }

    private fun stampWakeSingle(
        x: Float,
        z: Float,
        vx: Float,
        vz: Float,
        yaw: Float,
        safeDt: Float,
        speed: Float,
        plunge: Float,
        weightScale: Float,
        bowSliceIntensity: Float,
        vesselType: VesselType,
        planingFactor: Float,
        yawRate: Float
    ) {
        val spec = BoatHullProfile.specFor(vesselType)
        val stations = spec.stations
        if (stations.isEmpty()) return

        val keelX = sin(yaw)
        val keelZ = cos(yaw)
        val portX = cos(yaw)
        val portZ = -sin(yaw)
        val pathX = if (speed > 0.2f) vx / speed else keelX
        val pathZ = if (speed > 0.2f) vz / speed else keelZ

        val clampedWeight = weightScale.coerceIn(0.5f, 3.0f)
        val planing = planingFactor.coerceIn(0f, 1f)
        // Archimedes draft scaling: heavier displacement increases draft ~ weight^(2/3), planing lifts keel upward
        val draftFactor = (0.72f + 0.28f * Math.pow(clampedWeight.toDouble(), 0.667).toFloat()) *
            (1f - 0.54f * planing)
        val hydro = computeHydroWakeMetrics(spec, max(speed, 0.5f), clampedWeight, planing, yawRate)
        val hullLen = (spec.halfLength * 2f).coerceAtLeast(2.0f)
        val froudeLen = speed / sqrt(9.81f * hullLen)
        // Havelock wave-making efficiency rises smoothly with Froude number and speed without blowing up on long displacement hulls
        val froudeGain = ((speed * 0.10f + froudeLen * 0.85f) * (1f - 0.28f * planing)).coerceIn(0.08f, 1.55f)
        val texel = wakeField.texel.coerceAtLeast(0.5f)
        // Exponential equilibrium relaxation gain per substep: smoothly approaches physical target height without frame-stacking spikes
        val relaxBlend = (1f - kotlin.math.exp(-safeDt * 12.0f)).coerceIn(0.06f, 0.58f)

        // 1. Michell slender-body integration over all 7 lofted hull stations:
        //    Compute submerged cross-sectional area A_k and true longitudinal area gradient dA/dx so outward
        //    Kelvin shoulder waves radiate where the bow widens (dA/dx > 0) while parallel mid-bodies carve a smooth trough.
        val nSt = stations.size
        val stationAreas = FloatArray(nSt)
        val stationDrafts = FloatArray(nSt)
        for (k in 0 until nSt) {
            val s = stations[k]
            val localDraft = max(0f, (0.04f - s.keelY) * draftFactor)
            stationDrafts[k] = localDraft
            val halfBeam = s.chineHalfW.coerceAtLeast(0.18f)
            stationAreas[k] = halfBeam * 2f * localDraft * 0.78f
        }

        for (k in 0 until nSt) {
            val s = stations[k]
            val localDraft = stationDrafts[k]
            if (localDraft <= 0.01f) continue

            val halfBeam = s.chineHalfW.coerceAtLeast(0.18f)
            val submergedArea = stationAreas[k]
            val stX = x + keelX * s.z
            val stZ = z + keelZ * s.z

            // Broad physical kernel radii proportional to true hull beam (smooth rolling swells, zero conical spikes)
            val coreRadiusTex = ((halfBeam * 1.45f + 0.90f) / texel).coerceIn(1.5f, 14.0f)
            val swellRadiusTex = ((halfBeam * 1.65f + 1.35f) / texel).coerceIn(1.8f, 15.0f)

            // Station longitudinal fraction: 1 = bow stem, 0 = transom stern
            val fwdFrac = ((s.z - spec.sternZ) / hullLen).coerceIn(0f, 1f)

            // Michell longitudinal area rate dA/dx > 0 where the hull widens aft of the stem (bow entry & forward shoulder)
            val michellOutward = if (k > 0) {
                val dzFwd = (stations[k - 1].z - s.z).coerceAtLeast(0.45f)
                max(0f, (stationAreas[k] - stationAreas[k - 1]) / dzFwd)
            } else {
                0f
            }

            // (a) Natural bow stagnation pressure swell + outward kinematic velocity impulse at forward entry (k == 0 or 1)
            if (k <= 1 && (speed > 0.35f || plunge > 0.45f)) {
                val stagnationHead = ((speed * speed) / (2f * GRAVITY)).coerceAtMost(localDraft * 1.05f)
                val bowTarget = ((stagnationHead * 0.30f + plunge * 0.105f * sqrt(localDraft)) *
                    (0.50f + 0.50f * s.entrySin) * (1f - 0.16f * planing)).coerceAtMost(0.88f)
                if (bowTarget > 0.01f) {
                    val bowPushZ = s.z + halfBeam * 0.40f + 0.45f
                    val bx = x + keelX * bowPushZ
                    val bz = z + keelZ * bowPushZ
                    wakeField.stampRelax(bx, bz, bowTarget, blend = relaxBlend * 0.92f, radiusTexels = swellRadiusTex)
                    wakeField.stampVelocity(bx, bz, bowTarget * safeDt * 6.2f, radiusTexels = swellRadiusTex)
                    val bowFoam = (bowTarget * 1.15f + bowSliceIntensity * 0.24f).coerceIn(0.12f, 0.88f)
                    foamField.stampFoam(bx, bz, bowFoam, radiusMeters = (halfBeam * 1.20f + 0.50f).coerceIn(0.50f, 4.8f))
                }
            }

            // (b) Smooth Bernoulli drawdown & Archimedes hull displacement trough along immersed hull body
            if (k in 1 until nSt - 1) {
                val areaNorm = sqrt(submergedArea).coerceIn(0.18f, 3.8f)
                val troughTarget = -(localDraft * 0.34f * (0.40f + 0.60f * froudeGain) * (0.58f + 0.18f * areaNorm))
                    .coerceAtMost(0.96f)
                if (troughTarget < -0.006f) {
                    wakeField.stampRelax(stX, stZ, troughTarget, blend = relaxBlend, radiusTexels = coreRadiusTex)
                }
            }

            // (c) Michell outward Kelvin shoulder swells: radiates where hull widens (bow/forward shoulder) or bow plunges,
            //     staying calm along flat parallel cargo mid-bodies where dA/dx ~ 0!
            val michellSlope = (michellOutward / (localDraft + 0.35f)).coerceIn(0f, 1.85f)
            val steadyShoulder = localDraft * 0.30f * michellSlope * (0.38f + 0.62f * froudeGain) * (1f - 0.18f * planing)
            val plungeShoulder = plunge * 0.11f * sqrt(halfBeam * localDraft) * (0.28f + 0.72f * fwdFrac)
            val shoulderTarget = ((steadyShoulder + plungeShoulder) * (0.84f + 0.16f * bowSliceIntensity.coerceIn(0f, 1.4f)))
                .coerceAtMost(0.88f)
            if (shoulderTarget > 0.008f && k in 1 until nSt - 1) {
                val shoulderOffset = halfBeam * 1.50f + 0.85f
                val foamR = (halfBeam * 0.85f + 0.45f).coerceIn(0.42f, 4.4f)
                val shoulderFoam = (0.14f + shoulderTarget * 0.85f + plunge * 0.08f).coerceIn(0.10f, 0.82f)
                for (sideSign in floatArrayOf(1f, -1f)) {
                    val sx = stX + portX * (shoulderOffset * sideSign)
                    val sz = stZ + portZ * (shoulderOffset * sideSign)
                    wakeField.stampRelax(sx, sz, shoulderTarget, blend = relaxBlend * 0.88f, radiusTexels = swellRadiusTex)
                    // Kinematic vertical velocity push radiates smooth outward Kelvin bow-shoulder waves
                    wakeField.stampVelocity(sx, sz, shoulderTarget * safeDt * 6.8f, radiusTexels = swellRadiusTex)
                    if (k <= 3 || plunge > 0.8f) {
                        foamField.stampFoam(sx, sz, shoulderFoam, radiusMeters = foamR)
                    }
                }
            }
        }

        // 2. Single broad stern pressure-recovery swell + wide turbulent aerated prop-wash foam trail
        val sternStation = stations.last()
        val sternDraft = max(0.06f, (0.04f - sternStation.keelY) * draftFactor)
        val sternHalfW = sternStation.chineHalfW.coerceAtLeast(0.28f)
        val sternDist = abs(spec.sternZ)
        val sternX = x - keelX * sternDist
        val sternZ = z - keelZ * sternDist
        val aftSpacing = (sternHalfW * 1.25f + 0.65f).coerceIn(0.60f, 5.2f)
        val aftX = sternX - pathX * aftSpacing
        val aftZ = sternZ - pathZ * aftSpacing

        // Single broad stern recovery swell (eliminates 4-stamp stern volcano stacking on Freighter & Yacht!)
        val sternTarget = (sternDraft * 0.27f * (0.40f + 0.60f * froudeGain) * (1.0f + 0.14f * minOf(sternHalfW, 3.2f)))
            .coerceIn(0.02f, 0.78f)
        val sternWaveRadius = ((sternHalfW * 2.15f + 1.55f) / texel).coerceIn(2.0f, 16.5f)
        wakeField.stampRelax(
            (sternX + aftX) * 0.5f,
            (sternZ + aftZ) * 0.5f,
            sternTarget,
            blend = relaxBlend * 0.82f,
            radiusTexels = sternWaveRadius
        )

        // Wide, lively aerated propeller wash foam trail behind stern & twin flank recovery eddies
        val propFoam = hydro.gridFoamIntensity
        val foamRadius = (hydro.gridFoamRadius * 1.12f).coerceAtMost(6.8f)
        foamField.stampFoam(sternX, sternZ, propFoam, radiusMeters = foamRadius)
        foamField.stampFoam(aftX, aftZ, propFoam * 0.66f, radiusMeters = foamRadius * 0.96f)

        if (sternHalfW > 1.25f) {
            val flankOff = sternHalfW * 0.74f
            val aft2X = aftX - pathX * (aftSpacing * 0.85f)
            val aft2Z = aftZ - pathZ * (aftSpacing * 0.85f)
            foamField.stampFoam(aft2X, aft2Z, propFoam * 0.52f, radiusMeters = foamRadius * 0.96f)
            for (sideSign in floatArrayOf(1f, -1f)) {
                val fx = sternX + portX * (flankOff * sideSign)
                val fz = sternZ + portZ * (flankOff * sideSign)
                foamField.stampFoam(fx, fz, propFoam * 0.68f, radiusMeters = foamRadius * 0.78f)
            }
        }
    }

    fun stepSurfaceFields(dt: Float, camX: Float, camZ: Float, params: SimulationParams) {
        if (dt <= 0f) {
            recenterWorldFields(camX, camZ, packNow = true)
            return
        }
        val windRad = Math.toRadians(params.windDirectionDeg.toDouble()).toFloat()
        val windward = params.foamWindwardStrength.coerceIn(0f, 1.5f)
        val windScale = (params.windSpeed * 0.15f + params.waveHeight * params.waveHeight * 0.28f) * windward
        val wx = cos(windRad) * windScale
        val wz = sin(windRad) * windScale
        foamField.step(dt, camX, camZ, wx, wz, params) { x, z ->
            fftSpectrum.sampleInstantFold(x, z)
        }
        wakeField.recenter(camX, camZ, packNow = false)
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
            wakePointUniforms[idx + 3] = w.speedMps

            wakeDirUniforms[idx] = w.fwdX
            wakeDirUniforms[idx + 1] = w.fwdZ
            wakeDirUniforms[idx + 2] = w.beamMeters
            wakeDirUniforms[idx + 3] = w.kelvinAmpMeters

            if (w.speedMps > 0.15f && w.startTime > -50f && w.kelvinAmpMeters > 0.004f) {
                // Generous AABB radius covers the full far-trailing 19.47° Kelvin V-wedge (up to ~85m half-width)
                val maxAgeBound = 22.0f * (0.78f + 0.34f * sqrt(max(w.beamMeters, 0.40f)))
                val r = (w.beamMeters * 2.5f + 0.42f * w.speedMps * maxAgeBound + 12.0f).coerceIn(18.0f, 115.0f)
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

    private fun smoothstep(edge0: Float, edge1: Float, x: Float): Float {
        val t = ((x - edge0) / (edge1 - edge0).coerceAtLeast(1e-5f)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    /**
     * Exact 1:1 CPU mirror of the GPU 3D Kelvin–Havelock dispersive wave-packet solver (`WATER_VERT` & `WATER_FRAG`).
     * Evaluates continuous, phase-coherent diverging echelon V-crests (19.47° cusp, 35.26° wave vector) and
     * curved transverse stern swells along straight or curved vessel tracks, writing `[eta, dh/dx, dh/dz]` into [out].
     */
    fun evaluateKelvinWake(
        x: Float,
        z: Float,
        simTime: Float,
        params: SimulationParams,
        out: FloatArray
    ): Boolean {
        out[0] = 0f; out[1] = 0f; out[2] = 0f
        if (wakeBounds[0] > wakeBounds[2]) return false
        if (x < wakeBounds[0] || x > wakeBounds[2] || z < wakeBounds[1] || z > wakeBounds[3]) return false

        val stormFactor = (params.rainIntensity * 0.65f + ((params.windSpeed - 12f) / 14f).coerceIn(0f, 1f) * 0.45f).coerceIn(0f, 1f)
        val seaDisperse = (max(params.windSpeed - 2.2f, 0f) * 0.048f +
            params.waveHeight * 0.46f +
            stormFactor * 0.36f).coerceIn(0f, 1.55f)
        val baseMaxAge = 22.0f + (11.5f - 22.0f) * (seaDisperse * 0.55f).coerceIn(0f, 1f)

        var sumW = 0f
        var sumEta = 0f
        var sumGx = 0f
        var sumGz = 0f

        for (i in 0 until MAX_WAKE_NODES) {
            val w = wakeNodes[i]
            val speed = w.speedMps
            val baseAmp = w.kelvinAmpMeters
            if (speed <= 0.15f || baseAmp <= 0.004f || w.startTime <= -50f) continue
            val beam = max(w.beamMeters, 0.40f)
            val maxAge = baseMaxAge * (0.78f + 0.34f * sqrt(beam))
            val rawAge = simTime - w.startTime
            if (rawAge <= 0f || rawAge > maxAge) continue

            val dx = x - w.x
            val dz = z - w.z
            val sApprox = speed * rawAge
            val maxNodeRad = beam * 1.6f + 0.44f * sApprox + 12.0f
            if (dx * dx + dz * dz > maxNodeRad * maxNodeRad) continue

            val fwdX = w.fwdX
            val fwdZ = w.fwdZ
            val rightX = -fwdZ
            val rightZ = fwdX
            val along = dx * fwdX + dz * fwdZ
            val across = dx * rightX + dz * rightZ
            val yAbs = abs(across)

            val stepS = (1.55f + beam * 0.78f).coerceIn(1.80f, 4.40f)
            val sigmaS = stepS * 1.22f
            val alongW = exp(-(along * along) / (2.0f * sigmaS * sigmaS))
            if (alongW < 0.008f) continue

            // Continuous retarded wake age guarantees exact phase coherence across neighboring curved-track nodes
            val tauEff = rawAge - along / max(speed, 0.8f)
            if (tauEff <= 0.02f || tauEff > maxAge) continue
            val s = speed * tauEff

            val entryRamp = smoothstep(0f, beam * 1.35f + 1.4f, s)
            val lifeFade = 1f - smoothstep(maxAge * 0.62f, maxAge, tauEff)

            val uCap = 3.85f * sqrt(beam + 0.55f)
            val uRatio = speed / uCap
            val uEff = (speed / sqrt(1f + uRatio * uRatio)).coerceIn(2.15f, 7.6f)
            val kT = GRAVITY / (uEff * uEff)
            val kC = 1.5f * kT
            val lambdaC = TWO_PI / kC
            val yCusp = beam * 0.85f + TAN_KELVIN_CUSP * s

            // 1. Diverging feathered echelon V-crests (Airy cusp envelope + exact 35.26° wave vector)
            val wD = 0.72f * lambdaC + 0.11f * Math.pow((s + 1.0f).toDouble(), 0.72).toFloat()
            val dC = yAbs - yCusp
            val invW = if (dC <= 0f) (1f / wD) else (1f / (0.46f * wD))
            val uEnv = dC * invW
            val envD = exp(-uEnv * uEnv)
            val dEnvD = -2.0f * uEnv * invW * envD

            val phiD = kC * (SIN_CUSP_WAVE * yAbs - COS_CUSP_WAVE * s)
            val cosD = cos(phiD)
            val sinD = sin(phiD)
            val spreadD = Math.pow((1.0 + s / (beam * 5.0 + 7.0)), -0.3333).toFloat()
            val ampD = minOf(baseAmp * 1.15f, 0.27f / kC) * entryRamp * lifeFade * spreadD
            val etaD = ampD * envD * cosD
            val dEtaDds = ampD * (envD * (-sinD) * (-COS_CUSP_WAVE * kC) + dEnvD * (-TAN_KELVIN_CUSP) * cosD)
            val dEtaDdy = ampD * (envD * (-sinD) * (SIN_CUSP_WAVE * kC) + dEnvD * cosD)

            // 2. Curved transverse stern swells spanning the Kelvin wedge interior
            val tMask = 1f - smoothstep(yCusp * 0.55f, yCusp + 0.35f * wD, yAbs)
            val sTerm = s + beam * 2.5f + 2.0f
            val phiT = -kT * (s - 0.85f * (yAbs * yAbs) / sTerm) - 0.6f
            val cosT = cos(phiT)
            val sinT = sin(phiT)
            val spreadT = Math.pow((1.0 + s / (beam * 4.5 + 6.0)), -0.50).toFloat()
            val ampT = minOf(baseAmp * 0.72f, 0.22f / kT) * entryRamp * lifeFade * spreadT
            val etaT = ampT * tMask * cosT
            val dPhiTds = -kT * (1f + 0.85f * (yAbs * yAbs) / (sTerm * sTerm))
            val dPhiTdy = kT * (1.70f * yAbs / sTerm)
            val dEtaTds = ampT * tMask * (-sinT) * dPhiTds
            val dEtaTdy = ampT * tMask * (-sinT) * dPhiTdy

            val smoothSign = (across / 0.45f).coerceIn(-1f, 1f)
            val gAlong = -(dEtaDds + dEtaTds)
            val gAcross = smoothSign * (dEtaDdy + dEtaTdy)

            sumW += alongW
            sumEta += (etaD + etaT) * alongW
            sumGx += (fwdX * gAlong + rightX * gAcross) * alongW
            sumGz += (fwdZ * gAlong + rightZ * gAcross) * alongW
        }

        if (sumW <= 0.001f) return false
        val invNorm = 1f / max(sumW, 1.0f)
        out[0] = sumEta * invNorm
        out[1] = sumGx * invNorm
        out[2] = sumGz * invNorm
        return true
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

        if (includeWake) {
            if (wakeField.hasOrigin && wakeField.sampleHeightAndSlopeWorld(x, z, scratchWake)) {
                dispY += scratchWake[0] * shoalAtten
                sx += scratchWake[1] * shoalAtten
                sz += scratchWake[2] * shoalAtten
            }
            if (evaluateKelvinWake(x, z, simTime, params, scratchKelvin)) {
                dispY += scratchKelvin[0] * shoalAtten
                sx += scratchKelvin[1] * shoalAtten
                sz += scratchKelvin[2] * shoalAtten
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
