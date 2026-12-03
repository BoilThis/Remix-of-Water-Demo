package com.example.engine.physics

import com.example.engine.model.SimulationMode
import com.example.engine.model.SimulationParams
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

enum class SplashSourceKind {
    BOULDER,
    PILING,
    SHORE_BREAKER,
    BOAT_HULL
}

/**
 * Pooled Stage 1 3D ballistic liquid splash curtain driven strictly by impact normal velocity.
 * Peak height is exact projectile kinematics `H = launchVy^2 / (2g)` and lifetime `T = 2 * launchVy / g`.
 * For boulders and pier pilings, `arcRadius > 0` wraps the splash into a curved 3D horseshoe dome
 * hugging the colliding rock or piling flank.
 */
class ImpactSplashCurtain {
    var active: Boolean = false
    var x: Float = 0f
    var y: Float = 0f
    var z: Float = 0f
    var outX: Float = 0f
    var outZ: Float = 1f
    var tanX: Float = 1f
    var tanZ: Float = 0f
    var launchVy: Float = 0f
    var launchHoriz: Float = 0f
    var spanWidth: Float = 1.0f
    var arcRadius: Float = 0f
    var age: Float = 0f
    var duration: Float = 0.6f
    var verticality: Float = 0.7f
    var energy: Float = 0f
    var sourceKind: SplashSourceKind = SplashSourceKind.BOULDER

    /** Exact ballistic apex height H = v_y^2 / (2g). */
    fun peakHeightMeters(): Float = (launchVy * launchVy) / (2f * WaveImpactSplashSolver.GRAVITY)
}

/**
 * First-Principles, Wave-Impact-Synchronized 3-Stage Splash Orchestrator.
 *
 * Evaluates the exact rendered free surface (`eta`, matching `WATER_VERT`'s FFT-to-SWE blend 1:1)
 * and true normal collision velocity across all 4 physical collision sources:
 * 1. Exposed coastal basalt boulders (rising wave front colliding with exposed rock flank; submerged rocks never spray)
 * 2. Cylindrical timber pier pilings (vertical-wall Cooker-Peregrine flip-through jets)
 * 3. Shallow breaking shore bores / hydraulic jumps (strictly gated to the shallow breaking surf band)
 * 4. Waves slamming boat hulls (gated by relative bow plunge/slam velocity with a per-slam re-arm latch)
 *
 * Zero hardcoded timers or preset splash cycles: each obstacle uses a physical wave-cycle re-arm latch
 * that fires once at the instant a rising wave front collides with the exposed rock/piling face,
 * stays silent across the crest and receding back-slope, and re-arms automatically once the trough passes.
 */
class WaveImpactSplashSolver {

    companion object {
        const val MAX_CURTAINS = 14
        const val GRAVITY = 9.81f
        // Physical Weber breakup critical impact velocity (m/s): below this, water laps smoothly without atomizing
        const val V_CRIT_VERTICAL = 1.12f
        const val V_CRIT_SLOPED = 1.26f
        const val V_CRIT_BREAKER = 1.42f
        const val V_CRIT_HULL = 1.28f
        private const val MIN_ANTI_CHATTER_SEC = 0.18f
    }

    val curtains = Array(MAX_CURTAINS) { ImpactSplashCurtain() }
    private var curtainCursor = 0
    private var randState = 0x2F6E2B1

    // Per-obstacle physical wave-cycle tracking (re-arms on trough passage — zero random timers)
    private var obstaclePrevEta = FloatArray(0)
    private var obstacleHasPrev = BooleanArray(0)
    private var obstacleArmed = BooleanArray(0)
    private var obstaclePeakEta = FloatArray(0)
    private var obstacleMinHold = FloatArray(0)
    private var obstacleLastProbeX = FloatArray(0)
    private var obstacleLastProbeZ = FloatArray(0)

    // Shallow-surf bore temporal derivative tracking
    private val prevSweH = FloatArray(CoastalSwashField.SWASH_N * CoastalSwashField.SWASH_N)
    private var hasPrevSweH = false
    private var breakerScanRow = 0
    private var breakerHold = 0f

    // Boat hull bow-slam wave-cycle latch
    private var hullArmed = true
    private var hullMinHold = 0f
    private var prevBowWaveH = 0f
    private var hasPrevBowWaveH = false

    private val scratchFlow = FloatArray(5)
    private val scratchSurf = FloatArray(7)
    private val scratchSurfBack = FloatArray(7)
    private val scratchObs = FloatArray(4)

