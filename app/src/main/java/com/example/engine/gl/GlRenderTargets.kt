package com.example.engine.gl

import android.opengl.GLES30
import android.util.Log

/**
 * Manages OpenGL ES 3.0 offscreen Framebuffer Objects (FBOs):
 * 1. Full-resolution Scene Refraction + 24-Bit Hardware Depth FBO for Water Pro v4
 *    (true screen-space Snell refraction, pixel-exact Beer-Lambert RGB depth absorption,
 *    zero-bleed hull rejection, and automatic shoreline/rock/hull contact foam).
 * 2. Screen-Space Fluid Rendering (SSFR) FBOs for the 3D Particle Tank
 *    (16-bit RG-packed depth + separable narrow-range bilateral blur).
 */
class GlRenderTargets {

    companion object {
        private const val TAG = "TideForgeFBO"
    }

    // Scene Refraction & 24-Bit Depth Target (Ocean & Coastal modes)
    var sceneFbo = 0
        private set
    var sceneColorTex = 0
        private set
    var sceneDepthTex = 0
        private set
    var sceneWidth = 0
        private set
    var sceneHeight = 0
        private set
    var sceneReady = false
        private set

    // SSFR Fluid Tank Targets (Raw Depth/Thickness + Horizontal Blur + Vertical Blur)
    var ssfrRawFbo = 0
        private set
    var ssfrRawTex = 0
        private set
    private var ssfrRawDepthRb = 0

    var ssfrBlurHFbo = 0
        private set
    var ssfrBlurHTex = 0
        private set

    var ssfrBlurVFbo = 0
        private set
    var ssfrBlurVTex = 0
        private set

    var ssfrWidth = 0
        private set
    var ssfrHeight = 0
        private set
    var ssfrReady = false
        private set

    private fun computeAspectPreservedSize(
        viewportWidth: Int,
        viewportHeight: Int,
        requestedScale: Float,
        minDim: Int,
        maxDim: Int
    ): Pair<Int, Int> {
        val safeW = viewportWidth.coerceAtLeast(1)
        val safeH = viewportHeight.coerceAtLeast(1)
        val maxSide = maxOf(safeW, safeH).toFloat()
        val capScale = maxDim.toFloat() / maxSide
        val effScale = minOf(requestedScale, capScale)
        val targetW = (safeW * effScale).toInt().coerceIn(minDim, maxDim)
        val targetH = (safeH * effScale).toInt().coerceIn(minDim, maxDim)
        return targetW to targetH
    }

