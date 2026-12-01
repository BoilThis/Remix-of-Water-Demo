package com.example.engine.gl

import android.opengl.GLES30
import android.util.Log
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.ShortBuffer
import kotlin.math.cos
import kotlin.math.sin

/**
 * ES 3.0 fragment-shader radix-2 inverse FFT.
 * Same Cooley-Tukey schedule as [com.example.engine.physics.FftOceanSpectrum]:
 * bit-reverse, then butterflies with a positive exponent, no 1/N scale
 * (the spectrum is already RMS-normalized).
 *
 * Falls back silently when RGBA16F color buffers are unavailable.
 * Output texture is RGBA16F: R = cascade-0 height, G = cascade-1 height.
 */
class GpuButterflyFft(
    private val n: Int = 64
) {
    var ready: Boolean = false
        private set
    var heightTex: Int = 0
        private set

    private var progButterfly = 0
    private var progBitrev = 0
    private var texA = 0
    private var texB = 0
    private var fboA = 0
    private var fboB = 0
    private var quadVao = 0
    private var quadVbo = 0
    private val bits = Integer.numberOfTrailingZeros(n)
    private val upload: ShortBuffer = ByteBuffer.allocateDirect(n * n * 4 * 2)
        .order(ByteOrder.nativeOrder())
        .asShortBuffer()

    fun init(): Boolean {
        if (n <= 0 || n and (n - 1) != 0) return false
        destroy()
        progBitrev = compile(BITREV_FRAG)
        progButterfly = compile(BUTTERFLY_FRAG)
        if (progBitrev == 0 || progButterfly == 0) {
            destroy()
            return false
        }
        val tex = IntArray(3)
        val fbo = IntArray(2)
        GLES30.glGenTextures(3, tex, 0)
        GLES30.glGenFramebuffers(2, fbo, 0)
        texA = tex[0]
        texB = tex[1]
        heightTex = tex[2]
        fboA = fbo[0]
        fboB = fbo[1]
        if (!allocFloat(texA) || !allocFloat(texB) || !allocFloat(heightTex)) {
            destroy()
            return false
        }
        if (!attach(fboA, texA) || !attach(fboB, texB)) {
            destroy()
            return false
        }
        val quad = floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)
        val vao = IntArray(1)
        val vbo = IntArray(1)
        GLES30.glGenVertexArrays(1, vao, 0)
        GLES30.glGenBuffers(1, vbo, 0)
        quadVao = vao[0]
        quadVbo = vbo[0]
        GLES30.glBindVertexArray(quadVao)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, quadVbo)
        val buf = ByteBuffer.allocateDirect(quad.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        buf.put(quad).position(0)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, quad.size * 4, buf, GLES30.GL_STATIC_DRAW)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 8, 0)
        GLES30.glBindVertexArray(0)
        // Point sampling stays on the ping-pong targets. Height can filter when the device allows it.
        val ext = GLES30.glGetString(GLES30.GL_EXTENSIONS) ?: ""
        if (ext.contains("GL_OES_texture_half_float_linear") || ext.contains("GL_EXT_color_buffer_float")) {
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, heightTex)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        }
        ready = true
        return true
    }

    /**
     * Inverse-FFT a packed spectrum whose real part is cascade 0 and whose
     * imaginary part is cascade 1 (the same packing the CPU uses).
     */
    fun transform(packedRe: FloatArray, packedIm: FloatArray) {
        if (!ready || packedRe.size < n * n || packedIm.size < n * n) return
        upload.clear()
        val count = n * n
        for (i in 0 until count) {
            upload.put(floatToHalf(packedRe[i]))
            upload.put(floatToHalf(packedIm[i]))
            upload.put(0.toShort())
            upload.put(floatToHalf(1f))
        }
        upload.position(0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texA)
        GLES30.glTexSubImage2D(
            GLES30.GL_TEXTURE_2D, 0, 0, 0, n, n,
            GLES30.GL_RGBA, GLES30.GL_HALF_FLOAT, upload
        )

        val saved = IntArray(4)
        GLES30.glGetIntegerv(GLES30.GL_VIEWPORT, saved, 0)
        val depthWas = GLES30.glIsEnabled(GLES30.GL_DEPTH_TEST)
        val blendWas = GLES30.glIsEnabled(GLES30.GL_BLEND)
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glViewport(0, 0, n, n)

        // Horizontal bit-reverse + butterflies, then vertical.
        var srcTex = texA
        var srcFbo = fboA
        var dstTex = texB
        var dstFbo = fboB
        passBitrev(srcTex, dstFbo, horizontal = true)
        swap().also {
            srcTex = texB; srcFbo = fboB; dstTex = texA; dstFbo = fboA
        }
        var size = 2
        while (size <= n) {
            passButterfly(srcTex, dstFbo, size, horizontal = true)
            val tmpT = srcTex; srcTex = dstTex; dstTex = tmpT
            val tmpF = srcFbo; srcFbo = dstFbo; dstFbo = tmpF
            size = size shl 1
        }
        passBitrev(srcTex, dstFbo, horizontal = false)
        run { val tmpT = srcTex; srcTex = dstTex; dstTex = tmpT
            val tmpF = srcFbo; srcFbo = dstFbo; dstFbo = tmpF }
        size = 2
        while (size <= n) {
            passButterfly(srcTex, dstFbo, size, horizontal = false)
            val tmpT = srcTex; srcTex = dstTex; dstTex = tmpT
            val tmpF = srcFbo; srcFbo = dstFbo; dstFbo = tmpF
            size = size shl 1
        }

        // srcTex holds the spatial field. Copy into the publicly sampled texture.
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        copyTexture(srcTex, heightTex)
        if (depthWas) GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        if (blendWas) GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glViewport(saved[0], saved[1], saved[2], saved[3])
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glBindVertexArray(0)
    }

    fun destroy() {
        ready = false
        val tex = intArrayOf(texA, texB, heightTex)
        val fbo = intArrayOf(fboA, fboB)
        if (texA != 0 || texB != 0 || heightTex != 0) GLES30.glDeleteTextures(3, tex, 0)
        if (fboA != 0 || fboB != 0) GLES30.glDeleteFramebuffers(2, fbo, 0)
        if (progBitrev != 0) GLES30.glDeleteProgram(progBitrev)
        if (progButterfly != 0) GLES30.glDeleteProgram(progButterfly)
        if (quadVao != 0) GLES30.glDeleteVertexArrays(1, intArrayOf(quadVao), 0)
        if (quadVbo != 0) GLES30.glDeleteBuffers(1, intArrayOf(quadVbo), 0)
        texA = 0; texB = 0; heightTex = 0; fboA = 0; fboB = 0
        progBitrev = 0; progButterfly = 0; quadVao = 0; quadVbo = 0
    }

    private fun swap() = Unit

    private fun passBitrev(src: Int, dstFbo: Int, horizontal: Boolean) {
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, dstFbo)
        GLES30.glUseProgram(progBitrev)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, src)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(progBitrev, "uSrc"), 0)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(progBitrev, "uN"), n)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(progBitrev, "uBits"), bits)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(progBitrev, "uHorizontal"), if (horizontal) 1 else 0)
        drawQuad()
    }

    private fun passButterfly(src: Int, dstFbo: Int, size: Int, horizontal: Boolean) {
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, dstFbo)
        GLES30.glUseProgram(progButterfly)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, src)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(progButterfly, "uSrc"), 0)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(progButterfly, "uN"), n)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(progButterfly, "uSize"), size)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(progButterfly, "uHorizontal"), if (horizontal) 1 else 0)
        drawQuad()
    }

    private fun drawQuad() {
        GLES30.glBindVertexArray(quadVao)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
    }

    private fun copyTexture(src: Int, dst: Int) {
        // Attach dst and blit via a 1:1 butterfly of size 1 is wasteful.
        // A raw copy: bind src and glCopyTexSubImage from the current FBO.
        // Caller left the result in src, which is NOT bound as the draw target.
        // Re-bind the source FBO (the one that has src attached) and copy.
        val srcFbo = if (src == texA) fboA else fboB
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, srcFbo)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, dst)
        GLES30.glCopyTexSubImage2D(GLES30.GL_TEXTURE_2D, 0, 0, 0, 0, 0, n, n)
    }

    private fun allocFloat(tex: Int): Boolean {
        GLES30.glGetError()
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_NEAREST)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_NEAREST)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_REPEAT)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_REPEAT)
        GLES30.glTexImage2D(
            GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA16F,
            n, n, 0, GLES30.GL_RGBA, GLES30.GL_HALF_FLOAT, null
        )
        return GLES30.glGetError() == GLES30.GL_NO_ERROR
    }

    /** IEEE half, bit pattern in the low 16 bits. Spec type for RGBA16F uploads. */
    private fun floatToHalf(value: Float): Short {
        val bits = java.lang.Float.floatToRawIntBits(value)
        val sign = (bits ushr 16) and 0x8000
        val mantissa = bits and 0x7fffff
        val exp = (bits ushr 23) and 0xff
        val half = when {
            exp == 255 -> sign or 0x7c00 or (if (mantissa != 0) 0x200 else 0)
            exp == 0 -> sign
            else -> {
                val newExp = exp - 127 + 15
                when {
                    newExp >= 31 -> sign or 0x7c00
                    newExp <= 0 -> {
                        if (newExp < -10) sign
                        else {
                            val mant = (mantissa or 0x800000) shr (1 - newExp + 13)
                            sign or mant
                        }
                    }
                    else -> sign or (newExp shl 10) or (mantissa shr 13)
                }
            }
        }
        return half.toShort()
    }

    private fun attach(fbo: Int, tex: Int): Boolean {
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo)
        GLES30.glFramebufferTexture2D(
            GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, tex, 0
        )
        val status = GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        if (status != GLES30.GL_FRAMEBUFFER_COMPLETE) {
            Log.w(TAG, "RGBA16F FBO incomplete ($status). GPU FFT disabled.")
            return false
        }
        return true
    }

    private fun compile(frag: String): Int {
        return ShaderLibrary.compileProgram(VERT, frag, "GpuFft")
    }

    companion object {
        private const val TAG = "TideForgeGpuFft"

        val VERT = """#version 300 es
            precision highp float;
            precision highp int;
            layout(location = 0) in vec2 aPos;
            void main() { gl_Position = vec4(aPos, 0.0, 1.0); }
        """

        val BITREV_FRAG = """#version 300 es
            precision highp float;
            precision highp int;
            uniform sampler2D uSrc;
            uniform int uN;
            uniform int uBits;
            uniform int uHorizontal;
            out vec4 fragColor;
            int brev(int x) {
                int r = 0;
                int v = x;
                for (int i = 0; i < 8; i++) {
                    if (i >= uBits) break;
                    r = (r << 1) | (v & 1);
                    v = v >> 1;
                }
                return r;
            }
            void main() {
                int x = int(gl_FragCoord.x);
                int y = int(gl_FragCoord.y);
                int sx = (uHorizontal == 1) ? brev(x) : x;
                int sy = (uHorizontal == 1) ? y : brev(y);
                fragColor = texelFetch(uSrc, ivec2(sx, sy), 0);
            }
        """

        val BUTTERFLY_FRAG = """#version 300 es
            precision highp float;
            precision highp int;
            uniform sampler2D uSrc;
            uniform int uN;
            uniform int uSize;
            uniform int uHorizontal;
            out vec4 fragColor;
            void main() {
                int x = int(gl_FragCoord.x);
                int y = int(gl_FragCoord.y);
                int idx = (uHorizontal == 1) ? x : y;
                int halfN = uSize >> 1;
                int start = (idx / uSize) * uSize;
                int j = idx - start;
                int jIn = (j >= halfN) ? (j - halfN) : j;
                int a = start + jIn;
                int b = a + halfN;
                ivec2 ca = (uHorizontal == 1) ? ivec2(a, y) : ivec2(x, a);
                ivec2 cb = (uHorizontal == 1) ? ivec2(b, y) : ivec2(x, b);
                vec2 A = texelFetch(uSrc, ca, 0).rg;
                vec2 B = texelFetch(uSrc, cb, 0).rg;
                float ang = 6.28318530718 * float(jIn * (uN / uSize)) / float(uN);
                float wr = cos(ang);
                float wi = sin(ang);
                float tr = B.x * wr - B.y * wi;
                float ti = B.x * wi + B.y * wr;
                vec2 outv = (j >= halfN) ? (A - vec2(tr, ti)) : (A + vec2(tr, ti));
                fragColor = vec4(outv, 0.0, 1.0);
            }
        """

        fun shaderSources(): List<Pair<String, String>> = listOf(
            "GPU_FFT_VERT" to VERT,
            "GPU_FFT_BITREV_FRAG" to BITREV_FRAG,
            "GPU_FFT_BUTTERFLY_FRAG" to BUTTERFLY_FRAG
        )
    }
}

