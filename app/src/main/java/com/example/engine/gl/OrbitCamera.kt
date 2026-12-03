package com.example.engine.gl

import android.opengl.Matrix
import com.example.engine.model.CameraViewMode
import com.example.engine.model.SimulationMode
import com.example.engine.model.SimulationParams
import com.example.engine.physics.BoatHullProfile
import com.example.engine.physics.BuoyantBody
import com.example.engine.physics.WaterSurfaceField
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Damped spherical orbit, Captain first-person helm, split-waterline, and underwater dive camera rig
 * with seabed clearance clamping, smooth transitions, lens wetness decay on surfacing,
 * and screen-to-world raycasting.
 */
class OrbitCamera {

    companion object {
        const val DEFAULT_NEAR_PLANE = 0.25f
        const val FPV_NEAR_PLANE = 0.08f
        const val NEAR_PLANE = DEFAULT_NEAR_PLANE
        const val FAR_PLANE = 640f
        const val SKY_FAR_PLANE = 960f
        const val SKY_MIN_WATER_CLEARANCE = 1.0f
        const val SKY_MIN_TERRAIN_CLEARANCE = 1.2f
        const val SKY_MAX_ALTITUDE = 160.0f
        const val SKY_WORLD_BOUND = 4000.0f
        const val SKY_CRUISE_SPEED = 18.0f
        const val SKY_FAST_SPEED = 42.0f
    }

    var nearPlane = DEFAULT_NEAR_PLANE
        private set
    var farPlane = FAR_PLANE
        private set
    private var fovDeg = 48f

    var yawDeg = 32f
        private set
    var pitchDeg = 26f
        private set
    var distance = 21f
        private set

    private var targetYawDeg = 32f
    private var targetPitchDeg = 26f
    private var targetDistance = 21f

    private var targetX = 0f
    private var targetY = 0.2f
    private var targetZ = -1.5f
    private var desiredTargetX = 0f
    private var desiredTargetY = 0.2f
    private var desiredTargetZ = -1.5f

    private var aspectRatio = 1f
    private var viewMode = CameraViewMode.ORBIT
    private var wasUnderwater = false

    // Captain First-Person View head-look offset & auto-recenter state
    var fpvLookYawDeg = 0f
        private set
    var fpvLookPitchDeg = -4.5f
        private set
    private var fpvDefaultPitchDeg = -4.5f
    private var fpvHoldTimer = 0f
    private val fpvFwdWorld = FloatArray(3)
    private val fpvUpWorld = FloatArray(3)

    // Dynamic Stern Boat-Chase Camera state (critically damped stern follow + free orbit inspection)
    var chaseOrbitYawDeg = 0f
        private set
    var chaseOrbitPitchDeg = 0f
        private set
    var chaseDistScale = 1.0f
        private set
    private var chaseTargetOrbitYawDeg = 0f
    private var chaseTargetOrbitPitchDeg = 0f
    private var chaseTargetDistScale = 1.0f
    private var chaseHoldTimer = 0f
    private var chaseSmoothedYawRad = 0f
    private var chaseSmoothedPosX = 0f
    private var chaseSmoothedPosY = 0.4f
    private var chaseSmoothedPosZ = 0f
    private var chaseSmoothedDist = 15.0f
    private var chaseInitialized = false
    val chaseLookTarget = FloatArray(3)

    // Sky Free-Flight Camera state (damped 6-DOF aerial exploration)
    val skyPos = floatArrayOf(0f, 18f, 24f)
    private val skyVel = FloatArray(3)
    var skyYawDeg = 18f
        private set
    var skyPitchDeg = -22f
        private set
    private var skyTargetYawDeg = 18f
    private var skyTargetPitchDeg = -22f
    private var skyInitialized = false
    val skyLookForward = floatArrayOf(0f, -0.35f, -0.94f)

    @Volatile private var skyInputForward = 0f
    @Volatile private var skyInputStrafe = 0f
    @Volatile private var skyInputVertical = 0f
    @Volatile private var skyInputBoost = false

    /** Current camera altitude above sea level (meters, clamped >= 0 for HUD readout). */
    var cameraAltitudeMeters = 0f
        private set

    /** Smoothly decays from 1 -> 0 over ~2.8s after emerging from underwater for dripping lens droplets. */
    var lensWetness = 0f
        private set

    /** True when the camera eye is currently below the local wave surface. */
    var isUnderwater = false
        private set

    /** Local wave surface Y directly at camera XZ (used for waterline meniscus rendering). */
    var localWaterY = 0f
        private set

    val camPos = FloatArray(3)
    val camRight = floatArrayOf(1f, 0f, 0f)
    val camUp = floatArrayOf(0f, 1f, 0f)
    val viewMatrix = FloatArray(16)
    val projMatrix = FloatArray(16)
    val viewProjMatrix = FloatArray(16)
    val invViewProjMatrix = FloatArray(16)

    // Vertically mirrored planar reflection camera across the y = 0 water plane
    val reflCamPos = FloatArray(3)
    val reflViewMatrix = FloatArray(16)
    val reflViewProjMatrix = FloatArray(16)
    val reflInvViewProjMatrix = FloatArray(16)

    fun setViewport(width: Int, height: Int) {
        aspectRatio = if (height > 0) width.toFloat() / height.toFloat() else 1f
        updateProjectionMatrix()
    }