    var totalImpactsTriggered: Int = 0
        private set

    fun clear() {
        for (c in curtains) c.active = false
        obstacleHasPrev.fill(false)
        obstacleArmed.fill(true)
        obstaclePeakEta.fill(-10f)
        obstacleMinHold.fill(0f)
        hasPrevSweH = false
        breakerHold = 0f
        hullArmed = true
        hullMinHold = 0f
        hasPrevBowWaveH = false
        totalImpactsTriggered = 0
    }

    fun activeCurtainCount(): Int {
        var n = 0
        for (c in curtains) if (c.active) n++
        return n
    }

    fun step(
        dt: Float,
        simTime: Float,
        params: SimulationParams,
        surface: WaterSurfaceField,
        buoyancy: BuoyancySolver
    ) {
        val safeDt = dt.coerceIn(0f, 0.08f)
        if (safeDt <= 1e-5f) return

        // 1. Advance existing ballistic Stage 1 splash curtains
        for (c in curtains) {
            if (!c.active) continue
            c.age += safeDt
            if (c.age >= c.duration) {
                c.active = false
            }
        }

        if (!params.sprayEnabled) return

        val windRad = Math.toRadians(params.windDirectionDeg.toDouble()).toFloat()
        val windX = cos(windRad)
        val windZ = sin(windRad)

        breakerHold = (breakerHold - safeDt).coerceAtLeast(0f)
        hullMinHold = (hullMinHold - safeDt).coerceAtLeast(0f)

        // 2. Coastal Boulders & Timber Pier Pilings + Shallow Shore Breakers (COASTAL_SHORE mode)
        if (params.mode == SimulationMode.COASTAL_SHORE && surface.coastalSwash.bakedReady) {
            stepObstacleImpacts(safeDt, simTime, params, surface, buoyancy, windX, windZ)
            stepShoreBreakerImpacts(safeDt, simTime, params, surface, buoyancy, windX, windZ)
        }

        // 3. Wave Slaps on Boat Hulls (both COASTAL_SHORE and OPEN_OCEAN)
        stepBoatHullWaveImpacts(safeDt, simTime, params, surface, buoyancy, windX, windZ)
    }

    /**
     * Pure physical obstacle impact decision gate shared by the live coastal loop and deterministic JVM tests.
     *
     * Enforces:
     * - Exposed rock/piling flank (`baseY + 0.04 < eta < crownY - 0.02`): submerged rocks never erupt fountains.
     * - Rising front + inward fluid motion (`riseRate > 0.16 && vInward > 0.22`): calm/falling water stays silent.
     * - Wave-cycle re-arm latch: fires once per colliding crest, then waits until the trough passes before re-arming.
     *
     * Returns positive resultant normal impact speed `vn` (> vCrit) when an impact triggers, or 0f otherwise.
     */
    internal fun evaluateObstacleImpactGate(
        index: Int,
        dt: Float,
        eta: Float,
        prevEta: Float,
        baseY: Float,
        crownY: Float,
        isVerticalWall: Boolean,
        vInward: Float,
        activeDepth: Float
    ): Float {
        obstacleMinHold[index] = (obstacleMinHold[index] - dt).coerceAtLeast(0f)
        val riseRate = ((eta - prevEta) / dt.coerceAtLeast(1e-4f)).coerceIn(-6f, 9f)
        val vCrit = if (isVerticalWall) V_CRIT_VERTICAL else V_CRIT_SLOPED

        // Compute true resultant impact velocity without triple-counting horizontal & vertical components
        val vVert = max(0f, riseRate)
        val vn = hypot(max(0f, vInward), 0.65f * vVert)

        // Re-arm latch only once the wave crest passes into a receding trough (or water drains below base)
        if (!obstacleArmed[index]) {
            if (eta > obstaclePeakEta[index]) obstaclePeakEta[index] = eta
            val droppedFromPeak = riseRate < -0.05f && (eta < obstaclePeakEta[index] - 0.06f || vn < vCrit * 0.55f)
            val drained = eta < baseY + 0.04f || activeDepth < 0.08f
            if (obstacleMinHold[index] <= 0f && (droppedFromPeak || drained)) {
                obstacleArmed[index] = true
                obstaclePeakEta[index] = eta
            }
            return 0f
        }

        // Guard 1: Must have real water depth and an EXPOSED rock/piling face (submerged boulders overtop smoothly)
        if (activeDepth < 0.10f) return 0f
        if (eta <= baseY + 0.04f) return 0f
        if (!isVerticalWall && eta >= crownY - 0.02f) return 0f

        // Guard 2: Must be an active rising wave front moving inward against the obstacle face
        if (riseRate <= 0.16f || vInward <= 0.22f) return 0f
        if (vn <= vCrit) return 0f

        // Latch disarmed until trough passes; tiny numerical anti-chatter floor prevents sub-frame double hits
        obstacleArmed[index] = false
        obstaclePeakEta[index] = eta
        obstacleMinHold[index] = MIN_ANTI_CHATTER_SEC
        return vn
    }

