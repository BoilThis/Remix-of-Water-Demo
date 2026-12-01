package com.example.engine.physics

import com.example.engine.model.SimulationParams
import com.example.engine.model.VesselType
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

internal class HullStationSprayEvaluator {

    private val scratchKeelWorld = FloatArray(3)
    private val scratchChineWorld = FloatArray(3)
    private val scratchOuterWorld = FloatArray(3)

    /**
     * Multi-station Wagner/Savitsky V-hull spray jet engine.
     * Samples live 2D FFT wave heights at each of the 5 lofted hull stations on both port (+X local)
     * and starboard (-X local) sides using the exact 3D hull transform, computing local immersion depth,
     * normal entry speed, spray volume flux, outward throw velocity, and bow-shoulder slicing point.
     */
    fun evaluateHullStationSpray(
        body: BuoyantBody,
        spec: VesselHullSpec,
        sinY: Float,
        cosY: Float,
        fwdSpeed: Float,
        weightScale: Float,
        safeDt: Float,
        simTime: Float,
        params: SimulationParams,
        surface: WaterSurfaceField,
        emitter: BuoyancySprayEmitter
    ) {
        val sinP = sin(body.pitch)
        val cosP = cos(body.pitch)
        val sinR = sin(body.roll)
        val cosR = cos(body.roll)
        val windRad = Math.toRadians(params.windDirectionDeg.toDouble()).toFloat()
        val windDirX = cos(windRad)
        val windDirZ = sin(windRad)
        val weightSqrt = sqrt(weightScale)
        val massFactor = (0.70f + 0.30f * weightScale) * spec.sprayFluxScale

        val stations = spec.sprayStations
        val shouldEmitMist = params.sprayEnabled && !body.isGrounded && !body.isAirborne && body.sideSprayCooldown <= 0f
        val smoothRate = (safeDt * 12f).coerceAtMost(1f)
        var maxEmitFlux = 0f
        var sliceZAccum = 0f
        var sliceWeightAccum = 0f
        var sliceEnergyMax = 0f

        for (i in stations.indices) {
            val s = stations[i]
            val bottomHeight = (s.chineY - s.keelY).coerceAtLeast(0.12f)
            // Keel centerline world height at this longitudinal station
            BoatHullProfile.localToWorld(
                0f, s.keelY, s.z,
                body.x, body.y, body.z,
                sinY, cosY, sinP, cosP, sinR, cosR,
                scratchKeelWorld
            )
            val keelWorldY = scratchKeelWorld[1]

            // Evaluate both port (+1 -> local +X, sideIdx=0) and starboard (-1 -> local -X, sideIdx=1)
            for (sideIdx in 0..1) {
                val localSideSign = if (sideIdx == 0) 1f else -1f
                val slot = i * 2 + sideIdx
                val sheetSt = body.spraySheetStations[sideIdx][i]

                BoatHullProfile.localToWorld(
                    localSideSign * s.chineHalfW, s.chineY, s.z,
                    body.x, body.y, body.z,
                    sinY, cosY, sinP, cosP, sinR, cosR,
                    scratchChineWorld
                )
                val wSample = surface.sampleWater(scratchChineWorld[0], scratchChineWorld[2], simTime, params)
                val waveRiseVel = if (body.hasPrevStationWaves) {
                    ((wSample.height - body.prevStationWaveY[slot]) / safeDt).coerceIn(-4.5f, 6.5f)
                } else {
                    0f
                }
                body.prevStationWaveY[slot] = wSample.height

                // Outward world unit vector for this hull side: R_y(yaw) * (localSideSign, 0, 0)
                val outX = cosY * localSideSign
                val outZ = -sinY * localSideSign

                // Exact waterline intersection beam along the V-hull bottom (keelY -> chineY -> deckY)
                // so the curling spray sheet anchors directly AT the water surface right against the wet hull skin
                val chineWorldY = scratchChineWorld[1]
                val waterlineHalfW = if (wSample.height < chineWorldY) {
                    val vFrac = ((wSample.height - keelWorldY) / (chineWorldY - keelWorldY).coerceAtLeast(0.08f))
                        .coerceIn(0.22f, 1.0f)
                    s.chineHalfW * vFrac
                } else {
                    val flareFrac = ((wSample.height - chineWorldY) / (s.deckY - s.chineY).coerceAtLeast(0.12f))
                        .coerceIn(0f, 1f)
                    s.chineHalfW + (s.deckHalfW - s.chineHalfW) * flareFrac
                }
                BoatHullProfile.localToWorld(
                    localSideSign * (waterlineHalfW + 0.02f), s.chineY, s.z,
                    body.x, body.y, body.z,
                    sinY, cosY, sinP, cosP, sinR, cosR,
                    scratchOuterWorld
                )
                // Always lock sheet root strictly to the live wave surface at the wet hull intersection
                sheetSt.rootX = scratchOuterWorld[0]
                sheetSt.rootY = wSample.height + 0.015f
                sheetSt.rootZ = scratchOuterWorld[2]
                sheetSt.outX = outX
                sheetSt.outZ = outZ
                sheetSt.aftX = -sinY
                sheetSt.aftZ = -cosY

                // Exact local immersion depth of the V-bottom on this side beneath the live wave surface:
                // includes roll-coupled chine drop and Wagner stagnation pile-up, without subtracting dry upper chine height
                val rollDrop = -localSideSign * s.chineHalfW * sinR
                val sideBottomY = keelWorldY - rollDrop * 0.58f
                val wagnerPileUp = 0.04f + min(max(0f, fwdSpeed), 20f) * 0.0055f
                val bottomImmersion = max(0f, (wSample.height + wagnerPileUp) - sideBottomY)
                val chineOverwash = max(0f, wSample.height - chineWorldY) * 0.65f
                val wettedRatio = ((bottomImmersion + chineOverwash) / bottomHeight).coerceIn(0f, 1.95f)

                // Normal water-entry velocity V_n = forward parting + turn lateral slip + vertical wave slam
                val fwdEntry = max(0f, fwdSpeed) * (s.entrySin * 0.56f + 0.14f + body.planingFactor * 0.16f)
                val stationLatVel = (body.vx * outX + body.vz * outZ) + (body.vYaw * s.z * localSideSign)
                val latEntry = max(0f, stationLatVel) * 0.62f
                val stationVy = body.vy + body.vPitch * s.z + body.vRoll * (localSideSign * s.chineHalfW)
                val vertSlam = max(0f, waveRiseVel - stationVy) * 0.55f
                val vn = fwdEntry + latEntry + vertSlam

                // Track forward-most actively immersed hull shoulder for surface bow-slicing waves & foam
                if (wettedRatio > 0.06f && fwdSpeed > 1.2f && s.z >= 0.0f && !body.isGrounded) {
                    val forwardBias = 0.55f + (s.z / 2.0f).coerceIn(0f, 0.9f)
                    val sliceSignal = (fwdSpeed * 0.14f) * wettedRatio * forwardBias * (0.78f + 0.22f * weightScale)
                    if (sliceSignal > 0.06f) {
                        sliceZAccum += s.z * sliceSignal
                        sliceWeightAccum += sliceSignal
                        if (sliceSignal > sliceEnergyMax) sliceEnergyMax = sliceSignal
                    }
                }

                // Respect calm slow-drift stillness: require real forward headway (~4.8+ kt) or genuine wave slam
                val hasJetSeparation = fwdSpeed > 2.45f || vertSlam > 1.35f
                val flux = if (wettedRatio > 0.06f && hasJetSeparation && vn > 0.55f && !body.isGrounded && !body.isAirborne) {
                    vn * wettedRatio * (0.45f + s.chineHalfW) * massFactor
                } else {
                    0f
                }

                if (flux > 0.30f && params.sprayEnabled) {
                    if (flux > maxEmitFlux) maxEmitFlux = flux

                    val jetSpeed = (
                        0.76f * vn * (0.54f + 0.46f * s.cotDeadrise) *
                            (1f + 0.22f * s.flareTan) * (0.84f + 0.16f * weightSqrt)
                        ).coerceIn(1.15f, 9.6f)

                    val vyJet = (
                        (0.42f + s.flareTan * 0.65f) * (0.58f + vn * 0.24f) *
                            (0.76f + min(wettedRatio, 1.35f) * 0.24f) + max(0f, waveRiseVel) * 0.24f
                        ).coerceIn(0.55f, 2.85f)

                    // Ballistic flight arc determines horizontal reach, curl height, and hull-proportional aft sweep
                    val isHydro = spec.vesselType == VesselType.RACING_HYDROPLANE
                    val hullLen = spec.halfLength * 2f
                    val maxReach = (hullLen * 0.62f * spec.sprayReachScale).coerceIn(0.55f, 5.2f)
                    val maxAft = (hullLen * 0.72f * spec.sprayAftScale).coerceIn(0.42f, 5.8f)
                    val hydroSideTrim = if (isHydro) (1f - body.planingFactor * 0.42f) else 1f

                    val flightTime = (vyJet / 4.1f).coerceIn(0.15f, if (isHydro) 0.34f else 0.62f)
                    val targetReach = (jetSpeed * flightTime * 1.05f * spec.sprayReachScale * hydroSideTrim)
                        .coerceIn(0.24f, maxReach)
                    val targetHeight = ((vyJet * vyJet) / (2f * 6.0f) * (0.92f + s.flareTan * 0.36f) * spec.sprayHeightScale)
                        .coerceIn(0.08f, if (isHydro) 0.48f else 1.38f)
                    val targetAftSweep = (max(0f, fwdSpeed) * flightTime * 0.84f * spec.sprayAftScale)
                        .coerceIn(0.20f, maxAft)
                    val targetAlpha = (((flux - 0.25f) / 1.95f) * (if (isHydro) 0.62f else 1.0f))
                        .coerceIn(0.10f, if (isHydro) 0.64f else 1.0f)

                    sheetSt.reach += (targetReach - sheetSt.reach) * smoothRate
                    sheetSt.peakHeight += (targetHeight - sheetSt.peakHeight) * smoothRate
                    sheetSt.aftSweep += (targetAftSweep - sheetSt.aftSweep) * smoothRate
                    sheetSt.alpha += (targetAlpha - sheetSt.alpha) * smoothRate
                    sheetSt.jetSpeed += (jetSpeed - sheetSt.jetSpeed) * smoothRate

                    // Layer 1: Waterline root boil & sweeping V-wing splashdown surface foam flanking the wake
                    val windDrift = params.windSpeed * 0.036f * flightTime
                    val landX = sheetSt.rootX + outX * (sheetSt.reach * 1.06f) + sheetSt.aftX * (sheetSt.aftSweep * 1.04f) + windDirX * windDrift
                    val landZ = sheetSt.rootZ + outZ * (sheetSt.reach * 1.06f) + sheetSt.aftZ * (sheetSt.aftSweep * 1.04f) + windDirZ * windDrift
                    sheetSt.splashLandX = landX
                    sheetSt.splashLandZ = landZ
                    if (sheetSt.alpha > 0.14f && !body.isGrounded && !body.isAirborne) {
                        val rootBoil = (0.20f + sheetSt.alpha * 0.34f).coerceAtMost(0.60f)
                        surface.foamField.stampFoam(
                            sheetSt.rootX + outX * 0.14f,
                            sheetSt.rootZ + outZ * 0.14f,
                            rootBoil,
                            radiusMeters = if (isHydro) 0.28f else 0.44f
                        )
                        val splashFoam = (0.22f + sheetSt.alpha * 0.44f).coerceAtMost(if (isHydro) 0.46f else 0.74f)
                        val splashRadius = (0.42f + sheetSt.reach * 0.14f).coerceIn(0.36f, if (isHydro) 0.64f else 1.18f)
                        surface.foamField.stampFoam(landX, landZ, splashFoam, radiusMeters = splashRadius)
                        if (fwdSpeed > 6.5f && spec.sprayAftScale > 0.5f) {
                            // Mid-wing splashdown bridge keeps V-wing foam continuous at 25-45+ kt planing speeds
                            val midX = sheetSt.rootX + outX * (sheetSt.reach * 0.78f) + sheetSt.aftX * (sheetSt.aftSweep * 0.70f)
                            val midZ = sheetSt.rootZ + outZ * (sheetSt.reach * 0.78f) + sheetSt.aftZ * (sheetSt.aftSweep * 0.70f)
                            surface.foamField.stampFoam(midX, midZ, splashFoam * 0.72f, radiusMeters = splashRadius * 0.86f)
                        }
                    }

                    // Layer 4: Dual airborne emission off the breaking curl -> billowing V-wing mist + crisp sunlit droplets
                    val mistFluxThresh = if (isHydro) 0.72f else 0.42f
                    if (shouldEmitMist && flux > mistFluxThresh) {
                        val mistCount = when {
                            isHydro -> if (emitter.nextRand() < 0.36f) 1 else 0
                            flux > 2.8f -> 2
                            flux > 1.05f -> if (emitter.nextRand() < 0.78f) 2 else 1
                            else -> if (emitter.nextRand() < (flux / 1.05f)) 1 else 0
                        }
                        for (k in 0 until mistCount) {
                            val p = emitter.nextSlot()
                            val uLip = 0.46f + emitter.nextRand() * 0.44f
                            val zJitter = (emitter.nextRand() - 0.5f) * (if (isHydro) 0.24f else 0.42f)
                            val lipOut = sheetSt.reach * (0.92f + uLip * 0.36f) * uLip
                            val lipAft = sheetSt.aftSweep * (uLip * uLip * 1.18f)
                            val lipArcY = sheetSt.peakHeight * (1.28f * sin(uLip * 2.55f) - 0.16f * uLip * uLip).coerceAtLeast(0.04f)

                            p.x = sheetSt.rootX + outX * lipOut + sheetSt.aftX * lipAft + sinY * zJitter
                            p.y = sheetSt.rootY + lipArcY
                            p.z = sheetSt.rootZ + outZ * lipOut + sheetSt.aftZ * lipAft + cosY * zJitter

                            val spreadScale = (if (isHydro) 0.42f else 0.68f) + emitter.nextRand() * 0.36f
                            val aftPeel = (0.45f + emitter.nextRand() * 0.65f) * (0.55f + min(fwdSpeed, 18f) * 0.05f)
                            p.vx = body.vx * (if (isHydro) 0.10f else 0.24f) + outX * (jetSpeed * 0.72f * spreadScale) - sinY * aftPeel
                            p.vy = vyJet * (0.48f + emitter.nextRand() * 0.34f)
                            p.vz = body.vz * (if (isHydro) 0.10f else 0.24f) + outZ * (jetSpeed * 0.72f * spreadScale) - cosY * aftPeel

                            p.maxLife = if (isHydro) {
                                (0.18f + emitter.nextRand() * 0.16f).coerceIn(0.18f, 0.36f)
                            } else {
                                (0.40f + jetSpeed * 0.046f + emitter.nextRand() * 0.22f).coerceIn(0.38f, 0.94f)
                            }
                            p.life = p.maxLife
                            p.size = if (isHydro) {
                                (0.12f + emitter.nextRand() * 0.08f).coerceIn(0.12f, 0.22f)
                            } else {
                                (0.20f + min(flux, 4.5f) * 0.052f + emitter.nextRand() * 0.09f).coerceIn(0.20f, 0.48f)
                            }
                            p.isBubble = false
                            p.isDroplet = false
                        }

                        // Crisp sunlit water droplet bursts shooting off the turbulent breaking crest
                        val dropletCount = when {
                            isHydro -> if (emitter.nextRand() < 0.30f) 1 else 0
                            flux > 2.4f -> 2
                            flux > 0.85f -> 1
                            else -> if (emitter.nextRand() < 0.55f) 1 else 0
                        }
                        for (k in 0 until dropletCount) {
                            val d = emitter.nextSlot()
                            val uCrest = 0.32f + emitter.nextRand() * 0.50f
                            val zJitter = (emitter.nextRand() - 0.5f) * (if (isHydro) 0.20f else 0.34f)
                            val crestOut = sheetSt.reach * uCrest * (1.02f + emitter.nextRand() * 0.24f)
                            val crestAft = sheetSt.aftSweep * (uCrest * uCrest * 1.05f)
                            val crestY = sheetSt.peakHeight * (1.12f * sin(uCrest * 2.65f)).coerceAtLeast(0.05f)

                            d.x = sheetSt.rootX + outX * crestOut + sheetSt.aftX * crestAft + sinY * zJitter
                            d.y = sheetSt.rootY + crestY
                            d.z = sheetSt.rootZ + outZ * crestOut + sheetSt.aftZ * crestAft + cosY * zJitter

                            val speedBurst = (if (isHydro) 0.52f else 0.88f) + emitter.nextRand() * 0.36f
                            val aftBurst = (0.25f + emitter.nextRand() * 0.42f) * (0.45f + min(fwdSpeed, 18f) * 0.04f)
                            d.vx = body.vx * (if (isHydro) 0.14f else 0.32f) + outX * (jetSpeed * 0.94f * speedBurst) - sinY * aftBurst
                            d.vy = vyJet * (0.58f + emitter.nextRand() * 0.42f)
                            d.vz = body.vz * (if (isHydro) 0.14f else 0.32f) + outZ * (jetSpeed * 0.94f * speedBurst) - cosY * aftBurst

                            d.maxLife = if (isHydro) {
                                (0.14f + emitter.nextRand() * 0.12f).coerceIn(0.14f, 0.28f)
                            } else {
                                (0.28f + jetSpeed * 0.032f + emitter.nextRand() * 0.14f).coerceIn(0.26f, 0.64f)
                            }
                            d.life = d.maxLife
                            d.size = if (isHydro) {
                                (0.10f + emitter.nextRand() * 0.06f).coerceIn(0.10f, 0.18f)
                            } else {
                                (0.16f + min(flux, 4.5f) * 0.026f + emitter.nextRand() * 0.07f).coerceIn(0.16f, 0.32f)
                            }
                            d.isBubble = false
                            d.isDroplet = true
                        }
                    }
                } else {
                    // Smoothly retract sheet back to zero when dry, slow, or spray disabled
                    sheetSt.alpha += (0f - sheetSt.alpha) * smoothRate
                    sheetSt.reach += (0f - sheetSt.reach) * smoothRate
                    sheetSt.peakHeight += (0f - sheetSt.peakHeight) * smoothRate
                    sheetSt.aftSweep += (0f - sheetSt.aftSweep) * smoothRate
                    sheetSt.jetSpeed *= (1f - smoothRate)
                }
            }
        }

        body.hasPrevStationWaves = true
        if (sliceWeightAccum > 0.01f) {
            body.bowSliceZ = (sliceZAccum / sliceWeightAccum).coerceIn(0.20f, spec.stations.first().z * 0.90f)
            body.bowSliceIntensity = sliceEnergyMax.coerceIn(0f, 1.45f)
        } else {
            body.bowSliceIntensity = 0f
        }

        if (shouldEmitMist && maxEmitFlux > 0.42f) {
            body.sideSprayCooldown = (0.044f - min(maxEmitFlux, 4.5f) * 0.0045f).coerceIn(0.022f, 0.048f)
        }
    }