    private fun updateProjectionMatrix() {
        Matrix.perspectiveM(projMatrix, 0, fovDeg, aspectRatio, nearPlane, farPlane)
    }

    fun setSkyFlightInput(forward: Float, strafe: Float, vertical: Float, boost: Boolean) {
        skyInputForward = forward.coerceIn(-1f, 1f)
        skyInputStrafe = strafe.coerceIn(-1f, 1f)
        skyInputVertical = vertical.coerceIn(-1f, 1f)
        skyInputBoost = boost
    }

    fun resetFpvLook(defaultPitchDeg: Float = fpvDefaultPitchDeg) {
        fpvDefaultPitchDeg = defaultPitchDeg
        fpvLookYawDeg = 0f
        fpvLookPitchDeg = defaultPitchDeg
        fpvHoldTimer = 0f
    }

    fun applyViewMode(
        camMode: CameraViewMode,
        simMode: SimulationMode,
        immediate: Boolean = false,
        preserveFromChase: Boolean = false
    ) {
        val prevMode = viewMode
        viewMode = if (simMode == SimulationMode.PARTICLE_TANK) CameraViewMode.ORBIT else camMode
        val desiredNear = if (viewMode == CameraViewMode.CAPTAIN_FPV) FPV_NEAR_PLANE else DEFAULT_NEAR_PLANE
        val desiredFar = if (viewMode == CameraViewMode.SKY_FLY) SKY_FAR_PLANE else FAR_PLANE
        val desiredFov = when (viewMode) {
            CameraViewMode.CAPTAIN_FPV -> 56f
            CameraViewMode.SKY_FLY -> 54f
            CameraViewMode.BOAT_CHASE -> 50f
            else -> 48f
        }
        if (desiredNear != nearPlane || desiredFar != farPlane || desiredFov != fovDeg) {
            nearPlane = desiredNear
            farPlane = desiredFar
            fovDeg = desiredFov
            updateProjectionMatrix()
        }
        when (viewMode) {
            CameraViewMode.ORBIT -> {
                if (preserveFromChase && prevMode == CameraViewMode.BOAT_CHASE && chaseInitialized) {
                    // Zero-snap release from Boat Chase into Orbit at the exact current vantage point
                    val dx = camPos[0] - chaseLookTarget[0]
                    val dy = camPos[1] - chaseLookTarget[1]
                    val dz = camPos[2] - chaseLookTarget[2]
                    val horiz = sqrt(dx * dx + dz * dz).coerceAtLeast(0.01f)
                    val dist = sqrt(dx * dx + dy * dy + dz * dz).coerceIn(6.5f, 155f)
                    yawDeg = Math.toDegrees(kotlin.math.atan2(dx.toDouble(), dz.toDouble())).toFloat()
                    pitchDeg = Math.toDegrees(kotlin.math.atan2(dy.toDouble(), horiz.toDouble())).toFloat().coerceIn(-28f, 80f)
                    distance = dist
                    targetYawDeg = yawDeg
                    targetPitchDeg = pitchDeg
                    targetDistance = dist
                    targetX = chaseLookTarget[0]
                    targetY = chaseLookTarget[1]
                    targetZ = chaseLookTarget[2]
                    desiredTargetX = targetX
                    desiredTargetY = targetY
                    desiredTargetZ = targetZ
                } else {
                    frameForMode(simMode, immediate)
                }
            }
            CameraViewMode.BOAT_CHASE -> {
                chaseOrbitYawDeg = 0f
                chaseOrbitPitchDeg = 0f
                chaseTargetOrbitYawDeg = 0f
                chaseTargetOrbitPitchDeg = 0f
                chaseDistScale = 1.0f
                chaseTargetDistScale = 1.0f
                chaseHoldTimer = 0f
                chaseInitialized = false
            }
            CameraViewMode.CAPTAIN_FPV -> resetFpvLook(fpvDefaultPitchDeg)
            CameraViewMode.SKY_FLY -> initSkyFlyFromCurrentView(simMode)
            CameraViewMode.WATERLINE_SPLIT -> {
                targetYawDeg = if (simMode == SimulationMode.COASTAL_SHORE) 12f else 28f
                targetPitchDeg = 2.0f
                targetDistance = 12.0f
                desiredTargetX = 0f
                desiredTargetY = 0.05f
                desiredTargetZ = if (simMode == SimulationMode.COASTAL_SHORE) -1.0f else 0f
                if (immediate) snapTargets()
            }
            CameraViewMode.UNDERWATER -> {
                targetYawDeg = if (simMode == SimulationMode.COASTAL_SHORE) 18f else 35f
                targetPitchDeg = -18.5f
                targetDistance = 9.5f
                desiredTargetX = 0f
                desiredTargetY = 0.35f
                desiredTargetZ = if (simMode == SimulationMode.COASTAL_SHORE) 1.5f else 0f
                if (immediate) snapTargets()
            }
        }
    }