    internal fun ensureObstacleStateCapacity(count: Int) {
        if (obstaclePrevEta.size != count) {
            obstaclePrevEta = FloatArray(count)
            obstacleHasPrev = BooleanArray(count)
            obstacleArmed = BooleanArray(count) { true }
            obstaclePeakEta = FloatArray(count) { -10f }
            obstacleMinHold = FloatArray(count)
            obstacleLastProbeX = FloatArray(count)
            obstacleLastProbeZ = FloatArray(count)
        }
    }

    internal fun isObstacleArmed(index: Int): Boolean =
        index in obstacleArmed.indices && obstacleArmed[index]

    private fun stepObstacleImpacts(
        dt: Float,
        simTime: Float,
        params: SimulationParams,
        surface: WaterSurfaceField,
        buoyancy: BuoyancySolver,
        windX: Float,
        windZ: Float
    ) {
        val obstacles = surface.coastalSwash.bakedObstacles
        if (obstacles.isEmpty()) return
        ensureObstacleStateCapacity(obstacles.size)

        for (i in obstacles.indices) {
            val obs = obstacles[i]
            // Evaluate boulders (rx >= 0.85m) and all vertical pier pilings in the active surf/waterline band
            if (!obs.isVerticalWall && obs.rx < 0.85f) continue
            if (obs.baseY > 0.65f || obs.crownY < -0.15f) continue

            // Seaward approach vector from refracted shoreward bathymetry gradient blended with wind direction
            val gx = surface.getSeabedHeight(obs.x + 0.6f, obs.z, SimulationMode.COASTAL_SHORE) -
                surface.getSeabedHeight(obs.x - 0.6f, obs.z, SimulationMode.COASTAL_SHORE)
            val gz = surface.getSeabedHeight(obs.x, obs.z + 0.6f, SimulationMode.COASTAL_SHORE) -
                surface.getSeabedHeight(obs.x, obs.z - 0.6f, SimulationMode.COASTAL_SHORE)
            val gLen = hypot(gx, gz)

            // `approach` points seaward (toward incoming waves) so we probe the exact windward/seaward rock face
            val appRawX: Float
            val appRawZ: Float
            if (gLen > 0.01f && !obs.isVerticalWall) {
                appRawX = (-gx / gLen) * 0.72f - windX * 0.28f
                appRawZ = (-gz / gLen) * 0.72f - windZ * 0.28f
            } else {
                appRawX = -windX
                appRawZ = -windZ
            }
            val appLen = hypot(appRawX, appRawZ).coerceAtLeast(1e-3f)
            val seaX = appRawX / appLen
            val seaZ = appRawZ / appLen

            // Project precisely onto the rotated-ellipse solid perimeter + 0.08m contact margin
            val seedDist = max(obs.rx, obs.rz)
            val seedX = obs.x + seaX * seedDist
            val seedZ = obs.z + seaZ * seedDist
            CoastalObstacleGeometry.evalObstacleAt(obs, seedX, seedZ, scratchObs)
            val shift = 0.08f - scratchObs[0]
            val hitX = seedX + scratchObs[1] * shift
            val hitZ = seedZ + scratchObs[2] * shift
            CoastalObstacleGeometry.evalObstacleAt(obs, hitX, hitZ, scratchObs)
            val nOutX = scratchObs[1]
            val nOutZ = scratchObs[2]

            // Reset temporal finite difference cleanly if wind rotation moved the probe point significantly
            if (obstacleHasPrev[i]) {
                val moved = hypot(hitX - obstacleLastProbeX[i], hitZ - obstacleLastProbeZ[i])
                if (moved > 0.25f) {
                    obstacleHasPrev[i] = false
                }
            }
            obstacleLastProbeX[i] = hitX
            obstacleLastProbeZ[i] = hitZ

            // Sample EXACT rendered free surface matching WATER_VERT's FFT-to-SWE blend 1:1
            sampleRenderedSurface(hitX, hitZ, simTime, params, surface, scratchSurf)
            val eta = scratchSurf[0]
            val sweBlend = scratchSurf[1]
            val faceSeabed = scratchSurf[2]
            val sweDepth = scratchSurf[3]
            val sweUx = scratchSurf[4]
            val sweUz = scratchSurf[5]

            if (!obstacleHasPrev[i]) {
                obstaclePrevEta[i] = eta
                obstacleHasPrev[i] = true
                continue
            }
            val prevEta = obstaclePrevEta[i]
            obstaclePrevEta[i] = eta

            val activeDepth = max(sweDepth, eta - faceSeabed)
            if (activeDepth < 0.06f) {
                evaluateObstacleImpactGate(
                    index = i, dt = dt, eta = eta, prevEta = prevEta,
                    baseY = obs.baseY, crownY = obs.crownY,
                    isVerticalWall = obs.isVerticalWall, vInward = 0f, activeDepth = activeDepth
                )
                continue
            }

            // Sample 0.45m seaward along outward normal to determine real incoming wave slope & propagation sign
            sampleRenderedSurface(
                hitX + nOutX * 0.45f,
                hitZ + nOutZ * 0.45f,
                simTime,
                params,
                surface,
                scratchSurfBack
            )
            val etaSeaward = scratchSurfBack[0]
            val dEtaOut = (etaSeaward - eta) / 0.45f
            val riseRate = ((eta - prevEta) / dt).coerceIn(-6f, 9f)

            // First-principles fluid velocity consistent with WATER_VERT's exact `sweBlend`:
            // - SWE component: physical Saint-Venant velocity into face `-u_swe · n_out`
            // - Offshore FFT component: Airy progressive orbital speed `sqrt(g / d) * max(0, eta)` gated by
            //   approaching wave slope (`dEtaOut > 0`) or active rising front so receding crests contribute 0
            val sweIntoFace = max(0f, -(sweUx * nOutX + sweUz * nOutZ))
            val airyScale = min(sqrt(GRAVITY / max(activeDepth, 0.50f)), 3.2f)
            val approachWeight = max(
                smoothstep(0.01f, 0.14f, dEtaOut),
                smoothstep(0.12f, 0.45f, riseRate)
            )
            val airyIntoFace = max(0f, eta) * airyScale * approachWeight
            val vInward = airyIntoFace * (1f - sweBlend) + sweIntoFace * sweBlend

            val vn = evaluateObstacleImpactGate(
                index = i,
                dt = dt,
                eta = eta,
                prevEta = prevEta,
                baseY = obs.baseY,
                crownY = obs.crownY,
                isVerticalWall = obs.isVerticalWall,
                vInward = vInward,
                activeDepth = activeDepth
            )

            if (vn > 0f) {
                val verticality = obs.verticality
                // Cooker-Peregrine pressure focusing converts horizontal impact into vertical flip-through jet
                val launchVy = (vn * (0.76f + 0.72f * verticality)).coerceIn(1.45f, 8.6f)
                // Compact outward flare away from the solid rock (never negative — never clips backward through basalt!)
                val launchHoriz = (vn * (0.52f - 0.18f * verticality)).coerceIn(0.45f, 3.4f)
                val obsRadius = min(obs.rx, obs.rz).coerceAtLeast(0.22f)
                val span = if (obs.isVerticalWall) 0.72f else (obsRadius * 1.15f).coerceIn(0.85f, 2.35f)
                val arcRadius = if (obs.isVerticalWall) 0.28f else obsRadius * 0.92f

                // Deflect strictly outward/upward along `+nOut` with subtle wind shear
                val outRawX = nOutX * (0.78f + 0.12f * verticality) + windX * 0.22f
                val outRawZ = nOutZ * (0.78f + 0.12f * verticality) + windZ * 0.22f
                val outLen = hypot(outRawX, outRawZ).coerceAtLeast(1e-3f)

                emitThreeStageSplash(
                    x = hitX,
                    y = eta + 0.03f,
                    z = hitZ,
                    outX = outRawX / outLen,
                    outZ = outRawZ / outLen,
                    launchVy = launchVy,
                    launchHoriz = launchHoriz,
                    spanWidth = span,
                    arcRadius = arcRadius,
                    verticality = verticality,
                    sourceKind = if (obs.isVerticalWall) SplashSourceKind.PILING else SplashSourceKind.BOULDER,
                    simTime = simTime,
                    surface = surface,
                    buoyancy = buoyancy
                )
            }
        }
    }

