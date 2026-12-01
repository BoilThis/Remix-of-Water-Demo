package com.example.engine.gl

import android.opengl.GLES30
import android.opengl.Matrix
import com.example.engine.model.CameraViewMode
import com.example.engine.model.SimulationParams
import kotlin.math.abs

internal class PostProcessPasses(private val state: RendererState) {

    fun drawCrepuscularRaysPass(
        sunDir: FloatArray,
        stormFactor: Float,
        params: SimulationParams,
        hasDepth: Boolean
    ) {
        val quad = state.quadMesh ?: return
        val targets = state.targets
        val crepuscularProg = state.crepuscularProg
        val crepuscularAddProg = state.crepuscularAddProg

        val sunWorld = floatArrayOf(
            state.camera.camPos[0] + sunDir[0] * 80f,
            state.camera.camPos[1] + sunDir[1] * 80f,
            state.camera.camPos[2] + sunDir[2] * 80f,
            1f
        )
        Matrix.multiplyMV(state.sunClipVec, 0, state.camera.viewProjMatrix, 0, sunWorld, 0)
        if (state.sunClipVec[3] <= 0.01f) return

        val ndcX = state.sunClipVec[0] / state.sunClipVec[3]
        val ndcY = state.sunClipVec[1] / state.sunClipVec[3]
        val offDist = maxOf(abs(ndcX) - 1.0f, abs(ndcY) - 1.0f, 0f)
        val screenFade = (1f - offDist / 0.85f).coerceIn(0f, 1f)
        if (screenFade <= 0.01f) return

        val sunScreenX = ndcX * 0.5f + 0.5f
        val sunScreenY = ndcY * 0.5f + 0.5f
        val sunsetWarmth = (1f - ((sunDir[1] - 0.04f) / 0.30f).coerceIn(0f, 1f)) * (1f - stormFactor * 0.72f)

        GLES30.glDisable(GLES30.GL_SCISSOR_TEST)
        GLES30.glColorMask(true, true, true, true)
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glDepthMask(false)
        GLES30.glBindVertexArray(quad.vao)

        // Step 1: Radial volumetric shaft trace into quarter-res bloomFboB
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, targets.bloomFboB)
        GLES30.glViewport(0, 0, targets.bloomWidth, targets.bloomHeight)
        GLES30.glClearColor(0f, 0f, 0f, 1f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
        GLES30.glUseProgram(crepuscularProg)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, targets.mainColorTex)
        GLES30.glUniform1i(state.uLoc(crepuscularProg, "uMainColorTex"), 0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, if (hasDepth) targets.sceneDepthTex else 0)
        GLES30.glUniform1i(state.uLoc(crepuscularProg, "uSceneDepthTex"), 1)
        GLES30.glUniform1i(state.uLoc(crepuscularProg, "uHasDepth"), if (hasDepth) 1 else 0)
        GLES30.glUniform2f(state.uLoc(crepuscularProg, "uSunScreenPos"), sunScreenX, sunScreenY)
        GLES30.glUniform1f(state.uLoc(crepuscularProg, "uSunInFront"), screenFade)
        GLES30.glUniform1f(state.uLoc(crepuscularProg, "uSunElev"), sunDir[1])
        GLES30.glUniform1f(state.uLoc(crepuscularProg, "uHaze"), params.atmosphereHaze)
        GLES30.glUniform1f(state.uLoc(crepuscularProg, "uCloudCoverage"), params.cloudCoverage)
        GLES30.glUniform1f(state.uLoc(crepuscularProg, "uStormFactor"), stormFactor)
        GLES30.glUniform3f(
            state.uLoc(crepuscularProg, "uRayTint"),
            1.0f,
            0.94f - sunsetWarmth * 0.24f,
            0.84f - sunsetWarmth * 0.44f
        )
        GLES30.glDrawElements(GLES30.GL_TRIANGLES, quad.indexCount, GLES30.GL_UNSIGNED_INT, 0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)