    private fun initSkyFlyFromCurrentView(simMode: SimulationMode) {
        val hasCurrent = abs(camPos[0]) + abs(camPos[1]) + abs(camPos[2]) > 0.01f
        if (hasCurrent) {
            skyPos[0] = camPos[0].coerceIn(-SKY_WORLD_BOUND, SKY_WORLD_BOUND)
            skyPos[1] = camPos[1].coerceAtLeast(16.0f).coerceAtMost(SKY_MAX_ALTITUDE)
            skyPos[2] = camPos[2].coerceIn(-SKY_WORLD_BOUND, SKY_WORLD_BOUND)
            val dx = targetX - skyPos[0]
            val dy = (targetY - skyPos[1])
            val dz = targetZ - skyPos[2]
            val horiz = sqrt(dx * dx + dz * dz).coerceAtLeast(0.01f)
            // Forward vector is (-sin(yaw)*cos(pitch), sin(pitch), -cos(yaw)*cos(pitch))
            val yawRad = kotlin.math.atan2(-dx.toDouble(), -dz.toDouble())
            val pitchRad = kotlin.math.atan2(dy.toDouble(), horiz.toDouble())
            skyYawDeg = Math.toDegrees(yawRad).toFloat()
            skyPitchDeg = Math.toDegrees(pitchRad).toFloat().coerceIn(-75f, 35f)
        } else {
            skyPos[0] = if (simMode == SimulationMode.COASTAL_SHORE) 14f else 0f
            skyPos[1] = 22f
            skyPos[2] = if (simMode == SimulationMode.COASTAL_SHORE) 24f else 26f
            skyYawDeg = 22f
            skyPitchDeg = -24f
        }
        skyTargetYawDeg = skyYawDeg
        skyTargetPitchDeg = skyPitchDeg
        skyVel[0] = 0f; skyVel[1] = 0f; skyVel[2] = 0f
        skyInitialized = true
    }

    fun frameForMode(mode: SimulationMode, immediate: Boolean = false) {
        viewMode = CameraViewMode.ORBIT
        if (nearPlane != DEFAULT_NEAR_PLANE || farPlane != FAR_PLANE || fovDeg != 48f) {
            nearPlane = DEFAULT_NEAR_PLANE
            farPlane = FAR_PLANE
            fovDeg = 48f
            updateProjectionMatrix()
        }
        when (mode) {
            SimulationMode.COASTAL_SHORE -> {
                targetYawDeg = 18f
                targetPitchDeg = 22f
                targetDistance = 26.5f
                desiredTargetX = -0.2f
                desiredTargetY = 0.4f
                desiredTargetZ = -3.2f
            }
            SimulationMode.OPEN_OCEAN -> {
                targetYawDeg = 38f
                targetPitchDeg = 20f
                targetDistance = 22.0f
                desiredTargetX = 0f
                desiredTargetY = 0.4f
                desiredTargetZ = 0f
            }
            SimulationMode.PARTICLE_TANK -> {
                targetYawDeg = 24f
                targetPitchDeg = 22f
                targetDistance = 10.6f
                desiredTargetX = 0f
                desiredTargetY = 1.65f
                desiredTargetZ = 0f
            }
        }
        if (immediate) snapTargets()
    }

    private fun snapTargets() {
        yawDeg = targetYawDeg
        pitchDeg = targetPitchDeg
        distance = targetDistance
        targetX = desiredTargetX
        targetY = desiredTargetY
        targetZ = desiredTargetZ
    }

    fun orbitBy(deltaXNorm: Float, deltaYNorm: Float, mode: SimulationMode = SimulationMode.COASTAL_SHORE) {
        if (viewMode == CameraViewMode.CAPTAIN_FPV) {
            fpvLookYawDeg = (fpvLookYawDeg + deltaXNorm * 125f).coerceIn(-115f, 115f)
            fpvLookPitchDeg = (fpvLookPitchDeg + deltaYNorm * 90f).coerceIn(-38f, 45f)
            fpvHoldTimer = 0.24f
            return
        }
        if (viewMode == CameraViewMode.SKY_FLY) {
            skyTargetYawDeg -= deltaXNorm * 165f
            skyTargetPitchDeg = (skyTargetPitchDeg + deltaYNorm * 105f).coerceIn(-85f, 85f)
            return
        }
        if (viewMode == CameraViewMode.BOAT_CHASE) {
            chaseTargetOrbitYawDeg = (chaseTargetOrbitYawDeg - deltaXNorm * 165f).coerceIn(-175f, 175f)
            chaseTargetOrbitPitchDeg = (chaseTargetOrbitPitchDeg + deltaYNorm * 95f).coerceIn(-10f, 52f)
            chaseHoldTimer = 2.2f
            return
        }
        targetYawDeg -= deltaXNorm * 165f
        val minPitch = if (mode == SimulationMode.PARTICLE_TANK) 5f else -28f
        targetPitchDeg = (targetPitchDeg + deltaYNorm * 110f).coerceIn(minPitch, 80f)
    }

    fun zoomBy(scaleFactor: Float, mode: SimulationMode) {
        if (viewMode == CameraViewMode.CAPTAIN_FPV) return
        if (viewMode == CameraViewMode.SKY_FLY) {
            val dolly = (scaleFactor.coerceIn(0.75f, 1.35f) - 1f) * 18f
            skyPos[0] = (skyPos[0] + skyLookForward[0] * dolly).coerceIn(-SKY_WORLD_BOUND, SKY_WORLD_BOUND)
            skyPos[1] = (skyPos[1] + skyLookForward[1] * dolly).coerceIn(SKY_MIN_WATER_CLEARANCE, SKY_MAX_ALTITUDE)
            skyPos[2] = (skyPos[2] + skyLookForward[2] * dolly).coerceIn(-SKY_WORLD_BOUND, SKY_WORLD_BOUND)
            return
        }
        if (viewMode == CameraViewMode.BOAT_CHASE) {
            chaseTargetDistScale = (chaseTargetDistScale / scaleFactor.coerceIn(0.65f, 1.55f)).coerceIn(0.55f, 2.40f)
            return
        }
        val minDist = if (mode == SimulationMode.PARTICLE_TANK) 5.2f else 6.5f
        val maxDist = if (mode == SimulationMode.PARTICLE_TANK) 19.0f else 155.0f
        targetDistance = (targetDistance / scaleFactor.coerceIn(0.6f, 1.6f)).coerceIn(minDist, maxDist)
    }