    private fun stepShoreBreakerImpacts(
        dt: Float,
        simTime: Float,
        params: SimulationParams,
        surface: WaterSurfaceField,
        buoyancy: BuoyancySolver,
        windX: Float,
        windZ: Float
    ) {
        val swash = surface.coastalSwash
        val n = CoastalSwashField.SWASH_N

        if (!hasPrevSweH) {
            System.arraycopy(swash.sweH, 0, prevSweH, 0, prevSweH.size)
            hasPrevSweH = true
            return
        }

        if (breakerHold <= 0f) {
            // Strided scan across SWE surf rows (16 rows per frame) strictly inside the shallow breaking surf band
            var bestIdx = -1
            var bestVn = V_CRIT_BREAKER
            var bestSeabed = 0f
            val startRow = breakerScanRow
            breakerScanRow = (breakerScanRow + 16) % n

            for (rOff in 0 until 16) {
                val iz = (startRow + rOff) % n
                if (iz <= 3 || iz >= n - 4) continue
                val row = iz * n
                for (ix in 3 until n - 3 step 2) {
                    val i = row + ix
                    val bore = swash.breakerBore[i]
                    if (bore < 0.48f) continue
                    val h = swash.sweH[i]
                    if (h < 0.06f || h > 0.62f) continue
                    val dHdt = (h - prevSweH[i]) / dt
                    if (dHdt < 0.14f) continue

                    val wx = CoastalSwashField.DOMAIN_MIN_X + ((ix + 0.5f) / n) * CoastalSwashField.DOMAIN_WIDTH
                    val wz = CoastalSwashField.DOMAIN_MIN_Z + ((iz + 0.5f) / n) * CoastalSwashField.DOMAIN_DEPTH
                    val seabed = surface.getSeabedHeight(wx, wz, SimulationMode.COASTAL_SHORE)
                    // Strict shallow-surf-zone guard: never spawn breaker plumes over deep open-bay water
                    if (seabed < -0.85f || seabed > 0.12f) continue

                    val sweBlend = computeSweBlend(wx, wz, seabed, swash)
                    if (sweBlend < 0.58f) continue

                    val ux = swash.sweUx[i]
                    val uz = swash.sweUz[i]
                    // Require flow moving upslope toward shore (never backwash or offshore swell)
                    val gx = surface.getSeabedHeight(wx + 0.6f, wz, SimulationMode.COASTAL_SHORE) -
                        surface.getSeabedHeight(wx - 0.6f, wz, SimulationMode.COASTAL_SHORE)
                    val gz = surface.getSeabedHeight(wx, wz + 0.6f, SimulationMode.COASTAL_SHORE) -
                        surface.getSeabedHeight(wx, wz - 0.6f, SimulationMode.COASTAL_SHORE)
                    val gLen = hypot(gx, gz)
                    val shorewardSpeed = if (gLen > 0.01f) (ux * gx + uz * gz) / gLen else 0f
                    if (shorewardSpeed < 0.22f) continue

                    val vn = hypot(shorewardSpeed, 0.55f * dHdt) * (0.72f + 0.45f * bore)
                    if (vn > bestVn) {
                        bestVn = vn
                        bestIdx = i
                        bestSeabed = seabed
                    }
                }
            }

            if (bestIdx >= 0) {
                val ix = bestIdx % n
                val iz = bestIdx / n
                val wx = CoastalSwashField.DOMAIN_MIN_X + ((ix + 0.5f) / n) * CoastalSwashField.DOMAIN_WIDTH
                val wz = CoastalSwashField.DOMAIN_MIN_Z + ((iz + 0.5f) / n) * CoastalSwashField.DOMAIN_DEPTH
                val ux = swash.sweUx[bestIdx]
                val uz = swash.sweUz[bestIdx]
                val uLen = hypot(ux, uz).coerceAtLeast(1e-3f)
                val outRawX = (ux / uLen) * 0.75f + windX * 0.25f
                val outRawZ = (uz / uLen) * 0.75f + windZ * 0.25f
                val outLen = hypot(outRawX, outRawZ).coerceAtLeast(1e-3f)
                val surfY = bestSeabed + swash.sweH[bestIdx]

                val launchVy = (bestVn * 0.84f).coerceIn(1.25f, 4.8f)
                val launchHoriz = (bestVn * 0.88f).coerceIn(0.95f, 4.8f)

                emitThreeStageSplash(
                    x = wx,
                    y = surfY + 0.03f,
                    z = wz,
                    outX = outRawX / outLen,
                    outZ = outRawZ / outLen,
                    launchVy = launchVy,
                    launchHoriz = launchHoriz,
                    spanWidth = (1.5f + swash.sweH[bestIdx] * 1.35f).coerceIn(1.4f, 3.2f),
                    arcRadius = 0f,
                    verticality = 0.50f,
                    sourceKind = SplashSourceKind.SHORE_BREAKER,
                    simTime = simTime,
                    surface = surface,
                    buoyancy = buoyancy
                )
                // Anti-stack guard scaled strictly to ballistic flight duration
                breakerHold = ((2f * launchVy / GRAVITY) * 0.75f).coerceIn(0.32f, 1.10f)
            }
        }

        System.arraycopy(swash.sweH, 0, prevSweH, 0, prevSweH.size)
    }

