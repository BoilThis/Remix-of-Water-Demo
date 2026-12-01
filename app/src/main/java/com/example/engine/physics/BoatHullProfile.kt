package com.example.engine.physics

import com.example.engine.model.VesselType
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.sin

/**
 * Single longitudinal cross-section of a lofted vessel hull, shared 1:1 between
 * 3D mesh generation and multi-station hydrodynamic spray/immersion physics.
 */
data class HullStation(
    val z: Float,
    val deckHalfW: Float,
    val deckY: Float,
    val chineHalfW: Float,
    val chineY: Float,
    val keelY: Float,
    val deadriseRad: Float,
    val cotDeadrise: Float,
    val flareTan: Float,
    val entrySin: Float
)

/**
 * Live hydrodynamic spray-sheet state for a single hull station on port or starboard,
 * anchored directly to the exact hull-to-water contact line.
 */
class SpraySheetStation {
    var rootX: Float = 0f
    var rootY: Float = 0f
    var rootZ: Float = 0f
    var outX: Float = 1f
    var outZ: Float = 0f
    var aftX: Float = 0f
    var aftZ: Float = -1f
    var reach: Float = 0f
    var peakHeight: Float = 0f
    var aftSweep: Float = 0f
    var alpha: Float = 0f
    var jetSpeed: Float = 0f
    var splashLandX: Float = 0f
    var splashLandZ: Float = 0f
}

data class CaptainHelmSpec(
    val eyeLocalX: Float,
    val eyeLocalY: Float,
    val eyeLocalZ: Float,
    val defaultLookPitchDeg: Float,
    val wheelPivotX: Float,
    val wheelPivotY: Float,
    val wheelPivotZ: Float,
    val wheelTiltDeg: Float,
    val wheelMaxTurnDeg: Float,
    val throttlePivotX: Float,
    val throttlePivotY: Float,
    val throttlePivotZ: Float
)

/**
 * Complete naval architecture, hull geometry, and hydrodynamic physics specification for a vessel class.
 */
data class VesselHullSpec(
    val vesselType: VesselType,
    val stations: List<HullStation>,
    val halfLength: Float,
    val halfWidth: Float,
    val radius: Float,
    val sternZ: Float,
    val bowAnchorZ: Float,
    val bowAnchorY: Float,
    val baseMass: Float,
    val displayTonsAt1x: Float,
    val baseBuoyancyOffset: Float,
    val draftDepth: Float,
    val seabedClearance: Float,
    // Planing vs displacement hydrodynamics
    val canPlane: Boolean,
    val planingHumpSpeed: Float,
    val planingFullSpeed: Float,
    val planingLiftMax: Float,
    val ramAirLiftGain: Float,
    val maxTrimPitchRad: Float,
    val thrustScale: Float,
    val reverseThrustScale: Float,
    val baseDrag: Float,
    val quadDrag: Float,
    val latDrag: Float,
    val yawTorque: Float,
    val yawDamp: Float,
    val turnBankFactor: Float,
    val waveTiltDamping: Float,
    val heaveSpringScale: Float,
    val rotSpringScale: Float,
    val waveJumpGain: Float,
    // Water reaction signatures
    val wakeWidthScale: Float,
    val wakeIntensityScale: Float,
    val sprayFluxScale: Float,
    val sprayReachScale: Float,
    val sprayHeightScale: Float,
    val roosterTailScale: Float,
    val sternBubbleCount: Int,
    val cameraFollowDistance: Float,
    val cameraFollowPivotY: Float,
    val autopilotOrbitRadius: Float,
    val autopilotCruiseSpeed: Float,
    val captainHelm: CaptainHelmSpec,
    val sprayAftScale: Float = 1.0f
) {
    /** 5 active spray-generating hull stations from forward bow shoulder to aft cockpit/hull. */
    val sprayStations: List<HullStation> = stations.subList(1, 6)

    /** Interpolated outer chine half-beam at any longitudinal local Z along the hull. */
    fun chineHalfBeamAt(localZ: Float): Float {
        if (localZ >= stations.first().z) return stations.first().chineHalfW
        if (localZ <= stations.last().z) return stations.last().chineHalfW
        for (i in 0 until stations.size - 1) {
            val a = stations[i]
            val b = stations[i + 1]
            if (localZ <= a.z && localZ >= b.z) {
                val t = ((a.z - localZ) / (a.z - b.z).coerceAtLeast(0.001f)).coerceIn(0f, 1f)
                return a.chineHalfW + (b.chineHalfW - a.chineHalfW) * t
            }
        }
        return stations.last().chineHalfW
    }
}

