package com.example.engine.gl

import android.opengl.GLES30
import android.opengl.Matrix
import com.example.engine.model.CloudType
import com.example.engine.model.PropKind
import com.example.engine.model.SimulationParams
import com.example.engine.physics.BuoyancySolver
import com.example.engine.physics.PbfFluidSolver
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

internal class TankAndSprayPasses(private val state: RendererState) {

    fun drawParticleTankScene(sunDir: FloatArray, stormFactor: Float, params: SimulationParams) {
        val cube = state.cubeMesh ?: return
        val sphere = state.sphereMesh ?: return
        val wire = state.tankWireMesh ?: return
        val solidProg = state.solidProg

        GLES30.glUseProgram(solidProg)
        GLES30.glUniformMatrix4fv(state.uLoc(solidProg, "uViewProj"), 1, false, state.camera.viewProjMatrix, 0)
        GLES30.glUniform3fv(state.uLoc(solidProg, "uCamPos"), 1, state.camera.camPos, 0)
        GLES30.glUniform3fv(state.uLoc(solidProg, "uSunDir"), 1, sunDir, 0)
        GLES30.glUniform1f(state.uLoc(solidProg, "uTime"), state.simTime)
        GLES30.glUniform1f(state.uLoc(solidProg, "uStormFactor"), stormFactor)
        GLES30.glUniform1i(state.uLoc(solidProg, "uClipMode"), 0)
        GLES30.glUniform1i(state.uLoc(solidProg, "uCameraUnderwater"), 0)
        GLES30.glUniform1f(state.uLoc(solidProg, "uCausticIntensity"), 0f)
        GLES30.glUniform1f(state.uLoc(solidProg, "uWaterClarity"), 1f)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, state.fftNormTex0)
        GLES30.glUniform1i(state.uLoc(solidProg, "uNormTex0"), 0)
        GLES30.glUniform1f(state.uLoc(solidProg, "uTileL0"), state.waterSurface.fftSpectrum.tileL0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, state.cloudVolTex)
        GLES30.glUniform1i(state.uLoc(solidProg, "uCloudVolTex"), 1)
        GLES30.glUniform1i(state.uLoc(solidProg, "uCloudType"), CloudType.CLEAR.shaderId)
        GLES30.glUniform1f(state.uLoc(solidProg, "uCloudCoverage"), 0f)
        GLES30.glUniform1f(state.uLoc(solidProg, "uCloudAltitude"), params.cloudAltitude)
        GLES30.glUniform1f(state.uLoc(solidProg, "uAtmosphereHaze"), params.atmosphereHaze)
        GLES30.glUniform1i(state.uLoc(solidProg, "uCloudShadowsEnabled"), 0)
        GLES30.glUniform2f(state.uLoc(solidProg, "uWindDir"), 1f, 0f)
        GLES30.glUniform1f(state.uLoc(solidProg, "uWindSpeed"), 0f)
        GLES30.glUniform1i(state.uLoc(solidProg, "uHasShadowMap"), 0)
        state.bindSolidWetnessTextures(solidProg, params)

        val locModel = state.uLoc(solidProg, "uModel")
        val locColor = state.uLoc(solidProg, "uColor")
        val locAccent = state.uLoc(solidProg, "uAccentColor")
        val locPattern = state.uLoc(solidProg, "uPatternType")

        // 1. Tank caustic floor plinth
        Matrix.setIdentityM(state.modelMatrix, 0)
        Matrix.translateM(state.modelMatrix, 0, 0f, -0.14f, 0f)
        Matrix.scaleM(state.modelMatrix, 0, PbfFluidSolver.HALF_X * 2f + 0.35f, 0.28f, PbfFluidSolver.HALF_Z * 2f + 0.35f)
        GLES30.glUniformMatrix4fv(locModel, 1, false, state.modelMatrix, 0)
        GLES30.glUniform4f(locColor, 0.08f, 0.17f, 0.24f, 1f)
        GLES30.glUniform3f(locAccent, 0.2f, 0.5f, 0.6f)
        GLES30.glUniform1i(locPattern, 4)
        GLES30.glBindVertexArray(cube.vao)
        GLES30.glDrawElements(GLES30.GL_TRIANGLES, cube.indexCount, GLES30.GL_UNSIGNED_INT, 0)

