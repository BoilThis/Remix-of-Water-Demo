package com.example.engine.gl

import android.opengl.GLES30
import android.opengl.Matrix
import com.example.engine.model.CameraViewMode
import com.example.engine.model.PropKind
import com.example.engine.model.QualityTier
import com.example.engine.model.SimulationMode
import com.example.engine.model.SimulationParams
import com.example.engine.model.WaterColorMode
import com.example.engine.physics.BoatHullProfile
import com.example.engine.physics.DispersiveWakeField
import com.example.engine.physics.WaterSurfaceField
import kotlin.math.cos
import kotlin.math.sin

internal class WaterAndVesselPasses(private val state: RendererState) {

    fun drawWaterSurface(
        sunDir: FloatArray,
        stormFactor: Float,
        params: SimulationParams,
        hasSceneRefraction: Boolean,
        hasPlanarRefl: Boolean,
        targetWidth: Int = state.viewportWidth,
        targetHeight: Int = state.viewportHeight
    ) {
        val mesh = state.waterMesh ?: return
        val waterProg = state.waterProg
        val windRad = Math.toRadians(params.windDirectionDeg.toDouble()).toFloat()
        val modeInt = if (params.mode == SimulationMode.COASTAL_SHORE) 1 else 0

        GLES30.glUseProgram(waterProg)
        GLES30.glUniformMatrix4fv(state.uLoc(waterProg, "uViewProj"), 1, false, state.camera.viewProjMatrix, 0)
        GLES30.glUniformMatrix4fv(state.uLoc(waterProg, "uReflViewProj"), 1, false, state.camera.reflViewProjMatrix, 0)
        GLES30.glUniform1f(state.uLoc(waterProg, "uTime"), state.simTime)
        GLES30.glUniform1i(state.uLoc(waterProg, "uMode"), modeInt)
        GLES30.glUniform3f(
            state.uLoc(waterProg, "uTileLengths"),
            state.waterSurface.fftSpectrum.tileL0,
            state.waterSurface.fftSpectrum.tileL1,
            state.waterSurface.fftSpectrum.tileL2
        )
        GLES30.glUniform2f(state.uLoc(waterProg, "uCamXZ"), state.camera.camPos[0], state.camera.camPos[2])
        GLES30.glUniform4f(
            state.uLoc(waterProg, "uClipParams"),
            state.clipBaseSpacing,
            state.clipHalfSegs,
            state.clipMaxRing,
            state.clipMorphEnd
        )
        GLES30.glUniform1f(state.uLoc(waterProg, "uClipMorphStart"), state.clipMorphStart)
        GLES30.glUniform2f(
            state.uLoc(waterProg, "uFarFade"),
            minOf(state.clipOuter * 0.22f, 155f),
            minOf(state.clipOuter * 0.98f, 480f)
        )

        // Unit 0: Real-time 128x128 SWE velocity, overtop sheet & bore map (fragment shader stays <= 16 units!)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, if (state.swashFlowTex != 0) state.swashFlowTex else state.fftNormTex0)
        GLES30.glUniform1i(state.uLoc(waterProg, "uSwashFlowTex"), 0)

        // Vertex-only Cascade 0 FFT displacement texture on unit 16 (keeps WATER_FRAG at exactly 16 samplers)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE16)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, state.fftDispTex0)
        GLES30.glUniform1i(state.uLoc(waterProg, "uDispTex0"), 16)

        GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, state.fftNormTex0)
        GLES30.glUniform1i(state.uLoc(waterProg, "uNormTex0"), 1)