/**
 * Canonical multi-vessel hull catalog shared 1:1 between 3D procedural naval meshes and
 * multi-station hydrodynamic buoyancy, 3D physical wake, and 4-layer spray calculations.
 */
object BoatHullProfile {

    const val SPRAY_STATION_COUNT = 5

    private fun buildStations(raw: Array<FloatArray>): List<HullStation> = raw.indices.map { i ->
        val s = raw[i]
        val z = s[0]
        val deckHalfW = s[1]
        val deckY = s[2]
        val chineHalfW = s[3]
        val chineY = s[4]
        val keelY = s[5]

        val rise = (chineY - keelY).coerceAtLeast(0.08f)
        val deadriseRad = atan2(rise, chineHalfW.coerceAtLeast(0.05f))
        val cotDeadrise = (chineHalfW / rise).coerceIn(0.35f, 2.4f)
        val flareTan = ((deckHalfW - chineHalfW).coerceAtLeast(0f) / (deckY - chineY).coerceAtLeast(0.10f))
            .coerceIn(0f, 1.25f)

        val prev = raw[(i - 1).coerceAtLeast(0)]
        val dz = abs(prev[0] - z).coerceAtLeast(0.25f)
        val dBeam = (chineHalfW - prev[3]).coerceAtLeast(0f)
        val entryAngle = atan2(dBeam, dz)
        val entrySin = sin(entryAngle).coerceIn(0.05f, 0.68f)

        HullStation(
            z = z,
            deckHalfW = deckHalfW,
            deckY = deckY,
            chineHalfW = chineHalfW,
            chineY = chineY,
            keelY = keelY,
            deadriseRad = deadriseRad,
            cotDeadrise = cotDeadrise,
            flareTan = flareTan,
            entrySin = entrySin
        )
    }