    private fun stepBoatHullWaveImpacts(
        dt: Float,
        simTime: Float,
        params: SimulationParams,
        surface: WaterSurfaceField,
        buoyancy: BuoyancySolver,
        windX: Float,
        windZ: Float
    ) {
        val boat = buoyancy.primaryBoat() ?: return
        if (boat.isAirborne || boat.isGrounded) {
            hullArmed = true
            hasPrevBowWaveH = false
            return
        }

        val spec = BoatHullProfile.specFor(boat.vesselType)
        val sinY = sin(boat.yaw)
        val cosY = cos(boat.yaw)
        val fwdSpeed = max(0f, boat.vx * sinY + boat.vz * cosY)

        val bowX = boat.x + sinY * (spec.halfLength * 0.78f)
        val bowZ = boat.z + cosY * (spec.halfLength * 0.78f)
        val bowSample = surface.sampleWater(bowX, bowZ, simTime, params, includeWake = false)

        val bowWaveRise = if (hasPrevBowWaveH) {
            ((bowSample.height - prevBowWaveH) / dt).coerceIn(-6f, 9f)
        } else {
            0f
        }
        prevBowWaveH = bowSample.height
        hasPrevBowWaveH = true

        // Re-arm hull slam latch only when bow plunge & wave rise subside into a trough
        if (!hullArmed) {
            if (hullMinHold <= 0f && boat.bowPlungeSpeed < 0.25f && bowWaveRise < 0.22f) {
                hullArmed = true
            }
            return
        }

        // True normal bow-slam velocity: vertical bow plunge + rising wave slope + forward chine entry
        val vn = hypot(
            fwdSpeed * spec.stations[1].entrySin * 0.55f,
            boat.bowPlungeSpeed * 0.92f + max(0f, bowWaveRise) * 0.50f
        )

        val isRealSlam = boat.bowPlungeSpeed > 0.55f || (bowWaveRise > 0.65f && fwdSpeed > 1.2f)
        if (hullMinHold <= 0f && vn > V_CRIT_HULL && isRealSlam) {
            val sideSign = if (nextRand() < 0.5f) 1f else -1f
            val portX = cosY * sideSign
            val portZ = -sinY * sideSign
            val shoulderW = spec.chineHalfBeamAt(spec.halfLength * 0.65f) + 0.12f
            val anchorX = bowX + portX * shoulderW
            val anchorZ = bowZ + portZ * shoulderW

            val outRawX = portX * 0.78f + sinY * 0.22f + windX * 0.25f
            val outRawZ = portZ * 0.78f + cosY * 0.22f + windZ * 0.25f
            val outLen = hypot(outRawX, outRawZ).coerceAtLeast(1e-3f)

            val verticality = (0.58f + spec.stations[1].flareTan * 0.35f).coerceIn(0.45f, 0.96f)
            val hullScale = (0.75f + sqrt(spec.draftDepth.coerceAtLeast(0.18f)) * 0.42f).coerceIn(0.8f, 1.65f)
            val launchVy = (vn * (0.76f + 0.42f * verticality) * hullScale).coerceIn(1.45f, 7.6f)
            val launchHoriz = (vn * 0.85f * hullScale).coerceIn(1.1f, 5.8f)

            emitThreeStageSplash(
                x = anchorX,
                y = bowSample.height + 0.05f,
                z = anchorZ,
                outX = outRawX / outLen,
                outZ = outRawZ / outLen,
                launchVy = launchVy,
                launchHoriz = launchHoriz,
                spanWidth = (spec.halfLength * 0.42f).coerceIn(0.9f, 4.6f),
                arcRadius = 0f,
                verticality = verticality,
                sourceKind = SplashSourceKind.BOAT_HULL,
                simTime = simTime,
                surface = surface,
                buoyancy = buoyancy
            )
            hullArmed = false
            hullMinHold = MIN_ANTI_CHATTER_SEC
        }
    }