        // Step 1B: Separable Gaussian smoothing on quarter-res shafts to eliminate dither grain & sharp seams
        val bloomBlurProg = state.bloomBlurProg
        if (bloomBlurProg != 0) {
            GLES30.glUseProgram(bloomBlurProg)
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, targets.bloomFboA)
            GLES30.glViewport(0, 0, targets.bloomWidth, targets.bloomHeight)
            GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, targets.bloomTexB)
            GLES30.glUniform1i(state.uLoc(bloomBlurProg, "uSourceTex"), 0)
            GLES30.glUniform2f(state.uLoc(bloomBlurProg, "uBlurStep"), 1.25f / targets.bloomWidth, 0f)
            GLES30.glDrawElements(GLES30.GL_TRIANGLES, quad.indexCount, GLES30.GL_UNSIGNED_INT, 0)

            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, targets.bloomFboB)
            GLES30.glViewport(0, 0, targets.bloomWidth, targets.bloomHeight)
            GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, targets.bloomTexA)
            GLES30.glUniform2f(state.uLoc(bloomBlurProg, "uBlurStep"), 0f, 1.25f / targets.bloomHeight)
            GLES30.glDrawElements(GLES30.GL_TRIANGLES, quad.indexCount, GLES30.GL_UNSIGNED_INT, 0)
        }

        // Step 2: Additively composite smoothed radial rays back into targets.mainFbo before HDR Bloom
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, targets.mainFbo)
        GLES30.glViewport(0, 0, targets.mainWidth, targets.mainHeight)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE)
        GLES30.glUseProgram(crepuscularAddProg)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, targets.bloomTexB)
        GLES30.glUniform1i(state.uLoc(crepuscularAddProg, "uSourceTex"), 0)
        GLES30.glUniform1f(state.uLoc(crepuscularAddProg, "uIntensity"), 0.72f)
        GLES30.glDrawElements(GLES30.GL_TRIANGLES, quad.indexCount, GLES30.GL_UNSIGNED_INT, 0)

        GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        GLES30.glBindVertexArray(0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glDepthMask(true)
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
    }

    fun drawBloomPass(sunDir: FloatArray, stormFactor: Float) {
        val quad = state.quadMesh ?: return
        val targets = state.targets
        val bloomExtractProg = state.bloomExtractProg
        val bloomBlurProg = state.bloomBlurProg
        val bloomCompositeProg = state.bloomCompositeProg

        GLES30.glDisable(GLES30.GL_SCISSOR_TEST)
        GLES30.glColorMask(true, true, true, true)
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glDepthMask(false)

        val dayF = ((sunDir[1] + 0.06f) / 0.20f).coerceIn(0f, 1f)
        val sunsetFactor = ((0.32f - sunDir[1].coerceAtLeast(-0.04f)) / 0.24f).coerceIn(0f, 1f) * dayF * (1f - stormFactor * 0.75f)
        val threshold = 0.78f - sunsetFactor * 0.08f
        val dayOrNightIntensity = if (sunDir[1] < -0.02f) 0.18f else (0.34f + sunsetFactor * 0.24f)
        val bloomIntensity = dayOrNightIntensity * (1f - stormFactor * 0.72f)

        GLES30.glBindVertexArray(quad.vao)
        GLES30.glClearColor(0f, 0f, 0f, 1f)

        // Step A: Quarter-res bright-pass extract -> bloomFboA
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, targets.bloomFboA)
        GLES30.glViewport(0, 0, targets.bloomWidth, targets.bloomHeight)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
        GLES30.glUseProgram(bloomExtractProg)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, targets.mainColorTex)
        GLES30.glUniform1i(state.uLoc(bloomExtractProg, "uMainColorTex"), 0)
        GLES30.glUniform1f(state.uLoc(bloomExtractProg, "uThreshold"), threshold)
        GLES30.glUniform2f(state.uLoc(bloomExtractProg, "uTexelSize"), 1f / targets.mainWidth, 1f / targets.mainHeight)
        GLES30.glDrawElements(GLES30.GL_TRIANGLES, quad.indexCount, GLES30.GL_UNSIGNED_INT, 0)

        // Step B: Horizontal 9-tap Gaussian blur -> bloomFboB
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, targets.bloomFboB)
        GLES30.glViewport(0, 0, targets.bloomWidth, targets.bloomHeight)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
        GLES30.glUseProgram(bloomBlurProg)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, targets.bloomTexA)
        GLES30.glUniform1i(state.uLoc(bloomBlurProg, "uSourceTex"), 0)
        GLES30.glUniform2f(state.uLoc(bloomBlurProg, "uBlurStep"), 1.35f / targets.bloomWidth, 0f)
        GLES30.glDrawElements(GLES30.GL_TRIANGLES, quad.indexCount, GLES30.GL_UNSIGNED_INT, 0)

        // Step C: Vertical 9-tap Gaussian blur -> bloomFboA
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, targets.bloomFboA)
        GLES30.glViewport(0, 0, targets.bloomWidth, targets.bloomHeight)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, targets.bloomTexB)
        GLES30.glUniform2f(state.uLoc(bloomBlurProg, "uBlurStep"), 0f, 1.35f / targets.bloomHeight)
        GLES30.glDrawElements(GLES30.GL_TRIANGLES, quad.indexCount, GLES30.GL_UNSIGNED_INT, 0)

        // Step D: Composite Full-Res Main Color + Sun-Glitter Bloom -> Default Display FBO 0
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glViewport(0, 0, state.viewportWidth, state.viewportHeight)
        GLES30.glUseProgram(bloomCompositeProg)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, targets.mainColorTex)
        GLES30.glUniform1i(state.uLoc(bloomCompositeProg, "uMainColorTex"), 0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, targets.bloomTexA)
        GLES30.glUniform1i(state.uLoc(bloomCompositeProg, "uBloomTex"), 1)
        GLES30.glUniform1f(state.uLoc(bloomCompositeProg, "uBloomIntensity"), bloomIntensity)
        val tintR = if (dayF < 0.25f) 0.78f else 1.0f
        val tintG = if (dayF < 0.25f) 0.88f else (0.97f - sunsetFactor * 0.21f)
        val tintB = if (dayF < 0.25f) 1.0f else (0.90f - sunsetFactor * 0.44f)
        GLES30.glUniform3f(state.uLoc(bloomCompositeProg, "uBloomTint"), tintR, tintG, tintB)
        GLES30.glDrawElements(GLES30.GL_TRIANGLES, quad.indexCount, GLES30.GL_UNSIGNED_INT, 0)

        GLES30.glBindVertexArray(0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glClearColor(0.02f, 0.07f, 0.11f, 1.0f)
        GLES30.glDepthMask(true)
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        GLES30.glEnable(GLES30.GL_BLEND)
    }

    fun drawUnderwaterPost(sunDir: FloatArray, stormFactor: Float, params: SimulationParams) {
        val quad = state.quadMesh ?: return
        val underwaterPostProg = state.underwaterPostProg
        if (underwaterPostProg == 0) return

        // Project sun direction into screen UV space for authentic god-ray alignment
        val sunWorld = floatArrayOf(
            state.camera.camPos[0] + sunDir[0] * 40f,
            state.camera.camPos[1] + sunDir[1] * 40f,
            state.camera.camPos[2] + sunDir[2] * 40f,
            1f
        )
        Matrix.multiplyMV(state.sunClipVec, 0, state.camera.viewProjMatrix, 0, sunWorld, 0)
        val sunScreenX = if (state.sunClipVec[3] > 0.01f) ((state.sunClipVec[0] / state.sunClipVec[3]) * 0.5f + 0.5f).coerceIn(-0.2f, 1.2f) else 0.5f
        val sunScreenY = if (state.sunClipVec[3] > 0.01f) ((state.sunClipVec[1] / state.sunClipVec[3]) * 0.5f + 0.5f).coerceIn(0.65f, 1.35f) else 1.1f

        val isSplit = params.cameraViewMode == CameraViewMode.WATERLINE_SPLIT
        val splitLineY = (0.50f - (state.camera.camPos[1] - state.camera.localWaterY) * 0.55f).coerceIn(0.36f, 0.64f)
        val dayScale = 0.20f + 0.80f * ((sunDir[1] + 0.06f) / 0.20f).coerceIn(0f, 1f)

        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glDepthMask(false)
        GLES30.glUseProgram(underwaterPostProg)
        GLES30.glUniform1f(state.uLoc(underwaterPostProg, "uTime"), state.simTime)
        GLES30.glUniform1f(state.uLoc(underwaterPostProg, "uSubmergedAmount"), if (state.camera.isUnderwater) 1f else 0f)
        GLES30.glUniform1f(state.uLoc(underwaterPostProg, "uSplitLineY"), splitLineY)
        GLES30.glUniform1f(state.uLoc(underwaterPostProg, "uSplitActive"), if (isSplit) 1f else 0f)
        GLES30.glUniform1f(state.uLoc(underwaterPostProg, "uLensWetness"), state.camera.lensWetness)
        GLES30.glUniform1f(state.uLoc(underwaterPostProg, "uGodRaysIntensity"), params.godRaysIntensity * dayScale)
        GLES30.glUniform1f(state.uLoc(underwaterPostProg, "uWaterClarity"), params.waterClarity)
        GLES30.glUniform1f(state.uLoc(underwaterPostProg, "uStormFactor"), stormFactor)
        GLES30.glUniform2f(state.uLoc(underwaterPostProg, "uSunScreenPos"), sunScreenX, sunScreenY)

        // 3D world-space volumetric underwater raymarch uniforms
        GLES30.glUniformMatrix4fv(state.uLoc(underwaterPostProg, "uInvViewProj"), 1, false, state.camera.invViewProjMatrix, 0)
        GLES30.glUniform3fv(state.uLoc(underwaterPostProg, "uCamPos"), 1, state.camera.camPos, 0)
        GLES30.glUniform3fv(state.uLoc(underwaterPostProg, "uSunDir"), 1, sunDir, 0)
        GLES30.glUniform1f(state.uLoc(underwaterPostProg, "uTileL0"), state.waterSurface.fftSpectrum.tileL0)
        GLES30.glUniform1i(state.uLoc(underwaterPostProg, "uRaySteps"), state.governor.effectiveTier.underwaterRaySteps)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, state.fftNormTex0)
        GLES30.glUniform1i(state.uLoc(underwaterPostProg, "uNormTex0"), 0)

        GLES30.glUniform1i(state.uLoc(underwaterPostProg, "uHasShadowMap"), if (state.hasActiveSunShadow) 1 else 0)
        if (state.hasActiveSunShadow) {
            GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, state.targets.shadowDepthTex)
            GLES30.glUniform1i(state.uLoc(underwaterPostProg, "uShadowMap"), 1)
            GLES30.glUniformMatrix4fv(state.uLoc(underwaterPostProg, "uLightViewProj"), 1, false, state.lightViewProjMatrix, 0)
        }

        GLES30.glBindVertexArray(quad.vao)
        GLES30.glDrawElements(GLES30.GL_TRIANGLES, quad.indexCount, GLES30.GL_UNSIGNED_INT, 0)
        GLES30.glBindVertexArray(0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glDepthMask(true)
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
    }
}
