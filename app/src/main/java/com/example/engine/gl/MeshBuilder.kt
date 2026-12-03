package com.example.engine.gl

import android.opengl.GLES30
import com.example.engine.model.SimulationMode
import com.example.engine.physics.PbfFluidSolver
import com.example.engine.physics.WaterSurfaceField
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.IntBuffer
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

data class GlMesh(
    val vao: Int,
    val vbo: Int,
    val ebo: Int,
    val indexCount: Int,
    val drawMode: Int = GLES30.GL_TRIANGLES
) {
    fun destroy() {
        val vaos = intArrayOf(vao)
        val bufs = intArrayOf(vbo, ebo)
        GLES30.glDeleteVertexArrays(1, vaos, 0)
        GLES30.glDeleteBuffers(2, bufs, 0)
    }
}

/**
 * Procedural OpenGL ES 3.0 VAO/VBO/EBO geometry builders for the circular radial water mesh,
 * tropical island cove seabed, detailed patrol cruiser (hull + sloped wheelhouse + radar arch),
 * swaying coconut palm trees, sculpted volcanic boulders, buoyant props, and SSFR fluid billboards.
 */
object MeshBuilder {

    fun createFullscreenQuad(): GlMesh {
        val verts = floatArrayOf(
            -1f, -1f,
             1f, -1f,
             1f,  1f,
            -1f,  1f
        )
        val indices = intArrayOf(0, 1, 2, 0, 2, 3)
        return uploadPos2Mesh(verts, indices)
    }

    fun createClipmapWater(rings: Int, segments: Int = 40, baseSpacing: Float = 0.55f): Pair<GlMesh, ClipmapBuilder.Geometry> {
        val geo = ClipmapBuilder.build(rings = rings, segments = segments, baseSpacing = baseSpacing)
        return uploadClipMesh(geo.vertices, geo.indices) to geo
    }

    /**
     * Adaptive circular radial water mesh concentrating vertex density near the viewer/lagoon
     * while reaching 168m out to the circular horizon with zero straight corners.
     */
    fun createWaterGrid(resolution: Int): GlMesh {
        val n = resolution.coerceIn(48, 160)
        val vertCount = (n + 1) * (n + 1)
        val verts = FloatArray(vertCount * 2)
        var vi = 0
        for (iz in 0..n) {
            val tz = (iz.toFloat() / n) * 2f - 1f
            for (ix in 0..n) {
                val tx = (ix.toFloat() / n) * 2f - 1f
                val (wx, wz) = mapToRadialDisk(tx, tz)
                verts[vi++] = wx
                verts[vi++] = wz
            }
        }
        val indices = buildGridIndices(n)
        return uploadPos2Mesh(verts, indices)
    }

    private fun mapToRadialDisk(tx: Float, tz: Float): Pair<Float, Float> {
        val dx = tx * sqrt((1f - 0.5f * tz * tz).coerceAtLeast(0f))
        val dz = tz * sqrt((1f - 0.5f * tx * tx).coerceAtLeast(0f))
        val r = sqrt(dx * dx + dz * dz)
        if (r < 1e-5f) return 0f to 0f
        // Tight near-field resolution (~0.28m spacing across lagoon & cruiser) expanding smoothly to 160m horizon
        val scaledR = r * 22f + r * r * r * 138f
        val mul = scaledR / r
        return (dx * mul) to (dz * mul)
    }

    internal fun mapToSeabedDisk(tx: Float, tz: Float): Pair<Float, Float> {
        val dx = tx * sqrt((1f - 0.5f * tz * tz).coerceAtLeast(0f))
        val dz = tz * sqrt((1f - 0.5f * tx * tx).coerceAtLeast(0f))
        val r = sqrt(dx * dx + dz * dz)
        if (r < 1e-5f) return 0f to 0f
        // Keep uniform ~1.0-1.2m vertex density across the 0..80m cove, main beach, AND steep West/East Islets
        // before stretching smoothly via r^9 across the deep underwater outer apron to the 180m horizon.
        val r3 = r * r * r
        val r9 = r3 * r3 * r3
        val scaledR = r * 100f + r9 * 80f
        val mul = scaledR / r
        return (dx * mul) to (dz * mul)
    }

    /**
     * Circular radial bathymetry seabed & tropical island mesh built from WaterSurfaceField.
     */
    fun createSeabedGrid(resolution: Int, mode: SimulationMode, surface: WaterSurfaceField): GlMesh {
        val n = resolution.coerceIn(144, 192)
        val vertCount = (n + 1) * (n + 1)
        val verts = FloatArray(vertCount * 6)
        val eps = 0.25f
        var vi = 0
        for (iz in 0..n) {
            val tz = (iz.toFloat() / n) * 2f - 1f
            for (ix in 0..n) {
                val tx = (ix.toFloat() / n) * 2f - 1f
                val (x, z) = mapToSeabedDisk(tx, tz)
                val y = surface.getSeabedHeight(x, z, mode)
                val hx = surface.getSeabedHeight(x + eps, z, mode) - surface.getSeabedHeight(x - eps, z, mode)
                val hz = surface.getSeabedHeight(x, z + eps, mode) - surface.getSeabedHeight(x, z - eps, mode)
                var nx = -hx
                var ny = 2f * eps
                var nz = -hz
                val inv = 1f / sqrt(nx * nx + ny * ny + nz * nz).coerceAtLeast(0.0001f)
                nx *= inv; ny *= inv; nz *= inv

                verts[vi++] = x; verts[vi++] = y; verts[vi++] = z
                verts[vi++] = nx; verts[vi++] = ny; verts[vi++] = nz
            }
        }
        val indices = buildGridIndices(n)
        return uploadPosNormalMesh(verts, indices)
    }

