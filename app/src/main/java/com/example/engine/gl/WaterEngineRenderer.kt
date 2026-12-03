package com.example.engine.gl

import android.opengl.GLES30
import android.opengl.GLSurfaceView
import com.example.engine.model.CameraViewMode
import com.example.engine.model.EngineTelemetry
import com.example.engine.model.PropKind
import com.example.engine.model.QualityTier
import com.example.engine.model.SimulationMode
import com.example.engine.model.SimulationParams
import com.example.engine.model.SimulationPreset
import com.example.engine.model.VesselType
import com.example.engine.physics.BoatControlInput
import com.example.engine.physics.BoatHullProfile
import java.util.concurrent.ConcurrentLinkedQueue
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

sealed interface EngineCommand {
    data class Orbit(val dxNorm: Float, val dyNorm: Float) : EngineCommand
    data class Zoom(val scale: Float) : EngineCommand
    data class Stir(val normX: Float, val normY: Float, val dxNorm: Float, val dyNorm: Float) : EngineCommand
    data class SpawnProp(val kind: PropKind) : EngineCommand
    data class SetCameraViewMode(val mode: CameraViewMode, val preserveFromChase: Boolean = false) : EngineCommand
    data object ClearProps : EngineCommand
    data object ResetScene : EngineCommand
    data object ResetCamera : EngineCommand
}

/**
 * High-FPS Native-Resolution OpenGL ES 3.0 Water & Fluid Engine Renderer.
 * Coordinates GL state, physics stepping, and modular shadow/world/water/tank/post render passes.
 */