        // 2. Oscillating wave-maker paddle
        Matrix.setIdentityM(state.modelMatrix, 0)
        Matrix.translateM(state.modelMatrix, 0, state.pbfSolver.paddleX - 0.08f, PbfFluidSolver.TANK_HEIGHT * 0.48f, 0f)
        Matrix.scaleM(state.modelMatrix, 0, 0.16f, PbfFluidSolver.TANK_HEIGHT * 0.94f, PbfFluidSolver.HALF_Z * 1.94f)
        GLES30.glUniformMatrix4fv(locModel, 1, false, state.modelMatrix, 0)
        GLES30.glUniform4f(locColor, 0.18f, 0.36f, 0.48f, 0.88f)
        GLES30.glUniform1i(locPattern, 0)
        GLES30.glDrawElements(GLES30.GL_TRIANGLES, cube.indexCount, GLES30.GL_UNSIGNED_INT, 0)

        // 3. Two buoyant spheres inside the fluid tank
        for (b in 0 until 2) {
            val base = b * 3
            Matrix.setIdentityM(state.modelMatrix, 0)
            Matrix.translateM(
                state.modelMatrix, 0,
                state.pbfSolver.floatBallPos[base],
                state.pbfSolver.floatBallPos[base + 1],
                state.pbfSolver.floatBallPos[base + 2]
            )
            val r = state.pbfSolver.floatBallRadius
            Matrix.scaleM(state.modelMatrix, 0, r, r, r)
            GLES30.glUniformMatrix4fv(locModel, 1, false, state.modelMatrix, 0)
            if (b == 0) {
                GLES30.glUniform4f(locColor, 0.96f, 0.62f, 0.14f, 1f)
                GLES30.glUniform3f(locAccent, 0.98f, 0.98f, 0.98f)
            } else {
                GLES30.glUniform4f(locColor, 0.94f, 0.32f, 0.34f, 1f)
                GLES30.glUniform3f(locAccent, 0.98f, 0.98f, 0.98f)
            }
            GLES30.glUniform1i(locPattern, 1)
            GLES30.glBindVertexArray(sphere.vao)
            GLES30.glDrawElements(GLES30.GL_TRIANGLES, sphere.indexCount, GLES30.GL_UNSIGNED_INT, 0)
        }