    fun createUnitCube(): GlMesh {
        val verts = floatArrayOf(
            // Front (+Z)
            -0.5f,-0.5f, 0.5f,  0f, 0f, 1f,  0.5f,-0.5f, 0.5f,  0f, 0f, 1f,
             0.5f, 0.5f, 0.5f,  0f, 0f, 1f, -0.5f, 0.5f, 0.5f,  0f, 0f, 1f,
            // Back (-Z)
             0.5f,-0.5f,-0.5f,  0f, 0f,-1f, -0.5f,-0.5f,-0.5f,  0f, 0f,-1f,
            -0.5f, 0.5f,-0.5f,  0f, 0f,-1f,  0.5f, 0.5f,-0.5f,  0f, 0f,-1f,
            // Left (-X)
            -0.5f,-0.5f,-0.5f, -1f, 0f, 0f, -0.5f,-0.5f, 0.5f, -1f, 0f, 0f,
            -0.5f, 0.5f, 0.5f, -1f, 0f, 0f, -0.5f, 0.5f,-0.5f, -1f, 0f, 0f,
            // Right (+X)
             0.5f,-0.5f, 0.5f,  1f, 0f, 0f,  0.5f,-0.5f,-0.5f,  1f, 0f, 0f,
             0.5f, 0.5f,-0.5f,  1f, 0f, 0f,  0.5f, 0.5f, 0.5f,  1f, 0f, 0f,
            // Top (+Y)
            -0.5f, 0.5f, 0.5f,  0f, 1f, 0f,  0.5f, 0.5f, 0.5f,  0f, 1f, 0f,
             0.5f, 0.5f,-0.5f,  0f, 1f, 0f, -0.5f, 0.5f,-0.5f,  0f, 1f, 0f,
            // Bottom (-Y)
            -0.5f,-0.5f,-0.5f,  0f,-1f, 0f,  0.5f,-0.5f,-0.5f,  0f,-1f, 0f,
             0.5f,-0.5f, 0.5f,  0f,-1f, 0f, -0.5f,-0.5f, 0.5f,  0f,-1f, 0f
        )
        val indices = IntArray(36)
        for (f in 0 until 6) {
            val baseV = f * 4
            val baseI = f * 6
            indices[baseI] = baseV; indices[baseI + 1] = baseV + 1; indices[baseI + 2] = baseV + 2
            indices[baseI + 3] = baseV; indices[baseI + 4] = baseV + 2; indices[baseI + 5] = baseV + 3
        }
        return uploadPosNormalMesh(verts, indices)
    }

    fun createSphere(stacks: Int = 10, slices: Int = 14): GlMesh {
        val verts = ArrayList<Float>()
        val indices = ArrayList<Int>()
        for (i in 0..stacks) {
            val phi = PI * i / stacks
            val sinPhi = sin(phi).toFloat()
            val cosPhi = cos(phi).toFloat()
            for (j in 0..slices) {
                val theta = 2.0 * PI * j / slices
                val x = (cos(theta) * sinPhi).toFloat()
                val y = cosPhi
                val z = (sin(theta) * sinPhi).toFloat()
                verts.add(x); verts.add(y); verts.add(z)
                verts.add(x); verts.add(y); verts.add(z)
            }
        }
        val stride = slices + 1
        for (i in 0 until stacks) {
            for (j in 0 until slices) {
                val a = i * stride + j
                val b = a + stride
                indices.add(a); indices.add(b); indices.add(a + 1)
                indices.add(b); indices.add(b + 1); indices.add(a + 1)
            }
        }
        return uploadPosNormalMesh(verts.toFloatArray(), indices.toIntArray())
    }

    fun createCylinder(segments: Int = 12): GlMesh {
        val profile = arrayOf(
            floatArrayOf(0.01f, -0.5f),
            floatArrayOf(0.5f, -0.5f),
            floatArrayOf(0.5f,  0.5f),
            floatArrayOf(0.01f,  0.5f)
        )
        return createLatheMesh(profile, segments)
    }

    fun createBuoyMesh(segments: Int = 16): GlMesh {
        val profile = arrayOf(
            floatArrayOf(0.01f, -0.65f),
            floatArrayOf(0.55f, -0.25f),
            floatArrayOf(0.58f,  0.12f),
            floatArrayOf(0.32f,  0.35f),
            floatArrayOf(0.16f,  0.95f),
            floatArrayOf(0.01f,  1.05f)
        )
        return createLatheMesh(profile, segments)
    }