    /**
     * Evaluates the exact rendered free surface `eta` matching `WATER_VERT` lines 97-118 1:1.
     * Writes `[eta, sweBlend, seabed, sweDepth, sweUx, sweUz, bore]` into `out` (length >= 7).
     */
    private fun sampleRenderedSurface(
        x: Float,
        z: Float,
        simTime: Float,
        params: SimulationParams,
        surface: WaterSurfaceField,
        out: FloatArray
    ) {
        val seabed = surface.getSeabedHeight(x, z, params.mode)
        val wave = surface.sampleWater(x, z, simTime, params, includeWake = true)
        var eta = wave.height
        var sweBlend = 0f
        var sweDepth = 0f
        var ux = 0f
        var uz = 0f
        var bore = 0f

        if (params.mode == SimulationMode.COASTAL_SHORE && surface.coastalSwash.bakedReady) {
            val u = (x - CoastalSwashField.DOMAIN_MIN_X) / CoastalSwashField.DOMAIN_WIDTH
            val v = (z - CoastalSwashField.DOMAIN_MIN_Z) / CoastalSwashField.DOMAIN_DEPTH
            if (u > 0f && u < 1f && v > 0f && v < 1f) {
                val coastalEdge = smoothstep(0f, 0.14f, u) * (1f - smoothstep(0.86f, 1f, u)) *
                    smoothstep(0f, 0.14f, v) * (1f - smoothstep(0.86f, 1f, v))
                surface.sampleCoastalFlow(x, z, scratchFlow)
                sweDepth = scratchFlow[0]
                ux = scratchFlow[1]
                uz = scratchFlow[2]
                bore = scratchFlow[3]
                sweBlend = computeSweBlend(x, z, seabed, surface.coastalSwash)
                val dryTuck = 0.012f * (1f - smoothstep(0f, 0.018f, sweDepth))
                val sweSurfY = seabed + sweDepth - dryTuck
                eta = wave.height * (1f - sweBlend) + sweSurfY * sweBlend
                eta += bore * 0.14f * coastalEdge * smoothstep(0.015f, 0.12f, max(eta - seabed, 0f))
            }
        }

        out[0] = eta
        out[1] = sweBlend
        out[2] = seabed
        out[3] = sweDepth
        out[4] = ux
        out[5] = uz
        out[6] = bore
    }