    /** Gently pulls orbit distance to a comfortable framing distance when switching vessel classes. */
    fun frameForVessel(preferredDist: Float) {
        if (viewMode == CameraViewMode.ORBIT) {
            targetDistance = preferredDist.coerceIn(12.5f, 95.0f)
        } else if (viewMode == CameraViewMode.BOAT_CHASE) {
            chaseTargetDistScale = 1.0f
        }
    }

    /** Smoothly tracks a moving vessel as the orbit pivot while preserving user orbit yaw/pitch/zoom. */
    fun setFollowTarget(x: Float, y: Float, z: Float) {
        desiredTargetX = x
        desiredTargetY = y
        desiredTargetZ = z
    }

    /** Restores the default mode look-at center without snapping user orbit yaw/pitch. */
    fun restoreDefaultPivot(mode: SimulationMode) {
        when (mode) {
            SimulationMode.COASTAL_SHORE -> {
                desiredTargetX = -0.2f
                desiredTargetY = 0.4f
                desiredTargetZ = -3.2f
            }
            SimulationMode.OPEN_OCEAN -> {
                desiredTargetX = 0f
                desiredTargetY = 0.4f
                desiredTargetZ = 0f
            }
            SimulationMode.PARTICLE_TANK -> {
                desiredTargetX = 0f
                desiredTargetY = 1.65f
                desiredTargetZ = 0f
            }
        }
    }

    fun update(
        dt: Float,
        simTime: Float,
        params: SimulationParams,
        surface: WaterSurfaceField,
        primaryBoat: BuoyantBody? = null
    ) {
        if (viewMode == CameraViewMode.BOAT_CHASE && params.mode != SimulationMode.PARTICLE_TANK && primaryBoat != null) {
            updateBoatChase(dt, simTime, params, surface, primaryBoat)
            return
        }
        if (viewMode == CameraViewMode.CAPTAIN_FPV && params.mode != SimulationMode.PARTICLE_TANK && primaryBoat != null) {
            updateCaptainFpv(dt, simTime, params, surface, primaryBoat)
            return
        }
        if (viewMode == CameraViewMode.SKY_FLY && params.mode != SimulationMode.PARTICLE_TANK) {
            updateSkyFly(dt, simTime, params, surface)
            return
        }

        val lerp = (dt * 7.5f).coerceIn(0.05f, 1f)
        yawDeg += (targetYawDeg - yawDeg) * lerp
        pitchDeg += (targetPitchDeg - pitchDeg) * lerp
        distance += (targetDistance - distance) * lerp
        targetX += (desiredTargetX - targetX) * lerp
        targetY += (desiredTargetY - targetY) * lerp
        targetZ += (desiredTargetZ - targetZ) * lerp

        val yawRad = Math.toRadians(yawDeg.toDouble()).toFloat()
        val pitchRad = Math.toRadians(pitchDeg.toDouble()).toFloat()
        val cosP = cos(pitchRad)

        camPos[0] = targetX + distance * cosP * sin(yawRad)
        camPos[2] = targetZ + distance * cosP * cos(yawRad)

        if (params.mode == SimulationMode.PARTICLE_TANK) {
            camPos[1] = (targetY + distance * sin(pitchRad)).coerceAtLeast(0.8f)
            localWaterY = -10f
            isUnderwater = false
            lensWetness = 0f
            cameraAltitudeMeters = camPos[1]
        } else {
            val sample = surface.sampleWater(camPos[0], camPos[2], simTime, params)
            localWaterY = sample.height
            val rawY = when (viewMode) {
                CameraViewMode.WATERLINE_SPLIT -> sample.height + 0.04f + sin(pitchRad) * 2.2f
                CameraViewMode.UNDERWATER -> (sample.height - 2.35f).coerceAtMost(-1.45f)
                CameraViewMode.ORBIT, CameraViewMode.BOAT_CHASE, CameraViewMode.CAPTAIN_FPV, CameraViewMode.SKY_FLY -> targetY + distance * sin(pitchRad)
            }
            val minSafeY = sample.seabedHeight + 0.72f
            camPos[1] = rawY.coerceAtLeast(minSafeY)
            cameraAltitudeMeters = (camPos[1] - sample.height).coerceAtLeast(0f)

            val currentlySubmerged = camPos[1] < sample.height - 0.02f
            if (wasUnderwater && !currentlySubmerged) {
                lensWetness = 1.0f
            } else if (currentlySubmerged) {
                lensWetness = 0.0f
            } else if (lensWetness > 0f) {
                lensWetness = (lensWetness - dt * 0.34f).coerceAtLeast(0f)
            }
            wasUnderwater = currentlySubmerged
            isUnderwater = currentlySubmerged
        }

        val lookTargetY = if (viewMode == CameraViewMode.WATERLINE_SPLIT) {
            localWaterY + 0.06f
        } else {
            targetY
        }

        Matrix.setLookAtM(
            viewMatrix, 0,
            camPos[0], camPos[1], camPos[2],
            targetX, lookTargetY, targetZ,
            0f, 1f, 0f
        )
        Matrix.multiplyMM(viewProjMatrix, 0, projMatrix, 0, viewMatrix, 0)
        Matrix.invertM(invViewProjMatrix, 0, viewProjMatrix, 0)

        // Extract camera right & up basis vectors from row 0 and row 1 of viewMatrix (column-major)
        camRight[0] = viewMatrix[0]; camRight[1] = viewMatrix[4]; camRight[2] = viewMatrix[8]
        camUp[0] = viewMatrix[1]; camUp[1] = viewMatrix[5]; camUp[2] = viewMatrix[9]

        // Mirrored planar reflection matrices across y = 0 for live island/palm/rock/boat reflections
        reflCamPos[0] = camPos[0]
        reflCamPos[1] = -camPos[1]
        reflCamPos[2] = camPos[2]
        Matrix.setLookAtM(
            reflViewMatrix, 0,
            reflCamPos[0], reflCamPos[1], reflCamPos[2],
            targetX, -lookTargetY, targetZ,
            0f, 1f, 0f
        )
        Matrix.multiplyMM(reflViewProjMatrix, 0, projMatrix, 0, reflViewMatrix, 0)
        Matrix.invertM(reflInvViewProjMatrix, 0, reflViewProjMatrix, 0)
    }

