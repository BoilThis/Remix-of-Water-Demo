package com.example.engine.model

import kotlin.math.exp

/**
 * Published-order Jerlov ocean types (Jerlov 1976 diffuse attenuation, red dies first).
 * Coefficients are standard Beer-Lambert values used in real-time ocean shading, in 1/meters.
 * They are not taken from any commercial water library.
 */
enum class JerlovType(
    val absorbR: Float,
    val absorbG: Float,
    val absorbB: Float
) {
    I(0.42f, 0.058f, 0.018f),
    IA(0.48f, 0.076f, 0.030f),
    IB(0.58f, 0.11f, 0.052f),
    II(0.78f, 0.19f, 0.095f),
    III(1.15f, 0.38f, 0.22f);

    fun transmittance(pathMeters: Float): FloatArray {
        val d = pathMeters.coerceAtLeast(0f)
        return floatArrayOf(
            exp(-absorbR * d),
            exp(-absorbG * d),
            exp(-absorbB * d)
        )
    }
}

enum class WaterColorMode {
    ARTIST,
    JERLOV
}
