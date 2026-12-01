package com.example.engine.gl

import kotlin.math.sqrt

/**
 * Lightweight 6-plane Gribb-Hartmann frustum culler extracted from a column-major
 * OpenGL projection-view matrix (`viewProjMatrix`). Zero per-frame heap allocations.
 */
internal class FrustumCuller {
    // Each plane stored as (nx, ny, nz, d) normalized so nx*x + ny*y + nz*z + d >= -radius
    private val planes = FloatArray(24)

    fun extract(m: FloatArray) {
        // Left: row3 + row0
        setPlane(0, m[3] + m[0], m[7] + m[4], m[11] + m[8], m[15] + m[12])
        // Right: row3 - row0
        setPlane(1, m[3] - m[0], m[7] - m[4], m[11] - m[8], m[15] - m[12])
        // Bottom: row3 + row1
        setPlane(2, m[3] + m[1], m[7] + m[5], m[11] + m[9], m[15] + m[13])
        // Top: row3 - row1
        setPlane(3, m[3] - m[1], m[7] - m[5], m[11] - m[9], m[15] - m[13])
        // Near: row3 + row2
        setPlane(4, m[3] + m[2], m[7] + m[6], m[11] + m[10], m[15] + m[14])
        // Far: row3 - row2
        setPlane(5, m[3] - m[2], m[7] - m[6], m[11] - m[10], m[15] - m[14])
    }

    private fun setPlane(idx: Int, a: Float, b: Float, c: Float, d: Float) {
        val len = sqrt(a * a + b * b + c * c).coerceAtLeast(1e-6f)
        val inv = 1f / len
        val base = idx * 4
        planes[base] = a * inv
        planes[base + 1] = b * inv
        planes[base + 2] = c * inv
        planes[base + 3] = d * inv
    }

    fun intersectsSphere(x: Float, y: Float, z: Float, radius: Float): Boolean {
        for (i in 0 until 6) {
            val base = i * 4
            val dist = planes[base] * x + planes[base + 1] * y + planes[base + 2] * z + planes[base + 3]
            if (dist < -radius) return false
        }
        return true
    }
}