    // 1. Offshore Pilothouse Patrol Cruiser / Sportfisher (1.0x baseline — 4.14m Carolina-flared deep-V hull)
    private val cruiserSpec = VesselHullSpec(
        vesselType = VesselType.PATROL_CRUISER,
        stations = buildStations(
            arrayOf(
                floatArrayOf( 2.32f, 0.025f, 0.74f, 0.018f, 0.28f,  0.04f),
                floatArrayOf( 1.78f, 0.45f,  0.66f, 0.28f,  0.17f, -0.22f),
                floatArrayOf( 1.12f, 0.78f,  0.58f, 0.56f,  0.11f, -0.32f),
                floatArrayOf( 0.35f, 0.94f,  0.50f, 0.72f,  0.07f, -0.36f),
                floatArrayOf(-0.45f, 0.92f,  0.46f, 0.71f,  0.07f, -0.34f),
                floatArrayOf(-1.18f, 0.86f,  0.44f, 0.66f,  0.09f, -0.30f),
                floatArrayOf(-1.82f, 0.78f,  0.42f, 0.60f,  0.11f, -0.25f)
            )
        ),
        halfLength = 1.65f,
        halfWidth = 0.72f,
        radius = 1.65f,
        sternZ = -1.82f,
        bowAnchorZ = 2.26f,
        bowAnchorY = 0.42f,
        baseMass = 8.5f,
        displayTonsAt1x = 4.2f,
        baseBuoyancyOffset = 0.29f,
        draftDepth = 0.44f,
        seabedClearance = 0.34f,
        canPlane = true,
        planingHumpSpeed = 4.6f,
        planingFullSpeed = 13.5f,
        planingLiftMax = 0.36f,
        ramAirLiftGain = 0f,
        maxTrimPitchRad = 0.145f,
        thrustScale = 1.0f,
        reverseThrustScale = 1.0f,
        baseDrag = 0.96f,
        quadDrag = 0.0195f,
        latDrag = 3.35f,
        yawTorque = 3.8f,
        yawDamp = 3.6f,
        turnBankFactor = 0.24f,
        waveTiltDamping = 0.78f,
        heaveSpringScale = 1.0f,
        rotSpringScale = 1.0f,
        waveJumpGain = 1.0f,
        wakeWidthScale = 0.88f,
        wakeIntensityScale = 0.86f,
        sprayFluxScale = 1.0f,
        sprayReachScale = 1.0f,
        sprayHeightScale = 1.0f,
        roosterTailScale = 1.0f,
        sternBubbleCount = 2,
        cameraFollowDistance = 17.5f,
        cameraFollowPivotY = 0.55f,
        autopilotOrbitRadius = 7.2f,
        autopilotCruiseSpeed = 3.1f,
        captainHelm = CaptainHelmSpec(
            eyeLocalX = -0.22f,
            eyeLocalY = 0.96f,
            eyeLocalZ = -0.14f,
            defaultLookPitchDeg = -4.5f,
            wheelPivotX = -0.22f,
            wheelPivotY = 0.69f,
            wheelPivotZ = 0.22f,
            wheelTiltDeg = 36f,
            wheelMaxTurnDeg = 135f,
            throttlePivotX = -0.43f,
            throttlePivotY = 0.67f,
            throttlePivotZ = 0.25f
        )
    )

    // 2. Unlimited Racing Hydroplane (~0.75x cruiser — 3.10m compact picklefork 3-point sponson hull)
    private val hydroplaneSpec = VesselHullSpec(
        vesselType = VesselType.RACING_HYDROPLANE,
        stations = buildStations(
            arrayOf(
                floatArrayOf( 1.70f, 0.66f, 0.19f, 0.63f, 0.06f, -0.04f), // Compact picklefork sponson tips
                floatArrayOf( 1.20f, 0.76f, 0.21f, 0.72f, 0.03f, -0.10f), // Forward sponson shoes
                floatArrayOf( 0.62f, 0.79f, 0.22f, 0.75f, 0.02f, -0.12f), // Sponson step / ride pads
                floatArrayOf( 0.04f, 0.64f, 0.23f, 0.60f, 0.04f, -0.09f), // Aft sponson taper
                floatArrayOf(-0.48f, 0.53f, 0.22f, 0.50f, 0.04f, -0.08f), // Turbine fuselage waist
                floatArrayOf(-0.96f, 0.49f, 0.21f, 0.46f, 0.05f, -0.07f), // Aft hull
                floatArrayOf(-1.40f, 0.46f, 0.20f, 0.43f, 0.05f, -0.07f)  // Transom & prop fulcrum
            )
        ),
        halfLength = 1.42f,
        halfWidth = 0.76f,
        radius = 1.18f,
        sternZ = -1.40f,
        bowAnchorZ = 1.12f,
        bowAnchorY = 0.20f,
        baseMass = 4.2f,
        displayTonsAt1x = 3.1f,
        baseBuoyancyOffset = 0.30f,
        draftDepth = 0.19f,
        seabedClearance = 0.14f,
        canPlane = true,
        planingHumpSpeed = 3.2f,
        planingFullSpeed = 9.5f,
        planingLiftMax = 0.13f,
        ramAirLiftGain = 0.05f, // Surface-effect air cushion inside the picklefork tunnel
        maxTrimPitchRad = 0.085f, // Rides razor-flat on 3 points
        thrustScale = 1.65f,
        reverseThrustScale = 0.45f,
        baseDrag = 0.62f,
        quadDrag = 0.0120f, // Blistering ~40-80+ kt top speed
        latDrag = 4.65f, // Flush side turn-fin bites hard in turns
        yawTorque = 4.8f,
        yawDamp = 4.2f,
        turnBankFactor = 0.06f, // Flat razor-tight cornering
        waveTiltDamping = 0.92f,
        heaveSpringScale = 1.24f,
        rotSpringScale = 1.28f,
        waveJumpGain = 1.32f, // Exciting wave-crest hops at high speed
        wakeWidthScale = 0.58f,
        wakeIntensityScale = 0.54f,
        sprayFluxScale = 0.42f,
        sprayReachScale = 0.56f,
        sprayHeightScale = 0.48f, // Minimal crisp sponson-tip side spray tucked close to hull
        roosterTailScale = 4.40f, // Iconic towering surface-piercing prop rooster tail
        sprayAftScale = 0.28f,
        sternBubbleCount = 3,
        cameraFollowDistance = 14.5f,
        cameraFollowPivotY = 0.36f,
        autopilotOrbitRadius = 9.2f,
        autopilotCruiseSpeed = 6.8f,
        captainHelm = CaptainHelmSpec(
            eyeLocalX = 0f,
            eyeLocalY = 0.39f,
            eyeLocalZ = -0.02f,
            defaultLookPitchDeg = -4.5f,
            wheelPivotX = 0f,
            wheelPivotY = 0.24f,
            wheelPivotZ = 0.26f,
            wheelTiltDeg = 18f,
            wheelMaxTurnDeg = 48f,
            throttlePivotX = -0.16f,
            throttlePivotY = 0.19f,
            throttlePivotZ = 0.16f
        )
    )