    /**
     * Sleek smooth-shaded coastal patrol cruiser hull oriented along +Z bow with sweeping
     * Carolina bow flare, curved chine strakes, sculpted V-keel, and raised teak foredeck.
     */
    fun createBoatHull(): GlMesh {
        // 7-station lofted hull shared 1:1 with BoatHullProfile hydrodynamic physics
        val stations = com.example.engine.physics.BoatHullProfile.stations.map { s ->
            floatArrayOf(s.z, s.deckHalfW, s.deckY, s.chineHalfW, s.chineY, s.keelY)
        }.toTypedArray()

        val smoothPos = ArrayList<FloatArray>()
        val smoothNorm = ArrayList<FloatArray>()
        val smoothIdx = ArrayList<Int>()

        // Build smooth-shaded starboard & port hullsides separately from crisp deck & transom
        fun addSmoothSurface(grid: List<List<FloatArray>>, flip: Boolean) {
            val base = smoothPos.size
            val rows = grid.size
            val cols = grid[0].size
            for (r in 0 until rows) {
                for (c in 0 until cols) {
                    smoothPos.add(grid[r][c])
                    smoothNorm.add(FloatArray(3))
                }
            }
            fun accum(ia: Int, ib: Int, ic: Int) {
                val a = smoothPos[ia]; val b = smoothPos[ib]; val c = smoothPos[ic]
                val ux = b[0] - a[0]; val uy = b[1] - a[1]; val uz = b[2] - a[2]
                val vx = c[0] - a[0]; val vy = c[1] - a[1]; val vz = c[2] - a[2]
                val nx = uy * vz - uz * vy
                val ny = uz * vx - ux * vz
                val nz = ux * vy - uy * vx
                smoothNorm[ia][0] += nx; smoothNorm[ia][1] += ny; smoothNorm[ia][2] += nz
                smoothNorm[ib][0] += nx; smoothNorm[ib][1] += ny; smoothNorm[ib][2] += nz
                smoothNorm[ic][0] += nx; smoothNorm[ic][1] += ny; smoothNorm[ic][2] += nz
                smoothIdx.add(ia); smoothIdx.add(ib); smoothIdx.add(ic)
            }
            for (r in 0 until rows - 1) {
                for (c in 0 until cols - 1) {
                    val a = base + r * cols + c
                    val b = base + r * cols + c + 1
                    val d = base + (r + 1) * cols + c
                    val e = base + (r + 1) * cols + c + 1
                    if (!flip) {
                        accum(a, b, e); accum(a, e, d)
                    } else {
                        accum(a, e, b); accum(a, d, e)
                    }
                }
            }
        }

        // Starboard smooth curved hullside (deck -> mid-side -> chine -> keel)
        val stbdGrid = stations.map { s ->
            val midW = (s[1] + s[3]) * 0.54f
            val midY = (s[2] + s[4]) * 0.50f
            listOf(
                floatArrayOf(s[1], s[2], s[0]),
                floatArrayOf(midW, midY, s[0]),
                floatArrayOf(s[3], s[4], s[0]),
                floatArrayOf(0f, s[5], s[0])
            )
        }
        val portGrid = stations.map { s ->
            val midW = (s[1] + s[3]) * 0.54f
            val midY = (s[2] + s[4]) * 0.50f
            listOf(
                floatArrayOf(-s[1], s[2], s[0]),
                floatArrayOf(-midW, midY, s[0]),
                floatArrayOf(-s[3], s[4], s[0]),
                floatArrayOf(0f, s[5], s[0])
            )
        }
        addSmoothSurface(stbdGrid, flip = false)
        addSmoothSurface(portGrid, flip = true)

        // Crisp flat deck top surface + raised bow coaming + stern transom
        fun addFlatQuad(a: FloatArray, b: FloatArray, c: FloatArray, d: FloatArray) {
            val base = smoothPos.size
            val ux = b[0] - a[0]; val uy = b[1] - a[1]; val uz = b[2] - a[2]
            val vx = c[0] - a[0]; val vy = c[1] - a[1]; val vz = c[2] - a[2]
            var nx = uy * vz - uz * vy
            var ny = uz * vx - ux * vz
            var nz = ux * vy - uy * vx
            val inv = 1f / sqrt(nx * nx + ny * ny + nz * nz).coerceAtLeast(0.0001f)
            nx *= inv; ny *= inv; nz *= inv
            val pts = arrayOf(a, b, c, d)
            for (p in pts) {
                smoothPos.add(p)
                smoothNorm.add(floatArrayOf(nx, ny, nz))
            }
            smoothIdx.add(base); smoothIdx.add(base + 1); smoothIdx.add(base + 2)
            smoothIdx.add(base); smoothIdx.add(base + 2); smoothIdx.add(base + 3)
        }

        for (i in 0 until stations.size - 1) {
            val s0 = stations[i]; val s1 = stations[i + 1]
            addFlatQuad(
                floatArrayOf(-s0[1], s0[2], s0[0]),
                floatArrayOf( s0[1], s0[2], s0[0]),
                floatArrayOf( s1[1], s1[2], s1[0]),
                floatArrayOf(-s1[1], s1[2], s1[0])
            )
        }

        // Close transom stern
        val st = stations.last()
        addFlatQuad(
            floatArrayOf( st[1], st[2], st[0]),
            floatArrayOf( st[3], st[4], st[0]),
            floatArrayOf(-st[3], st[4], st[0]),
            floatArrayOf(-st[1], st[2], st[0])
        )
        addFlatQuad(
            floatArrayOf( st[3], st[4], st[0]),
            floatArrayOf(0f, st[5], st[0]),
            floatArrayOf(0f, st[5], st[0]),
            floatArrayOf(-st[3], st[4], st[0])
        )

        val outVerts = FloatArray(smoothPos.size * 6)
        for (i in smoothPos.indices) {
            val p = smoothPos[i]
            val n = smoothNorm[i]
            val inv = 1f / sqrt(n[0] * n[0] + n[1] * n[1] + n[2] * n[2]).coerceAtLeast(0.0001f)
            val base = i * 6
            outVerts[base] = p[0]; outVerts[base + 1] = p[1]; outVerts[base + 2] = p[2]
            outVerts[base + 3] = n[0] * inv; outVerts[base + 4] = n[1] * inv; outVerts[base + 5] = n[2] * inv
        }
        return uploadPosNormalMesh(outVerts, smoothIdx.toIntArray())
    }

