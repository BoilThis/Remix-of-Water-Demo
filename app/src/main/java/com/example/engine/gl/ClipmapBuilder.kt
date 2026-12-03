package com.example.engine.gl

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.round

/**
 * World-locked concentric ocean geometry clipmap with GPU-translated L-trim stitching.
 *
 * Every ring `r` snaps independently to its own `2 * spacing(r)` world lattice so NO vertex on
 * ANY ring ever swims or boils when the camera or boat moves. Each outer ring (`r > 0`) omits a
 * `(2q + 1) x (2q + 1)` interior cutout and fills the exact 1-cell parity gap around Ring `r - 1`
 * using two pure-translation L-trim strips (preserving CCW winding, zero cracks, zero overlap,
 * single `glDrawElements` draw call).
 */
object ClipmapBuilder {

    const val TRIM_NONE = 0
    const val TRIM_VERTICAL = 1
    const val TRIM_HORIZONTAL = 2
    const val VERTEX_STRIDE_FLOATS = 6 // localX, localZ, deltaCoarseX, deltaCoarseZ, ring, trimRole

    data class Vertex(
        val ring: Int,
        val x: Float,
        val z: Float,
        val coarseX: Float,
        val coarseZ: Float,
        val morph: Float,
        val trimRole: Int = TRIM_NONE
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
    ) {
        val halfSegments: Int get() = segments / 2
        val morphEnd: Float get() = ((halfSegments - 2f) / halfSegments.toFloat()).coerceIn(0.68f, 0.90f)
        val morphStart: Float get() = (morphEnd * 0.72f).coerceAtLeast(0.58f)

        /**
         * Exact CPU twin of the vertex shader's per-ring world-locked placement + L-trim translation
         * + continuous camera-distance skirt morphing (used for JVM seam & zero-swimming tests).
         */
        fun evalWorldPosition(v: Vertex, camX: Float, camZ: Float): Pair<Float, Float> {
            val spacing = baseSpacing * (1 shl v.ring)
            val coarse = spacing * 2f
            val q = halfSegments / 2
            val ox = floor(camX / coarse) * coarse
            val oz = floor(camZ / coarse) * coarse

            var lx = v.x
            var lz = v.z
            if (v.trimRole != TRIM_NONE && v.ring > 0) {
                val innerCoarse = spacing // 2 * (spacing / 2)
                val innerOx = floor(camX / innerCoarse) * innerCoarse
                val innerOz = floor(camZ / innerCoarse) * innerCoarse
                val offX = if ((innerOx - ox) > spacing * 0.5f) 1f else 0f
                val offZ = if ((innerOz - oz) > spacing * 0.5f) 1f else 0f
                if (v.trimRole == TRIM_VERTICAL) {
                    lx += (if (offX < 0.5f) q else -q) * spacing
                } else {
                    lx += offX * spacing
                    lz += (if (offZ < 0.5f) q else -q) * spacing
                }
            }

            val baseX = ox + lx
            val baseZ = oz + lz
            val extent = halfSegments * spacing
            val radial = max(abs(baseX - camX), abs(baseZ - camZ)) / extent
            val m = if (v.ring == rings - 1 || v.trimRole != TRIM_NONE) {
                0f
            } else {
                smooth(morphStart, morphEnd, radial)
            }
            val wx = baseX + (v.coarseX - v.x) * m
            val wz = baseZ + (v.coarseZ - v.z) * m
            return wx to wz
        }
    }