    // 3. Modern Luxury Motor Superyacht (~4.0x cruiser — 16.6m elongated plumb-bow tri-deck superyacht)
    private val luxuryYachtSpec = VesselHullSpec(
        vesselType = VesselType.LUXURY_YACHT,
        stations = buildStations(
            arrayOf(
                floatArrayOf( 8.60f, 0.08f, 1.98f, 0.06f, 0.68f, -0.52f), // Sharp modern plumb bow
                floatArrayOf( 6.55f, 1.18f, 1.88f, 0.98f, 0.44f, -0.88f), // Forward sleek shear
                floatArrayOf( 3.95f, 1.86f, 1.76f, 1.66f, 0.32f, -1.04f), // Foredeck lounge beam
                floatArrayOf( 0.85f, 2.10f, 1.68f, 1.92f, 0.28f, -1.12f), // Full midship beam (4.2m)
                floatArrayOf(-2.35f, 2.06f, 1.60f, 1.88f, 0.28f, -1.06f), // Main salon beam
                floatArrayOf(-5.45f, 1.94f, 1.48f, 1.76f, 0.32f, -0.92f), // Aft deck taper
                floatArrayOf(-8.00f, 1.80f, 1.12f, 1.64f, 0.32f, -0.74f)  // Stepped aft beach club transom
            )
        ),
        halfLength = 7.90f,
        halfWidth = 2.05f,
        radius = 5.40f,
        sternZ = -8.00f,
        bowAnchorZ = 8.35f,
        bowAnchorY = 1.68f,
        baseMass = 36.0f,
        displayTonsAt1x = 240.0f,
        baseBuoyancyOffset = 0.22f,
        draftDepth = 1.38f,
        seabedClearance = 1.12f,
        canPlane = true, // Semi-displacement subtle lift at full power
        planingHumpSpeed = 6.2f,
        planingFullSpeed = 16.5f,
        planingLiftMax = 0.14f,
        ramAirLiftGain = 0f,
        maxTrimPitchRad = 0.065f,
        thrustScale = 0.78f,
        reverseThrustScale = 0.70f,
        baseDrag = 1.02f,
        quadDrag = 0.030f, // ~18-28 kt semi-displacement cruise
        latDrag = 3.60f,
        yawTorque = 2.40f,
        yawDamp = 3.4f,
        turnBankFactor = 0.12f,
        waveTiltDamping = 0.40f, // Gyro-stabilized silky smooth ride over ocean chop
        heaveSpringScale = 0.78f,
        rotSpringScale = 0.65f,
        waveJumpGain = 0.16f,
        wakeWidthScale = 2.30f,
        wakeIntensityScale = 1.65f,
        sprayFluxScale = 1.55f,
        sprayReachScale = 1.48f,
        sprayHeightScale = 1.32f,
        roosterTailScale = 0.20f,
        sternBubbleCount = 4,
        cameraFollowDistance = 39.0f,
        cameraFollowPivotY = 2.25f,
        autopilotOrbitRadius = 22.0f,
        autopilotCruiseSpeed = 4.6f,
        captainHelm = CaptainHelmSpec(
            eyeLocalX = -0.42f,
            eyeLocalY = 3.90f,
            eyeLocalZ = 0.55f,
            defaultLookPitchDeg = -5.0f,
            wheelPivotX = -0.42f,
            wheelPivotY = 3.55f,
            wheelPivotZ = 1.18f,
            wheelTiltDeg = 34f,
            wheelMaxTurnDeg = 135f,
            throttlePivotX = -0.76f,
            throttlePivotY = 3.52f,
            throttlePivotZ = 1.28f
        )
    )