    /**
     * Stainless steel bow pulpit & foredeck guard-rail for the patrol cruiser.
     */
    fun createBoatRailMesh(): GlMesh {
        val pts = arrayOf(
            // Top continuous rail around bow
            floatArrayOf(-0.80f, 0.74f, 0.35f),
            floatArrayOf(-0.68f, 0.80f, 1.15f),
            floatArrayOf(-0.38f, 0.86f, 1.78f),
            floatArrayOf( 0.00f, 0.90f, 2.26f),
            floatArrayOf( 0.38f, 0.86f, 1.78f),
            floatArrayOf( 0.68f, 0.80f, 1.15f),
            floatArrayOf( 0.80f, 0.74f, 0.35f),
            // Deck stanchion bases
            floatArrayOf(-0.82f, 0.50f, 0.35f),
            floatArrayOf(-0.70f, 0.57f, 1.15f),
            floatArrayOf(-0.40f, 0.64f, 1.78f),
            floatArrayOf( 0.00f, 0.72f, 2.26f),
            floatArrayOf( 0.40f, 0.64f, 1.78f),
            floatArrayOf( 0.70f, 0.57f, 1.15f),
            floatArrayOf( 0.82f, 0.50f, 0.35f)
        )
        val edges = intArrayOf(
            0, 1, 1, 2, 2, 3, 3, 4, 4, 5, 5, 6,
            0, 7, 1, 8, 2, 9, 3, 10, 4, 11, 5, 12, 6, 13
        )
        val verts = FloatArray(pts.size * 6)
        for (i in pts.indices) {
            verts[i * 6] = pts[i][0]; verts[i * 6 + 1] = pts[i][1]; verts[i * 6 + 2] = pts[i][2]
            verts[i * 6 + 3] = 0f; verts[i * 6 + 4] = 1f; verts[i * 6 + 5] = 0f
        }
        return uploadPosNormalMesh(verts, edges, drawMode = GLES30.GL_LINES)
    }

    /**
     * Sloped marine wheelhouse pilot cabin with angled panoramic windshield.
     */
    fun createBoatCabin(): GlMesh {
        val fBot = 0.62f; val fTop = 0.36f
        val rBot = -0.62f; val rTop = -0.58f
        val wBot = 0.56f; val wTop = 0.46f
        val yBot = 0.0f; val yTop = 0.56f

        val p0 = floatArrayOf(-wBot, yBot, fBot); val p1 = floatArrayOf( wBot, yBot, fBot)
        val p2 = floatArrayOf( wBot, yBot, rBot); val p3 = floatArrayOf(-wBot, yBot, rBot)
        val p4 = floatArrayOf(-wTop, yTop, fTop); val p5 = floatArrayOf( wTop, yTop, fTop)
        val p6 = floatArrayOf( wTop, yTop, rTop); val p7 = floatArrayOf(-wTop, yTop, rTop)

        val tris = ArrayList<FloatArray>()
        fun addQuad(a: FloatArray, b: FloatArray, c: FloatArray, d: FloatArray) {
            tris.add(a); tris.add(b); tris.add(c)
            tris.add(a); tris.add(c); tris.add(d)
        }
        addQuad(p0, p1, p5, p4) // Sloped windshield front
        addQuad(p1, p2, p6, p5) // Starboard side
        addQuad(p2, p3, p7, p6) // Aft bulkhead
        addQuad(p3, p0, p4, p7) // Port side
        addQuad(p4, p5, p6, p7) // Cabin roof
        return buildFlatShadedMesh(tris)
    }

    /**
     * Curved tapered coconut palm trunk (variant 0 = classic curved, 1 = tall sweeping lean, 2 = compact coastal palm).
     */
    fun createPalmTrunkMesh(variant: Int = 0): GlMesh {
        val rings = 9
        val segs = 8
        val verts = ArrayList<Float>()
        val indices = ArrayList<Int>()
        val height = when (variant) {
            1 -> 5.2f
            2 -> 3.0f
            else -> 4.1f
        }
        val leanX = when (variant) {
            1 -> 1.38f
            2 -> 0.52f
            else -> 0.85f
        }
        val baseRad = when (variant) {
            1 -> 0.23f
            2 -> 0.19f
            else -> 0.24f
        }

        for (r in 0..rings) {
            val t = r.toFloat() / rings
            val y = t * height
            val bendX = t * t * leanX + sin(t * PI.toFloat()) * (if (variant == 1) 0.18f else 0.05f)
            val bendZ = sin(t * PI.toFloat() * 0.7f) * (if (variant == 2) -0.22f else 0.25f)
            val radius = (baseRad * (1f - t * 0.62f)) * (1f + 0.07f * sin(r * 2.8f))

            for (s in 0..segs) {
                val a = (2.0 * PI * s / segs).toFloat()
                val c = cos(a); val sn = sin(a)
                verts.add(bendX + c * radius)
                verts.add(y)
                verts.add(bendZ + sn * radius)
                verts.add(c); verts.add(0.12f); verts.add(sn)
            }
        }
        val stride = segs + 1
        for (r in 0 until rings) {
            for (s in 0 until segs) {
                val a = r * stride + s
                val b = a + stride
                indices.add(a); indices.add(a + 1); indices.add(b)
                indices.add(b); indices.add(a + 1); indices.add(b + 1)
            }
        }
        return uploadPosNormalMesh(verts.toFloatArray(), indices.toIntArray())
    }