    fun build(rings: Int = 7, segments: Int = 40, baseSpacing: Float = 0.55f): Geometry {
        val ringCount = rings.coerceIn(1, 8)
        // Multiple of 4 guarantees even halfSegments and exact integer quarter q = half / 2
        val segs = segments.coerceIn(12, 96).let { ((it / 4) * 4).coerceAtLeast(12) }
        val half = segs / 2
        val q = half / 2
        val stride = segs + 1
        val verts = ArrayList<Float>(ringCount * (stride * stride + 6 * (2 * q + 2)) * VERTEX_STRIDE_FLOATS)
        val indices = ArrayList<Int>(ringCount * segs * segs * 6)
        val perRing = ArrayList<List<Vertex>>(ringCount)
        var outer = baseSpacing

        fun emitVertex(
            ringVerts: MutableList<Vertex>,
            ring: Int,
            x: Float,
            z: Float,
            cx: Float,
            cz: Float,
            morph: Float,
            trimRole: Int
        ): Int {
            val idx = verts.size / VERTEX_STRIDE_FLOATS
            ringVerts.add(Vertex(ring, x, z, cx, cz, morph, trimRole))
            verts.add(x)
            verts.add(z)
            verts.add(cx - x)
            verts.add(cz - z)
            verts.add(ring.toFloat())
            verts.add(trimRole.toFloat())
            return idx
        }

        for (ring in 0 until ringCount) {
            val spacing = baseSpacing * (1 shl ring)
            val extent = half * spacing
            outer = extent
            val coarse = spacing * 2f
            val ringVerts = ArrayList<Vertex>(stride * stride + 4 * (2 * q + 2))
            val baseVertex = verts.size / VERTEX_STRIDE_FLOATS

            // 1. Main concentric ring grid covering [-half .. +half] x [-half .. +half]
            for (iz in 0..segs) {
                for (ix in 0..segs) {
                    val x = (ix - half) * spacing
                    val z = (iz - half) * spacing
                    val radial = max(abs(x), abs(z)) / extent
                    val morph = if (ring == ringCount - 1) 0f else smooth(0.68f, 1f, radial)
                    val cx = round(x / coarse) * coarse
                    val cz = round(z / coarse) * coarse
                    emitVertex(ringVerts, ring, x, z, cx, cz, morph, TRIM_NONE)
                }
            }

            // Omit [-q, q + 1] x [-q, q + 1] interior cutout for outer rings (covered by Ring r-1 + L-trim)
            for (iz in 0 until segs) {
                val gz0 = iz - half
                for (ix in 0 until segs) {
                    val gx0 = ix - half
                    if (ring > 0 && gx0 >= -q && gx0 <= q && gz0 >= -q && gz0 <= q) {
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

            // 2. GPU-translated 1-cell L-trim strips for Ring r > 0 (pure translation -> CCW winding preserved!)
            if (ring > 0) {
                // Vertical strip: local x in [0, 1], local z in [-q, q + 1] (1 quad wide x 2q+1 quads tall)
                val vRows = 2 * q + 1
                val vBase = verts.size / VERTEX_STRIDE_FLOATS
                for (rz in 0..vRows) {
                    val z = (rz - q) * spacing
                    for (rx in 0..1) {
                        val x = rx * spacing
                        emitVertex(ringVerts, ring, x, z, x, z, 0f, TRIM_VERTICAL)
                    }
                }
                for (rz in 0 until vRows) {
                    val a = vBase + rz * 2
                    val b = a + 1
                    val c = a + 2
                    val d = c + 1
                    indices.add(a); indices.add(c); indices.add(b)
                    indices.add(b); indices.add(c); indices.add(d)
                }

                // Horizontal strip: local x in [-q, q], local z in [0, 1] (2q quads wide x 1 quad tall)
                val hCols = 2 * q
                val hStride = hCols + 1
                val hBase = verts.size / VERTEX_STRIDE_FLOATS
                for (rz in 0..1) {
                    val z = rz * spacing
                    for (rx in 0..hCols) {
                        val x = (rx - q) * spacing
                        emitVertex(ringVerts, ring, x, z, x, z, 0f, TRIM_HORIZONTAL)
                    }
                }
                for (rx in 0 until hCols) {
                    val a = hBase + rx
                    val b = a + 1
                    val c = a + hStride
                    val d = c + 1
                    indices.add(a); indices.add(c); indices.add(b)
                    indices.add(b); indices.add(c); indices.add(d)
                }
            }

            perRing.add(ringVerts)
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
