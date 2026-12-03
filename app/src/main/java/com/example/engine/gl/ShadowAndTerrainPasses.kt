package com.example.engine.gl

import android.opengl.GLES30
import android.opengl.Matrix
import com.example.engine.model.CameraViewMode
import com.example.engine.model.PropKind
import com.example.engine.model.SimulationMode
import com.example.engine.model.SimulationParams
import com.example.engine.physics.BuoyancySolver
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin
import kotlin.math.sqrt

internal class ShadowAndTerrainPasses(
    private val state: RendererState
) {

    private val shadowRocksY: FloatArray by lazy {
        FloatArray(CovePlacements.coveRocks.size) { i ->
            val r = CovePlacements.coveRocks[i]
            state.waterSurface.getSeabedHeight(r.x, r.z, SimulationMode.COASTAL_SHORE)
        }
    }

    private val shadowPalmsY: FloatArray by lazy {
        FloatArray(CovePlacements.covePalms.size) { i ->
            val p = CovePlacements.covePalms[i]
            state.waterSurface.getSeabedHeight(p.x, p.z, SimulationMode.COASTAL_SHORE)
        }
    }

    /**
     * Pass 0: Real-time directional sun shadow depth map covering the tropical island cliffs,
     * wind-swaying coconut palms, weathered timber pier, headland boulders, and buoyant vessels.
     * Uses texel-snapped orthographic light-space framing to prevent shadow-edge swimming.
     */
    fun drawSunShadowPass(sunDir: FloatArray, params: SimulationParams) {
        if (!state.targets.shadowReady || state.shadowProg == 0 || sunDir[1] <= 0.06f) {
            state.hasActiveSunShadow = false
            return
        }

        // Clamp shadow ray elevation gently near sunset so depth precision remains crisp
        val clampedY = sunDir[1].coerceAtLeast(0.24f)
        val dirLen = sqrt(sunDir[0] * sunDir[0] + clampedY * clampedY + sunDir[2] * sunDir[2]).coerceAtLeast(1e-4f)
        val sx = sunDir[0] / dirLen
        val sy = clampedY / dirLen
        val sz = sunDir[2] / dirLen

        val anchorBoat = state.buoyancy.primaryBoat()
        val isSkyFly = params.cameraViewMode == CameraViewMode.SKY_FLY
        // Adaptive camera-forward frustum boosts texel density at low altitude (down to ~2.1-4.3 cm/texel on close-up sand)
        val halfExtent = computeShadowHalfExtent(isSkyFly, state.camera.camPos[1])
        val cullRadius = halfExtent + 16f
        val centerX: Float
        val centerZ: Float
        if (isSkyFly) {
            val lookY = state.camera.skyLookForward[1]
            val tGround = if (lookY < -0.10f) (-state.camera.camPos[1] / lookY).coerceIn(3.5f, 52f) else 18f
            centerX = (state.camera.camPos[0] + state.camera.skyLookForward[0] * tGround).coerceIn(-68f, 68f)
            centerZ = (state.camera.camPos[2] + state.camera.skyLookForward[2] * tGround).coerceIn(-64f, 44f)
        } else if (params.mode == SimulationMode.COASTAL_SHORE) {
            centerX = if (anchorBoat != null) (anchorBoat.x * 0.50f) else 0f
            centerZ = if (anchorBoat != null) (-8.5f + (anchorBoat.z + 4f) * 0.38f) else -8.5f
        } else {
            centerX = anchorBoat?.x ?: state.camera.camPos[0]
            centerZ = anchorBoat?.z ?: state.camera.camPos[2]
        }

        // Light view matrix anchored at origin with texel-snapped orthographic bounds
        val upX = if (abs(sy) > 0.96f) 0f else 0f
        val upY = if (abs(sy) > 0.96f) 0f else 1f
        val upZ = if (abs(sy) > 0.96f) 1f else 0f
        Matrix.setLookAtM(state.lightViewMatrix, 0, sx * 90f, sy * 90f, sz * 90f, 0f, 0f, 0f, upX, upY, upZ)

        state.lightCenterVec[0] = centerX
        state.lightCenterVec[1] = 0f
        state.lightCenterVec[2] = centerZ
        state.lightCenterVec[3] = 1f
        Matrix.multiplyMV(state.lightCenterVec, 0, state.lightViewMatrix, 0, state.lightCenterVec, 0)

        val texelWorld = (halfExtent * 2f) / state.targets.shadowSize.coerceAtLeast(256)
        val snapX = floor(state.lightCenterVec[0] / texelWorld) * texelWorld
        val snapY = floor(state.lightCenterVec[1] / texelWorld) * texelWorld
        Matrix.orthoM(
            state.lightProjMatrix, 0,
            snapX - halfExtent, snapX + halfExtent,
            snapY - halfExtent, snapY + halfExtent,
            10f, 220f
        )
        Matrix.multiplyMM(state.lightViewProjMatrix, 0, state.lightProjMatrix, 0, state.lightViewMatrix, 0)

        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, state.targets.shadowFbo)
        GLES30.glViewport(0, 0, state.targets.shadowSize, state.targets.shadowSize)
        GLES30.glColorMask(false, false, false, false)
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        GLES30.glDepthMask(true)
        GLES30.glEnable(GLES30.GL_POLYGON_OFFSET_FILL)
        GLES30.glPolygonOffset(2.1f, 4.0f)
        GLES30.glClear(GLES30.GL_DEPTH_BUFFER_BIT)

        // 1. Static & rigid shadow casters (Island seabed/cliffs, pier, headland rocks, boats & buoys)
        val shadowProg = state.shadowProg
        GLES30.glUseProgram(shadowProg)
        GLES30.glUniformMatrix4fv(state.uLoc(shadowProg, "uLightViewProj"), 1, false, state.lightViewProjMatrix, 0)
        val locModel = state.uLoc(shadowProg, "uModel")

        if (params.mode == SimulationMode.COASTAL_SHORE) {
            state.seabedMesh?.let { bed ->
                Matrix.setIdentityM(state.modelMatrix, 0)
                GLES30.glUniformMatrix4fv(locModel, 1, false, state.modelMatrix, 0)
                GLES30.glBindVertexArray(bed.vao)
                GLES30.glDrawElements(GLES30.GL_TRIANGLES, bed.indexCount, GLES30.GL_UNSIGNED_INT, 0)
            }
            state.pierMeshes?.let { pier ->
                Matrix.setIdentityM(state.modelMatrix, 0)
                GLES30.glUniformMatrix4fv(locModel, 1, false, state.modelMatrix, 0)
                GLES30.glBindVertexArray(pier.deckMesh.vao)
                GLES30.glDrawElements(GLES30.GL_TRIANGLES, pier.deckMesh.indexCount, GLES30.GL_UNSIGNED_INT, 0)
                GLES30.glBindVertexArray(pier.pilingMesh.vao)
                GLES30.glDrawElements(GLES30.GL_TRIANGLES, pier.pilingMesh.indexCount, GLES30.GL_UNSIGNED_INT, 0)
            }
            state.coastalRockMesh?.let { rock ->
                GLES30.glBindVertexArray(rock.vao)
                for (i in CovePlacements.coveRocks.indices) {
                    val r = CovePlacements.coveRocks[i]
                    if (abs(r.x - centerX) > cullRadius || abs(r.z - centerZ) > cullRadius) continue
                    val gy = shadowRocksY[i]
                    Matrix.setIdentityM(state.modelMatrix, 0)
                    Matrix.translateM(state.modelMatrix, 0, r.x, gy + r.sy * 0.22f, r.z)
                    Matrix.rotateM(state.modelMatrix, 0, r.yawDeg, 0f, 1f, 0f)
                    Matrix.scaleM(state.modelMatrix, 0, r.sx, r.sy, r.sz)
                    GLES30.glUniformMatrix4fv(locModel, 1, false, state.modelMatrix, 0)
                    GLES30.glDrawElements(GLES30.GL_TRIANGLES, rock.indexCount, GLES30.GL_UNSIGNED_INT, 0)
                }
            }
        }

        // Floating boats, buoys & crates cast crisp sun shadows onto the water and seabed caustics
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
                    GLES30.glBindVertexArray(mesh.vao)
                    GLES30.glDrawElements(GLES30.GL_TRIANGLES, mesh.indexCount, GLES30.GL_UNSIGNED_INT, 0)
                }
                PropKind.CRATE -> {
                    val mesh = state.cubeMesh ?: continue
                    Matrix.scaleM(state.tempMatrix, 0, state.modelMatrix, 0, 1.15f, 0.95f, 1.15f)
                    GLES30.glUniformMatrix4fv(locModel, 1, false, state.tempMatrix, 0)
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
                        locColor = -1,
                        locAccent = -1,
                        locPattern = -1
                    )
                }
            }
        }

        // 2. Wind-swaying coconut palm trunks & canopies casting animated dappled shadows onto beach & water
        if (params.mode == SimulationMode.COASTAL_SHORE && state.shadowFoliageProg != 0 && state.palmTrunkMeshes[0] != null) {
            val shadowFoliageProg = state.shadowFoliageProg
            val windRad = Math.toRadians(params.windDirectionDeg.toDouble()).toFloat()
            GLES30.glUseProgram(shadowFoliageProg)
            GLES30.glUniformMatrix4fv(state.uLoc(shadowFoliageProg, "uLightViewProj"), 1, false, state.lightViewProjMatrix, 0)
            GLES30.glUniform1f(state.uLoc(shadowFoliageProg, "uTime"), state.simTime)
            GLES30.glUniform2f(state.uLoc(shadowFoliageProg, "uWindDir"), cos(windRad), sin(windRad))
            GLES30.glUniform1f(state.uLoc(shadowFoliageProg, "uWindSpeed"), params.windSpeed)
            val locFModel = state.uLoc(shadowFoliageProg, "uModel")
            val locFPhase = state.uLoc(shadowFoliageProg, "uPhaseOffset")
            val locFSwayH = state.uLoc(shadowFoliageProg, "uSwayRefHeight")
            for (i in CovePlacements.covePalms.indices) {
                val palm = CovePlacements.covePalms[i]
                if (abs(palm.x - centerX) > cullRadius || abs(palm.z - centerZ) > cullRadius) continue
                val groundY = shadowPalmsY[i]
                if (groundY < 0.30f) continue
                val trunk = state.palmTrunkMeshes[palm.variant.coerceIn(0, 2)] ?: continue
                val fronds = state.palmFrondMeshes[palm.variant.coerceIn(0, 2)] ?: continue
                val swayH = when (palm.variant) {
                    1 -> 5.2f
                    2 -> 3.0f
                    else -> 4.1f
                }
                Matrix.setIdentityM(state.modelMatrix, 0)
                Matrix.translateM(state.modelMatrix, 0, palm.x, groundY - 0.16f, palm.z)
                Matrix.rotateM(state.modelMatrix, 0, palm.yawDeg, 0f, 1f, 0f)
                Matrix.scaleM(state.modelMatrix, 0, palm.scale, palm.scale, palm.scale)
                GLES30.glUniformMatrix4fv(locFModel, 1, false, state.modelMatrix, 0)
                GLES30.glUniform1f(locFPhase, palm.phase)
                GLES30.glUniform1f(locFSwayH, swayH)
                GLES30.glBindVertexArray(trunk.vao)
                GLES30.glDrawElements(GLES30.GL_TRIANGLES, trunk.indexCount, GLES30.GL_UNSIGNED_INT, 0)
                GLES30.glBindVertexArray(fronds.vao)
                GLES30.glDrawElements(GLES30.GL_TRIANGLES, fronds.indexCount, GLES30.GL_UNSIGNED_INT, 0)
            }
        }

        GLES30.glBindVertexArray(0)
        GLES30.glDisable(GLES30.GL_POLYGON_OFFSET_FILL)
        GLES30.glColorMask(true, true, true, true)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        state.hasActiveSunShadow = true
    }

    fun drawSky(
        sunDir: FloatArray,
        stormFactor: Float,
        params: SimulationParams,
        invViewProj: FloatArray,
        camPos: FloatArray,
        cloudStepsOverride: Int = -1
    ) {
        val quad = state.quadMesh ?: return
        val skyProg = state.skyProg
        GLES30.glDepthMask(false)
        GLES30.glUseProgram(skyProg)
        GLES30.glUniformMatrix4fv(state.uLoc(skyProg, "uInvViewProj"), 1, false, invViewProj, 0)
        GLES30.glUniform3fv(state.uLoc(skyProg, "uCamPos"), 1, camPos, 0)
        GLES30.glUniform3fv(state.uLoc(skyProg, "uSunDir"), 1, sunDir, 0)
        GLES30.glUniform1f(state.uLoc(skyProg, "uTime"), state.simTime)
        GLES30.glUniform1f(state.uLoc(skyProg, "uStormFactor"), stormFactor)
        val steps = if (cloudStepsOverride >= 0) cloudStepsOverride else state.governor.effectiveTier.cloudSteps
        GLES30.glUniform1i(state.uLoc(skyProg, "uCloudSteps"), steps)
        state.bindCloudAtmosphereUniforms(
            program = skyProg,
            params = params,
            cloudTexUnit = 0,
            includeShadowToggle = false,
            includeWind = true,
            includeCoverage = true
        )

        GLES30.glBindVertexArray(quad.vao)
        GLES30.glDrawElements(GLES30.GL_TRIANGLES, quad.indexCount, GLES30.GL_UNSIGNED_INT, 0)
        GLES30.glBindVertexArray(0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, 0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glDepthMask(true)
    }

    fun drawSceneCopyPass() {
        val quad = state.quadMesh ?: return
        val sceneCopyProg = state.sceneCopyProg
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        GLES30.glDepthFunc(GLES30.GL_ALWAYS)
        GLES30.glDepthMask(true)

        GLES30.glUseProgram(sceneCopyProg)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, state.targets.sceneColorTex)
        GLES30.glUniform1i(state.uLoc(sceneCopyProg, "uSceneColorTex"), 0)

        GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, state.targets.sceneDepthTex)
        GLES30.glUniform1i(state.uLoc(sceneCopyProg, "uSceneDepthTex"), 1)

        GLES30.glBindVertexArray(quad.vao)
        GLES30.glDrawElements(GLES30.GL_TRIANGLES, quad.indexCount, GLES30.GL_UNSIGNED_INT, 0)
        GLES30.glBindVertexArray(0)

        GLES30.glDepthFunc(GLES30.GL_LEQUAL)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
    }

    fun drawSeabed(
        sunDir: FloatArray,
        stormFactor: Float,
        params: SimulationParams,
        viewProj: FloatArray,
        camPos: FloatArray,
        clipMode: Int,
        cameraUnderwater: Boolean
    ) {
        val mesh = state.seabedMesh ?: return
        val seabedProg = state.seabedProg
        GLES30.glUseProgram(seabedProg)
        GLES30.glUniformMatrix4fv(state.uLoc(seabedProg, "uViewProj"), 1, false, viewProj, 0)
        GLES30.glUniform3fv(state.uLoc(seabedProg, "uCamPos"), 1, camPos, 0)
        GLES30.glUniform3fv(state.uLoc(seabedProg, "uSunDir"), 1, sunDir, 0)
        GLES30.glUniform1f(state.uLoc(seabedProg, "uTime"), state.simTime)
        GLES30.glUniform1f(state.uLoc(seabedProg, "uStormFactor"), stormFactor)
        GLES30.glUniform1f(state.uLoc(seabedProg, "uCausticIntensity"), params.causticIntensity)
        GLES30.glUniform1f(state.uLoc(seabedProg, "uWaterClarity"), params.waterClarity)
        GLES30.glUniform1i(state.uLoc(seabedProg, "uClipMode"), clipMode)
        GLES30.glUniform1i(state.uLoc(seabedProg, "uCameraUnderwater"), if (cameraUnderwater) 1 else 0)
        GLES30.glUniform4fv(state.uLoc(seabedProg, "uShadowCasters"), BuoyancySolver.MAX_SHADOW_CASTERS, state.buoyancy.shadowCasters, 0)
        GLES30.glUniform1i(state.uLoc(seabedProg, "uShadowCount"), state.buoyancy.shadowCasterCount)

        // Bind live FFT swell normal map & displacement height map for caustics + wave-synced wet sand
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, state.fftNormTex0)
        GLES30.glUniform1i(state.uLoc(seabedProg, "uNormTex0"), 0)
        GLES30.glUniform1f(state.uLoc(seabedProg, "uTileL0"), state.waterSurface.fftSpectrum.tileL0)
        GLES30.glUniform1f(state.uLoc(seabedProg, "uWaveHeight"), params.waveHeight)

        state.bindCloudAtmosphereUniforms(
            program = seabedProg,
            params = params,
            cloudTexUnit = 1,
            includeShadowToggle = true,
            includeWind = true,
            includeCoverage = true
        )

        GLES30.glActiveTexture(GLES30.GL_TEXTURE2)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, state.fftDispTex0)
        GLES30.glUniform1i(state.uLoc(seabedProg, "uDispTex0"), 2)

        // Second FFT cascade for dual-scale refractive Voronoi seabed caustics
        GLES30.glActiveTexture(GLES30.GL_TEXTURE3)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, state.fftNormTex1)
        GLES30.glUniform1i(state.uLoc(seabedProg, "uNormTex1"), 3)
        GLES30.glUniform1f(state.uLoc(seabedProg, "uTileL1"), state.waterSurface.fftSpectrum.tileL1)

        // Directional sun shadow map (unit 4)
        state.bindSunShadowUniforms(seabedProg, shadowTexUnit = 4)

        // Dynamic swash & drying wet-sand hysteresis texture (unit 5) + baked coastal SDF (unit 7)
        val hasCoastalSwash = params.mode == SimulationMode.COASTAL_SHORE && state.coastalTex != 0 && state.swashTex != 0
        GLES30.glUniform1i(state.uLoc(seabedProg, "uHasCoastalSwash"), if (hasCoastalSwash) 1 else 0)
        if (hasCoastalSwash) {
            GLES30.glActiveTexture(GLES30.GL_TEXTURE5)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, state.swashTex)
            GLES30.glUniform1i(state.uLoc(seabedProg, "uSwashTex"), 5)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE7)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, state.coastalTex)
            GLES30.glUniform1i(state.uLoc(seabedProg, "uCoastalTex"), 7)
        }
        val hasBathy = params.mode == SimulationMode.COASTAL_SHORE && state.bathyTex != 0
        GLES30.glUniform1i(state.uLoc(seabedProg, "uHasBathyTex"), if (hasBathy) 1 else 0)
        if (hasBathy) {
            GLES30.glActiveTexture(GLES30.GL_TEXTURE6)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, state.bathyTex)
            GLES30.glUniform1i(state.uLoc(seabedProg, "uBathyTex"), 6)
        }

        GLES30.glBindVertexArray(mesh.vao)
        GLES30.glDrawElements(GLES30.GL_TRIANGLES, mesh.indexCount, GLES30.GL_UNSIGNED_INT, 0)
        GLES30.glBindVertexArray(0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, 0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
    }

    companion object {
        /**
         * Adaptive orthographic shadow frustum half-extent: tightens smoothly to 22m at low
         * Sky Fly altitudes (<= 2m) for ~2.1–4.3 cm/texel close-up beach shadows, expanding
         * smoothly to 38m at 12m altitude and 58m at high aerial viewpoints.
         */
        internal fun computeShadowHalfExtent(isSkyFly: Boolean, camY: Float): Float {
            if (!isSkyFly) return 38f
            return if (camY <= 12f) {
                val t = ((camY - 2f) / 10f).coerceIn(0f, 1f)
                val smooth = t * t * (3f - 2f * t)
                22f + 16f * smooth
            } else {
                (38f + (camY - 12f).coerceIn(0f, 36f) * 0.55f).coerceIn(38f, 58f)
            }
        }
    }
}