/**
 * CPU twin of the GPU butterfly, used to prove the schedule matches the engine IFFT.
 * Positive exponent, no 1/N. Operates in place on row-major buffers.
 */
object ButterflySchedule {
    fun ifft2D(re: FloatArray, im: FloatArray, n: Int) {
        val rowRe = FloatArray(n)
        val rowIm = FloatArray(n)
        for (y in 0 until n) {
            val base = y * n
            for (x in 0 until n) {
                rowRe[x] = re[base + x]
                rowIm[x] = im[base + x]
            }
            ifft1D(rowRe, rowIm)
            for (x in 0 until n) {
                re[base + x] = rowRe[x]
                im[base + x] = rowIm[x]
            }
        }
        for (x in 0 until n) {
            for (y in 0 until n) {
                rowRe[y] = re[y * n + x]
                rowIm[y] = im[y * n + x]
            }
            ifft1D(rowRe, rowIm)
            for (y in 0 until n) {
                re[y * n + x] = rowRe[y]
                im[y * n + x] = rowIm[y]
            }
        }
    }

    fun ifft1D(re: FloatArray, im: FloatArray) {
        val n = re.size
        val bits = Integer.numberOfTrailingZeros(n)
        for (i in 0 until n) {
            val j = Integer.reverse(i) ushr (32 - bits)
            if (j > i) {
                val tr = re[i]; re[i] = re[j]; re[j] = tr
                val ti = im[i]; im[i] = im[j]; im[j] = ti
            }
        }
        var size = 2
        while (size <= n) {
            val half = size ushr 1
            val tableStep = n / size
            var start = 0
            while (start < n) {
                var k = 0
                for (j in 0 until half) {
                    val ang = 2.0 * Math.PI * k / n
                    val wr = cos(ang).toFloat()
                    val wi = sin(ang).toFloat()
                    k += tableStep
                    val a = start + j
                    val b = a + half
                    val tr = re[b] * wr - im[b] * wi
                    val ti = re[b] * wi + im[b] * wr
                    re[b] = re[a] - tr
                    im[b] = im[a] - ti
                    re[a] = re[a] + tr
                    im[a] = im[a] + ti
                }
                start += size
            }
            size = size shl 1
        }
    }
}