    /**
     * Multi-tier radiating crown of arched palm fronds matched to trunk [variant], plus a coconut cluster.
     */
    fun createPalmFrondsMesh(variant: Int = 0): GlMesh {
        val height = when (variant) {
            1 -> 5.2f
            2 -> 3.0f
            else -> 4.1f
        }
        val crownX = when (variant) {
            1 -> 1.38f
            2 -> 0.52f
            else -> 0.85f
        }
        val crownY = height - 0.02f
        val crownZ = sin(PI.toFloat() * 0.7f) * (if (variant == 2) -0.22f else 0.25f)

        val tris = ArrayList<FloatArray>()
        fun addTier(frondCount: Int, phaseOff: Float, baseLen: Float, liftAmt: Float, droopScale: Float, bladeW: Float) {
            for (f in 0 until frondCount) {
                val angle = (2.0 * PI * f / frondCount + phaseOff + (if (f % 2 == 0) 0.12 else -0.07)).toFloat()
                val dirX = cos(angle); val dirZ = sin(angle)
                val sideX = -dirZ; val sideZ = dirX
                val length = baseLen * (if (f % 2 == 0) 1.07f else 0.91f)
                val lift = liftAmt * (if (f % 2 == 0) 0.94f else 1.12f)

                val steps = 6
                for (s in 0 until steps) {
                    val t0 = s.toFloat() / steps
                    val t1 = (s + 1).toFloat() / steps
                    val r0 = t0 * length; val r1 = t1 * length
                    val y0 = crownY + lift * t0 - droopScale * t0 * t0
                    val y1 = crownY + lift * t1 - droopScale * t1 * t1
                    val w0 = sin(t0 * PI.toFloat()).coerceAtLeast(0.07f) * bladeW
                    val w1 = sin(t1 * PI.toFloat()).coerceAtLeast(0.025f) * bladeW
                    val droop0 = w0 * 0.36f; val droop1 = w1 * 0.36f

                    val spine0 = floatArrayOf(crownX + dirX * r0, y0, crownZ + dirZ * r0)
                    val spine1 = floatArrayOf(crownX + dirX * r1, y1, crownZ + dirZ * r1)
                    val left0 = floatArrayOf(spine0[0] - sideX * w0, y0 - droop0, spine0[2] - sideZ * w0)
                    val left1 = floatArrayOf(spine1[0] - sideX * w1, y1 - droop1, spine1[2] - sideZ * w1)
                    val right0 = floatArrayOf(spine0[0] + sideX * w0, y0 - droop0, spine0[2] + sideZ * w0)
                    val right1 = floatArrayOf(spine1[0] + sideX * w1, y1 - droop1, spine1[2] + sideZ * w1)

                    tris.add(spine0); tris.add(left0); tris.add(left1)
                    tris.add(spine0); tris.add(left1); tris.add(spine1)
                    tris.add(spine0); tris.add(right1); tris.add(right0)
                    tris.add(spine0); tris.add(spine1); tris.add(right1)
                }
            }
        }
        when (variant) {
            1 -> {
                addTier(frondCount = 8, phaseOff = 0.2f, baseLen = 3.05f, liftAmt = 0.96f, droopScale = 1.85f, bladeW = 0.45f)
                addTier(frondCount = 5, phaseOff = 0.6f, baseLen = 2.15f, liftAmt = 1.56f, droopScale = 1.38f, bladeW = 0.34f)
            }
            2 -> {
                addTier(frondCount = 6, phaseOff = 0.35f, baseLen = 2.25f, liftAmt = 0.95f, droopScale = 1.35f, bladeW = 0.42f)
                addTier(frondCount = 4, phaseOff = 0.85f, baseLen = 1.65f, liftAmt = 1.38f, droopScale = 1.05f, bladeW = 0.32f)
            }
            else -> {
                addTier(frondCount = 7, phaseOff = 0.0f, baseLen = 2.75f, liftAmt = 0.88f, droopScale = 1.65f, bladeW = 0.44f)
                addTier(frondCount = 4, phaseOff = 0.44f, baseLen = 1.95f, liftAmt = 1.48f, droopScale = 1.32f, bladeW = 0.35f)
            }
        }
        return buildFlatShadedMesh(tris)
    }