    // 4. Modern Container Freighter (~10.0x cruiser — 41.5m bulbous-bow ULCS commercial cargo leviathan)
    private val containerFreighterSpec = VesselHullSpec(
        vesselType = VesselType.CONTAINER_FREIGHTER,
        stations = buildStations(
            arrayOf(
                floatArrayOf( 21.50f, 0.22f, 3.45f, 0.38f, 0.72f, -1.35f), // Flared stem above protruding bulbous bow
                floatArrayOf( 16.40f, 2.55f, 3.18f, 2.25f, 0.56f, -1.96f), // Fine bow entry
                floatArrayOf(  9.40f, 3.60f, 2.94f, 3.46f, 0.44f, -2.14f), // Forward cargo bay
                floatArrayOf(  0.80f, 3.70f, 2.86f, 3.56f, 0.40f, -2.18f), // Parallel mid-body cargo hold (7.4m beam)
                floatArrayOf( -7.80f, 3.70f, 2.86f, 3.56f, 0.40f, -2.14f), // Aft cargo hold
                floatArrayOf(-15.20f, 3.42f, 2.90f, 3.16f, 0.50f, -1.94f), // Aft bridge section
                floatArrayOf(-20.00f, 3.00f, 2.92f, 2.60f, 0.64f, -1.48f)  // Transom overhang above deep screw
            )
        ),
        halfLength = 19.80f,
        halfWidth = 3.60f,
        radius = 12.0f,
        sternZ = -20.00f,
        bowAnchorZ = 20.80f,
        bowAnchorY = 2.65f,
        baseMass = 140.0f,
        displayTonsAt1x = 68000.0f,
        baseBuoyancyOffset = 0.22f,
        draftDepth = 2.60f,
        seabedClearance = 2.20f,
        canPlane = false, // Pure full-displacement steel hull — never planes or jumps airborne!
        planingHumpSpeed = 99f,
        planingFullSpeed = 99f,
        planingLiftMax = 0f,
        ramAirLiftGain = 0f,
        maxTrimPitchRad = 0.020f,
        thrustScale = 0.50f, // Massive inertia, slow deliberate throttle acceleration & coasting
        reverseThrustScale = 0.42f,
        baseDrag = 0.85f,
        quadDrag = 0.044f, // ~12-18 kt authentic container ship service speed
        latDrag = 4.20f,
        yawTorque = 1.35f, // Wide commercial rudder turning circle
        yawDamp = 2.65f,
        turnBankFactor = 0.04f,
        waveTiltDamping = 0.22f, // Plows straight through heavy seas with slow commanding roll
        heaveSpringScale = 0.56f,
        rotSpringScale = 0.38f,
        waveJumpGain = 0f,
        wakeWidthScale = 4.35f, // Broad churning wake proportional to 7.4m beam & 41.5m hull
        wakeIntensityScale = 2.55f, // Surging bow wave & lacy churning prop wash
        sprayFluxScale = 1.95f,
        sprayReachScale = 1.85f,
        sprayHeightScale = 1.40f,
        roosterTailScale = 0f, // Deep submerged propeller — massive churning foam & bubbles, zero rooster tail
        sternBubbleCount = 8,
        cameraFollowDistance = 74.0f,
        cameraFollowPivotY = 4.80f,
        autopilotOrbitRadius = 46.0f,
        autopilotCruiseSpeed = 4.2f,
        captainHelm = CaptainHelmSpec(
            eyeLocalX = 0f,
            eyeLocalY = 10.50f,
            eyeLocalZ = -13.88f,
            defaultLookPitchDeg = -6.0f,
            wheelPivotX = 0f,
            wheelPivotY = 10.14f,
            wheelPivotZ = -13.45f,
            wheelTiltDeg = 30f,
            wheelMaxTurnDeg = 150f,
            throttlePivotX = -0.54f,
            throttlePivotY = 10.08f,
            throttlePivotZ = -13.34f
        )
    )