        GLES30.glActiveTexture(GLES30.GL_TEXTURE2)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, state.fftNormTex1)
        GLES30.glUniform1i(state.uLoc(waterProg, "uNormTex1"), 2)

        GLES30.glActiveTexture(GLES30.GL_TEXTURE3)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, state.fftMicroTexA)
        GLES30.glUniform1i(state.uLoc(waterProg, "uMicroTexA"), 3)

        GLES30.glActiveTexture(GLES30.GL_TEXTURE4)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, state.fftMicroTexB)
        GLES30.glUniform1i(state.uLoc(waterProg, "uMicroTexB"), 4)

        // Bind Water Pro v4.5 Screen-Space Refraction Color, 24-Bit Depth & Planar Reflection textures
        GLES30.glUniform1i(state.uLoc(waterProg, "uHasSceneRefraction"), if (hasSceneRefraction) 1 else 0)
        GLES30.glUniform1i(state.uLoc(waterProg, "uHasPlanarRefl"), if (hasPlanarRefl) 1 else 0)
        GLES30.glUniform2f(state.uLoc(waterProg, "uInvViewport"), 1f / targetWidth.coerceAtLeast(1), 1f / targetHeight.coerceAtLeast(1))
        GLES30.glUniform2f(state.uLoc(waterProg, "uNearFar"), state.camera.nearPlane, state.camera.farPlane)
        if (hasSceneRefraction) {
            GLES30.glActiveTexture(GLES30.GL_TEXTURE5)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, state.targets.sceneColorTex)
            GLES30.glUniform1i(state.uLoc(waterProg, "uSceneColorTex"), 5)

            GLES30.glActiveTexture(GLES30.GL_TEXTURE6)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, state.targets.sceneDepthTex)
            GLES30.glUniform1i(state.uLoc(waterProg, "uSceneDepthTex"), 6)
        }
        if (hasPlanarRefl) {
            GLES30.glActiveTexture(GLES30.GL_TEXTURE7)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, state.targets.reflColorTex)
            GLES30.glUniform1i(state.uLoc(waterProg, "uReflTex"), 7)
        }

        val foam = state.waterSurface.foamField
        val wake = state.waterSurface.wakeField
        GLES30.glActiveTexture(GLES30.GL_TEXTURE8)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, state.foamTex)
        GLES30.glUniform1i(state.uLoc(waterProg, "uFoamTex"), 8)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE9)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, state.wakeTex)
        GLES30.glUniform1i(state.uLoc(waterProg, "uWakeTex"), 9)
        val hasBathy = modeInt == 1 && state.bathyTex != 0
        GLES30.glUniform1i(state.uLoc(waterProg, "uHasBathyTex"), if (hasBathy) 1 else 0)
        if (hasBathy) {
            GLES30.glActiveTexture(GLES30.GL_TEXTURE10)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, state.bathyTex)
            GLES30.glUniform1i(state.uLoc(waterProg, "uBathyTex"), 10)
        }
        GLES30.glUniform1i(state.uLoc(waterProg, "uUseWorldFields"), if (state.foamTex != 0) 1 else 0)
        GLES30.glUniform2f(state.uLoc(waterProg, "uFoamOrigin"), foam.originX, foam.originZ)
        GLES30.glUniform2f(state.uLoc(waterProg, "uWakeOrigin"), wake.originX, wake.originZ)
        GLES30.glUniform1f(state.uLoc(waterProg, "uFoamWorldSize"), foam.worldSize)
        GLES30.glUniform1f(state.uLoc(waterProg, "uWakeWorldSize"), wake.worldSize)
        GLES30.glUniform1f(state.uLoc(waterProg, "uWakeInvRes"), 1f / wake.resolution)
        GLES30.glUniform1f(state.uLoc(waterProg, "uWakeEncodeScale"), DispersiveWakeField.ENCODE_SCALE)

        // Live active vessel hull-cavity & wave-parting uniforms (carves hull footprint, parts swells, keeps interior dry)
        val activeBoat = state.buoyancy.primaryBoat()
        if (activeBoat != null && !activeBoat.isAirborne) {
            val spec = BoatHullProfile.specFor(activeBoat.vesselType)
            val fwdSpeed = activeBoat.vx * sin(activeBoat.yaw) + activeBoat.vz * cos(activeBoat.yaw)
            GLES30.glUniform1i(state.uLoc(waterProg, "uHasHullCavity"), 1)
            GLES30.glUniform4f(state.uLoc(waterProg, "uHullPosYaw"), activeBoat.x, activeBoat.y, activeBoat.z, activeBoat.yaw)
            GLES30.glUniform4f(state.uLoc(waterProg, "uHullDims"), spec.halfLength, spec.halfWidth, spec.draftDepth, spec.sternZ)
            GLES30.glUniform4f(state.uLoc(waterProg, "uHullKinematics"), fwdSpeed, activeBoat.planingFactor, activeBoat.roll, activeBoat.pitch)
        } else {
            GLES30.glUniform1i(state.uLoc(waterProg, "uHasHullCavity"), 0)
        }
        val jerlov = params.colorMode == WaterColorMode.JERLOV
        GLES30.glUniform1i(state.uLoc(waterProg, "uColorMode"), if (jerlov) 1 else 0)
        GLES30.glUniform3f(
            state.uLoc(waterProg, "uJerlovAbsorb"),
            params.jerlov.absorbR,
            params.jerlov.absorbG,
            params.jerlov.absorbB
        )
        val ssrSteps = when {
            !params.ssrEnabled -> 0
            !hasSceneRefraction -> 0
            state.camera.isUnderwater -> 0
            state.governor.effectiveTier == QualityTier.LOW -> 0
            state.governor.effectiveTier == QualityTier.MEDIUM -> 6
            else -> 10
        }
        GLES30.glUniform1i(state.uLoc(waterProg, "uSsrSteps"), ssrSteps)

        GLES30.glUniform1i(state.uLoc(waterProg, "uHasActiveRipples"), if (state.waterSurface.hasActiveRipples) 1 else 0)
        GLES30.glUniform4fv(state.uLoc(waterProg, "uRipples"), WaterSurfaceField.MAX_RIPPLES, state.waterSurface.rippleUniforms, 0)
        GLES30.glUniform4fv(state.uLoc(waterProg, "uWakePoints"), WaterSurfaceField.MAX_WAKE_NODES, state.waterSurface.wakePointUniforms, 0)
        GLES30.glUniform4fv(state.uLoc(waterProg, "uWakeDirs"), WaterSurfaceField.MAX_WAKE_NODES, state.waterSurface.wakeDirUniforms, 0)
        GLES30.glUniform4fv(state.uLoc(waterProg, "uWakeBounds"), 1, state.waterSurface.wakeBounds, 0)

        GLES30.glUniform3fv(state.uLoc(waterProg, "uCamPos"), 1, state.camera.camPos, 0)
        GLES30.glUniform3fv(state.uLoc(waterProg, "uSunDir"), 1, sunDir, 0)
        GLES30.glUniform1f(state.uLoc(waterProg, "uStormFactor"), stormFactor)
        GLES30.glUniform1f(state.uLoc(waterProg, "uCloudCoverage"), params.cloudCoverage)
        GLES30.glUniform1f(state.uLoc(waterProg, "uFresnelStrength"), params.fresnelStrength)
        GLES30.glUniform1f(state.uLoc(waterProg, "uFoamThreshold"), params.foamThreshold)
        GLES30.glUniform1f(state.uLoc(waterProg, "uSubsurfaceIntensity"), params.subsurfaceIntensity)
        GLES30.glUniform1f(state.uLoc(waterProg, "uCausticIntensity"), params.causticIntensity)
        GLES30.glUniform1f(state.uLoc(waterProg, "uWaterClarity"), params.waterClarity)
        GLES30.glUniform1f(state.uLoc(waterProg, "uSurfaceDetail"), params.surfaceDetail)
        GLES30.glUniform2f(state.uLoc(waterProg, "uWindDir"), cos(windRad), sin(windRad))
        GLES30.glUniform1f(state.uLoc(waterProg, "uWindSpeed"), params.windSpeed)
        GLES30.glUniform1f(state.uLoc(waterProg, "uWaveHeight"), params.waveHeight)
        GLES30.glUniform1f(state.uLoc(waterProg, "uRainIntensity"), if (params.rainEnabled) params.rainIntensity else 0f)

        state.bindCloudAtmosphereUniforms(
            program = waterProg,
            params = params,
            cloudTexUnit = 11,
            includeShadowToggle = true,
            includeWind = false,
            includeCoverage = false
        )

        // Directional sun shadow map (unit 12)
        state.bindSunShadowUniforms(waterProg, shadowTexUnit = 12)

        // Hybrid Baked Coastal SDF/Refraction (unit 13) + Real-Time Dynamic Swash (unit 14)
        val hasCoastalSwash = params.mode == SimulationMode.COASTAL_SHORE && state.coastalTex != 0 && state.swashTex != 0
        GLES30.glUniform1i(state.uLoc(waterProg, "uHasCoastalSwash"), if (hasCoastalSwash) 1 else 0)
        if (hasCoastalSwash) {
            GLES30.glActiveTexture(GLES30.GL_TEXTURE13)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, state.coastalTex)
            GLES30.glUniform1i(state.uLoc(waterProg, "uCoastalTex"), 13)

            GLES30.glActiveTexture(GLES30.GL_TEXTURE14)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, state.swashTex)
            GLES30.glUniform1i(state.uLoc(waterProg, "uSwashTex"), 14)
        }

        // 4th Macro Deep-Ocean Swell Cascade (unit 15) eliminates horizon tiling in Sky Fly / wide views
        GLES30.glActiveTexture(GLES30.GL_TEXTURE15)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, state.fftMacroDispTex)
        GLES30.glUniform1i(state.uLoc(waterProg, "uMacroDispTex"), 15)
        GLES30.glUniform1f(state.uLoc(waterProg, "uTileMacro"), state.waterSurface.fftSpectrum.tileLMacro)

        val cullWaterBackfaces = !state.camera.isUnderwater && params.cameraViewMode != CameraViewMode.WATERLINE_SPLIT
        if (cullWaterBackfaces) {
            GLES30.glEnable(GLES30.GL_CULL_FACE)
            GLES30.glCullFace(GLES30.GL_BACK)
        }
        GLES30.glBindVertexArray(mesh.vao)
        GLES30.glDrawElements(GLES30.GL_TRIANGLES, mesh.indexCount, GLES30.GL_UNSIGNED_INT, 0)
        GLES30.glBindVertexArray(0)
        if (cullWaterBackfaces) {
            GLES30.glDisable(GLES30.GL_CULL_FACE)
        }
        GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, 0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
    }

    fun drawBuoyantProps(
        sunDir: FloatArray,
        stormFactor: Float,
        params: SimulationParams,
        viewProj: FloatArray,
        camPos: FloatArray,
        clipMode: Int,
        cameraUnderwater: Boolean
    ) {
        val solidProg = state.solidProg
        GLES30.glUseProgram(solidProg)
        GLES30.glUniformMatrix4fv(state.uLoc(solidProg, "uViewProj"), 1, false, viewProj, 0)
        GLES30.glUniform3fv(state.uLoc(solidProg, "uCamPos"), 1, camPos, 0)
        GLES30.glUniform3fv(state.uLoc(solidProg, "uSunDir"), 1, sunDir, 0)
        GLES30.glUniform1f(state.uLoc(solidProg, "uTime"), state.simTime)
        GLES30.glUniform1f(state.uLoc(solidProg, "uStormFactor"), stormFactor)
        GLES30.glUniform1i(state.uLoc(solidProg, "uClipMode"), clipMode)
        GLES30.glUniform1i(state.uLoc(solidProg, "uCameraUnderwater"), if (cameraUnderwater) 1 else 0)
        GLES30.glUniform1f(state.uLoc(solidProg, "uCausticIntensity"), params.causticIntensity)
        GLES30.glUniform1f(state.uLoc(solidProg, "uWaterClarity"), params.waterClarity)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, state.fftNormTex0)
        GLES30.glUniform1i(state.uLoc(solidProg, "uNormTex0"), 0)
        GLES30.glUniform1f(state.uLoc(solidProg, "uTileL0"), state.waterSurface.fftSpectrum.tileL0)
        state.bindCloudAtmosphereUniforms(
            program = solidProg,
            params = params,
            cloudTexUnit = 1,
            includeShadowToggle = true,
            includeWind = true,
            includeCoverage = true
        )
        state.bindSunShadowUniforms(solidProg, shadowTexUnit = 2)
        state.bindSolidWetnessTextures(solidProg, params)

        val locModel = state.uLoc(solidProg, "uModel")
        val locColor = state.uLoc(solidProg, "uColor")
        val locAccent = state.uLoc(solidProg, "uAccentColor")
        val locPattern = state.uLoc(solidProg, "uPatternType")

        for (body in state.buoyancy.bodies) {
            Matrix.setIdentityM(state.modelMatrix, 0)
            Matrix.translateM(state.modelMatrix, 0, body.x, body.y, body.z)
            Matrix.rotateM(state.modelMatrix, 0, Math.toDegrees(body.yaw.toDouble()).toFloat(), 0f, 1f, 0f)
            Matrix.rotateM(state.modelMatrix, 0, Math.toDegrees(-body.pitch.toDouble()).toFloat(), 1f, 0f, 0f)
            Matrix.rotateM(state.modelMatrix, 0, Math.toDegrees(body.roll.toDouble()).toFloat(), 0f, 0f, 1f)

            when (body.kind) {
                PropKind.BUOY -> {
                    val mesh = state.buoyMesh ?: continue
                    GLES30.glUniformMatrix4fv(locModel, 1, false, state.modelMatrix, 0)
                    GLES30.glUniform4f(locColor, 0.94f, 0.28f, 0.18f, 1f)
                    GLES30.glUniform3f(locAccent, 0.96f, 0.97f, 0.98f)
                    GLES30.glUniform1i(locPattern, 1)
                    GLES30.glBindVertexArray(mesh.vao)
                    GLES30.glDrawElements(GLES30.GL_TRIANGLES, mesh.indexCount, GLES30.GL_UNSIGNED_INT, 0)

                    val beacon = state.sphereMesh ?: continue
                    Matrix.translateM(state.tempMatrix, 0, state.modelMatrix, 0, 0f, 1.12f, 0f)
                    Matrix.scaleM(state.tempMatrix, 0, 0.16f, 0.16f, 0.16f)
                    GLES30.glUniformMatrix4fv(locModel, 1, false, state.tempMatrix, 0)
                    val pulse = 0.72f + 0.28f * sin(state.simTime * 4.5f + body.id)
                    GLES30.glUniform4f(locColor, 1.0f * pulse, 0.76f * pulse, 0.15f, 1f)
                    GLES30.glUniform1i(locPattern, 7)
                    GLES30.glBindVertexArray(beacon.vao)
                    GLES30.glDrawElements(GLES30.GL_TRIANGLES, beacon.indexCount, GLES30.GL_UNSIGNED_INT, 0)
                }

                PropKind.CRATE -> {
                    val mesh = state.cubeMesh ?: continue
                    Matrix.scaleM(state.tempMatrix, 0, state.modelMatrix, 0, 1.15f, 0.95f, 1.15f)
                    GLES30.glUniformMatrix4fv(locModel, 1, false, state.tempMatrix, 0)
                    GLES30.glUniform4f(locColor, 0.68f, 0.48f, 0.27f, 1f)
                    GLES30.glUniform3f(locAccent, 0.42f, 0.28f, 0.14f)
                    GLES30.glUniform1i(locPattern, 2)
                    GLES30.glBindVertexArray(mesh.vao)
                    GLES30.glDrawElements(GLES30.GL_TRIANGLES, mesh.indexCount, GLES30.GL_UNSIGNED_INT, 0)
                }

                PropKind.BOAT -> {
                    val vMeshes = state.vesselMeshes ?: continue
                    val cyl = state.cylinderMesh ?: continue
                    val sphere = state.sphereMesh ?: continue
                    VesselRenderer.drawBoatOpaque(
                        body = body,
                        meshes = vMeshes,
                        sphereMesh = sphere,
                        cylinderMesh = cyl,
                        modelMatrix = state.modelMatrix,
                        tempMatrix = state.tempMatrix,
                        locModel = locModel,
                        locColor = locColor,
                        locAccent = locAccent,
                        locPattern = locPattern
                    )
                }
            }
        }
        GLES30.glBindVertexArray(0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, 0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
    }

    fun drawBoatGlass(
        sunDir: FloatArray,
        stormFactor: Float,
        params: SimulationParams
    ) {
        val vMeshes = state.vesselMeshes ?: return
        val solidProg = state.solidProg
        if (solidProg == 0) return
        var hasBoat = false
        for (body in state.buoyancy.bodies) {
            if (body.kind == PropKind.BOAT) {
                hasBoat = true
                break
            }
        }
        if (!hasBoat) return

        GLES30.glDepthMask(false)
        GLES30.glUseProgram(solidProg)
        GLES30.glUniformMatrix4fv(state.uLoc(solidProg, "uViewProj"), 1, false, state.camera.viewProjMatrix, 0)
        GLES30.glUniform3fv(state.uLoc(solidProg, "uCamPos"), 1, state.camera.camPos, 0)
        GLES30.glUniform3fv(state.uLoc(solidProg, "uSunDir"), 1, sunDir, 0)
        GLES30.glUniform1f(state.uLoc(solidProg, "uTime"), state.simTime)
        GLES30.glUniform1f(state.uLoc(solidProg, "uStormFactor"), stormFactor)
        GLES30.glUniform1i(state.uLoc(solidProg, "uClipMode"), 0)
        GLES30.glUniform1i(state.uLoc(solidProg, "uCameraUnderwater"), if (state.camera.isUnderwater) 1 else 0)
        GLES30.glUniform1f(state.uLoc(solidProg, "uCausticIntensity"), params.causticIntensity)
        GLES30.glUniform1f(state.uLoc(solidProg, "uWaterClarity"), params.waterClarity)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, state.fftNormTex0)
        GLES30.glUniform1i(state.uLoc(solidProg, "uNormTex0"), 0)
        GLES30.glUniform1f(state.uLoc(solidProg, "uTileL0"), state.waterSurface.fftSpectrum.tileL0)
        state.bindCloudAtmosphereUniforms(
            program = solidProg,
            params = params,
            cloudTexUnit = 1,
            includeShadowToggle = true,
            includeWind = true,
            includeCoverage = true
        )
        state.bindSunShadowUniforms(solidProg, shadowTexUnit = 2)
        state.bindSolidWetnessTextures(solidProg, params)

        val locModel = state.uLoc(solidProg, "uModel")
        val locColor = state.uLoc(solidProg, "uColor")
        val locAccent = state.uLoc(solidProg, "uAccentColor")
        val locPattern = state.uLoc(solidProg, "uPatternType")

        for (body in state.buoyancy.bodies) {
            if (body.kind != PropKind.BOAT) continue
            Matrix.setIdentityM(state.modelMatrix, 0)
            Matrix.translateM(state.modelMatrix, 0, body.x, body.y, body.z)
            Matrix.rotateM(state.modelMatrix, 0, Math.toDegrees(body.yaw.toDouble()).toFloat(), 0f, 1f, 0f)
            Matrix.rotateM(state.modelMatrix, 0, Math.toDegrees(-body.pitch.toDouble()).toFloat(), 1f, 0f, 0f)
            Matrix.rotateM(state.modelMatrix, 0, Math.toDegrees(body.roll.toDouble()).toFloat(), 0f, 0f, 1f)

            VesselRenderer.drawBoatGlass(
                body = body,
                meshes = vMeshes,
                modelMatrix = state.modelMatrix,
                locModel = locModel,
                locColor = locColor,
                locAccent = locAccent,
                locPattern = locPattern
            )
        }
        GLES30.glBindVertexArray(0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, 0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glDepthMask(true)
    }
}