    /**
     * Fanned multi-blade coastal sea-oat & dune grass tuft mesh (~0.75m tall) for upper beach berms.
     */
    fun createDuneGrassMesh(): GlMesh {
        val tris = ArrayList<FloatArray>()
        val bladeCount = 14
        for (b in 0 until bladeCount) {
            val a = (2.0 * PI * b / bladeCount + (b % 3) * 0.17).toFloat()
            val dirX = cos(a)
            val dirZ = sin(a)
            val sideX = -dirZ
            val sideZ = dirX
            val baseOffR = 0.04f + (b % 3) * 0.045f
            val bx = dirX * baseOffR
            val bz = dirZ * baseOffR
            val bladeH = 0.56f + (b % 4) * 0.11f
            val reach = 0.34f + (b % 3) * 0.14f
            val droop = 0.14f + (b % 3) * 0.06f
            val baseW = 0.048f

            val steps = 3
            for (s in 0 until steps) {
                val t0 = s.toFloat() / steps
                val t1 = (s + 1).toFloat() / steps
                val r0 = t0 * t0 * reach
                val r1 = t1 * t1 * reach
                val y0 = bladeH * t0 - droop * t0 * t0 * t0
                val y1 = bladeH * t1 - droop * t1 * t1 * t1
                val w0 = baseW * (1f - t0 * 0.85f)
                val w1 = baseW * (1f - t1 * 0.96f)

                val p0L = floatArrayOf(bx + dirX * r0 - sideX * w0, y0, bz + dirZ * r0 - sideZ * w0)
                val p0R = floatArrayOf(bx + dirX * r0 + sideX * w0, y0, bz + dirZ * r0 + sideZ * w0)
                val p1L = floatArrayOf(bx + dirX * r1 - sideX * w1, y1, bz + dirZ * r1 - sideZ * w1)
                val p1R = floatArrayOf(bx + dirX * r1 + sideX * w1, y1, bz + dirZ * r1 + sideZ * w1)
                tris.add(p0L); tris.add(p0R); tris.add(p1R)
                tris.add(p0L); tris.add(p1R); tris.add(p1L)
            }
        }
        return buildFlatShadedMesh(tris)
    }

    /**
     * Natural small-to-medium coastal stone mesh (variant 0 = wave-rounded river/beach cobble, 1 = angular shore stone).
     */
    fun createCoastalStoneMesh(variant: Int = 0): GlMesh {
        val stacks = 8
        val slices = 12
        val stride = slices + 1
        val vertCount = (stacks + 1) * stride
        val pos = Array(vertCount) { FloatArray(3) }
        val norm = Array(vertCount) { FloatArray(3) }

        for (i in 0..stacks) {
            val phi = PI * i / stacks
            val sinPhi = sin(phi).toFloat()
            val cosPhi = cos(phi).toFloat()
            for (j in 0..slices) {
                val theta = 2.0 * PI * j / slices
                val bx = (cos(theta) * sinPhi).toFloat()
                val by = cosPhi * (if (variant == 0) 0.56f else 0.66f)
                val bz = (sin(theta) * sinPhi).toFloat()
                val disp = if (variant == 0) {
                    1.0f + 0.10f * sin(bx * 2.4f + bz * 1.9f) + 0.06f * cos(bz * 3.8f - by * 2.5f)
                } else {
                    1.0f + 0.16f * sin(bx * 3.4f - bz * 2.9f) * cos(by * 3.1f) + 0.08f * cos(bx * 5.2f + by * 4.4f)
                }
                val idx = i * stride + j
                pos[idx][0] = bx * disp
                pos[idx][1] = by * disp
                pos[idx][2] = bz * disp
            }
        }

        val indices = ArrayList<Int>(stacks * slices * 6)
        fun accumTri(ia: Int, ib: Int, ic: Int) {
            indices.add(ia); indices.add(ib); indices.add(ic)
            val a = pos[ia]; val b = pos[ib]; val c = pos[ic]
            val ux = b[0] - a[0]; val uy = b[1] - a[1]; val uz = b[2] - a[2]
            val vx = c[0] - a[0]; val vy = c[1] - a[1]; val vz = c[2] - a[2]
            val nx = uy * vz - uz * vy
            val ny = uz * vx - ux * vz
            val nz = ux * vy - uy * vx
            norm[ia][0] += nx; norm[ia][1] += ny; norm[ia][2] += nz
            norm[ib][0] += nx; norm[ib][1] += ny; norm[ib][2] += nz
            norm[ic][0] += nx; norm[ic][1] += ny; norm[ic][2] += nz
        }
        for (i in 0 until stacks) {
            for (j in 0 until slices) {
                val a = i * stride + j
                val b = (i + 1) * stride + j
                val c = i * stride + (j + 1)
                val d = (i + 1) * stride + (j + 1)
                accumTri(a, b, c)
                accumTri(b, d, c)
            }
        }
        for (i in 0..stacks) {
            val first = i * stride
            val last = i * stride + slices
            for (k in 0..2) {
                val sum = norm[first][k] + norm[last][k]
                norm[first][k] = sum
                norm[last][k] = sum
            }
        }
        val verts = FloatArray(vertCount * 6)
        for (v in 0 until vertCount) {
            val p = pos[v]; val n = norm[v]
            val inv = 1f / sqrt(n[0] * n[0] + n[1] * n[1] + n[2] * n[2]).coerceAtLeast(0.0001f)
            val base = v * 6
            verts[base] = p[0]; verts[base + 1] = p[1]; verts[base + 2] = p[2]
            verts[base + 3] = n[0] * inv; verts[base + 4] = n[1] * inv; verts[base + 5] = n[2] * inv
        }
        return uploadPosNormalMesh(verts, indices.toIntArray())
    }