    /**
     * Pure-kinematics dynamic stern boat-chase update (testable on JVM without GL Matrix mocks).
     * Smoothly tracks vessel world position and stern heading with speed-adaptive damping,
     * scales framing proportionally to vessel hull dimensions, preserves free-orbit inspection
     * angles for 2.2s after touch release before gently recentering, and clamps above waves/seabed.
     */
    internal fun stepBoatChaseKinematics(
        dt: Float,
        simTime: Float,
        params: SimulationParams,
        surface: WaterSurfaceField,
        boat: BuoyantBody
    ) {
        viewMode = CameraViewMode.BOAT_CHASE
        val safeDt = dt.coerceIn(0f, 0.06f)
        val spec = BoatHullProfile.specFor(boat.vesselType)
        val baseDist = (spec.cameraFollowDistance * 0.82f).coerceIn(11.5f, 62.0f)
        val basePitchDeg = (15.0f + (spec.halfLength * 0.34f).coerceAtMost(7.5f))
        val lookAhead = (spec.halfLength * 0.55f).coerceIn(1.5f, 10.5f)
        val pivotY = boat.y + spec.cameraFollowPivotY

        if (!chaseInitialized) {
            chaseSmoothedPosX = boat.x
            chaseSmoothedPosY = pivotY
            chaseSmoothedPosZ = boat.z
            chaseSmoothedYawRad = boat.yaw
            chaseSmoothedDist = baseDist * chaseTargetDistScale
            chaseInitialized = true
        }

        // Critically damped position tracking (tau ~ 0.14s) keeps hull heave/pitch visually readable
        val posLerp = (1f - exp((-safeDt / 0.14f).toDouble()).toFloat()).coerceIn(0.04f, 1f)
        chaseSmoothedPosX += (boat.x - chaseSmoothedPosX) * posLerp
        chaseSmoothedPosY += (pivotY - chaseSmoothedPosY) * posLerp
        chaseSmoothedPosZ += (boat.z - chaseSmoothedPosZ) * posLerp

        // Speed-adaptive shortest-angle heading spring: agile underway (~0.42s), calm at anchor (~1.1s)
        val horizSpeed = sqrt(boat.vx * boat.vx + boat.vz * boat.vz)
        val speedNorm = (horizSpeed / 3.5f).coerceIn(0f, 1f)
        val yawTau = 1.10f - speedNorm * 0.68f
        val yawLerp = (1f - exp((-safeDt / yawTau).toDouble()).toFloat()).coerceIn(0.02f, 1f)
        var dYaw = boat.yaw - chaseSmoothedYawRad
        val twoPi = (Math.PI * 2.0).toFloat()
        val pi = Math.PI.toFloat()
        while (dYaw > pi) dYaw -= twoPi
        while (dYaw < -pi) dYaw += twoPi
        chaseSmoothedYawRad += dYaw * yawLerp

        // Hold custom free-orbit viewing angle for 2.2s after touch drag, then softly glide back behind stern
        if (chaseHoldTimer > 0f) {
            chaseHoldTimer = (chaseHoldTimer - safeDt).coerceAtLeast(0f)
        } else {
            val recenter = exp((-safeDt * 1.45f).toDouble()).toFloat()
            chaseTargetOrbitYawDeg *= recenter
            chaseTargetOrbitPitchDeg *= recenter
        }

        val orbitLerp = (1f - exp((-safeDt * 10.0f).toDouble()).toFloat()).coerceIn(0.06f, 1f)
        chaseOrbitYawDeg += (chaseTargetOrbitYawDeg - chaseOrbitYawDeg) * orbitLerp
        chaseOrbitPitchDeg += (chaseTargetOrbitPitchDeg - chaseOrbitPitchDeg) * orbitLerp
        chaseDistScale += (chaseTargetDistScale - chaseDistScale) * orbitLerp

        val desiredDist = (baseDist * chaseDistScale).coerceIn(7.0f, 135.0f)
        val distLerp = (1f - exp((-safeDt * 5.2f).toDouble()).toFloat()).coerceIn(0.04f, 1f)
        chaseSmoothedDist += (desiredDist - chaseSmoothedDist) * distLerp

        // Stern is directly opposite forward (sin(yaw), cos(yaw)) -> camera placed at (-sin(camYaw), -cos(camYaw))
        val totalYawRad = chaseSmoothedYawRad + Math.toRadians(chaseOrbitYawDeg.toDouble()).toFloat()
        val totalPitchRad = Math.toRadians((basePitchDeg + chaseOrbitPitchDeg).coerceIn(5f, 68f).toDouble()).toFloat()
        val cosP = cos(totalPitchRad)
        val sinP = sin(totalPitchRad)

        val fwdX = sin(chaseSmoothedYawRad)
        val fwdZ = cos(chaseSmoothedYawRad)
        chaseLookTarget[0] = chaseSmoothedPosX + fwdX * lookAhead
        chaseLookTarget[1] = chaseSmoothedPosY
        chaseLookTarget[2] = chaseSmoothedPosZ + fwdZ * lookAhead

        camPos[0] = chaseSmoothedPosX - sin(totalYawRad) * cosP * chaseSmoothedDist
        camPos[2] = chaseSmoothedPosZ - cos(totalYawRad) * cosP * chaseSmoothedDist
        val rawCamY = chaseSmoothedPosY + sinP * chaseSmoothedDist

        val sample = surface.sampleWater(camPos[0], camPos[2], simTime, params)
        localWaterY = sample.height
        val minSafeY = kotlin.math.max(sample.seabedHeight + 0.85f, sample.height + 0.65f)
        camPos[1] = rawCamY.coerceAtLeast(minSafeY)
        cameraAltitudeMeters = (camPos[1] - sample.height).coerceAtLeast(0f)

        if (lensWetness > 0f) {
            lensWetness = (lensWetness - safeDt * 0.34f).coerceAtLeast(0f)
        }
        wasUnderwater = false
        isUnderwater = false
    }