    /**
     * Emits wide twin port-and-starboard V-hull splashdown sheets along forward-to-midship stations
     * when the boat lands back onto the water after catching air off a steep wave crest.
     */
    fun emitHullSplashdownSheets(
        body: BuoyantBody,
        sinY: Float,
        cosY: Float,
        waterY: Float,
        impactSpeed: Float,
        weightScale: Float,
        emitter: BuoyancySprayEmitter
    ) {
        val sinP = sin(body.pitch)
        val cosP = cos(body.pitch)
        val sinR = sin(body.roll)
        val cosR = cos(body.roll)
        val weightSqrt = sqrt(weightScale)
        val impactNorm = ((impactSpeed - 1.5f) / 6.5f).coerceIn(0.30f, 1.45f)
        val perStationCount = (2 + (impactNorm * 2.2f).toInt()).coerceIn(2, 5)

        val landingStations = BoatHullProfile.specFor(body.vesselType).sprayStations.subList(0, 4) // forward flare -> mid-aft
        for (s in landingStations) {
            for (sideIdx in 0..1) {
                val localSideSign = if (sideIdx == 0) 1f else -1f
                val outX = cosY * localSideSign
                val outZ = -sinY * localSideSign
                val clearanceW = max(s.chineHalfW, s.deckHalfW) + 0.18f
                BoatHullProfile.localToWorld(
                    localSideSign * clearanceW, s.chineY + 0.06f, s.z,
                    body.x, body.y, body.z,
                    sinY, cosY, sinP, cosP, sinR, cosR,
                    scratchOuterWorld
                )
                val baseThrow = (2.4f + impactSpeed * 0.72f) * (0.58f + 0.42f * s.cotDeadrise) * (0.85f + 0.15f * weightSqrt)
                for (k in 0 until perStationCount) {
                    val p = emitter.nextSlot()
                    val zOff = (emitter.nextRand() - 0.5f) * 0.55f
                    p.x = scratchOuterWorld[0] + sinY * zOff + outX * (emitter.nextRand() * 0.22f)
                    p.y = max(waterY, scratchOuterWorld[1]) + 0.14f + emitter.nextRand() * 0.10f
                    p.z = scratchOuterWorld[2] + cosY * zOff + outZ * (emitter.nextRand() * 0.22f)

                    val spread = 0.72f + emitter.nextRand() * 0.56f
                    p.vx = body.vx * 0.25f + outX * (baseThrow * spread)
                    p.vy = (1.65f + impactSpeed * 0.38f + emitter.nextRand() * 1.15f) * (0.85f + s.flareTan * 0.35f)
                    p.vz = body.vz * 0.25f + outZ * (baseThrow * spread)

                    p.maxLife = (0.48f + impactNorm * 0.24f + emitter.nextRand() * 0.22f).coerceIn(0.45f, 0.98f)
                    p.life = p.maxLife
                    p.size = (0.28f + impactNorm * 0.16f + emitter.nextRand() * 0.12f).coerceIn(0.28f, 0.56f)
                    p.isBubble = false
                    p.isDroplet = (k and 1) == 1
                }
            }
        }
    }
}
