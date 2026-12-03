package com.example.engine.physics

import com.example.engine.model.PropKind
import com.example.engine.model.SimulationMode
import com.example.engine.model.SimulationParams
import com.example.engine.model.VesselType
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

internal class BuoyancyHydrodynamics(
    private val sprayEmitter: BuoyancySprayEmitter,
    hullSprayEvaluator: HullStationSprayEvaluator
) {

    private val submergedDynamics = BuoyancySubmergedDynamics(sprayEmitter, hullSprayEvaluator)

    fun stepBodies(
        bodies: MutableList<BuoyantBody>,
        dt: Float,
        simTime: Float,
        params: SimulationParams,
        surface: WaterSurfaceField,
        boatControl: BoatControlInput,
        rockObstacles: List<RockObstacle>,
        primaryBoatId: Int
    ) {
        val safeDt = dt.coerceAtLeast(0.0001f)
        val gravity = -9.81f
        val windRad = Math.toRadians(params.windDirectionDeg.toDouble()).toFloat()
        val windDirX = cos(windRad)
        val windDirZ = sin(windRad)
        // Wind leeway + Stokes wave drift direction (waves propagate along windDir)
        val stokesMag = params.waveHeight * params.waveHeight * 0.24f

        for (body in bodies) {
            stepSingleBody(
                body = body,
                dt = dt,
                safeDt = safeDt,
                simTime = simTime,
                gravity = gravity,
                windDirX = windDirX,
                windDirZ = windDirZ,
                stokesMag = stokesMag,
                params = params,
                surface = surface,
                boatControl = boatControl,
                isPrimaryBoat = body.id == primaryBoatId
            )
        }

        // 6. Multi-body rigid collisions (Boat <-> Crates/Buoys/Boats & Objects <-> Coastal Rocks)
        MarineCollisionSolver.resolveAll(
            bodies = bodies,
            rocks = rockObstacles,
            simTime = simTime,
            params = params,
            surface = surface
        ) { ix, iy, iz, impactSpeed ->
            val scale = ((impactSpeed - 1.0f) / 3.5f).coerceIn(0.25f, 1.0f)
            surface.injectRipple(ix, iz, simTime, amplitude = (0.04f + scale * 0.08f).coerceAtMost(0.13f))
            if (params.sprayEnabled) {
                sprayEmitter.emitSplashBurst(ix, iy + 0.08f, iz, count = (3 + (scale * 5f).toInt()).coerceIn(3, 8), strength = 0.85f + scale * 0.9f)
            }
        }

        // 7. Enforce open-water containment for buoys/crates and clamp every body cleanly above the seabed
        for (body in bodies) {
            MarineCollisionSolver.enforcePropOpenWater(body, params, surface)
            val seabed = surface.getSeabedHeight(body.x, body.z, params.mode)
            val clearance = if (body.kind == PropKind.BOAT) {
                BoatHullProfile.specFor(body.vesselType).seabedClearance
            } else {
                body.radius * 0.45f
            }
            val floorY = seabed + clearance
            if (body.y < floorY) {
                body.y = floorY
                if (body.vy < 0f) body.vy = -body.vy * 0.18f
            }
        }
    }

    private fun stepSingleBody(
        body: BuoyantBody,
        dt: Float,
        safeDt: Float,
        simTime: Float,
        gravity: Float,
        windDirX: Float,
        windDirZ: Float,
        stokesMag: Float,
        params: SimulationParams,
        surface: WaterSurfaceField,
        boatControl: BoatControlInput,
        isPrimaryBoat: Boolean
    ) {
        val isBoat = body.kind == PropKind.BOAT
        val spec = if (isBoat) BoatHullProfile.specFor(body.vesselType) else null
        val weightScale = if (isBoat) params.boatWeightScale.coerceIn(0.5f, 3.0f) else 1.0f
        val massRatio = if (spec != null) (spec.baseMass / 8.5f).coerceIn(0.45f, 12.0f) else 1.0f
        val weightInertia = if (isBoat) sqrt(weightScale) * massRatio.pow(0.24f) else 1.0f
        val enginePower = params.boatEnginePower.coerceIn(0.6f, 4.0f)
        if (spec != null) {
            body.mass = spec.baseMass * weightScale
        }

        val cosY = cos(body.yaw)
        val sinY = sin(body.yaw)
        val fx = sinY * body.halfLength
        val fz = cosY * body.halfLength
        val rx = cosY * body.halfWidth
        val rz = -sinY * body.halfWidth

        // 4-point buoyancy sampling (bow +Z, stern -Z, port +X local, starboard -X local).
        // Non-boat floating props (buoys, crates) couple to the live 3D physical wake field so passing ship wakes heave & rock them.
        val coupleWake = !isBoat
        val bow = surface.sampleWater(body.x + fx, body.z + fz, simTime, params, includeWake = coupleWake)
        val stern = surface.sampleWater(body.x - fx, body.z - fz, simTime, params, includeWake = coupleWake)
        val portSide = surface.sampleWater(body.x + rx, body.z + rz, simTime, params, includeWake = coupleWake)
        val starbSide = surface.sampleWater(body.x - rx, body.z - rz, simTime, params, includeWake = coupleWake)

        val bowWaveRise = if (body.hasPrevBowWave) (bow.height - body.prevBowWaveY) / safeDt else 0f
        body.prevBowWaveY = bow.height
        body.hasPrevBowWave = true
        body.sprayCooldown = (body.sprayCooldown - dt).coerceAtLeast(0f)
        body.roosterCooldown = (body.roosterCooldown - dt).coerceAtLeast(0f)
        body.sideSprayCooldown = (body.sideSprayCooldown - dt).coerceAtLeast(0f)

        val avgWaterY = (bow.height + stern.height + portSide.height + starbSide.height) * 0.25f
        val avgNx = (bow.normalX + stern.normalX + portSide.normalX + starbSide.normalX) * 0.25f
        val avgNz = (bow.normalZ + stern.normalZ + portSide.normalZ + starbSide.normalZ) * 0.25f

        // Savitsky (1964) Beam Froude Number: Cv = V / sqrt(g * beam), gated by vessel planing capability
        val fwdSpeedPre = body.vx * sinY + body.vz * cosY
        val hullBeam = (body.halfWidth * 2f).coerceAtLeast(0.5f)
        val canPlane = spec?.canPlane == true
        val cvRaw = if (canPlane) max(0f, fwdSpeedPre) / sqrt(9.81f * hullBeam) else 0f
        val cvEff = if (canPlane) cvRaw / (0.72f + 0.28f * sqrt(weightScale)) else 0f
        val planingEdge0 = if (spec != null && spec.vesselType == VesselType.RACING_HYDROPLANE) 0.78f else 1.15f
        val planingEdge1 = if (spec != null && spec.vesselType == VesselType.RACING_HYDROPLANE) 1.68f else 2.25f
        val humpCenter = (planingEdge0 + 0.13f)
        val humpDelta = (cvEff - humpCenter) / 0.44f
        val humpFactor = if (canPlane && !body.anchored && !body.isGrounded) exp(-humpDelta * humpDelta) else 0f
        val planingRaw = if (canPlane && !body.anchored && !body.isGrounded) {
            smoothstep01(planingEdge0, planingEdge1, cvEff)
        } else {
            0f
        }
        // Smooth hull planing state so lift & HUD indicator transition naturally without jitter
        body.planingFactor += (planingRaw - body.planingFactor) * (dt * 7.5f).coerceAtMost(1f)
        if (!canPlane) body.planingFactor = 0f

        // Static weight displacement offset + Savitsky hydrodynamic planing & hydroplane ram-air lift
        val staticOffset = if (spec != null) {
            val draftScale = (spec.draftDepth / 0.44f).coerceIn(0.65f, 1.85f)
            (spec.baseBuoyancyOffset - (weightScale - 1.0f) * (0.135f * draftScale))
                .coerceIn(spec.baseBuoyancyOffset - 0.42f, spec.baseBuoyancyOffset + 0.14f)
        } else {
            body.buoyancyOffset
        }
        val planingLiftRise = if (spec != null && canPlane) {
            val liftScale = (spec.planingLiftMax / 0.36f).coerceIn(0f, 1.2f)
            val basePlanLift = (body.planingFactor * (0.24f + 0.036f * min(max(cvEff - planingEdge0, 0f), 3.4f)) / (0.78f + 0.22f * sqrt(weightScale))) * liftScale
            val ramAirLift = spec.ramAirLiftGain * (max(0f, fwdSpeedPre) / 22f).coerceIn(0f, 1.35f).pow(2f)
            (basePlanLift + ramAirLift).coerceIn(0f, spec.planingLiftMax + spec.ramAirLiftGain)
        } else {
            0f
        }
        val effectiveBuoyancyOffset = staticOffset + planingLiftRise
        val submergence = (avgWaterY + effectiveBuoyancyOffset) - body.y

        // Sync drop/weigh anchor state for the primary boat
        if (isPrimaryBoat && spec != null) {
            val wantAnchor = params.boatAnchored && !params.boatAutopilot
            if (wantAnchor && !body.anchored) {
                val ax = body.x + sinY * spec.bowAnchorZ
                val az = body.z + cosY * spec.bowAnchorZ
                val seabedY = surface.getSeabedHeight(ax, az, params.mode)
                val waterDepth = max(0.3f, avgWaterY - seabedY)
                body.anchored = true
                body.anchorX = ax
                body.anchorZ = az
                body.anchorY = max(seabedY, avgWaterY - 9.5f)
                body.anchorRodeLength = (2.1f + spec.halfLength * 0.45f + waterDepth * 0.95f).coerceIn(2.4f, 14.0f)
            } else if (!wantAnchor && body.anchored) {
                body.anchored = false
            }
        } else {
            body.anchored = false
        }

        var dynamicTrimPitch = 0f
        var turnBankRoll = 0f

        if (body.kind == PropKind.BOAT && params.boatAutopilot) {
            stepAutopilot(body, spec, dt, weightInertia, params)
        } else {
            val trimAndBank = stepManualAndDriftForces(
                body = body,
                spec = spec,
                isPrimaryBoat = isPrimaryBoat,
                isBoat = isBoat,
                dt = dt,
                sinY = sinY,
                cosY = cosY,
                avgWaterY = avgWaterY,
                avgNx = avgNx,
                avgNz = avgNz,
                windDirX = windDirX,
                windDirZ = windDirZ,
                stokesMag = stokesMag,
                submergence = submergence,
                weightInertia = weightInertia,
                enginePower = enginePower,
                humpFactor = humpFactor,
                cvEff = cvEff,
                params = params,
                boatControl = boatControl
            )
            dynamicTrimPitch = trimAndBank.first
            turnBankRoll = trimAndBank.second
        }

        // 5. Buoyancy lift, Savitsky planing drag, wave-crest launch, and airborne ballistic physics
        if (submergence > 0f) {
            submergedDynamics.stepSubmergedDynamics(
                body = body,
                spec = spec,
                isBoat = isBoat,
                dt = dt,
                safeDt = safeDt,
                simTime = simTime,
                gravity = gravity,
                sinY = sinY,
                cosY = cosY,
                windDirX = windDirX,
                windDirZ = windDirZ,
                bow = bow,
                stern = stern,
                portSide = portSide,
                starbSide = starbSide,
                bowWaveRise = bowWaveRise,
                avgWaterY = avgWaterY,
                fwdSpeedPre = fwdSpeedPre,
                submergence = submergence,
                weightScale = weightScale,
                weightInertia = weightInertia,
                humpFactor = humpFactor,
                dynamicTrimPitch = dynamicTrimPitch,
                turnBankRoll = turnBankRoll,
                params = params,
                surface = surface
            )
        } else {
            submergedDynamics.stepAirborneDynamics(
                body = body,
                spec = spec,
                isBoat = isBoat,
                dt = dt,
                gravity = gravity,
                bow = bow,
                stern = stern,
                portSide = portSide,
                starbSide = starbSide,
                submergence = submergence,
                weightScale = weightScale
            )
        }

        body.x += body.vx * dt
        body.y += body.vy * dt
        body.z += body.vz * dt
    }

    private fun stepAutopilot(
        body: BuoyantBody,
        spec: VesselHullSpec?,
        dt: Float,
        weightInertia: Float,
        params: SimulationParams
    ) {
        // Vessel-scaled scenic patrol autopilot loop (stately offshore loops for 16.6m Yacht & 41.5m Freighter)
        val orbitSpec = spec ?: BoatHullProfile.specFor(body.vesselType)
        val orbitR = orbitSpec.autopilotOrbitRadius
        val cruiseSpeed = orbitSpec.autopilotCruiseSpeed
        val angVel = (cruiseSpeed / orbitR).coerceIn(0.08f, 0.52f)
        body.patrolAngle += dt * angVel
        val targetX = cos(body.patrolAngle) * orbitR
        val centerZ = if (params.mode == SimulationMode.COASTAL_SHORE) {
            when (body.vesselType) {
                VesselType.CONTAINER_FREIGHTER -> 64.0f
                VesselType.LUXURY_YACHT -> 26.0f
                else -> 3.6f
            }
        } else {
            0.0f
        }
        val radiusZ = if (params.mode == SimulationMode.COASTAL_SHORE) {
            when (body.vesselType) {
                VesselType.CONTAINER_FREIGHTER -> 26.0f
                VesselType.LUXURY_YACHT -> 14.5f
                else -> 3.4f
            }
        } else {
            orbitR * 0.94f
        }
        val targetZ = centerZ + sin(body.patrolAngle) * radiusZ

        val dx = targetX - body.x
        val dz = targetZ - body.z
        val dist = sqrt(dx * dx + dz * dz).coerceAtLeast(0.001f)
        val desiredVx = (dx / dist) * cruiseSpeed
        val desiredVz = (dz / dist) * cruiseSpeed
        val accelRate = (2.2f / (0.65f + 0.35f * weightInertia)).coerceIn(0.65f, 2.6f)
        body.vx += (desiredVx - body.vx) * (dt * accelRate).coerceAtMost(1f)
        body.vz += (desiredVz - body.vz) * (dt * accelRate).coerceAtMost(1f)
        val targetYaw = atan2(body.vx, body.vz)
        var yawDiff = targetYaw - body.yaw
        while (yawDiff > Math.PI) yawDiff -= (2.0 * Math.PI).toFloat()
        while (yawDiff < -Math.PI) yawDiff += (2.0 * Math.PI).toFloat()
        val turnRate = (3.5f / (0.60f + 0.40f * weightInertia)).coerceIn(0.9f, 4.0f)
        body.yaw += yawDiff * (dt * turnRate).coerceAtMost(1f)
        body.vYaw *= (1f - 5f * dt).coerceAtLeast(0f)

        val controlBlend = (dt * 7.5f).coerceIn(0.05f, 1f)
        val targetAutoSteer = (-yawDiff * 1.4f).coerceIn(-0.85f, 0.85f)
        val targetAutoThrottle = (cruiseSpeed / 8.5f).coerceIn(0.28f, 0.72f)
        body.helmSteerSmoothed += (targetAutoSteer - body.helmSteerSmoothed) * controlBlend
        body.helmThrottleSmoothed += (targetAutoThrottle - body.helmThrottleSmoothed) * controlBlend
    }

    private fun stepManualAndDriftForces(
        body: BuoyantBody,
        spec: VesselHullSpec?,
        isPrimaryBoat: Boolean,
        isBoat: Boolean,
        dt: Float,
        sinY: Float,
        cosY: Float,
        avgWaterY: Float,
        avgNx: Float,
        avgNz: Float,
        windDirX: Float,
        windDirZ: Float,
        stokesMag: Float,
        submergence: Float,
        weightInertia: Float,
        enginePower: Float,
        humpFactor: Float,
        cvEff: Float,
        params: SimulationParams,
        boatControl: BoatControlInput
    ): Pair<Float, Float> {
        var dynamicTrimPitch = 0f
        var turnBankRoll = 0f

        // 1. Realistic Environmental Drift (Wind leeway + Live FFT wave-slope surfing + Stokes drift)
        // Heavier boats resist wind leeway and chop deflection more than light hulls.
        val windage = when (body.kind) {
            PropKind.CRATE -> 0.085f
            PropKind.BUOY -> 0.068f
            PropKind.BOAT -> 0.056f / weightInertia
        }
        val waveSlopePush = when (body.kind) {
            PropKind.CRATE -> 3.6f
            PropKind.BUOY -> 2.8f
            PropKind.BOAT -> 1.90f / weightInertia
        }
        val driftScale = if (body.isGrounded) 0.25f else 1.0f
        val stokesForBody = if (isBoat) stokesMag / (0.72f + 0.28f * weightInertia) else stokesMag
        val windAccelX = windDirX * (params.windSpeed * windage + stokesForBody) * driftScale
        val windAccelZ = windDirZ * (params.windSpeed * windage + stokesForBody) * driftScale
        // Water normal points up-and-downslope (Nx = -dh/dx), so floating objects surf along +normalXZ
        val slopeAccelX = avgNx * waveSlopePush * driftScale
        val slopeAccelZ = avgNz * waveSlopePush * driftScale

        if (submergence > 0f && !body.isAirborne) {
            body.vx += (windAccelX + slopeAccelX) * dt
            body.vz += (windAccelZ + slopeAccelZ) * dt
        } else if (body.wasSubmerged && !isBoat) {
            body.vx += (windAccelX + slopeAccelX) * dt
            body.vz += (windAccelZ + slopeAccelZ) * dt
        }

        // 2. Manual Helm Propulsion & Rudder Steering for primary boat (props only push while in water!)
        if (isPrimaryBoat && spec != null) {
            val throttle = boatControl.throttle.coerceIn(-1f, 1f)
            val steer = boatControl.steer.coerceIn(-1f, 1f)
            val controlBlend = (dt * 9.0f).coerceIn(0.05f, 1f)
            body.helmSteerSmoothed += (steer - body.helmSteerSmoothed) * controlBlend
            body.helmThrottleSmoothed += (throttle - body.helmThrottleSmoothed) * controlBlend

            if (submergence > -0.06f && !body.isAirborne) {
                val fwdSpeed = body.vx * sinY + body.vz * cosY

                // Vessel-specific propulsion: Hydroplane rockets on ram-air, Cruiser planes briskly,
                // Yacht accelerates smoothly, Container Freighter builds momentum slowly with huge inertia.
                if (abs(throttle) > 0.04f) {
                    val massAccelScale = 1f / (0.60f + 0.40f * weightInertia)
                    val accel = if (throttle > 0f) {
                        throttle * (if (body.anchored) 2.2f else 6.2f * spec.thrustScale * enginePower * massAccelScale)
                    } else {
                        val revPower = 0.65f + 0.35f * min(enginePower, 2.5f)
                        throttle * (if (body.anchored) 1.6f else 4.6f * spec.reverseThrustScale * revPower * massAccelScale)
                    }
                    body.vx += sinY * accel * dt
                    body.vz += cosY * accel * dt
                }

                // Rudder / skid-fin / twin-outboard steering scaled by vessel yawTorque & inertia
                if (abs(steer) > 0.03f) {
                    val reverseSign = if (fwdSpeed < -0.35f && throttle < -0.05f) -1f else 1f
                    val speedCurve = (abs(fwdSpeed) / 4.2f).coerceAtMost(1.35f) / (1f + max(0f, abs(fwdSpeed) - 12f) * 0.032f)
                    val flowAuthority = (0.48f + speedCurve + abs(throttle) * 0.42f).coerceIn(0.45f, 1.65f)
                    val turnInertiaScale = 1f / (0.76f + 0.24f * weightInertia)
                    val yawAuthority = spec.yawTorque / 3.8f
                    val desiredTurnRate = -steer * reverseSign * 1.48f * yawAuthority * flowAuthority * turnInertiaScale
                    body.vYaw += (desiredTurnRate - body.vYaw) * (dt * (6.5f * yawAuthority.coerceIn(0.45f, 1.4f) / (0.75f + 0.25f * weightInertia))).coerceAtMost(1f)
                }

                // Running trim pitch: Cruisers climb over hump, Hydroplanes ride flat on 3 points, Freighters stay dead-level
                val trimScale = (spec.maxTrimPitchRad / 0.145f).coerceIn(0.12f, 1.25f)
                dynamicTrimPitch = if (fwdSpeed >= 0f) {
                    val humpPitch = humpFactor * 0.19f * trimScale
                    val planePitch = body.planingFactor * (0.095f + 0.015f * min(max(cvEff - 1.5f, 0f), 3.2f)) * trimScale
                    val lowSpeedTrim = (fwdSpeed * 0.014f).coerceAtMost(0.06f) * (1f - body.planingFactor) * trimScale
                    ((humpPitch + planePitch + lowSpeedTrim) / (0.76f + 0.24f * weightInertia)).coerceIn(0f, 0.26f)
                } else {
                    (fwdSpeed * 0.022f * trimScale).coerceIn(-0.08f, 0f)
                }
                val bankScale = (spec.turnBankFactor * (0.75f + body.planingFactor * 0.25f)) / (0.75f + 0.25f * weightInertia)
                turnBankRoll = (-body.vYaw * (fwdSpeed / 6.0f).coerceIn(-0.6f, 1.45f) * bankScale).coerceIn(-0.30f, 0.30f)
            }
        }

        // 3. Drop Anchor Rode Tether (catenary pull + bow weathervaning into wind/rode)
        if (body.anchored && spec != null) {
            val bowX = body.x + sinY * spec.bowAnchorZ
            val bowZ = body.z + cosY * spec.bowAnchorZ
            val toAnchorX = body.anchorX - bowX
            val toAnchorZ = body.anchorZ - bowZ
            val horizDist = sqrt(toAnchorX * toAnchorX + toAnchorZ * toAnchorZ)
            val depthSpan = abs(avgWaterY - body.anchorY)
            val maxHorizRode = sqrt(max(0.64f, body.anchorRodeLength * body.anchorRodeLength - depthSpan * depthSpan * 0.65f))
                .coerceIn(1.1f, 5.2f)

            if (horizDist > maxHorizRode) {
                val invDist = 1f / horizDist.coerceAtLeast(0.001f)
                val dirX = toAnchorX * invDist
                val dirZ = toAnchorZ * invDist
                val stretch = horizDist - maxHorizRode
                // Smooth elastic catenary chain restoring force + damping
                val pull = (stretch * 14.5f).coerceAtMost(24f)
                body.vx += dirX * pull * dt
                body.vz += dirZ * pull * dt
                val vAway = -(body.vx * dirX + body.vz * dirZ)
                if (vAway > 0f) {
                    body.vx += dirX * vAway * (dt * 5.0f).coerceAtMost(0.85f)
                    body.vz += dirZ * vAway * (dt * 5.0f).coerceAtMost(0.85f)
                }
                // Weathervane bow smoothly toward the anchor rode direction
                val rodeYaw = atan2(dirX, dirZ)
                var yawDiff = rodeYaw - body.yaw
                while (yawDiff > Math.PI) yawDiff -= (2.0 * Math.PI).toFloat()
                while (yawDiff < -Math.PI) yawDiff += (2.0 * Math.PI).toFloat()
                body.vYaw += yawDiff * 2.4f * dt
            } else if (params.windSpeed > 1.5f) {
                // Gentle weathervaning into incoming wind while riding on slack rode
                val intoWindYaw = atan2(-windDirX, -windDirZ)
                var yawDiff = intoWindYaw - body.yaw
                while (yawDiff > Math.PI) yawDiff -= (2.0 * Math.PI).toFloat()
                while (yawDiff < -Math.PI) yawDiff += (2.0 * Math.PI).toFloat()
                body.vYaw += yawDiff * 0.55f * dt
            }
            // Extra chain drag dampens jitter while riding at anchor
            body.vx *= (1f - 1.35f * dt).coerceAtLeast(0.2f)
            body.vz *= (1f - 1.35f * dt).coerceAtLeast(0.2f)
        }

        // 4. Gentle containment ONLY for loose floating props (buoys/crates stay within 38m of the cove/origin);
        //    piloted vessels sail freely out into the endless open ocean with zero invisible outer circle wall!
        if (!isBoat) {
            val arenaCenterZ = if (params.mode == SimulationMode.COASTAL_SHORE) -4.0f else 0f
            val maxPropRadius = 38.0f
            val rX = body.x
            val rZ = body.z - arenaCenterZ
            val rDist = sqrt(rX * rX + rZ * rZ)
            if (rDist > maxPropRadius) {
                val push = ((rDist - maxPropRadius) * 0.65f).coerceAtMost(5.5f)
                body.vx -= (rX / rDist) * push * dt
                body.vz -= (rZ / rDist) * push * dt
            }
        }

        return dynamicTrimPitch to turnBankRoll
    }

    private fun smoothstep01(edge0: Float, edge1: Float, x: Float): Float {
        val t = ((x - edge0) / (edge1 - edge0)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    fun syncShadowCasters(bodies: List<BuoyantBody>, shadowCasters: FloatArray): Int {
        val count = bodies.size.coerceAtMost(BuoyancySolver.MAX_SHADOW_CASTERS)
        for (i in 0 until BuoyancySolver.MAX_SHADOW_CASTERS) {
            val idx = i * 4
            if (i < count) {
                val b = bodies[i]
                shadowCasters[idx] = b.x
                shadowCasters[idx + 1] = b.z
                shadowCasters[idx + 2] = b.radius * 1.45f
                shadowCasters[idx + 3] = 1f
            } else {
                shadowCasters[idx] = 0f
                shadowCasters[idx + 1] = 0f
                shadowCasters[idx + 2] = 0f
                shadowCasters[idx + 3] = 0f
            }
        }
        return count
    }
}