    private fun updateBoatChase(
        dt: Float,
        simTime: Float,
        params: SimulationParams,
        surface: WaterSurfaceField,
        boat: BuoyantBody
    ) {
        stepBoatChaseKinematics(dt, simTime, params, surface, boat)

        Matrix.setLookAtM(
            viewMatrix, 0,
            camPos[0], camPos[1], camPos[2],
            chaseLookTarget[0], chaseLookTarget[1], chaseLookTarget[2],
            0f, 1f, 0f
        )
        Matrix.multiplyMM(viewProjMatrix, 0, projMatrix, 0, viewMatrix, 0)
        Matrix.invertM(invViewProjMatrix, 0, viewProjMatrix, 0)

        camRight[0] = viewMatrix[0]; camRight[1] = viewMatrix[4]; camRight[2] = viewMatrix[8]
        camUp[0] = viewMatrix[1]; camUp[1] = viewMatrix[5]; camUp[2] = viewMatrix[9]

        reflCamPos[0] = camPos[0]
        reflCamPos[1] = -camPos[1]
        reflCamPos[2] = camPos[2]
        Matrix.setLookAtM(
            reflViewMatrix, 0,
            reflCamPos[0], reflCamPos[1], reflCamPos[2],
            chaseLookTarget[0], -chaseLookTarget[1], chaseLookTarget[2],
            0f, 1f, 0f
        )
        Matrix.multiplyMM(reflViewProjMatrix, 0, projMatrix, 0, reflViewMatrix, 0)
        Matrix.invertM(reflInvViewProjMatrix, 0, reflViewProjMatrix, 0)
    }