    /**
     * High-detail stratified jagged coastal basalt boulder with volcanic ledges and wave-cut ridges.
     */
    fun createCoastalRockMesh(): GlMesh {
        val stacks = 12
        val slices = 20
        val stride = slices + 1
        val vertCount = (stacks + 1) * stride
        val pos = Array(vertCount) { FloatArray(3) }
        val norm = Array(vertCount) { FloatArray(3) }

        for (i in 0..stacks) {
            val phi = PI * i / stacks
            val sinPhi = sin(phi).toFloat()
            val cosPhi = cos(phi).toFloat()
            for (j in 0..slices) {
                val theta = 2.0 * PI * j / slices
                val bx = (cos(theta) * sinPhi).toFloat()
                // Slightly flattened top shelf + broad anchored volcanic base
                val rawBy = cosPhi * 0.72f
                val by = if (rawBy > 0.32f) 0.32f + (rawBy - 0.32f) * 0.62f else rawBy
                val bz = (sin(theta) * sinPhi).toFloat()
                // Multi-octave angular basalt ridges + horizontal stratification ledges
                val strata = 0.075f * sin(by * 11.5f + bx * 1.8f)
                val crag1 = 0.17f * sin(bx * 3.1f + bz * 2.7f) * cos(by * 3.4f - bx * 2.1f)
                val crag2 = 0.09f * cos(bz * 5.4f - by * 4.2f + bx * 2.8f)
                val crag3 = 0.045f * sin(bx * 8.2f - bz * 7.6f)
                val disp = 1.0f + crag1 + crag2 + crag3 + strata
                val baseFlare = 1.0f + (1.0f - (by + 0.72f).coerceIn(0f, 1.44f) / 1.44f) * 0.24f
                val idx = i * stride + j
                pos[idx][0] = bx * disp * baseFlare
                pos[idx][1] = by * (1.0f + crag1 * 0.5f)
                pos[idx][2] = bz * disp * baseFlare
            }
        }

        val indices = ArrayList<Int>(stacks * slices * 6)
        fun accumTri(ia: Int, ib: Int, ic: Int) {
            indices.add(ia); indices.add(ib); indices.add(ic)
            val a = pos[ia]; val b = pos[ib]; val c = pos[ic]
            val ux = b[0] - a[0]; val uy = b[1] - a[1]; val uz = b[2] - a[2]
            val vx = c[0] - a[0]; val vy = c[1] - a[1]; val vz = c[2] - a[2]
            val nx = uy * vz - uz * vy
            val ny = uz * vx - ux * vz
            val nz = ux * vy - uy * vx
            norm[ia][0] += nx; norm[ia][1] += ny; norm[ia][2] += nz
            norm[ib][0] += nx; norm[ib][1] += ny; norm[ib][2] += nz
            norm[ic][0] += nx; norm[ic][1] += ny; norm[ic][2] += nz
        }

        for (i in 0 until stacks) {
            for (j in 0 until slices) {
                val a = i * stride + j
                val b = (i + 1) * stride + j
                val c = i * stride + (j + 1)
                val d = (i + 1) * stride + (j + 1)
                accumTri(a, b, c)
                accumTri(b, d, c)
            }
        }

        // Stitch seam normals so j == 0 and j == slices match seamlessly
        for (i in 0..stacks) {
            val first = i * stride
            val last = i * stride + slices
            for (k in 0..2) {
                val sum = norm[first][k] + norm[last][k]
                norm[first][k] = sum
                norm[last][k] = sum
            }
        }

        val verts = FloatArray(vertCount * 6)
        for (v in 0 until vertCount) {
            val p = pos[v]
            val n = norm[v]
            val inv = 1f / sqrt(n[0] * n[0] + n[1] * n[1] + n[2] * n[2]).coerceAtLeast(0.0001f)
            val base = v * 6
            verts[base] = p[0]; verts[base + 1] = p[1]; verts[base + 2] = p[2]
            verts[base + 3] = n[0] * inv; verts[base + 4] = n[1] * inv; verts[base + 5] = n[2] * inv
        }
        return uploadPosNormalMesh(verts, indices.toIntArray())
    }

    fun createTankWireframe(): GlMesh {
        val hx = PbfFluidSolver.HALF_X
        val h = PbfFluidSolver.TANK_HEIGHT
        val hz = PbfFluidSolver.HALF_Z
        val p = arrayOf(
            floatArrayOf(-hx, 0f, -hz), floatArrayOf(hx, 0f, -hz),
            floatArrayOf(hx, 0f, hz), floatArrayOf(-hx, 0f, hz),
            floatArrayOf(-hx, h, -hz), floatArrayOf(hx, h, -hz),
            floatArrayOf(hx, h, hz), floatArrayOf(-hx, h, hz)
        )
        val edges = intArrayOf(
            0, 1, 1, 2, 2, 3, 3, 0,
            4, 5, 5, 6, 6, 7, 7, 4,
            0, 4, 1, 5, 2, 6, 3, 7
        )
        val verts = FloatArray(8 * 6)
        for (i in 0 until 8) {
            verts[i * 6] = p[i][0]; verts[i * 6 + 1] = p[i][1]; verts[i * 6 + 2] = p[i][2]
            verts[i * 6 + 3] = 0f; verts[i * 6 + 4] = 1f; verts[i * 6 + 5] = 0f
        }
        return uploadPosNormalMesh(verts, edges, drawMode = GLES30.GL_LINES)
    }

    private fun buildFlatShadedMesh(triPoints: List<FloatArray>): GlMesh {
        val outVerts = FloatArray(triPoints.size * 6)
        val outIdx = IntArray(triPoints.size)
        for (t in 0 until triPoints.size step 3) {
            val a = triPoints[t]; val b = triPoints[t + 1]; val c = triPoints[t + 2]
            val ux = b[0] - a[0]; val uy = b[1] - a[1]; val uz = b[2] - a[2]
            val vx = c[0] - a[0]; val vy = c[1] - a[1]; val vz = c[2] - a[2]
            var nx = uy * vz - uz * vy
            var ny = uz * vx - ux * vz
            var nz = ux * vy - uy * vx
            val len = sqrt(nx * nx + ny * ny + nz * nz).coerceAtLeast(0.0001f)
            nx /= len; ny /= len; nz /= len

            val pts = arrayOf(a, b, c)
            for (k in 0..2) {
                val base = (t + k) * 6
                outVerts[base] = pts[k][0]; outVerts[base + 1] = pts[k][1]; outVerts[base + 2] = pts[k][2]
                outVerts[base + 3] = nx; outVerts[base + 4] = ny; outVerts[base + 5] = nz
                outIdx[t + k] = t + k
            }
        }
        return uploadPosNormalMesh(outVerts, outIdx)
    }

