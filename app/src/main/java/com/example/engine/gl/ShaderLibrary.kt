package com.example.engine.gl

import android.opengl.GLES30
import android.util.Log

/**
 * Facade and compiler for TideForge Water Lab's GLSL #version 300 es shader suite.
 * Delegates shader sources to domain-grouped modules while preserving all existing
 * entry-point properties and compilation helpers.
 */
object ShaderLibrary {
    private const val TAG = "TideForgeShaders"

    @Volatile
    var lastError: String? = null
        private set

    fun compileProgram(vertexSrc: String, fragmentSrc: String, label: String): Int {
        val vs = compileShader(GLES30.GL_VERTEX_SHADER, vertexSrc, "$label.vert")
        val fs = compileShader(GLES30.GL_FRAGMENT_SHADER, fragmentSrc, "$label.frag")
        if (vs == 0 || fs == 0) {
            if (vs != 0) GLES30.glDeleteShader(vs)
            if (fs != 0) GLES30.glDeleteShader(fs)
            return 0
        }

        val program = GLES30.glCreateProgram()
        GLES30.glAttachShader(program, vs)
        GLES30.glAttachShader(program, fs)
        GLES30.glLinkProgram(program)

        val status = IntArray(1)
        GLES30.glGetProgramiv(program, GLES30.GL_LINK_STATUS, status, 0)
        if (status[0] == 0) {
            val log = GLES30.glGetProgramInfoLog(program)
            lastError = "Link failed ($label): $log"
            Log.e(TAG, lastError!!)
            GLES30.glDeleteProgram(program)
            GLES30.glDeleteShader(vs)
            GLES30.glDeleteShader(fs)
            return 0
        }
        GLES30.glDeleteShader(vs)
        GLES30.glDeleteShader(fs)
        return program
    }

    private fun compileShader(type: Int, src: String, label: String): Int {
        val shader = GLES30.glCreateShader(type)
        GLES30.glShaderSource(shader, src)
        GLES30.glCompileShader(shader)
        val status = IntArray(1)
        GLES30.glGetShaderiv(shader, GLES30.GL_COMPILE_STATUS, status, 0)
        if (status[0] == 0) {
            val log = GLES30.glGetShaderInfoLog(shader)
            lastError = "Compile failed ($label): $log"
            Log.e(TAG, lastError!!)
            GLES30.glDeleteShader(shader)
            return 0
        }
        return shader
    }

    fun allShaderSources(): List<Pair<String, String>> = listOf(
        "SHADOW_VERT" to SHADOW_VERT,
        "SHADOW_FOLIAGE_VERT" to SHADOW_FOLIAGE_VERT,
        "SHADOW_FRAG" to SHADOW_FRAG,
        "SKY_VERT" to SKY_VERT,
        "SKY_FRAG" to SKY_FRAG,
        "SEABED_VERT" to SEABED_VERT,
        "SEABED_FRAG" to SEABED_FRAG,
        "FOLIAGE_VERT" to FOLIAGE_VERT,
        "FOLIAGE_FRAG" to FOLIAGE_FRAG,
        "WATER_VERT" to WATER_VERT,
        "WATER_FRAG" to WATER_FRAG,
        "SOLID_VERT" to SOLID_VERT,
        "SOLID_FRAG" to SOLID_FRAG,
        "PBF_VERT" to PBF_VERT,
        "PBF_FRAG" to PBF_FRAG,
        "PARTICLE_VERT" to PARTICLE_VERT,
        "PARTICLE_FRAG" to PARTICLE_FRAG,
        "SPRAY_BILLBOARD_VERT" to SPRAY_BILLBOARD_VERT,
        "SPRAY_BILLBOARD_FRAG" to SPRAY_BILLBOARD_FRAG,
        "SPRAY_SHEET_VERT" to SPRAY_SHEET_VERT,
        "SPRAY_SHEET_FRAG" to SPRAY_SHEET_FRAG
    ) + FluidPostShaders.allShaderSources()

    internal const val GLSL_TONEMAP_COMMON = CommonShadowShaders.GLSL_TONEMAP_COMMON
    internal const val GLSL_SHADOW_COMMON = CommonShadowShaders.GLSL_SHADOW_COMMON
    internal const val GLSL_SKY_COMMON = CommonShadowShaders.GLSL_SKY_COMMON
    internal const val GLSL_NOISE_COMMON = CommonShadowShaders.GLSL_NOISE_COMMON

    const val SHADOW_VERT = CommonShadowShaders.SHADOW_VERT
    const val SHADOW_FOLIAGE_VERT = CommonShadowShaders.SHADOW_FOLIAGE_VERT
    const val SHADOW_FRAG = CommonShadowShaders.SHADOW_FRAG

    const val SKY_VERT = EnvironmentShaders.SKY_VERT
    val SKY_FRAG: String get() = EnvironmentShaders.SKY_FRAG
    const val SEABED_VERT = EnvironmentShaders.SEABED_VERT
    val SEABED_FRAG: String get() = EnvironmentShaders.SEABED_FRAG
    const val FOLIAGE_VERT = EnvironmentShaders.FOLIAGE_VERT
    val FOLIAGE_FRAG: String get() = EnvironmentShaders.FOLIAGE_FRAG

    val WATER_VERT: String get() = WaterShaders.WATER_VERT
    val WATER_FRAG: String get() = WaterShaders.WATER_FRAG

    const val SOLID_VERT = SolidAndPbfShaders.SOLID_VERT
    val SOLID_FRAG: String get() = SolidAndPbfShaders.SOLID_FRAG
    const val PBF_VERT = SolidAndPbfShaders.PBF_VERT
    const val PBF_FRAG = SolidAndPbfShaders.PBF_FRAG

    const val PARTICLE_VERT = SprayParticleShaders.PARTICLE_VERT
    val PARTICLE_FRAG: String get() = SprayParticleShaders.PARTICLE_FRAG
    const val SPRAY_BILLBOARD_VERT = SprayParticleShaders.SPRAY_BILLBOARD_VERT
    val SPRAY_BILLBOARD_FRAG: String get() = SprayParticleShaders.SPRAY_BILLBOARD_FRAG
    const val SPRAY_SHEET_VERT = SprayParticleShaders.SPRAY_SHEET_VERT
    val SPRAY_SHEET_FRAG: String get() = SprayParticleShaders.SPRAY_SHEET_FRAG
}