    fun ensureSceneTarget(viewportWidth: Int, viewportHeight: Int, scale: Float) {
        // High-FPS refraction target (capped uniformly at 1152px max side to preserve aspect ratio)
        val effScale = (scale * 0.72f).coerceIn(0.48f, 0.76f)
        val (targetW, targetH) = computeAspectPreservedSize(viewportWidth, viewportHeight, effScale, 64, 1152)
        if (sceneReady && sceneWidth == targetW && sceneHeight == targetH) return

        destroySceneTarget()

        val fbos = IntArray(1)
        val texs = IntArray(2)
        GLES30.glGenFramebuffers(1, fbos, 0)
        GLES30.glGenTextures(2, texs, 0)

        sceneFbo = fbos[0]
        sceneColorTex = texs[0]
        sceneDepthTex = texs[1]

        // RGBA8 color attachment with linear filtering for silky wave-bent Snell refraction
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, sceneColorTex)
        GLES30.glTexImage2D(
            GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8,
            targetW, targetH, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null
        )
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)

        // 24-bit hardware depth texture (GL_NEAREST mandatory for core GLES 3.0 depth sampling)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, sceneDepthTex)
        GLES30.glTexImage2D(
            GLES30.GL_TEXTURE_2D, 0, GLES30.GL_DEPTH_COMPONENT24,
            targetW, targetH, 0, GLES30.GL_DEPTH_COMPONENT, GLES30.GL_UNSIGNED_INT, null
        )
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_NEAREST)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_NEAREST)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_COMPARE_MODE, GLES30.GL_NONE)

        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, sceneFbo)
        GLES30.glFramebufferTexture2D(
            GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0,
            GLES30.GL_TEXTURE_2D, sceneColorTex, 0
        )
        GLES30.glFramebufferTexture2D(
            GLES30.GL_FRAMEBUFFER, GLES30.GL_DEPTH_ATTACHMENT,
            GLES30.GL_TEXTURE_2D, sceneDepthTex, 0
        )

        val status = GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)

        if (status == GLES30.GL_FRAMEBUFFER_COMPLETE) {
            sceneWidth = targetW
            sceneHeight = targetH
            sceneReady = true
        } else {
            Log.e(TAG, "Scene Refraction FBO incomplete: status=$status")
            destroySceneTarget()
        }
    }

    fun destroySceneTarget() {
        if (sceneFbo != 0) GLES30.glDeleteFramebuffers(1, intArrayOf(sceneFbo), 0)
        if (sceneColorTex != 0 || sceneDepthTex != 0) {
            GLES30.glDeleteTextures(2, intArrayOf(sceneColorTex, sceneDepthTex), 0)
        }
        sceneFbo = 0
        sceneColorTex = 0
        sceneDepthTex = 0
        sceneWidth = 0
        sceneHeight = 0
        sceneReady = false
    }

    fun ensureSsfrTargets(viewportWidth: Int, viewportHeight: Int, scale: Float) {
        // Run SSFR at half-to-three-quarter res for silky smooth fluid edges at 60 FPS
        val effScale = (scale * 0.72f).coerceIn(0.45f, 0.80f)
        val (targetW, targetH) = computeAspectPreservedSize(viewportWidth, viewportHeight, effScale, 64, 1440)
        if (ssfrReady && ssfrWidth == targetW && ssfrHeight == targetH) return

        destroySsfrTargets()

        val fbos = IntArray(3)
        val texs = IntArray(3)
        val rbs = IntArray(1)
        GLES30.glGenFramebuffers(3, fbos, 0)
        GLES30.glGenTextures(3, texs, 0)
        GLES30.glGenRenderbuffers(1, rbs, 0)

        ssfrRawFbo = fbos[0]; ssfrRawTex = texs[0]; ssfrRawDepthRb = rbs[0]
        ssfrBlurHFbo = fbos[1]; ssfrBlurHTex = texs[1]
        ssfrBlurVFbo = fbos[2]; ssfrBlurVTex = texs[2]

        // Depth renderbuffer for raw particle occlusion
        GLES30.glBindRenderbuffer(GLES30.GL_RENDERBUFFER, ssfrRawDepthRb)
        GLES30.glRenderbufferStorage(GLES30.GL_RENDERBUFFER, GLES30.GL_DEPTH_COMPONENT24, targetW, targetH)
        GLES30.glBindRenderbuffer(GLES30.GL_RENDERBUFFER, 0)

        var allOk = true
        for (i in 0 until 3) {
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texs[i])
            GLES30.glTexImage2D(
                GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8,
                targetW, targetH, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null
            )
            // Packed 16-bit RG depth MUST use GL_NEAREST to prevent wrap-around seams at 1/255 boundaries
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_NEAREST)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_NEAREST)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)

            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbos[i])
            GLES30.glFramebufferTexture2D(
                GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0,
                GLES30.GL_TEXTURE_2D, texs[i], 0
            )
            if (i == 0) {
                GLES30.glFramebufferRenderbuffer(
                    GLES30.GL_FRAMEBUFFER, GLES30.GL_DEPTH_ATTACHMENT,
                    GLES30.GL_RENDERBUFFER, ssfrRawDepthRb
                )
            }
            if (GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER) != GLES30.GL_FRAMEBUFFER_COMPLETE) {
                allOk = false
            }
        }
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)

        if (allOk) {
            ssfrWidth = targetW
            ssfrHeight = targetH
            ssfrReady = true
        } else {
            Log.e(TAG, "SSFR Fluid FBO incomplete")
            destroySsfrTargets()
        }
    }

    fun destroySsfrTargets() {
        val fbos = intArrayOf(ssfrRawFbo, ssfrBlurHFbo, ssfrBlurVFbo)
        val texs = intArrayOf(ssfrRawTex, ssfrBlurHTex, ssfrBlurVTex)
        if (ssfrRawFbo != 0) GLES30.glDeleteFramebuffers(3, fbos, 0)
        if (ssfrRawTex != 0) GLES30.glDeleteTextures(3, texs, 0)
        if (ssfrRawDepthRb != 0) GLES30.glDeleteRenderbuffers(1, intArrayOf(ssfrRawDepthRb), 0)
        ssfrRawFbo = 0; ssfrBlurHFbo = 0; ssfrBlurVFbo = 0
        ssfrRawTex = 0; ssfrBlurHTex = 0; ssfrBlurVTex = 0
        ssfrRawDepthRb = 0; ssfrWidth = 0; ssfrHeight = 0; ssfrReady = false
    }

    // Half-Res Planar Water Reflection Target (Island, Palms, Rocks, Pier, Vessels)
    var reflFbo = 0
        private set
    var reflColorTex = 0
        private set
    private var reflDepthRb = 0
    var reflWidth = 0
        private set
    var reflHeight = 0
        private set
    var reflReady = false
        private set

    // Directional Sun Shadow Map Target (24-bit hardware depth FBO for crisp PCF sun shadows)
    var shadowFbo = 0
        private set
    var shadowDepthTex = 0
        private set
    var shadowSize = 0
        private set
    var shadowReady = false
        private set

    // Full-Res Main Composite + Quarter-Res Separable HDR Sun-Glitter Bloom Targets
    var mainFbo = 0
        private set
    var mainColorTex = 0
        private set
    private var mainDepthRb = 0
    var mainWidth = 0
        private set
    var mainHeight = 0
        private set
    var mainReady = false
        private set

    var bloomFboA = 0
        private set
    var bloomTexA = 0
        private set
    var bloomFboB = 0
        private set
    var bloomTexB = 0
        private set
    var bloomWidth = 0
        private set
    var bloomHeight = 0
        private set
    var bloomReady = false
        private set

    fun ensureReflectionTarget(
        viewportWidth: Int,
        viewportHeight: Int,
        scale: Float,
        maxDim: Int = 768
    ) {
        val effScale = scale.coerceIn(0.24f, 0.55f)
        val cap = maxDim.coerceIn(256, 1024)
        val (targetW, targetH) = computeAspectPreservedSize(viewportWidth, viewportHeight, effScale, 64, cap)
        if (reflReady && reflWidth == targetW && reflHeight == targetH) return

        destroyReflectionTarget()

        val fbos = IntArray(1)
        val texs = IntArray(1)
        val rbs = IntArray(1)
        GLES30.glGenFramebuffers(1, fbos, 0)
        GLES30.glGenTextures(1, texs, 0)
        GLES30.glGenRenderbuffers(1, rbs, 0)

        reflFbo = fbos[0]
        reflColorTex = texs[0]
        reflDepthRb = rbs[0]

        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, reflColorTex)
        GLES30.glTexImage2D(
            GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8,
            targetW, targetH, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null
        )
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)

        GLES30.glBindRenderbuffer(GLES30.GL_RENDERBUFFER, reflDepthRb)
        GLES30.glRenderbufferStorage(GLES30.GL_RENDERBUFFER, GLES30.GL_DEPTH_COMPONENT24, targetW, targetH)
        GLES30.glBindRenderbuffer(GLES30.GL_RENDERBUFFER, 0)

        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, reflFbo)
        GLES30.glFramebufferTexture2D(
            GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0,
            GLES30.GL_TEXTURE_2D, reflColorTex, 0
        )
        GLES30.glFramebufferRenderbuffer(
            GLES30.GL_FRAMEBUFFER, GLES30.GL_DEPTH_ATTACHMENT,
            GLES30.GL_RENDERBUFFER, reflDepthRb
        )

        val status = GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)

        if (status == GLES30.GL_FRAMEBUFFER_COMPLETE) {
            reflWidth = targetW
            reflHeight = targetH
            reflReady = true
        } else {
            Log.e(TAG, "Planar Reflection FBO incomplete: status=$status")
            destroyReflectionTarget()
        }
    }

    fun destroyReflectionTarget() {
        if (reflFbo != 0) GLES30.glDeleteFramebuffers(1, intArrayOf(reflFbo), 0)
        if (reflColorTex != 0) GLES30.glDeleteTextures(1, intArrayOf(reflColorTex), 0)
        if (reflDepthRb != 0) GLES30.glDeleteRenderbuffers(1, intArrayOf(reflDepthRb), 0)
        reflFbo = 0; reflColorTex = 0; reflDepthRb = 0
        reflWidth = 0; reflHeight = 0; reflReady = false
    }

    fun ensureShadowTarget(size: Int) {
        val targetSize = size.coerceIn(512, 2048)
        if (shadowReady && shadowSize == targetSize) return

        destroyShadowTarget()

        val fbos = IntArray(1)
        val texs = IntArray(1)
        GLES30.glGenFramebuffers(1, fbos, 0)
        GLES30.glGenTextures(1, texs, 0)

        shadowFbo = fbos[0]
        shadowDepthTex = texs[0]

        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, shadowDepthTex)
        GLES30.glTexImage2D(
            GLES30.GL_TEXTURE_2D, 0, GLES30.GL_DEPTH_COMPONENT24,
            targetSize, targetSize, 0, GLES30.GL_DEPTH_COMPONENT, GLES30.GL_UNSIGNED_INT, null
        )
        // Core GLES 3.0 hardware 2x2 bilinear depth comparison (sampler2DShadow) for silky smooth PCF
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_COMPARE_MODE, GLES30.GL_COMPARE_REF_TO_TEXTURE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_COMPARE_FUNC, GLES30.GL_LEQUAL)

        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, shadowFbo)
        GLES30.glFramebufferTexture2D(
            GLES30.GL_FRAMEBUFFER, GLES30.GL_DEPTH_ATTACHMENT,
            GLES30.GL_TEXTURE_2D, shadowDepthTex, 0
        )
        GLES30.glDrawBuffers(1, intArrayOf(GLES30.GL_NONE), 0)
        GLES30.glReadBuffer(GLES30.GL_NONE)

        val status = GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)

        if (status == GLES30.GL_FRAMEBUFFER_COMPLETE) {
            shadowSize = targetSize
            shadowReady = true
        } else {
            Log.e(TAG, "Directional Sun Shadow FBO incomplete: status=$status")
            destroyShadowTarget()
        }
    }

    fun destroyShadowTarget() {
        if (shadowFbo != 0) GLES30.glDeleteFramebuffers(1, intArrayOf(shadowFbo), 0)
        if (shadowDepthTex != 0) GLES30.glDeleteTextures(1, intArrayOf(shadowDepthTex), 0)
        shadowFbo = 0; shadowDepthTex = 0; shadowSize = 0; shadowReady = false
    }

    fun ensureBloomTargets(viewportWidth: Int, viewportHeight: Int, scale: Float = 1.0f) {
        val effScale = scale.coerceIn(0.60f, 1.0f)
        val (mW, mH) = computeAspectPreservedSize(viewportWidth, viewportHeight, effScale, 64, 2240)
        val (bW, bH) = computeAspectPreservedSize(mW, mH, 0.25f, 32, 560)
        if (mainReady && bloomReady && mainWidth == mW && mainHeight == mH && bloomWidth == bW && bloomHeight == bH) {
            return
        }

        destroyBloomTargets()

        val fbos = IntArray(3)
        val texs = IntArray(3)
        val rbs = IntArray(1)
        GLES30.glGenFramebuffers(3, fbos, 0)
        GLES30.glGenTextures(3, texs, 0)
        GLES30.glGenRenderbuffers(1, rbs, 0)

        mainFbo = fbos[0]; mainColorTex = texs[0]; mainDepthRb = rbs[0]
        bloomFboA = fbos[1]; bloomTexA = texs[1]
        bloomFboB = fbos[2]; bloomTexB = texs[2]

        // Full-res Main Composite FBO (RGBA8 + 24-bit depth renderbuffer)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, mainColorTex)
        GLES30.glTexImage2D(
            GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8,
            mW, mH, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null
        )
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)

        GLES30.glBindRenderbuffer(GLES30.GL_RENDERBUFFER, mainDepthRb)
        GLES30.glRenderbufferStorage(GLES30.GL_RENDERBUFFER, GLES30.GL_DEPTH_COMPONENT24, mW, mH)
        GLES30.glBindRenderbuffer(GLES30.GL_RENDERBUFFER, 0)

        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, mainFbo)
        GLES30.glFramebufferTexture2D(
            GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0,
            GLES30.GL_TEXTURE_2D, mainColorTex, 0
        )
        GLES30.glFramebufferRenderbuffer(
            GLES30.GL_FRAMEBUFFER, GLES30.GL_DEPTH_ATTACHMENT,
            GLES30.GL_RENDERBUFFER, mainDepthRb
        )
        val mainOk = GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER) == GLES30.GL_FRAMEBUFFER_COMPLETE

        // Quarter-res separable bloom ping-pong FBOs
        var bloomOk = true
        for (idx in 1..2) {
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texs[idx])
            GLES30.glTexImage2D(
                GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8,
                bW, bH, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null
            )
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)

            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbos[idx])
            GLES30.glFramebufferTexture2D(
                GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0,
                GLES30.GL_TEXTURE_2D, texs[idx], 0
            )
            if (GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER) != GLES30.GL_FRAMEBUFFER_COMPLETE) {
                bloomOk = false
            }
        }
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)

        if (mainOk && bloomOk) {
            mainWidth = mW; mainHeight = mH; mainReady = true
            bloomWidth = bW; bloomHeight = bH; bloomReady = true
        } else {
            Log.e(TAG, "Bloom/Main Composite FBO incomplete")
            destroyBloomTargets()
        }
    }

    fun destroyBloomTargets() {
        if (mainFbo != 0) GLES30.glDeleteFramebuffers(3, intArrayOf(mainFbo, bloomFboA, bloomFboB), 0)
        if (mainColorTex != 0) GLES30.glDeleteTextures(3, intArrayOf(mainColorTex, bloomTexA, bloomTexB), 0)
        if (mainDepthRb != 0) GLES30.glDeleteRenderbuffers(1, intArrayOf(mainDepthRb), 0)
        mainFbo = 0; mainColorTex = 0; mainDepthRb = 0
        bloomFboA = 0; bloomTexA = 0; bloomFboB = 0; bloomTexB = 0
        mainWidth = 0; mainHeight = 0; mainReady = false
        bloomWidth = 0; bloomHeight = 0; bloomReady = false
    }

    fun destroyAll() {
        destroySceneTarget()
        destroyReflectionTarget()
        destroyShadowTarget()
        destroyBloomTargets()
        destroySsfrTargets()
    }
}