    private fun createLatheMesh(profile: Array<FloatArray>, segments: Int): GlMesh {
        val verts = ArrayList<Float>()
        val indices = ArrayList<Int>()
        for (pIdx in profile.indices) {
            val r = profile[pIdx][0]
            val y = profile[pIdx][1]
            for (s in 0..segments) {
                val angle = (2.0 * PI * s / segments).toFloat()
                val c = cos(angle)
                val sn = sin(angle)
                verts.add(r * c); verts.add(y); verts.add(r * sn)
                verts.add(c); verts.add(0.25f); verts.add(sn)
            }
        }
        val stride = segments + 1
        for (pIdx in 0 until profile.size - 1) {
            for (s in 0 until segments) {
                val a = pIdx * stride + s
                val b = a + stride
                indices.add(a); indices.add(a + 1); indices.add(b)
                indices.add(b); indices.add(a + 1); indices.add(b + 1)
            }
        }
        return uploadPosNormalMesh(verts.toFloatArray(), indices.toIntArray())
    }

    private fun buildGridIndices(n: Int): IntArray {
        val indices = IntArray(n * n * 6)
        var ii = 0
        val stride = n + 1
        for (iz in 0 until n) {
            for (ix in 0 until n) {
                val a = iz * stride + ix
                val b = a + 1
                val c = a + stride
                val d = c + 1
                indices[ii++] = a; indices[ii++] = c; indices[ii++] = b
                indices[ii++] = b; indices[ii++] = c; indices[ii++] = d
            }
        }
        return indices
    }

    private fun uploadClipMesh(verts: FloatArray, indices: IntArray): GlMesh {
        val vaos = IntArray(1)
        val bufs = IntArray(2)
        GLES30.glGenVertexArrays(1, vaos, 0)
        GLES30.glGenBuffers(2, bufs, 0)

        GLES30.glBindVertexArray(vaos[0])
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, bufs[0])
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, verts.size * 4, toFloatBuffer(verts), GLES30.GL_STATIC_DRAW)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 4, GLES30.GL_FLOAT, false, 24, 0)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(1, 2, GLES30.GL_FLOAT, false, 24, 16)

        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, bufs[1])
        GLES30.glBufferData(GLES30.GL_ELEMENT_ARRAY_BUFFER, indices.size * 4, toIntBuffer(indices), GLES30.GL_STATIC_DRAW)

        GLES30.glBindVertexArray(0)
        return GlMesh(vaos[0], bufs[0], bufs[1], indices.size)
    }

    private fun uploadPos2Mesh(verts: FloatArray, indices: IntArray): GlMesh {
        val vaos = IntArray(1)
        val bufs = IntArray(2)
        GLES30.glGenVertexArrays(1, vaos, 0)
        GLES30.glGenBuffers(2, bufs, 0)

        GLES30.glBindVertexArray(vaos[0])
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, bufs[0])
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, verts.size * 4, toFloatBuffer(verts), GLES30.GL_STATIC_DRAW)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 8, 0)

        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, bufs[1])
        GLES30.glBufferData(GLES30.GL_ELEMENT_ARRAY_BUFFER, indices.size * 4, toIntBuffer(indices), GLES30.GL_STATIC_DRAW)

        GLES30.glBindVertexArray(0)
        return GlMesh(vaos[0], bufs[0], bufs[1], indices.size)
    }

    internal fun uploadPosNormalMesh(
        verts: FloatArray,
        indices: IntArray,
        drawMode: Int = GLES30.GL_TRIANGLES
    ): GlMesh {
        val vaos = IntArray(1)
        val bufs = IntArray(2)
        GLES30.glGenVertexArrays(1, vaos, 0)
        GLES30.glGenBuffers(2, bufs, 0)

        GLES30.glBindVertexArray(vaos[0])
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, bufs[0])
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, verts.size * 4, toFloatBuffer(verts), GLES30.GL_STATIC_DRAW)

        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, 24, 0)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(1, 3, GLES30.GL_FLOAT, false, 24, 12)

        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, bufs[1])
        GLES30.glBufferData(GLES30.GL_ELEMENT_ARRAY_BUFFER, indices.size * 4, toIntBuffer(indices), GLES30.GL_STATIC_DRAW)

        GLES30.glBindVertexArray(0)
        return GlMesh(vaos[0], bufs[0], bufs[1], indices.size, drawMode)
    }

    fun toFloatBuffer(data: FloatArray): FloatBuffer =
        ByteBuffer.allocateDirect(data.size * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .apply {
                put(data)
                position(0)
            }

    private fun toIntBuffer(data: IntArray): IntBuffer =
        ByteBuffer.allocateDirect(data.size * 4)
            .order(ByteOrder.nativeOrder())
            .asIntBuffer()
            .apply {
                put(data)
                position(0)
            }
}