class WaterEngineRenderer(
    private val onTelemetry: (EngineTelemetry) -> Unit
) : GLSurfaceView.Renderer {

    @Volatile
    private var latestParams: SimulationParams = SimulationParams.forPreset(SimulationPreset.TROPICAL_COVE)
    private var appliedMode: SimulationMode? = null
    private var appliedEffectiveQuality: QualityTier? = null
    private var appliedPreset: SimulationPreset? = null
    private var appliedCamView: CameraViewMode = CameraViewMode.ORBIT
    private var appliedVesselType: VesselType = VesselType.PATROL_CRUISER

    private val commands = ConcurrentLinkedQueue<EngineCommand>()

    private val state = RendererState()
    private val scenery = CoveSceneryAndWeatherRenderer(state)
    private val shadowAndTerrain = ShadowAndTerrainPasses(state)
    private val waterAndVessels = WaterAndVesselPasses(state)
    private val tankAndSpray = TankAndSprayPasses(state)
    private val postPasses = PostProcessPasses(state)

    // Real-time manual boat helm inputs streamed lock-free from Compose thumbstick
    @Volatile
    private var boatThrottle = 0f
    @Volatile
    private var boatSteer = 0f
    private var wasFollowBoat = false

    // Telemetry timing
    private var lastFrameNanos = 0L
    private var fpsAccumFrames = 0
    private var fpsAccumTime = 0f
    private var smoothedFps = 60
    private var telemetryTimer = 0f

    fun updateParams(params: SimulationParams) {
        latestParams = params
    }

    fun setBoatControl(throttle: Float, steer: Float) {
        boatThrottle = throttle.coerceIn(-1f, 1f)
        boatSteer = steer.coerceIn(-1f, 1f)
    }

    fun setSkyFlightControl(forward: Float, strafe: Float, vertical: Float, boost: Boolean) {
        state.camera.setSkyFlightInput(forward, strafe, vertical, boost)
    }

    fun enqueue(cmd: EngineCommand) {
        commands.add(cmd)
    }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        state.uniformCache.clear()
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        GLES30.glDepthFunc(GLES30.GL_LEQUAL)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        GLES30.glClearColor(0.02f, 0.07f, 0.11f, 1.0f)

        state.compileAllShaders()
        state.initAllMeshes()
        state.initInstancedPbfVbo()
        state.initInstancedSprayVbo()
        state.initSpraySheetMesh()
        state.initImpactCurtainMesh()
        state.initWeatherBuffer()
        scenery.initRainDrops()
        state.initFftTextures()
        state.initWorldFieldTextures()
        state.cloudVolTex = VolumetricSkyAssets.create3dCloudNoiseTexture()

        val initial = latestParams
        state.governor.reset(initial.qualityTier)
        state.rebuildTerrainAndWaterMeshes(state.governor.effectiveTier, initial.mode)
        state.waterSurface.ensureCoastalBaked()
        state.waterSurface.stepFftSpectrum(state.simTime, initial, 0.016f)
        state.waterSurface.stepCoastalSwash(0.016f, state.simTime, initial)
        state.reefFishFlock.update(state.simTime, state.waterSurface)
        state.uploadFftTextures(forceMicro = true)
        state.uploadCoastalSwashTextures(forceBaked = true)
        state.buoyancy.resetForMode(initial.mode, initial.boatAutopilot, initial.vesselType)
        state.pbfSolver.reset(initial.activePreset, state.governor.effectiveTier.pbfParticleCount)
        state.camera.applyViewMode(initial.cameraViewMode, initial.mode, immediate = true)

        appliedMode = initial.mode
        appliedEffectiveQuality = state.governor.effectiveTier
        appliedPreset = initial.activePreset
        appliedCamView = initial.cameraViewMode
        appliedVesselType = initial.vesselType
        lastFrameNanos = System.nanoTime()
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        state.viewportWidth = width.coerceAtLeast(1)
        state.viewportHeight = height.coerceAtLeast(1)
        GLES30.glViewport(0, 0, state.viewportWidth, state.viewportHeight)
        state.camera.setViewport(state.viewportWidth, state.viewportHeight)
        val tier = state.governor.effectiveTier
        state.targets.ensureSceneTarget(state.viewportWidth, state.viewportHeight, state.governor.fboScale)
        state.targets.ensureReflectionTarget(state.viewportWidth, state.viewportHeight, tier.reflScale, tier.reflMaxDim)
        state.targets.ensureShadowTarget(tier.shadowMapSize)
        state.targets.ensureBloomTargets(state.viewportWidth, state.viewportHeight, state.governor.fboScale)
        state.targets.ensureSsfrTargets(state.viewportWidth, state.viewportHeight, state.governor.fboScale)
    }

    override fun onDrawFrame(gl: GL10?) {
        val now = System.nanoTime()
        val rawDt = if (lastFrameNanos == 0L) 0.016f else ((now - lastFrameNanos) * 1e-9f)
        lastFrameNanos = now
        val dt = rawDt.coerceIn(0.001f, 0.050f)

        val params = latestParams
        val tierChangedByGovernor = state.governor.recordFrame(rawDt, params.autoQualityEnabled, params.qualityTier)
        if (tierChangedByGovernor) {
            val tier = state.governor.effectiveTier
            state.targets.ensureSceneTarget(state.viewportWidth, state.viewportHeight, state.governor.fboScale)
            state.targets.ensureReflectionTarget(state.viewportWidth, state.viewportHeight, tier.reflScale, tier.reflMaxDim)
            state.targets.ensureShadowTarget(tier.shadowMapSize)
            state.targets.ensureBloomTargets(state.viewportWidth, state.viewportHeight, state.governor.fboScale)
            state.targets.ensureSsfrTargets(state.viewportWidth, state.viewportHeight, state.governor.fboScale)
        }

        handleModeOrQualityChanges(params)
        processCommands(params)

        // Advance simulation physics & live JONSWAP 2D FFT spectral cascades + temporal foam
        val scaledDt = if (params.paused) 0f else dt * params.timeScale
        if (!params.paused) {
            state.simTime += scaledDt
            state.simTick++
        }
        if (params.mode == SimulationMode.PARTICLE_TANK) {
            if (!params.paused) {
                state.pbfSolver.step(scaledDt, params)
            }
            state.camera.update(dt, state.simTime, params, state.waterSurface)
        } else {
            // CPU grids are the buoyancy source of truth. Skip the upload when a paused frame did not change them.
            if (state.waterSurface.stepFftSpectrum(state.simTime, params, scaledDt)) {
                state.uploadFftTextures(forceMicro = false)
            }
            // CPU FFT heights are freshly uploaded in fftDispTex0/fftNormTex1 for buoyancy & slopes;
            // skip duplicate 14-pass GPU butterfly FBO switches each frame to save ~4ms on mobile GPUs.
            if (!params.paused) {
                val helmInput = BoatControlInput(throttle = boatThrottle, steer = boatSteer)
                val obstacles = if (params.mode == SimulationMode.COASTAL_SHORE) CovePlacements.coveRockObstacles else emptyList()
                // 1. Deterministic fixed-cadence substeps (<= 1/60s) for vessel buoyancy, wake drift & rain
                val subSteps = (scaledDt / (1f / 60f)).toInt().coerceIn(1, 4)
                val stepDt = scaledDt / subSteps
                var stepTime = state.simTime - scaledDt
                for (s in 0 until subSteps) {
                    stepTime += stepDt
                    state.buoyancy.step(stepDt, stepTime, params, state.waterSurface, helmInput, obstacles)
                    state.waterSurface.stepWakeDrift(stepDt, params)
                    scenery.stepRain(stepDt, params)
                }

                // 2. Recenter (aft-biased along vessel heading) & advance 192x192 isotropic 16-bit boat wakes BEFORE coastal SWE
                val anchorBoatNow = state.buoyancy.primaryBoat()
                val aftBias = if (anchorBoatNow != null) 24.0f else 0f
                val fieldAnchorX = if (anchorBoatNow != null) anchorBoatNow.x - kotlin.math.sin(anchorBoatNow.yaw) * aftBias else state.camera.camPos[0]
                val fieldAnchorZ = if (anchorBoatNow != null) anchorBoatNow.z - kotlin.math.cos(anchorBoatNow.yaw) * aftBias else state.camera.camPos[2]
                state.waterSurface.recenterWorldFields(fieldAnchorX, fieldAnchorZ, packNow = false)
                for (body in state.buoyancy.bodies) {
                    if (body.kind == PropKind.BOAT && !body.isAirborne) {
                        state.waterSurface.stampWake(
                            body.x,
                            body.z,
                            body.vx,
                            body.vz,
                            body.yaw,
                            scaledDt,
                            params.boatWeightScale,
                            bowSliceZ = body.bowSliceZ,
                            bowSliceIntensity = body.bowSliceIntensity,
                            vesselType = body.vesselType,
                            planingFactor = body.planingFactor,
                            yawRate = body.vYaw,
                            bowPlungeSpeed = body.bowPlungeSpeed
                        )
                    }
                }
                if (scaledDt > 0f) {
                    state.waterSurface.stepSurfaceFields(scaledDt, fieldAnchorX, fieldAnchorZ, params)
                }

                // 3. Every-frame 160x160 Coastal SWE reacts same-frame to fresh ocean swells, boat wakes & hulls
                if (params.mode == SimulationMode.COASTAL_SHORE) {
                    state.waterSurface.stepCoastalSwash(
                        dt = scaledDt.coerceAtMost(0.05f),
                        simTime = state.simTime,
                        params = params,
                        bodies = state.buoyancy.bodies
                    )
                    state.swashDtAccum = 0f
                    state.swashFrameCounter = 0
                    state.reefFishFlock.update(state.simTime, state.waterSurface)
                }

                // 4. Same-frame wave-impact splash solver reads freshly updated SWE + FFT surface (0-frame delay!)
                var splashTime = state.simTime - scaledDt
                for (s in 0 until subSteps) {
                    splashTime += stepDt
                    state.impactSplash.step(stepDt, splashTime, params, state.waterSurface, state.buoyancy)
                }

                state.waterSurface.syncRippleUniforms()
                state.waterSurface.syncWakeUniforms()
            } else {
                val anchorBoatPaused = state.buoyancy.primaryBoat()
                state.waterSurface.recenterWorldFields(
                    anchorBoatPaused?.x ?: state.camera.camPos[0],
                    anchorBoatPaused?.z ?: state.camera.camPos[2]
                )
            }

            if (params.mode == SimulationMode.COASTAL_SHORE) {
                state.uploadCoastalSwashTextures(forceBaked = false)
            }
            state.uploadWorldFieldTextures()

            // Optional Orbit Follow-Boat pivot tracking when in ORBIT mode (BOAT_CHASE drives full stern tracking directly)
            val followBoat = params.followBoatCamera &&
                params.mode != SimulationMode.PARTICLE_TANK &&
                params.cameraViewMode == CameraViewMode.ORBIT
            if (followBoat) {
                state.buoyancy.primaryBoat()?.let { boat ->
                    val spec = BoatHullProfile.specFor(boat.vesselType)
                    state.camera.setFollowTarget(boat.x, boat.y + spec.cameraFollowPivotY, boat.z)
                }
            } else if (wasFollowBoat && params.cameraViewMode == CameraViewMode.ORBIT) {
                state.camera.restoreDefaultPivot(params.mode)
            }
            wasFollowBoat = followBoat

            // Finalize current-frame camera against the finalized boat & water state
            val anchorBoat = state.buoyancy.primaryBoat()
            state.camera.update(dt, state.simTime, params, state.waterSurface, primaryBoat = anchorBoat)
        }

        val sunDir = computeSunDir(params.sunElevationDeg, params.sunAzimuthDeg)
        val stormFactor = computeStormFactor(params)

        GLES30.glDisable(GLES30.GL_SCISSOR_TEST)
        GLES30.glColorMask(true, true, true, true)

        if (params.mode == SimulationMode.PARTICLE_TANK) {
            state.hasActiveSunShadow = false
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
            GLES30.glViewport(0, 0, state.viewportWidth, state.viewportHeight)
            GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT)
            shadowAndTerrain.drawSky(sunDir, stormFactor, params, state.camera.invViewProjMatrix, state.camera.camPos)
            tankAndSpray.drawParticleTankScene(sunDir, stormFactor, params)
        } else {
            // Pass 0: Real-Time Directional Sun Shadow Map (Palms, Island Cliffs, Pier, Rocks & Vessels)
            shadowAndTerrain.drawSunShadowPass(sunDir, params)

            val useRefractionPass = state.targets.sceneReady && state.sceneCopyProg != 0 && !state.camera.isUnderwater
            val usePlanarRefl = state.targets.reflReady && !state.camera.isUnderwater
            val usePostProcess = state.governor.effectiveTier != QualityTier.LOW &&
                state.targets.mainReady && state.targets.bloomReady &&
                state.bloomExtractProg != 0 && state.bloomBlurProg != 0 && state.bloomCompositeProg != 0

            // Pass 1: Mirrored Planar Reflection FBO (Sky, Clouds, Cliffs, Swaying Palms, Pier, Rocks & Vessels)
            if (usePlanarRefl) {
                GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, state.targets.reflFbo)
                GLES30.glViewport(0, 0, state.targets.reflWidth, state.targets.reflHeight)
                GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT)
                drawBackgroundScene(
                    sunDir, stormFactor, params,
                    viewProj = state.camera.reflViewProjMatrix,
                    invViewProj = state.camera.reflInvViewProjMatrix,
                    camPos = state.camera.reflCamPos,
                    clipMode = 1,
                    cameraUnderwater = false
                )
            }

            // Pass 2: Full-Res Scene Refraction + 24-Bit Depth FBO
            if (useRefractionPass) {
                GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, state.targets.sceneFbo)
                GLES30.glViewport(0, 0, state.targets.sceneWidth, state.targets.sceneHeight)
                GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT)
                drawBackgroundScene(
                    sunDir, stormFactor, params,
                    viewProj = state.camera.viewProjMatrix,
                    invViewProj = state.camera.invViewProjMatrix,
                    camPos = state.camera.camPos,
                    clipMode = 0,
                    cameraUnderwater = false
                )
            }

            // Pass 3: Main Composite Target (scaled mainFbo across all tiers for sustained high FPS)
            val useScaledMain = state.targets.mainReady
            val pass3Fbo = if (useScaledMain) state.targets.mainFbo else 0
            val pass3W = if (useScaledMain) state.targets.mainWidth else state.viewportWidth
            val pass3H = if (useScaledMain) state.targets.mainHeight else state.viewportHeight
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, pass3Fbo)
            GLES30.glViewport(0, 0, pass3W, pass3H)
            GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT)

            if (useRefractionPass) {
                shadowAndTerrain.drawSceneCopyPass()
                waterAndVessels.drawWaterSurface(
                    sunDir, stormFactor, params,
                    hasSceneRefraction = true, hasPlanarRefl = usePlanarRefl,
                    targetWidth = pass3W, targetHeight = pass3H
                )
            } else {
                drawBackgroundScene(
                    sunDir, stormFactor, params,
                    viewProj = state.camera.viewProjMatrix,
                    invViewProj = state.camera.invViewProjMatrix,
                    camPos = state.camera.camPos,
                    clipMode = 0,
                    cameraUnderwater = state.camera.isUnderwater
                )
                waterAndVessels.drawWaterSurface(
                    sunDir, stormFactor, params,
                    hasSceneRefraction = false, hasPlanarRefl = false,
                    targetWidth = pass3W, targetHeight = pass3H
                )
            }

            // Waterline-anchored curling 3D hull spray sheets, Stage 1 ballistic impact splash curtains, silky mist/droplets & 3D bubbles
            tankAndSpray.drawHullSpraySheets(
                sunDir, stormFactor, params,
                hasDepth = useRefractionPass,
                targetWidth = pass3W, targetHeight = pass3H
            )
            tankAndSpray.drawImpactSplashCurtains(
                sunDir, stormFactor, params,
                hasDepth = useRefractionPass,
                targetWidth = pass3W, targetHeight = pass3H
            )
            tankAndSpray.drawVolumetricSprayAndBubbles(
                sunDir, stormFactor, params,
                hasDepth = useRefractionPass,
                targetWidth = pass3W, targetHeight = pass3H
            )
            waterAndVessels.drawBoatGlass(sunDir, stormFactor, params)
            tankAndSpray.drawRainStreaks(sunDir, params)
            if (params.cameraViewMode != CameraViewMode.SKY_FLY &&
                (state.camera.isUnderwater || params.cameraViewMode == CameraViewMode.WATERLINE_SPLIT || state.camera.lensWetness > 0.01f)
            ) {
                postPasses.drawUnderwaterPost(sunDir, stormFactor, params)
            }

            // Pass 4A: Quarter-Res Screen-Space Crepuscular God Rays through cloud gaps & terrain/palms
            if (usePostProcess && !state.camera.isUnderwater && params.atmosphereHaze > 0.04f &&
                state.crepuscularProg != 0 && state.crepuscularAddProg != 0 && sunDir[1] > -0.09f
            ) {
                postPasses.drawCrepuscularRaysPass(sunDir, stormFactor, params, hasDepth = useRefractionPass)
            }

            // Pass 4B: Quarter-Res Separable HDR Sun-Glitter Bloom -> Default FBO 0 (or fast blit on LOW tier)
            if (usePostProcess) {
                postPasses.drawBloomPass(sunDir, stormFactor)
            } else if (useScaledMain) {
                GLES30.glBindFramebuffer(GLES30.GL_READ_FRAMEBUFFER, state.targets.mainFbo)
                GLES30.glBindFramebuffer(GLES30.GL_DRAW_FRAMEBUFFER, 0)
                GLES30.glBlitFramebuffer(
                    0, 0, state.targets.mainWidth, state.targets.mainHeight,
                    0, 0, state.viewportWidth, state.viewportHeight,
                    GLES30.GL_COLOR_BUFFER_BIT, GLES30.GL_LINEAR
                )
                GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
                GLES30.glViewport(0, 0, state.viewportWidth, state.viewportHeight)
            }
        }

        updateTelemetry(rawDt, params)
    }

    private fun drawBackgroundScene(
        sunDir: FloatArray,
        stormFactor: Float,
        params: SimulationParams,
        viewProj: FloatArray,
        invViewProj: FloatArray,
        camPos: FloatArray,
        clipMode: Int,
        cameraUnderwater: Boolean
    ) {
        val cloudOverride = if (clipMode == 1) 0 else -1
        shadowAndTerrain.drawSky(sunDir, stormFactor, params, invViewProj, camPos, cloudStepsOverride = cloudOverride)
        // Skip seabed in planar reflection pass during Open Ocean mode (entire seabed is -14.5m below clip plane)
        if (clipMode == 0 || params.mode == SimulationMode.COASTAL_SHORE) {
            shadowAndTerrain.drawSeabed(sunDir, stormFactor, params, viewProj, camPos, clipMode, cameraUnderwater)
        }
        if (params.mode == SimulationMode.COASTAL_SHORE) {
            scenery.drawTropicalCoveScenery(sunDir, stormFactor, params, viewProj, camPos, clipMode, cameraUnderwater)
        }
        waterAndVessels.drawBuoyantProps(sunDir, stormFactor, params, viewProj, camPos, clipMode, cameraUnderwater)
    }

    private fun handleModeOrQualityChanges(params: SimulationParams) {
        val effectiveTier = state.governor.effectiveTier
        val modeChanged = appliedMode != params.mode
        val qualityChanged = appliedEffectiveQuality != effectiveTier
        val presetChanged = appliedPreset != params.activePreset
        val camViewChanged = appliedCamView != params.cameraViewMode
        val vesselChanged = appliedVesselType != params.vesselType

        if (modeChanged || (state.waterMesh == null && params.mode != SimulationMode.PARTICLE_TANK)) {
            if (params.mode != SimulationMode.PARTICLE_TANK) {
                state.rebuildTerrainAndWaterMeshes(effectiveTier, params.mode, rebuildWater = state.waterMesh == null)
            }
        }
        if (modeChanged) {
            state.camera.applyViewMode(params.cameraViewMode, params.mode, immediate = false)
            state.waterSurface.clearRipples()
            state.impactSplash.clear()
            if (params.mode == SimulationMode.PARTICLE_TANK) {
                state.pbfSolver.reset(params.activePreset, effectiveTier.pbfParticleCount)
            } else {
                state.buoyancy.resetForMode(params.mode, params.boatAutopilot, params.vesselType)
                if (params.vesselType != VesselType.PATROL_CRUISER) {
                    state.camera.frameForVessel(BoatHullProfile.specFor(params.vesselType).cameraFollowDistance)
                }
            }
        } else if (presetChanged) {
            state.impactSplash.clear()
            if (params.mode == SimulationMode.PARTICLE_TANK) {
                state.pbfSolver.reset(params.activePreset, effectiveTier.pbfParticleCount)
            } else {
                state.waterSurface.clearRipples()
                state.buoyancy.resetForMode(params.mode, params.boatAutopilot, params.vesselType)
            }
        } else if (qualityChanged && params.mode == SimulationMode.PARTICLE_TANK) {
            state.pbfSolver.reset(params.activePreset, effectiveTier.pbfParticleCount)
        } else if (vesselChanged && params.mode != SimulationMode.PARTICLE_TANK) {
            state.buoyancy.setPrimaryBoatVessel(params.vesselType, params, state.waterSurface)
            val newSpec = BoatHullProfile.specFor(params.vesselType)
            state.camera.frameForVessel(newSpec.cameraFollowDistance)
            state.camera.resetFpvLook(newSpec.captainHelm.defaultLookPitchDeg)
        }

        if (!modeChanged && camViewChanged) {
            if (params.cameraViewMode == CameraViewMode.CAPTAIN_FPV) {
                state.camera.resetFpvLook(BoatHullProfile.specFor(params.vesselType).captainHelm.defaultLookPitchDeg)
            }
            state.camera.applyViewMode(params.cameraViewMode, params.mode, immediate = false)
        }

        appliedMode = params.mode
        appliedEffectiveQuality = effectiveTier
        appliedPreset = params.activePreset
        appliedCamView = params.cameraViewMode
        appliedVesselType = params.vesselType
    }

    private fun processCommands(params: SimulationParams) {
        while (true) {
            val cmd = commands.poll() ?: break
            when (cmd) {
                is EngineCommand.Orbit -> state.camera.orbitBy(cmd.dxNorm, cmd.dyNorm, params.mode)
                is EngineCommand.Zoom -> state.camera.zoomBy(cmd.scale, params.mode)
                is EngineCommand.ResetCamera -> state.camera.applyViewMode(params.cameraViewMode, params.mode, immediate = false)
                is EngineCommand.SetCameraViewMode -> state.camera.applyViewMode(cmd.mode, params.mode, immediate = false, preserveFromChase = cmd.preserveFromChase)
                is EngineCommand.ClearProps -> state.buoyancy.clearAll()
                is EngineCommand.ResetScene -> {
                    state.waterSurface.clearRipples()
                    state.impactSplash.clear()
                    if (params.mode == SimulationMode.PARTICLE_TANK) {
                        state.pbfSolver.reset(params.activePreset, state.governor.effectiveTier.pbfParticleCount)
                    } else {
                        state.buoyancy.resetForMode(params.mode, params.boatAutopilot, params.vesselType)
                    }
                    state.camera.applyViewMode(params.cameraViewMode, params.mode, immediate = false)
                    if (params.mode != SimulationMode.PARTICLE_TANK) {
                        state.camera.frameForVessel(BoatHullProfile.specFor(params.vesselType).cameraFollowDistance)
                    }
                }
                is EngineCommand.SpawnProp -> {
                    if (params.mode != SimulationMode.PARTICLE_TANK) {
                        var sx = 0f
                        var sz = if (params.mode == SimulationMode.COASTAL_SHORE) 5.5f else 0f
                        if (params.mode == SimulationMode.COASTAL_SHORE) {
                            for (attempt in 0 until 12) {
                                val candX = (state.nextRand() - 0.5f) * 14.0f
                                val candZ = 4.2f + (state.nextRand() - 0.5f) * 9.5f
                                val sb = state.waterSurface.getSeabedHeight(candX, candZ, SimulationMode.COASTAL_SHORE)
                                val clearOfRocks = CovePlacements.coveRockObstacles.none {
                                    hypot(candX - it.x, candZ - it.z) < it.radius + 1.8f
                                }
                                if (sb <= -0.85f && clearOfRocks) {
                                    sx = candX
                                    sz = candZ
                                    break
                                }
                            }
                        } else {
                            sx = (state.nextRand() - 0.5f) * 10.5f
                            sz = (state.nextRand() - 0.5f) * 8.5f
                        }
                        state.buoyancy.spawnBody(cmd.kind, sx, sz, dropHeight = 4.6f, vesselType = params.vesselType)
                    } else {
                        state.pbfSolver.floatBallPos[0] = (state.nextRand() - 0.5f) * 2.5f
                        state.pbfSolver.floatBallPos[1] = 3.7f
                        state.pbfSolver.floatBallPos[2] = (state.nextRand() - 0.5f) * 1.6f
                        state.pbfSolver.floatBallVel[1] = -1.2f
                    }
                }
                is EngineCommand.Stir -> {
                    if (params.mode == SimulationMode.PARTICLE_TANK) {
                        val hit = state.camera.raycastToPlaneY(cmd.normX, cmd.normY, 1.35f)
                        if (hit != null) {
                            state.pbfSolver.applyStirForce(
                                hit[0], hit[1], hit[2],
                                dirX = cmd.dxNorm * 32f,
                                dirZ = cmd.dyNorm * 32f
                            )
                        }
                    } else {
                        val hit = state.camera.raycastToPlaneY(cmd.normX, cmd.normY, 0f)
                        if (hit != null) {
                            state.waterSurface.injectRipple(hit[0], hit[2], state.simTime, amplitude = 0.16f)
                            if (params.sprayEnabled) {
                                state.buoyancy.emitSplashBurst(hit[0], 0.14f, hit[2], count = 4, strength = 1.25f)
                            }
                        }
                    }
                }
            }
        }
    }

    private fun computeSunDir(elevDeg: Float, azimDeg: Float): FloatArray {
        val e = Math.toRadians(elevDeg.toDouble()).toFloat()
        val a = Math.toRadians(azimDeg.toDouble()).toFloat()
        return floatArrayOf(cos(e) * sin(a), sin(e), cos(e) * cos(a))
    }

    private fun computeStormFactor(params: SimulationParams): Float {
        val windStorm = ((params.windSpeed - 13f) / 14f).coerceIn(0f, 1f)
        val rainBoost = if (params.rainEnabled) 0.42f * params.rainIntensity else 0f
        return (windStorm * 0.72f + rainBoost).coerceIn(0f, 1f)
    }

    private fun updateTelemetry(rawDt: Float, params: SimulationParams) {
        fpsAccumFrames++
        fpsAccumTime += rawDt
        telemetryTimer += rawDt
        if (fpsAccumTime >= 0.4f) {
            val instantFps = (fpsAccumFrames / fpsAccumTime).toInt().coerceIn(1, 120)
            smoothedFps = ((smoothedFps * 0.6f) + (instantFps * 0.4f)).toInt()
            fpsAccumFrames = 0
            fpsAccumTime = 0f
        }
        if (telemetryTimer >= 0.30f) {
            telemetryTimer = 0f
            val boat = if (params.mode == SimulationMode.PARTICLE_TANK) null else state.buoyancy.primaryBoat()
            val boatSpeedKt = if (boat != null) {
                hypot(boat.vx, boat.vz) * 1.94384f
            } else {
                0f
            }
            onTelemetry(
                EngineTelemetry(
                    fps = smoothedFps,
                    activeMode = params.mode,
                    qualityTier = state.governor.effectiveTier,
                    autoQualityEnabled = params.autoQualityEnabled,
                    cameraViewMode = params.cameraViewMode,
                    isUnderwater = state.camera.isUnderwater,
                    propCount = if (params.mode == SimulationMode.PARTICLE_TANK) 2 else state.buoyancy.bodies.size,
                    particleCount = if (params.mode == SimulationMode.PARTICLE_TANK) state.pbfSolver.activeCount else 0,
                    simTick = state.simTick,
                    hasBoat = boat != null,
                    activeVessel = boat?.vesselType ?: params.vesselType,
                    boatSpeedKnots = boatSpeedKt,
                    boatAnchored = boat?.anchored == true,
                    boatGrounded = boat?.isGrounded == true,
                    boatPlaning = boat != null && boat.planingFactor >= 0.48f && !boat.isAirborne && !boat.isGrounded && !boat.anchored,
                    boatAirborne = boat?.isAirborne == true,
                    cameraAltitudeMeters = state.camera.cameraAltitudeMeters,
                    shaderError = ShaderLibrary.lastError
                )
            )
        }
    }
}