    private fun updateCaptainFpv(
        dt: Float,
        simTime: Float,
        params: SimulationParams,
        surface: WaterSurfaceField,
        boat: BuoyantBody
    ) {
        val spec = BoatHullProfile.specFor(boat.vesselType)
        val helm = spec.captainHelm
        fpvDefaultPitchDeg = helm.defaultLookPitchDeg

        if (fpvHoldTimer > 0f) {
            fpvHoldTimer = (fpvHoldTimer - dt).coerceAtLeast(0f)
        } else {
            val recenter = exp((-dt * 2.2f).toDouble()).toFloat()
            fpvLookYawDeg *= recenter
            fpvLookPitchDeg = fpvDefaultPitchDeg + (fpvLookPitchDeg - fpvDefaultPitchDeg) * recenter
        }

        val sinY = sin(boat.yaw); val cosY = cos(boat.yaw)
        val sinP = sin(boat.pitch); val cosP = cos(boat.pitch)
        val sinR = sin(boat.roll); val cosR = cos(boat.roll)

        BoatHullProfile.localToWorld(
            helm.eyeLocalX, helm.eyeLocalY, helm.eyeLocalZ,
            boat.x, boat.y, boat.z,
            sinY, cosY, sinP, cosP, sinR, cosR,
            camPos
        )

        val lyRad = Math.toRadians(fpvLookYawDeg.toDouble()).toFloat()
        val lpRad = Math.toRadians(fpvLookPitchDeg.toDouble()).toFloat()
        val cosLp = cos(lpRad)
        BoatHullProfile.localDirToWorld(
            sin(lyRad) * cosLp,
            sin(lpRad),
            cos(lyRad) * cosLp,
            sinY, cosY, sinP, cosP, sinR, cosR,
            fpvFwdWorld
        )
        BoatHullProfile.localDirToWorld(
            0f, 1f, 0f,
            sinY, cosY, sinP, cosP, sinR, cosR,
            fpvUpWorld
        )
        // Gently blend local up toward world up for comfortable horizon stability while retaining deck heel
        var upX = fpvUpWorld[0] * 0.70f
        var upY = fpvUpWorld[1] * 0.70f + 0.30f
        var upZ = fpvUpWorld[2] * 0.70f
        val upLen = sqrt(upX * upX + upY * upY + upZ * upZ).coerceAtLeast(1e-4f)
        upX /= upLen; upY /= upLen; upZ /= upLen

        val sample = surface.sampleWater(camPos[0], camPos[2], simTime, params)
        localWaterY = sample.height
        cameraAltitudeMeters = (camPos[1] - sample.height).coerceAtLeast(0f)
        val currentlySubmerged = camPos[1] < sample.height - 0.04f
        if (wasUnderwater && !currentlySubmerged) {
            lensWetness = 1.0f
        } else if (currentlySubmerged) {
            lensWetness = 0.0f
        } else if (lensWetness > 0f) {
            lensWetness = (lensWetness - dt * 0.34f).coerceAtLeast(0f)
        }
        wasUnderwater = currentlySubmerged
        isUnderwater = currentlySubmerged

        val lookAtX = camPos[0] + fpvFwdWorld[0] * 12f
        val lookAtY = camPos[1] + fpvFwdWorld[1] * 12f
        val lookAtZ = camPos[2] + fpvFwdWorld[2] * 12f

        Matrix.setLookAtM(
            viewMatrix, 0,
            camPos[0], camPos[1], camPos[2],
            lookAtX, lookAtY, lookAtZ,
            upX, upY, upZ
        )
        Matrix.multiplyMM(viewProjMatrix, 0, projMatrix, 0, viewMatrix, 0)
        Matrix.invertM(invViewProjMatrix, 0, viewProjMatrix, 0)

        camRight[0] = viewMatrix[0]; camRight[1] = viewMatrix[4]; camRight[2] = viewMatrix[8]
        camUp[0] = viewMatrix[1]; camUp[1] = viewMatrix[5]; camUp[2] = viewMatrix[9]

        reflCamPos[0] = camPos[0]
        reflCamPos[1] = -camPos[1]
        reflCamPos[2] = camPos[2]
        Matrix.setLookAtM(
            reflViewMatrix, 0,
            reflCamPos[0], reflCamPos[1], reflCamPos[2],
            lookAtX, -lookAtY, lookAtZ,
            upX, upY, upZ
        )
        Matrix.multiplyMM(reflViewProjMatrix, 0, projMatrix, 0, reflViewMatrix, 0)
        Matrix.invertM(reflInvViewProjMatrix, 0, reflViewProjMatrix, 0)
    }

    internal fun stepSkyFlyKinematics(
        dt: Float,
        simTime: Float,
        params: SimulationParams,
        surface: WaterSurfaceField
    ) {
        viewMode = CameraViewMode.SKY_FLY
        if (!skyInitialized) {
            initSkyFlyFromCurrentView(params.mode)
        }
        val safeDt = dt.coerceIn(0f, 0.06f)
        val lookLerp = (1f - exp((-safeDt * 12.0f).toDouble()).toFloat()).coerceIn(0.08f, 1f)
        skyYawDeg += (skyTargetYawDeg - skyYawDeg) * lookLerp
        skyPitchDeg += (skyTargetPitchDeg - skyPitchDeg) * lookLerp

        val yawRad = Math.toRadians(skyYawDeg.toDouble()).toFloat()
        val pitchRad = Math.toRadians(skyPitchDeg.toDouble()).toFloat()
        val cosP = cos(pitchRad)
        val sinP = sin(pitchRad)
        val sinY = sin(yawRad)
        val cosY = cos(yawRad)

        val fwdX = -sinY * cosP
        val fwdY = sinP
        val fwdZ = -cosY * cosP
        skyLookForward[0] = fwdX
        skyLookForward[1] = fwdY
        skyLookForward[2] = fwdZ

        // Intuitive 3D "fly where you look" basis: pushing stick forward climbs when looking up and dives when looking down,
        // while left/right strafe stays level on the horizontal right axis for smooth circling around islands.
        val rightX = cosY
        val rightZ = -sinY

        val maxSpeed = if (skyInputBoost) SKY_FAST_SPEED else SKY_CRUISE_SPEED
        val targetVx = (fwdX * skyInputForward + rightX * skyInputStrafe) * maxSpeed
        val targetVy = (fwdY * skyInputForward + skyInputVertical * 0.72f) * maxSpeed
        val targetVz = (fwdZ * skyInputForward + rightZ * skyInputStrafe) * maxSpeed

        val velLerp = (1f - exp((-safeDt * 7.5f).toDouble()).toFloat()).coerceIn(0.05f, 1f)
        skyVel[0] += (targetVx - skyVel[0]) * velLerp
        skyVel[1] += (targetVy - skyVel[1]) * velLerp
        skyVel[2] += (targetVz - skyVel[2]) * velLerp

        skyPos[0] = (skyPos[0] + skyVel[0] * safeDt).coerceIn(-SKY_WORLD_BOUND, SKY_WORLD_BOUND)
        skyPos[2] = (skyPos[2] + skyVel[2] * safeDt).coerceIn(-SKY_WORLD_BOUND, SKY_WORLD_BOUND)

        val sample = surface.sampleWater(skyPos[0], skyPos[2], simTime, params)
        localWaterY = sample.height
        val floorY = kotlin.math.max(
            sample.seabedHeight + SKY_MIN_TERRAIN_CLEARANCE,
            sample.height + SKY_MIN_WATER_CLEARANCE
        )
        val rawY = skyPos[1] + skyVel[1] * safeDt
        skyPos[1] = rawY.coerceIn(floorY, SKY_MAX_ALTITUDE)
        if (skyPos[1] <= floorY + 0.01f && skyVel[1] < 0f) {
            skyVel[1] = 0f
        }

        camPos[0] = skyPos[0]
        camPos[1] = skyPos[1]
        camPos[2] = skyPos[2]
        cameraAltitudeMeters = (camPos[1] - sample.height).coerceAtLeast(0f)

        if (lensWetness > 0f) {
            lensWetness = (lensWetness - safeDt * 0.34f).coerceAtLeast(0f)
        }
        wasUnderwater = false
        isUnderwater = false
    }