    private fun computeSweBlend(x: Float, z: Float, seabed: Float, swash: CoastalSwashField): Float {
        val u = (x - CoastalSwashField.DOMAIN_MIN_X) / CoastalSwashField.DOMAIN_WIDTH
        val v = (z - CoastalSwashField.DOMAIN_MIN_Z) / CoastalSwashField.DOMAIN_DEPTH
        if (u <= 0f || u >= 1f || v <= 0f || v >= 1f) return 0f
        val coastalEdge = smoothstep(0f, 0.14f, u) * (1f - smoothstep(0.86f, 1f, u)) *
            smoothstep(0f, 0.14f, v) * (1f - smoothstep(0.86f, 1f, v))
        val obsProx = sampleBakedObsProx(u, v, swash)
        val rawSweBlend = smoothstep(-2.35f, -0.35f, seabed) * coastalEdge
        val obsSafe = 1f - smoothstep(0.35f, 0.80f, obsProx) * (1f - smoothstep(-0.32f, 0.06f, seabed))
        return (rawSweBlend * obsSafe).coerceIn(0f, 1f)
    }

    private fun sampleBakedObsProx(uNorm: Float, vNorm: Float, swash: CoastalSwashField): Float {
        val n = CoastalSwashField.BAKE_N
        val u = uNorm.coerceIn(0f, 0.999f) * (n - 1)
        val v = vNorm.coerceIn(0f, 0.999f) * (n - 1)
        val x0 = u.toInt()
        val z0 = v.toInt()
        val x1 = min(x0 + 1, n - 1)
        val z1 = min(z0 + 1, n - 1)
        val fx = u - x0
        val fz = v - z0
        val arr = swash.bakedObsProx
        val a = arr[z0 * n + x0] + (arr[z0 * n + x1] - arr[z0 * n + x0]) * fx
        val b = arr[z1 * n + x0] + (arr[z1 * n + x1] - arr[z1 * n + x0]) * fx
        return a + (b - a) * fz
    }