    fun specFor(vesselType: VesselType): VesselHullSpec = when (vesselType) {
        VesselType.PATROL_CRUISER -> cruiserSpec
        VesselType.RACING_HYDROPLANE -> hydroplaneSpec
        VesselType.LUXURY_YACHT -> luxuryYachtSpec
        VesselType.CONTAINER_FREIGHTER -> containerFreighterSpec
    }

    // Backwards-compatible default accessors for Patrol Cruiser
    val stations: List<HullStation> = cruiserSpec.stations
    val sprayStations: List<HullStation> = cruiserSpec.sprayStations
    fun chineHalfBeamAt(localZ: Float, vesselType: VesselType = VesselType.PATROL_CRUISER): Float =
        specFor(vesselType).chineHalfBeamAt(localZ)

    /**
     * Transforms a boat-local point (lx, ly, lz) into world coordinates using the exact
     * render transform: T(x, y, z) * R_y(yaw) * R_x(-pitch) * R_z(roll).
     * Local +Z is bow, local +X is port, local -X is starboard.
     */
    fun localToWorld(
        lx: Float,
        ly: Float,
        lz: Float,
        bodyX: Float,
        bodyY: Float,
        bodyZ: Float,
        sinY: Float,
        cosY: Float,
        sinP: Float,
        cosP: Float,
        sinR: Float,
        cosR: Float,
        out: FloatArray
    ) {
        // 1. R_z(+roll)
        val x1 = lx * cosR - ly * sinR
        val y1 = lx * sinR + ly * cosR
        val z1 = lz
        // 2. R_x(-pitch)
        val y2 = y1 * cosP + z1 * sinP
        val z2 = -y1 * sinP + z1 * cosP
        // 3. R_y(+yaw) + translate
        out[0] = bodyX + x1 * cosY + z2 * sinY
        out[1] = bodyY + y2
        out[2] = bodyZ - x1 * sinY + z2 * cosY
    }

    /**
     * Transforms a boat-local direction vector (dx, dy, dz) into world coordinates
     * using the vessel rotation R_y(yaw) * R_x(-pitch) * R_z(roll).
     */
    fun localDirToWorld(
        dx: Float,
        dy: Float,
        dz: Float,
        sinY: Float,
        cosY: Float,
        sinP: Float,
        cosP: Float,
        sinR: Float,
        cosR: Float,
        out: FloatArray
    ) {
        val x1 = dx * cosR - dy * sinR
        val y1 = dx * sinR + dy * cosR
        val y2 = y1 * cosP + dz * sinP
        val z2 = -y1 * sinP + dz * cosP
        out[0] = x1 * cosY + z2 * sinY
        out[1] = y2
        out[2] = -x1 * sinY + z2 * cosY
    }
}