    private fun updateSkyFly(
        dt: Float,
        simTime: Float,
        params: SimulationParams,
        surface: WaterSurfaceField
    ) {
        stepSkyFlyKinematics(dt, simTime, params, surface)

        val desiredNear = (DEFAULT_NEAR_PLANE + (camPos[1] - 8f).coerceAtLeast(0f) * 0.035f)
            .coerceIn(DEFAULT_NEAR_PLANE, 1.8f)
        if (abs(desiredNear - nearPlane) > nearPlane * 0.15f) {
            nearPlane = desiredNear
            updateProjectionMatrix()
        }

        val lookAtX = camPos[0] + skyLookForward[0] * 16f
        val lookAtY = camPos[1] + skyLookForward[1] * 16f
        val lookAtZ = camPos[2] + skyLookForward[2] * 16f

        Matrix.setLookAtM(
            viewMatrix, 0,
            camPos[0], camPos[1], camPos[2],
            lookAtX, lookAtY, lookAtZ,
            0f, 1f, 0f
        )
        Matrix.multiplyMM(viewProjMatrix, 0, projMatrix, 0, viewMatrix, 0)
        Matrix.invertM(invViewProjMatrix, 0, viewProjMatrix, 0)

        camRight[0] = viewMatrix[0]; camRight[1] = viewMatrix[4]; camRight[2] = viewMatrix[8]
        camUp[0] = viewMatrix[1]; camUp[1] = viewMatrix[5]; camUp[2] = viewMatrix[9]

        reflCamPos[0] = camPos[0]
        reflCamPos[1] = -camPos[1]
        reflCamPos[2] = camPos[2]
        Matrix.setLookAtM(
            reflViewMatrix, 0,
            reflCamPos[0], reflCamPos[1], reflCamPos[2],
            lookAtX, -lookAtY, lookAtZ,
            0f, 1f, 0f
        )
        Matrix.multiplyMM(reflViewProjMatrix, 0, projMatrix, 0, reflViewMatrix, 0)
        Matrix.invertM(reflInvViewProjMatrix, 0, reflViewProjMatrix, 0)
    }

    /**
     * Unprojects normalized screen coordinates [0..1] onto a horizontal plane y = planeY.
     * Returns FloatArray(3) = (worldX, planeY, worldZ) or null if ray points away from plane.
     */
    fun raycastToPlaneY(screenNormX: Float, screenNormY: Float, planeY: Float): FloatArray? {
        val ndcX = screenNormX * 2f - 1f
        val ndcY = 1f - screenNormY * 2f

        val nearClip = floatArrayOf(ndcX, ndcY, -1f, 1f)
        val farClip = floatArrayOf(ndcX, ndcY, 1f, 1f)
        val nearWorld = FloatArray(4)
        val farWorld = FloatArray(4)

        Matrix.multiplyMV(nearWorld, 0, invViewProjMatrix, 0, nearClip, 0)
        Matrix.multiplyMV(farWorld, 0, invViewProjMatrix, 0, farClip, 0)
        if (abs(nearWorld[3]) < 1e-5f || abs(farWorld[3]) < 1e-5f) return null

        val ox = nearWorld[0] / nearWorld[3]
        val oy = nearWorld[1] / nearWorld[3]
        val oz = nearWorld[2] / nearWorld[3]

        val fx = farWorld[0] / farWorld[3]
        val fy = farWorld[1] / farWorld[3]
        val fz = farWorld[2] / farWorld[3]

        val dx = fx - ox
        val dy = fy - oy
        val dz = fz - oz
        if (abs(dy) < 1e-4f) return null

        val t = (planeY - oy) / dy
        if (t <= 0f || t > 520f) return null

        return floatArrayOf(ox + dx * t, planeY, oz + dz * t)
    }
}