        // 4. Upload active PBF fluid particle instances
        val count = state.pbfSolver.activeCount
        state.pbfInstanceBuffer.clear()
        state.pbfInstanceBuffer.put(state.pbfSolver.instanceData, 0, count * 4)
        state.pbfInstanceBuffer.position(0)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, state.pbfInstanceVbo)
        GLES30.glBufferSubData(GLES30.GL_ARRAY_BUFFER, 0, count * 4 * 4, state.pbfInstanceBuffer)

        // 5. Render Fluid: Smooth Screen-Space Liquid Surface (SSFR) OR Raw Particle Spheres
        val useSsfr = params.tankLiquidSurface && state.targets.ssfrReady &&
            state.ssfrDepthProg != 0 && state.ssfrBlurProg != 0 && state.ssfrCompositeProg != 0

        if (useSsfr) {
            drawSsfrLiquidSurface(count, sunDir, stormFactor)
        } else {
            val pbfProg = state.pbfProg
            GLES30.glUseProgram(pbfProg)
            GLES30.glUniformMatrix4fv(state.uLoc(pbfProg, "uViewProj"), 1, false, state.camera.viewProjMatrix, 0)
            GLES30.glUniform3fv(state.uLoc(pbfProg, "uCamPos"), 1, state.camera.camPos, 0)
            GLES30.glUniform3fv(state.uLoc(pbfProg, "uSunDir"), 1, sunDir, 0)
            GLES30.glUniform1f(state.uLoc(pbfProg, "uParticleRadius"), 0.165f)
            GLES30.glBindVertexArray(sphere.vao)
            GLES30.glDrawElementsInstanced(GLES30.GL_TRIANGLES, sphere.indexCount, GLES30.GL_UNSIGNED_INT, 0, count)
        }

        // 6. Tank glass wireframe & translucent glass enclosure
        GLES30.glUseProgram(solidProg)
        GLES30.glUniformMatrix4fv(state.uLoc(solidProg, "uViewProj"), 1, false, state.camera.viewProjMatrix, 0)
        GLES30.glDepthMask(false)
        Matrix.setIdentityM(state.modelMatrix, 0)
        GLES30.glUniformMatrix4fv(locModel, 1, false, state.modelMatrix, 0)
        GLES30.glUniform4f(locColor, 0.38f, 0.78f, 0.98f, 0.52f)
        GLES30.glUniform1i(locPattern, 0)
        GLES30.glLineWidth(2.5f)
        GLES30.glBindVertexArray(wire.vao)
        GLES30.glDrawElements(GLES30.GL_LINES, wire.indexCount, GLES30.GL_UNSIGNED_INT, 0)

        Matrix.setIdentityM(state.modelMatrix, 0)
        Matrix.translateM(state.modelMatrix, 0, 0f, PbfFluidSolver.TANK_HEIGHT * 0.5f, 0f)
        Matrix.scaleM(state.modelMatrix, 0, PbfFluidSolver.HALF_X * 2f, PbfFluidSolver.TANK_HEIGHT, PbfFluidSolver.HALF_Z * 2f)
        GLES30.glUniformMatrix4fv(locModel, 1, false, state.modelMatrix, 0)
        GLES30.glUniform4f(locColor, 0.42f, 0.80f, 0.96f, 0.09f)
        GLES30.glBindVertexArray(cube.vao)
        GLES30.glDrawElements(GLES30.GL_TRIANGLES, cube.indexCount, GLES30.GL_UNSIGNED_INT, 0)
        GLES30.glDepthMask(true)
        GLES30.glBindVertexArray(0)
    }

    private fun drawSsfrLiquidSurface(count: Int, sunDir: FloatArray, stormFactor: Float) {
        val bill = state.ssfrBillboardMesh ?: return
        val quad = state.quadMesh ?: return
        val targets = state.targets
        val ssfrDepthProg = state.ssfrDepthProg
        val ssfrBlurProg = state.ssfrBlurProg
        val ssfrCompositeProg = state.ssfrCompositeProg

        // Step A: Instanced sphere-impostor packed 16-bit depth + thickness + foam
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, targets.ssfrRawFbo)
        GLES30.glViewport(0, 0, targets.ssfrWidth, targets.ssfrHeight)
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        GLES30.glDepthMask(true)
        GLES30.glClearColor(1f, 1f, 0f, 0f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT)

        GLES30.glUseProgram(ssfrDepthProg)
        GLES30.glUniformMatrix4fv(state.uLoc(ssfrDepthProg, "uView"), 1, false, state.camera.viewMatrix, 0)
        GLES30.glUniformMatrix4fv(state.uLoc(ssfrDepthProg, "uProj"), 1, false, state.camera.projMatrix, 0)
        GLES30.glUniform1f(state.uLoc(ssfrDepthProg, "uParticleRadius"), 0.195f)
        GLES30.glBindVertexArray(bill.vao)
        GLES30.glDrawElementsInstanced(GLES30.GL_TRIANGLES, bill.indexCount, GLES30.GL_UNSIGNED_INT, 0, count)

        // Step B: Narrow-Range Separable Bilateral Depth Smoothing (Horizontal -> Vertical)
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glUseProgram(ssfrBlurProg)
        GLES30.glUniform1i(state.uLoc(ssfrBlurProg, "uBlurRadius"), state.governor.ssfrBlurRadius)
        GLES30.glBindVertexArray(quad.vao)

        // Horizontal pass
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, targets.ssfrBlurHFbo)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, targets.ssfrRawTex)
        GLES30.glUniform1i(state.uLoc(ssfrBlurProg, "uDepthTex"), 0)
        GLES30.glUniform2f(state.uLoc(ssfrBlurProg, "uTexelStep"), 1f / targets.ssfrWidth, 0f)
        GLES30.glDrawElements(GLES30.GL_TRIANGLES, quad.indexCount, GLES30.GL_UNSIGNED_INT, 0)

        // Vertical pass
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, targets.ssfrBlurVFbo)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, targets.ssfrBlurHTex)
        GLES30.glUniform2f(state.uLoc(ssfrBlurProg, "uTexelStep"), 0f, 1f / targets.ssfrHeight)
        GLES30.glDrawElements(GLES30.GL_TRIANGLES, quad.indexCount, GLES30.GL_UNSIGNED_INT, 0)

        // Step C: Composite Glossy Normal-Reconstructed Liquid Surface onto Screen
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glViewport(0, 0, state.viewportWidth, state.viewportHeight)
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glClearColor(0.02f, 0.07f, 0.11f, 1.0f)

        Matrix.invertM(state.invProjMatrix, 0, state.camera.projMatrix, 0)
        Matrix.invertM(state.invViewMatrix, 0, state.camera.viewMatrix, 0)

        GLES30.glUseProgram(ssfrCompositeProg)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, targets.ssfrBlurVTex)
        GLES30.glUniform1i(state.uLoc(ssfrCompositeProg, "uSmoothedTex"), 0)
        GLES30.glUniform2f(state.uLoc(ssfrCompositeProg, "uTexelSize"), 1f / targets.ssfrWidth, 1f / targets.ssfrHeight)
        GLES30.glUniformMatrix4fv(state.uLoc(ssfrCompositeProg, "uProj"), 1, false, state.camera.projMatrix, 0)
        GLES30.glUniformMatrix4fv(state.uLoc(ssfrCompositeProg, "uInvProj"), 1, false, state.invProjMatrix, 0)
        GLES30.glUniformMatrix4fv(state.uLoc(ssfrCompositeProg, "uInvView"), 1, false, state.invViewMatrix, 0)
        GLES30.glUniform3fv(state.uLoc(ssfrCompositeProg, "uCamPos"), 1, state.camera.camPos, 0)
        GLES30.glUniform3fv(state.uLoc(ssfrCompositeProg, "uSunDir"), 1, sunDir, 0)
        GLES30.glUniform1f(state.uLoc(ssfrCompositeProg, "uStormFactor"), stormFactor)

        GLES30.glDrawElements(GLES30.GL_TRIANGLES, quad.indexCount, GLES30.GL_UNSIGNED_INT, 0)
        GLES30.glBindVertexArray(0)
    }

    fun drawHullSpraySheets(
        sunDir: FloatArray,
        stormFactor: Float,
        params: SimulationParams,
        hasDepth: Boolean = false,
        targetWidth: Int = state.viewportWidth,
        targetHeight: Int = state.viewportHeight
    ) {
        if (!params.sprayEnabled || state.camera.isUnderwater || state.spraySheetProg == 0 || state.spraySheetVao == 0) return

        val windRad = Math.toRadians(params.windDirectionDeg.toDouble()).toFloat()
        val windShearScale = params.windSpeed * 0.042f
        val windShearX = cos(windRad) * windShearScale
        val windShearZ = sin(windRad) * windShearScale

        var boundProgram = false
        for (body in state.buoyancy.bodies) {
            if (body.kind != PropKind.BOAT) continue

            // Skip boats whose spray sheets have fully retracted (at rest, anchored, grounded, or airborne)
            var maxAlpha = 0f
            for (s in 0 until 2) {
                val stations = body.spraySheetStations[s]
                for (i in stations.indices) {
                    if (stations[i].alpha > maxAlpha) maxAlpha = stations[i].alpha
                }
            }
            if (maxAlpha <= 0.015f) continue

            var ptr = 0
            // Layer 0 = Dense inner liquid curling water wall; Layer 1 = Taller, wider, wind-sheared frothy breaking crest
            for (layer in 0 until state.sheetLayers) {
                val layerId = layer.toFloat()
                val reachMult = if (layer == 0) 0.94f else 1.24f
                val heightMult = if (layer == 0) 0.92f else 1.38f
                val sweepMult = if (layer == 0) 0.94f else 1.22f
                val rootLift = if (layer == 0) 0f else 0.032f
                val rootOutFrac = if (layer == 0) 0f else 0.08f
                val archFreq = if (layer == 0) 2.72f else 2.48f
                val curlDrop = if (layer == 0) 0.30f else 0.22f
                val windWeight = if (layer == 0) 0.32f else 1.0f

                for (side in 0 until 2) {
                    val stations = body.spraySheetStations[side]
                    val lastIdx = stations.lastIndex
                    for (r in 0 until state.sheetRows) {
                        val v = r.toFloat() / (state.sheetRows - 1).toFloat()
                        val fIdx = v * lastIdx
                        val i0 = fIdx.toInt().coerceIn(0, lastIdx)
                        val i1 = (i0 + 1).coerceIn(0, lastIdx)
                        val frac = fIdx - i0
                        val s0 = stations[i0]
                        val s1 = stations[i1]

                        val rootX = s0.rootX + (s1.rootX - s0.rootX) * frac
                        val rootY = s0.rootY + (s1.rootY - s0.rootY) * frac
                        val rootZ = s0.rootZ + (s1.rootZ - s0.rootZ) * frac
                        val outX = s0.outX + (s1.outX - s0.outX) * frac
                        val outZ = s0.outZ + (s1.outZ - s0.outZ) * frac
                        val aftX = s0.aftX + (s1.aftX - s0.aftX) * frac
                        val aftZ = s0.aftZ + (s1.aftZ - s0.aftZ) * frac
                        val reach = (s0.reach + (s1.reach - s0.reach) * frac) * reachMult
                        val peakH = (s0.peakHeight + (s1.peakHeight - s0.peakHeight) * frac) * heightMult
                        val aftSweep = (s0.aftSweep + (s1.aftSweep - s0.aftSweep) * frac) * sweepMult
                        val alpha = s0.alpha + (s1.alpha - s0.alpha) * frac
                        val jetSpeed = s0.jetSpeed + (s1.jetSpeed - s0.jetSpeed) * frac

                        // Organic wave-crest undulation breaks up straight geometric ribbon edges
                        val phaseA = v * (11.5f + layer * 3.0f) - state.simTime * (6.2f + layer * 1.4f) + side * 2.4f + layer * 1.9f
                        val phaseB = v * 19.0f - state.simTime * 9.4f + side * 1.1f
                        val reachRipple = 1.0f + (0.14f + layer * 0.08f) * sin(phaseA) + 0.06f * cos(phaseB)
                        val heightRipple = 1.0f + (0.12f + layer * 0.10f) * cos(phaseA * 0.85f + 0.7f)

                        for (c in 0 until state.sheetCols) {
                            val u = c.toFloat() / (state.sheetCols - 1).toFloat()
                            val edgeMod = 1.0f + (reachRipple - 1.0f) * u
                            val hMod = 1.0f + (heightRipple - 1.0f) * u
                            val outDist = (rootOutFrac + u * (1.0f - rootOutFrac)) * reach * edgeMod
                            val aftDist = u.pow(1.26f) * aftSweep * (0.94f + 0.10f * v)
                            val windU2 = u * u * windWeight
                            // Curling parabolic water arch: arcY == 0 strictly at u == 0 on inner layer (waterline root)
                            val arcY = rootLift * (1f - u * 0.5f) + peakH * hMod * (sin(u * archFreq) - curlDrop * u * u)
                            val curlSlope = (cos(u * archFreq) - 0.35f * u).coerceIn(-1f, 1f)

                            state.spraySheetVertData[ptr++] = rootX + outX * outDist + aftX * aftDist + windShearX * windU2
                            state.spraySheetVertData[ptr++] = rootY + arcY
                            state.spraySheetVertData[ptr++] = rootZ + outZ * outDist + aftZ * aftDist + windShearZ * windU2
                            state.spraySheetVertData[ptr++] = u
                            state.spraySheetVertData[ptr++] = v
                            state.spraySheetVertData[ptr++] = alpha
                            state.spraySheetVertData[ptr++] = jetSpeed
                            state.spraySheetVertData[ptr++] = layerId
                            state.spraySheetVertData[ptr++] = curlSlope
                        }
                    }
                }
            }

            if (!boundProgram) {
                val spraySheetProg = state.spraySheetProg
                GLES30.glDepthMask(false)
                GLES30.glUseProgram(spraySheetProg)
                GLES30.glUniformMatrix4fv(state.uLoc(spraySheetProg, "uViewProj"), 1, false, state.camera.viewProjMatrix, 0)
                GLES30.glUniform3fv(state.uLoc(spraySheetProg, "uCamPos"), 1, state.camera.camPos, 0)
                GLES30.glUniform3fv(state.uLoc(spraySheetProg, "uSunDir"), 1, sunDir, 0)
                GLES30.glUniform1f(state.uLoc(spraySheetProg, "uStormFactor"), stormFactor)
                GLES30.glUniform1f(state.uLoc(spraySheetProg, "uTime"), state.simTime)
                GLES30.glUniform1i(state.uLoc(spraySheetProg, "uHasDepth"), if (hasDepth) 1 else 0)
                GLES30.glUniform2f(state.uLoc(spraySheetProg, "uInvViewport"), 1f / targetWidth.coerceAtLeast(1), 1f / targetHeight.coerceAtLeast(1))
                GLES30.glUniform2f(state.uLoc(spraySheetProg, "uNearFar"), state.camera.nearPlane, state.camera.farPlane)
                if (hasDepth) {
                    GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
                    GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, state.targets.sceneDepthTex)
                    GLES30.glUniform1i(state.uLoc(spraySheetProg, "uSceneDepthTex"), 0)
                }
                GLES30.glBindVertexArray(state.spraySheetVao)
                boundProgram = true
            }

            state.spraySheetVertBuffer.clear()
            state.spraySheetVertBuffer.put(state.spraySheetVertData, 0, ptr)
            state.spraySheetVertBuffer.position(0)
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, state.spraySheetVbo)
            GLES30.glBufferSubData(GLES30.GL_ARRAY_BUFFER, 0, ptr * 4, state.spraySheetVertBuffer)
            GLES30.glDrawElements(GLES30.GL_TRIANGLES, state.spraySheetIndexCount, GLES30.GL_UNSIGNED_SHORT, 0)
        }

        if (boundProgram) {
            GLES30.glBindVertexArray(0)
            GLES30.glDepthMask(true)
        }
    }

    /**
     * Renders all active Stage 1 pooled 3D ballistic impact splash curtains (boulders, pier pilings,
     * shore breakers, and boat hull wave slaps) in a single batched draw call.
     */
    fun drawImpactSplashCurtains(
        sunDir: FloatArray,
        stormFactor: Float,
        params: SimulationParams,
        hasDepth: Boolean = false,
        targetWidth: Int = state.viewportWidth,
        targetHeight: Int = state.viewportHeight
    ) {
        if (!params.sprayEnabled || state.camera.isUnderwater || state.spraySheetProg == 0 || state.impactCurtainVao == 0) return

        val windRad = Math.toRadians(params.windDirectionDeg.toDouble()).toFloat()
        val windX = cos(windRad) * params.windSpeed * 0.22f
        val windZ = sin(windRad) * params.windSpeed * 0.22f

        var activeSlots = 0
        var ptr = 0
        val rows = state.impactCurtainRows
        val cols = state.impactCurtainCols
        val g = 9.81f

        for (c in state.impactSplash.curtains) {
            if (!c.active) continue
            val ageNorm = (c.age / c.duration.coerceAtLeast(0.05f)).coerceIn(0f, 1f)
            val fadeIn = (ageNorm * 8.0f).coerceIn(0f, 1f)
            val fadeOut = (1f - ((ageNorm - 0.58f) / 0.42f).coerceIn(0f, 1f))
            val alpha = (fadeIn * fadeOut * (0.68f + c.energy * 0.30f)).coerceIn(0f, 1f)
            if (alpha <= 0.015f) continue

            val tTip = minOf(c.age, c.duration * 0.94f)
            val isCurvedObstacle = c.arcRadius > 0.05f
            val halfSpan = c.spanWidth * 0.5f * (0.76f + 0.42f * ageNorm)
            // Center of curvature sits `arcRadius` behind the rock contact point along `-out`
            val arcCenterX = c.x - c.outX * c.arcRadius
            val arcCenterZ = c.z - c.outZ * c.arcRadius
            val wrapHalfAngle = if (c.sourceKind == com.example.engine.physics.SplashSourceKind.PILING) 1.22f else 0.94f

            for (r in 0 until rows) {
                val v = r.toFloat() / (rows - 1).toFloat()
                val vSigned = v * 2f - 1f
                // Parabolic crown arch across burst width so center rises highest and wings wrap down the rock flanks
                val crownArch = (1f - 0.42f * vSigned * vSigned).coerceAtLeast(0.38f)
                val ripplePhase = v * 7.5f - state.simTime * 6.5f + c.x * 0.35f
                val fingerMod = 1.0f + 0.12f * sin(ripplePhase)

                val theta = vSigned * wrapHalfAngle
                val cosT = cos(theta)
                val sinT = sin(theta)
                val radX = c.outX * cosT + c.tanX * sinT
                val radZ = c.outZ * cosT + c.tanZ * sinT

                for (col in 0 until cols) {
                    val u = col.toFloat() / (cols - 1).toFloat()
                    // Exact ballistic projectile kinematics from rock waterline root (u=0) to airborne crest (u=1)
                    val tFluid = u * tTip
                    val vyEff = c.launchVy * crownArch * (1f + (fingerMod - 1f) * u)
                    val yBallistic = (vyEff * tFluid - 0.5f * g * tFluid * tFluid).coerceAtLeast(0f)
                    val windDrift = tFluid * tFluid * 0.45f

                    val vxPos: Float
                    val vzPos: Float
                    if (isCurvedObstacle) {
                        // Compact 3D horseshoe hugging the rock flank and bulging outward with billowing whitewater volume
                        val radialFlare = c.launchHoriz * tFluid * (0.52f + 0.34f * crownArch) +
                            0.18f * sin(u * 3.14159f) * crownArch
                        val rTotal = c.arcRadius + radialFlare
                        vxPos = arcCenterX + radX * rTotal + windX * windDrift
                        vzPos = arcCenterZ + radZ * rTotal + windZ * windDrift
                    } else {
                        val outDist = c.launchHoriz * tFluid * (0.72f + 0.36f * crownArch)
                        val lateralOff = vSigned * halfSpan * (0.65f + 0.60f * u)
                        vxPos = c.x + c.outX * outDist + c.tanX * lateralOff + windX * windDrift
                        vzPos = c.z + c.outZ * outDist + c.tanZ * lateralOff + windZ * windDrift
                    }

                    state.impactCurtainVertData[ptr++] = vxPos
                    state.impactCurtainVertData[ptr++] = c.y + yBallistic
                    state.impactCurtainVertData[ptr++] = vzPos
                    state.impactCurtainVertData[ptr++] = u
                    state.impactCurtainVertData[ptr++] = v
                    state.impactCurtainVertData[ptr++] = alpha
                    state.impactCurtainVertData[ptr++] = c.launchVy
                    state.impactCurtainVertData[ptr++] = 2.0f       // layerId >= 2.0 selects Stage 1 impact burst shader path
                    state.impactCurtainVertData[ptr++] = ageNorm    // drives ragged rim erosion as burst dissolves into mist
                }
            }
            activeSlots++
        }
        if (activeSlots == 0) return

        val spraySheetProg = state.spraySheetProg
        GLES30.glDepthMask(false)
        GLES30.glUseProgram(spraySheetProg)
        GLES30.glUniformMatrix4fv(state.uLoc(spraySheetProg, "uViewProj"), 1, false, state.camera.viewProjMatrix, 0)
        GLES30.glUniform3fv(state.uLoc(spraySheetProg, "uCamPos"), 1, state.camera.camPos, 0)
        GLES30.glUniform3fv(state.uLoc(spraySheetProg, "uSunDir"), 1, sunDir, 0)
        GLES30.glUniform1f(state.uLoc(spraySheetProg, "uStormFactor"), stormFactor)
        GLES30.glUniform1f(state.uLoc(spraySheetProg, "uTime"), state.simTime)
        GLES30.glUniform1i(state.uLoc(spraySheetProg, "uHasDepth"), if (hasDepth) 1 else 0)
        GLES30.glUniform2f(state.uLoc(spraySheetProg, "uInvViewport"), 1f / targetWidth.coerceAtLeast(1), 1f / targetHeight.coerceAtLeast(1))
        GLES30.glUniform2f(state.uLoc(spraySheetProg, "uNearFar"), state.camera.nearPlane, state.camera.farPlane)
        if (hasDepth) {
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, state.targets.sceneDepthTex)
            GLES30.glUniform1i(state.uLoc(spraySheetProg, "uSceneDepthTex"), 0)
        }

        state.impactCurtainVertBuffer.clear()
        state.impactCurtainVertBuffer.put(state.impactCurtainVertData, 0, ptr)
        state.impactCurtainVertBuffer.position(0)
        GLES30.glBindVertexArray(state.impactCurtainVao)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, state.impactCurtainVbo)
        GLES30.glBufferSubData(GLES30.GL_ARRAY_BUFFER, 0, ptr * 4, state.impactCurtainVertBuffer)
        GLES30.glDrawElements(
            GLES30.GL_TRIANGLES,
            activeSlots * state.impactCurtainIndexCountPerSlot,
            GLES30.GL_UNSIGNED_SHORT,
            0
        )
        GLES30.glBindVertexArray(0)
        GLES30.glDepthMask(true)
    }

    fun drawVolumetricSprayAndBubbles(
        sunDir: FloatArray,
        stormFactor: Float,
        params: SimulationParams,
        hasDepth: Boolean,
        targetWidth: Int = state.viewportWidth,
        targetHeight: Int = state.viewportHeight
    ) {
        if (!params.sprayEnabled || state.sprayBillboardProg == 0) return
        val quad = state.sprayQuadMesh ?: return
        val sprayBillboardProg = state.sprayBillboardProg

        var count = 0
        for (p in state.buoyancy.sprayParticles) {
            if (p.life <= 0f || count >= BuoyancySolver.MAX_SPRAY) continue
            // Hide air-spray plumes when submerged; show rising 3D bubbles underwater and through clear refraction
            if (state.camera.isUnderwater && !p.isBubble) continue
            val lifeNorm = (p.life / p.maxLife).coerceIn(0f, 1f)
            val fadeIn = ((1f - lifeNorm) * 20f).coerceIn(0f, 1f)
            val alpha = when {
                p.isBubble -> lifeNorm * fadeIn * 0.80f
                p.isDroplet -> sqrt(lifeNorm) * fadeIn * 0.94f
                else -> sqrt(lifeNorm) * fadeIn * 0.72f
            }
            val base = count * 8
            state.sprayInstanceData[base] = p.x
            state.sprayInstanceData[base + 1] = p.y
            state.sprayInstanceData[base + 2] = p.z
            // Mist wisps expand softly without oversized circular outlines; jet/droplet streaks stay crisp
            state.sprayInstanceData[base + 3] = when {
                p.isBubble -> p.size
                p.isDroplet -> p.size * (0.84f + (1f - lifeNorm) * 0.25f)
                else -> p.size * (0.72f + (1f - lifeNorm) * 0.92f)
            }
            state.sprayInstanceData[base + 4] = p.vx
            state.sprayInstanceData[base + 5] = p.vy
            state.sprayInstanceData[base + 6] = p.vz
            state.sprayInstanceData[base + 7] = when {
                p.isBubble -> -alpha
                p.isDroplet -> 2.0f + alpha
                else -> alpha
            }
            count++
        }
        if (count == 0) return

        state.sprayInstanceBuffer.clear()
        state.sprayInstanceBuffer.put(state.sprayInstanceData, 0, count * 8)
        state.sprayInstanceBuffer.position(0)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, state.sprayInstanceVbo)
        GLES30.glBufferSubData(GLES30.GL_ARRAY_BUFFER, 0, count * 8 * 4, state.sprayInstanceBuffer)

        GLES30.glDepthMask(false)
        GLES30.glUseProgram(sprayBillboardProg)
        GLES30.glUniformMatrix4fv(state.uLoc(sprayBillboardProg, "uViewProj"), 1, false, state.camera.viewProjMatrix, 0)
        GLES30.glUniform3fv(state.uLoc(sprayBillboardProg, "uCamRight"), 1, state.camera.camRight, 0)
        GLES30.glUniform3fv(state.uLoc(sprayBillboardProg, "uCamUp"), 1, state.camera.camUp, 0)
        GLES30.glUniform3fv(state.uLoc(sprayBillboardProg, "uCamPos"), 1, state.camera.camPos, 0)
        GLES30.glUniform3fv(state.uLoc(sprayBillboardProg, "uSunDir"), 1, sunDir, 0)
        GLES30.glUniform1f(state.uLoc(sprayBillboardProg, "uStormFactor"), stormFactor)
        GLES30.glUniform1f(state.uLoc(sprayBillboardProg, "uTime"), state.simTime)
        GLES30.glUniform1i(state.uLoc(sprayBillboardProg, "uHasDepth"), if (hasDepth) 1 else 0)
        GLES30.glUniform2f(state.uLoc(sprayBillboardProg, "uInvViewport"), 1f / targetWidth.coerceAtLeast(1), 1f / targetHeight.coerceAtLeast(1))
        GLES30.glUniform2f(state.uLoc(sprayBillboardProg, "uNearFar"), state.camera.nearPlane, state.camera.farPlane)
        if (hasDepth) {
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, state.targets.sceneDepthTex)
            GLES30.glUniform1i(state.uLoc(sprayBillboardProg, "uSceneDepthTex"), 0)
        }

        GLES30.glBindVertexArray(quad.vao)
        GLES30.glDrawElementsInstanced(GLES30.GL_TRIANGLES, quad.indexCount, GLES30.GL_UNSIGNED_INT, 0, count)
        GLES30.glBindVertexArray(0)
        GLES30.glDepthMask(true)
    }

    fun drawRainStreaks(sunDir: FloatArray, params: SimulationParams) {
        if (!params.rainEnabled || state.camera.isUnderwater || state.particleProg == 0) return
        val activeRain = (state.rainCount * params.rainIntensity.coerceIn(0.2f, 1f)).toInt()
        if (activeRain <= 0) return

        val streakAlpha = 0.22f + params.rainIntensity.coerceIn(0f, 1f) * 0.16f
        for (i in 0 until activeRain) {
            val rBase = i * 3
            val base = i * 5
            state.weatherData[base] = state.rainPos[rBase]
            state.weatherData[base + 1] = state.rainPos[rBase + 1]
            state.weatherData[base + 2] = state.rainPos[rBase + 2]
            state.weatherData[base + 3] = 0.46f
            state.weatherData[base + 4] = streakAlpha
        }
        state.weatherBuffer.clear()
        state.weatherBuffer.put(state.weatherData, 0, activeRain * 5)
        state.weatherBuffer.position(0)

        val dayScale = 0.28f + 0.72f * ((sunDir[1] + 0.08f) / 0.22f).coerceIn(0f, 1f)
        val particleProg = state.particleProg
        GLES30.glDepthMask(false)
        GLES30.glUseProgram(particleProg)
        GLES30.glUniformMatrix4fv(state.uLoc(particleProg, "uViewProj"), 1, false, state.camera.viewProjMatrix, 0)
        GLES30.glUniform3f(state.uLoc(particleProg, "uColor"), 0.80f * dayScale, 0.90f * dayScale, 0.98f * dayScale)
        GLES30.glUniform1i(state.uLoc(particleProg, "uIsRain"), 1)
        GLES30.glBindVertexArray(state.weatherVao)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, state.weatherVbo)
        GLES30.glBufferSubData(GLES30.GL_ARRAY_BUFFER, 0, activeRain * 5 * 4, state.weatherBuffer)
        GLES30.glDrawArrays(GLES30.GL_POINTS, 0, activeRain)
        GLES30.glBindVertexArray(0)
        GLES30.glDepthMask(true)
    }
}