    private fun smoothstep(edge0: Float, edge1: Float, x: Float): Float {
        val t = ((x - edge0) / (edge1 - edge0)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    /**
     * Spawns all 3 physical splash stages in strict proportion to impact launch velocity:
     * - Stage 1: Pooled 3D ballistic liquid splash burst/curtain (`H = vy^2 / 2g`, `T = 2*vy / g`)
     * - Stage 2: Heavy ballistic droplet arcs (`diameter = 4mm`, `canSplashdown = true` -> landing ripples)
     * - Stage 3: Fine wind-sheared backlit mist (`diameter = 0.22mm`) + plunging underwater bubbles + foam collar
     */
    fun emitThreeStageSplash(
        x: Float,
        y: Float,
        z: Float,
        outX: Float,
        outZ: Float,
        launchVy: Float,
        launchHoriz: Float,
        spanWidth: Float,
        verticality: Float,
        sourceKind: SplashSourceKind,
        simTime: Float,
        surface: WaterSurfaceField,
        buoyancy: BuoyancySolver,
        arcRadius: Float = 0f
    ) {
        totalImpactsTriggered++

        // Stage 1: Allocate pooled ballistic 3D liquid splash curtain / rock-hugging horseshoe burst
        val curtain = curtains[curtainCursor]
        curtainCursor = (curtainCursor + 1) % MAX_CURTAINS
        val flightDuration = ((2f * launchVy / GRAVITY) * 1.08f).coerceIn(0.36f, 2.05f)
        val energyNorm = ((launchVy - 1.2f) / 5.5f).coerceIn(0.20f, 1.65f)

        curtain.active = true
        curtain.x = x
        curtain.y = y
        curtain.z = z
        curtain.outX = outX
        curtain.outZ = outZ
        curtain.tanX = -outZ
        curtain.tanZ = outX
        curtain.launchVy = launchVy
        curtain.launchHoriz = launchHoriz
        curtain.spanWidth = spanWidth
        curtain.arcRadius = arcRadius
        curtain.age = 0f
        curtain.duration = flightDuration
        curtain.verticality = verticality
        curtain.energy = energyNorm
        curtain.sourceKind = sourceKind

        // Stage 2 (Heavy 4mm ballistic droplets with water re-entry splashdown ripples) +
        // Stage 3 (Fine 0.22mm wind-sheared backlit mist)
        val dropletCount = (6 + (energyNorm * 10f).toInt()).coerceIn(6, 20)
        val mistCount = (5 + (energyNorm * 8f).toInt()).coerceIn(5, 16)
        buoyancy.emitImpactSprayStages(
            x = x,
            y = y,
            z = z,
            outX = outX,
            outZ = outZ,
            launchVy = launchVy,
            launchHoriz = launchHoriz,
            spanWidth = spanWidth,
            dropletCount = dropletCount,
            mistCount = mistCount
        )

        // Plunging underwater bubble cloud + persistent whitewater collar & impact wave ripple
        val bubbleCount = (3 + (energyNorm * 4f).toInt()).coerceIn(3, 8)
        buoyancy.emitUnderwaterBubbles(x, y - 0.24f, z, count = bubbleCount)

        surface.foamField.stampFoam(
            worldX = x,
            worldZ = z,
            amount = (0.56f + energyNorm * 0.34f).coerceIn(0.52f, 0.98f),
            radiusMeters = (spanWidth * 0.92f).coerceIn(0.85f, 3.6f)
        )
        surface.injectRipple(
            x = x,
            z = z,
            simTime = simTime,
            amplitude = (0.06f + energyNorm * 0.08f).coerceAtMost(0.20f)
        )
    }

    private fun nextRand(): Float {
        var x = randState
        x = x xor (x shl 13)
        x = x xor (x ushr 17)
        x = x xor (x shl 5)
        randState = x
        return ((x ushr 8) and 0xFFFFFF) / 16777216f
    }
}
