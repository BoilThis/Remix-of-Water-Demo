package com.example.engine.gl

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.round

/**
 * Concentric ocean clipmap. Each ring doubles the spacing of the one inside it.
 * The outer skirt of a ring morphs onto the coarser lattice so the shared edge
 * has no T-junction once the vertex shader applies [Vertex.morph].
 *
 * Local positions are centered on zero. The renderer snaps a world origin and adds it.
 */
object ClipmapBuilder {

    data class Vertex(
        val ring: Int,
        val x: Float,
        val z: Float,
        val coarseX: Float,
        val coarseZ: Float,
        val morph: Float
    ) {
        val morphedX: Float get() = x + (coarseX - x) * morph
        val morphedZ: Float get() = z + (coarseZ - z) * morph
    }

    data class Geometry(
        val vertices: FloatArray,
        val indices: IntArray,
        val rings: Int,
        val segments: Int,
        val baseSpacing: Float,
        val outerExtent: Float,
        val ringVertices: List<List<Vertex>>
    )

    fun build(rings: Int = 6, segments: Int = 24, baseSpacing: Float = 2.2f): Geometry {
        val ringCount = rings.coerceIn(1, 7)
        val segs = segments.coerceIn(8, 64).let { if (it % 2 == 0) it else it - 1 }
        val half = segs / 2
        val stride = segs + 1
        val verts = ArrayList<Float>(ringCount * stride * stride * 5)
        val indices = ArrayList<Int>(ringCount * segs * segs * 6)
        val perRing = ArrayList<List<Vertex>>(ringCount)
        var outer = baseSpacing

        for (ring in 0 until ringCount) {
            val spacing = baseSpacing * (1 shl ring)
            val extent = half * spacing
            outer = extent
            val coarse = spacing * 2f
            val ringVerts = ArrayList<Vertex>(stride * stride)
            val baseVertex = verts.size / 5

            for (iz in 0..segs) {
                for (ix in 0..segs) {
                    val x = (ix - half) * spacing
                    val z = (iz - half) * spacing
                    val radial = max(abs(x), abs(z)) / extent
                    val morph = if (ring == ringCount - 1) 0f else smooth(0.68f, 1f, radial)
                    val cx = round(x / coarse) * coarse
                    val cz = round(z / coarse) * coarse
                    ringVerts.add(Vertex(ring, x, z, cx, cz, morph))
                    verts.add(x)
                    verts.add(z)
                    verts.add(cx)
                    verts.add(cz)
                    verts.add(morph)
                }
            }
            perRing.add(ringVerts)

            val inner = if (ring == 0) -1f else extent * 0.5f
            for (iz in 0 until segs) {
                for (ix in 0 until segs) {
                    val x0 = (ix - half) * spacing
                    val z0 = (iz - half) * spacing
                    val x1 = x0 + spacing
                    val z1 = z0 + spacing
                    if (ring > 0 &&
                        max(abs(x0), abs(z0)) <= inner + 1e-3f &&
                        max(abs(x1), abs(z0)) <= inner + 1e-3f &&
                        max(abs(x0), abs(z1)) <= inner + 1e-3f &&
                        max(abs(x1), abs(z1)) <= inner + 1e-3f
                    ) {
                        continue
                    }
                    val a = baseVertex + iz * stride + ix
                    val b = a + 1
                    val c = a + stride
                    val d = c + 1
                    indices.add(a); indices.add(c); indices.add(b)
                    indices.add(b); indices.add(c); indices.add(d)
                }
            }
        }

        return Geometry(
            vertices = verts.toFloatArray(),
            indices = indices.toIntArray(),
            rings = ringCount,
            segments = segs,
            baseSpacing = baseSpacing,
            outerExtent = outer,
            ringVertices = perRing
        )
    }

    private fun smooth(edge0: Float, edge1: Float, x: Float): Float {
        val t = ((x - edge0) / (edge1 - edge0)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }
}
