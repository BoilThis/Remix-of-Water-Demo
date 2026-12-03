package com.example.engine.physics

import com.example.engine.model.PropKind
import com.example.engine.model.VesselType

data class BuoyantBody(
    val id: Int,
    val kind: PropKind,
    var x: Float,
    var y: Float,
    var z: Float,
    var vx: Float = 0f,
    var vy: Float = 0f,
    var vz: Float = 0f,
    var pitch: Float = 0f,
    var roll: Float = 0f,
    var yaw: Float = 0f,
    var vPitch: Float = 0f,
    var vRoll: Float = 0f,
    var vYaw: Float = 0f,
    var mass: Float = 1.0f,
    var radius: Float,
    var halfLength: Float,
    var halfWidth: Float,
    var buoyancyOffset: Float,
    var vesselType: VesselType = VesselType.PATROL_CRUISER,
    var wasSubmerged: Boolean = false,
    var isGrounded: Boolean = false,
    var isAirborne: Boolean = false,
    var airTime: Float = 0f,
    var planingFactor: Float = 0f,
    var anchored: Boolean = false,
    var anchorX: Float = 0f,
    var anchorY: Float = -3f,
    var anchorZ: Float = 0f,
    var anchorRodeLength: Float = 4.5f,
    var wakeTimer: Float = 0f,
    var lastWakeX: Float = Float.NaN,
    var lastWakeZ: Float = Float.NaN,
    var sprayCooldown: Float = 0f,
    var roosterCooldown: Float = 0f,
    var sideSprayCooldown: Float = 0f,
    var prevBowWaveY: Float = 0f,
    var hasPrevBowWave: Boolean = false,
    var bowSliceZ: Float = 1.12f,
    var bowSliceIntensity: Float = 0f,
    var bowPlungeSpeed: Float = 0f,
    var patrolAngle: Float = 0f,
    var helmSteerSmoothed: Float = 0f,
    var helmThrottleSmoothed: Float = 0f
) {
    val prevStationWaveY: FloatArray = FloatArray(BoatHullProfile.SPRAY_STATION_COUNT * 2)
    var hasPrevStationWaves: Boolean = false
    val spraySheetStations: Array<Array<SpraySheetStation>> = Array(2) {
        Array(BoatHullProfile.SPRAY_STATION_COUNT) { SpraySheetStation() }
    }

    fun applyVesselSpec(type: VesselType) {
        val spec = BoatHullProfile.specFor(type)
        vesselType = type
        radius = spec.radius
        halfLength = spec.halfLength
        halfWidth = spec.halfWidth
        buoyancyOffset = spec.baseBuoyancyOffset
        mass = spec.baseMass
        planingFactor = 0f
        bowSliceIntensity = 0f
        bowPlungeSpeed = 0f
        bowSliceZ = spec.sprayStations.first().z * 0.65f
        helmSteerSmoothed = 0f
        helmThrottleSmoothed = 0f
        lastWakeX = Float.NaN
        lastWakeZ = Float.NaN
        hasPrevBowWave = false
        hasPrevStationWaves = false
        for (sideArr in spraySheetStations) {
            for (st in sideArr) {
                st.alpha = 0f
                st.reach = 0f
                st.peakHeight = 0f
                st.aftSweep = 0f
                st.jetSpeed = 0f
            }
        }
    }
}

data class SprayParticle(
    var x: Float = 0f,
    var y: Float = 0f,
    var z: Float = 0f,
    var vx: Float = 0f,
    var vy: Float = 0f,
    var vz: Float = 0f,
    var life: Float = 0f,
    var maxLife: Float = 1f,
    var size: Float = 1f,
    var isBubble: Boolean = false,
    var isDroplet: Boolean = false,
    var diameterMm: Float = 2.0f,
    var canSplashdown: Boolean = false
)
