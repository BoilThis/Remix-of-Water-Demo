package com.example.engine.gl

import com.example.engine.physics.RockObstacle
import com.example.engine.physics.WaterSurfaceField
import com.example.engine.model.SimulationMode
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Procedural Tropical Archipelago props:
 *  - Weathered coastal timber pier with submerged barnacle-darkened pilings, deck planks,
 *    cross-stringers, mooring bollards, and solid marine collision obstacles.
 *  - Schooling tropical reef fish (3 underwater reef schools) with sleek fusiform geometry
 *    and smooth looping kinematics visible both from underwater Dive view and through refracted shallows.
 */
object ArchipelagoProps {

    const val PIER_CENTER_X = 18.5f
    const val PIER_START_Z = -15.6f
    const val PIER_END_Z = -4.0f
    const val PIER_DECK_Y = 1.18f

    data class PierMeshes(
        val deckMesh: GlMesh,
        val pilingMesh: GlMesh
    ) {
        fun destroy() {
            deckMesh.destroy()
            pilingMesh.destroy()
        }
    }

    data class ReefFishState(
        var x: Float = 0f,
        var y: Float = -1.2f,
        var z: Float = 0f,
        var yawRad: Float = 0f,
        var pitchRad: Float = 0f,
        var scale: Float = 0.24f,
        val colorR: Float = 0.96f,
        val colorG: Float = 0.72f,
        val colorB: Float = 0.16f
    )

    class ReefFishFlock(private val count: Int = 26) {
        val fish = Array(count) { i ->
            val school = i % 3
            val (r, g, b) = when (school) {
                0 -> Triple(0.98f, 0.74f, 0.14f) // Golden yellow tang
                1 -> Triple(0.16f, 0.76f, 0.94f) // Electric blue chromis
                else -> Triple(0.95f, 0.44f, 0.20f) // Coral reef anthias
            }
            ReefFishState(
                scale = 0.18f + (i % 5) * 0.028f,
                colorR = r,
                colorG = g,
                colorB = b
            )
        }

        // School centers positioned in crystal-clear sunlit shallows (near pier, central sandbar, west reef)
        private val schoolCx = floatArrayOf(15.2f, -3.5f, -16.5f)
        private val schoolCz = floatArrayOf(-5.6f, -3.2f, -4.8f)
        private val schoolRx = floatArrayOf(3.8f, 4.8f, 4.2f)
        private val schoolRz = floatArrayOf(2.6f, 3.1f, 2.8f)
        private val schoolSpeed = floatArrayOf(0.46f, 0.38f, 0.42f)

        fun update(simTime: Float, surface: WaterSurfaceField) {
            for (i in 0 until count) {
                val f = fish[i]
                val s = i % 3
                val memberIdx = i / 3
                val phase = simTime * schoolSpeed[s] + memberIdx * 0.62f + s * 2.1f
                val figure8 = sin(phase * 2f) * 0.45f
                val radialJitter = 0.72f + 0.34f * sin(memberIdx * 1.9f + simTime * 0.35f)
                val x = schoolCx[s] + cos(phase) * schoolRx[s] * radialJitter
                val z = schoolCz[s] + (sin(phase) * 0.82f + figure8 * 0.32f) * schoolRz[s] * radialJitter

                // Analytical tangent for smooth forward heading + gentle tail-swim yaw wiggle
                val dt = 0.08f
                val phase2 = phase + schoolSpeed[s] * dt
                val fig2 = sin(phase2 * 2f) * 0.45f
                val nx = schoolCx[s] + cos(phase2) * schoolRx[s] * radialJitter
                val nz = schoolCz[s] + (sin(phase2) * 0.82f + fig2 * 0.32f) * schoolRz[s] * radialJitter
                val vx = nx - x
                val vz = nz - z
                val baseYaw = atan2(vx.toDouble(), vz.toDouble()).toFloat()
                val tailWag = sin(simTime * 8.5f + i * 1.3f) * 0.11f

                val bedY = surface.getSeabedHeight(x, z, SimulationMode.COASTAL_SHORE)
                val targetY = (bedY + 0.58f + (memberIdx % 3) * 0.24f + sin(simTime * 1.4f + i) * 0.10f)
                    .coerceAtMost(-0.42f)

                f.x = x
                f.y = targetY
                f.z = z
                f.yawRad = baseYaw + tailWag
                f.pitchRad = sin(simTime * 1.4f + i) * 0.08f
            }
        }
    }

    /**
     * Solid marine collision obstacles along the timber pier pilings and T-head landing
     * so vessels glance off the dock realistically instead of clipping through wood posts.
     */
    fun pierCollisionObstacles(): List<RockObstacle> {
        val list = ArrayList<RockObstacle>(8)
        val zSteps = floatArrayOf(-14.0f, -11.6f, -9.2f, -6.8f, -4.6f)
        for (z in zSteps) {
            list.add(RockObstacle(PIER_CENTER_X, z, 1.55f))
        }
        // T-head mooring wings at seaward tip
        list.add(RockObstacle(PIER_CENTER_X - 1.65f, -4.5f, 1.15f))
        list.add(RockObstacle(PIER_CENTER_X + 1.65f, -4.5f, 1.15f))
        return list
    }

    /**
     * Builds the weathered tropical timber coastal pier:
     *  - deckMesh: individual timber deck planks, twin longitudinal stringers, edge curbs, and T-head landing
     *  - pilingMesh: cylindrical weathered pilings driven deep into the seabed + mooring bollards
     */
    fun createTimberPierMeshes(): PierMeshes {
        val deckVerts = ArrayList<Float>(4096)
        val deckIdx = ArrayList<Int>(2048)

        val pilingVerts = ArrayList<Float>(4096)
        val pilingIdx = ArrayList<Int>(2048)

        val cx = PIER_CENTER_X
        val deckY = PIER_DECK_Y
        val halfW = 1.32f

        // 1. Twin main longitudinal timber stringers under the deck
        for (sx in floatArrayOf(-0.96f, 0.96f)) {
            appendBox(
                deckVerts, deckIdx,
                cx + sx, deckY - 0.14f, (PIER_START_Z + PIER_END_Z) * 0.5f,
                0.18f, 0.20f, (PIER_END_Z - PIER_START_Z) + 0.2f
            )
        }
        // T-head transverse stringers at seaward end
        for (tz in floatArrayOf(-5.35f, -4.15f)) {
            appendBox(
                deckVerts, deckIdx,
                cx, deckY - 0.14f, tz,
                4.55f, 0.20f, 0.18f
            )
        }

        // 2. Individual weathered timber planks along main walkway (subtle spacing & micro height jitter)
        var pz = PIER_START_Z
        var plankIdx = 0
        while (pz <= -5.55f) {
            val jitterY = ((plankIdx * 19) % 5 - 2) * 0.004f
            appendBox(
                deckVerts, deckIdx,
                cx, deckY + jitterY, pz,
                halfW * 2.0f, 0.08f, 0.25f
            )
            pz += 0.295f
            plankIdx++
        }

        // 3. T-head landing deck planks (wider mooring platform at z = -5.45 .. -3.85)
        var tz = -5.38f
        while (tz <= -3.86f) {
            val jitterY = ((plankIdx * 13) % 5 - 2) * 0.004f
            appendBox(
                deckVerts, deckIdx,
                cx, deckY + jitterY, tz,
                4.65f, 0.08f, 0.25f
            )
            tz += 0.295f
            plankIdx++
        }

        // 4. Low timber side rub-rails / curbs along main pier edges
        for (sx in floatArrayOf(-halfW + 0.08f, halfW - 0.08f)) {
            appendBox(
                deckVerts, deckIdx,
                cx + sx, deckY + 0.09f, (PIER_START_Z - 5.55f) * 0.5f,
                0.12f, 0.10f, (-5.55f - PIER_START_Z)
            )
        }

        // 5. Cylindrical timber pilings driven deep into seabed (-4.8m up to deck + mooring posts)
        val pilingZPositions = floatArrayOf(-14.6f, -12.1f, -9.6f, -7.1f, -5.2f, -4.05f)
        for ((idx, zPos) in pilingZPositions.withIndex()) {
            val isTHead = zPos >= -5.4f
            val xOffsets = if (isTHead) floatArrayOf(-2.12f, -0.95f, 0.95f, 2.12f) else floatArrayOf(-1.12f, 1.12f)
            for (xOff in xOffsets) {
                val isBollardPost = isTHead && (xOff < -1.5f || xOff > 1.5f) || idx == 2 || idx == 3
                val topY = if (isBollardPost) deckY + 0.68f else deckY + 0.05f
                val bottomY = -4.6f
                appendCylinder(
                    pilingVerts, pilingIdx,
                    cx + xOff, bottomY, topY, zPos,
                    radiusBottom = 0.17f, radiusTop = 0.145f, segments = 10
                )
            }
            // Transverse tie-beam connecting each pair of pilings just below deck
            val beamW = if (isTHead) 4.45f else 2.48f
            appendBox(
                pilingVerts, pilingIdx,
                cx, deckY - 0.28f, zPos,
                beamW, 0.18f, 0.16f
            )
        }

        return PierMeshes(
            deckMesh = MeshBuilder.uploadPosNormalMesh(deckVerts.toFloatArray(), deckIdx.toIntArray()),
            pilingMesh = MeshBuilder.uploadPosNormalMesh(pilingVerts.toFloatArray(), pilingIdx.toIntArray())
        )
    }

    /**
     * Creates a sleek low-poly tropical reef fish mesh aligned along +Z (head at +Z, forked tail at -Z).
     */
    fun createReefFishMesh(): GlMesh {
        val verts = ArrayList<Float>(512)
        val indices = ArrayList<Int>(256)

        // Fusiform profile rings along Z: (z, halfWidthX, halfHeightY)
        val rings = arrayOf(
            floatArrayOf(0.55f, 0.01f, 0.015f),   // nose
            floatArrayOf(0.32f, 0.10f, 0.17f),    // head/gills
            floatArrayOf(0.05f, 0.13f, 0.24f),    // mid body
            floatArrayOf(-0.24f, 0.075f, 0.15f),  // peduncle taper
            floatArrayOf(-0.44f, 0.03f, 0.06f)    // tail root
        )
        val segs = 8
        for (r in rings.indices) {
            val z = rings[r][0]
            val rx = rings[r][1]
            val ry = rings[r][2]
            for (s in 0 until segs) {
                val a = (2.0 * PI * s / segs).toFloat()
                val ca = cos(a)
                val sa = sin(a)
                val vx = ca * rx
                val vy = sa * ry
                val nx = ca / rx.coerceAtLeast(0.02f)
                val ny = sa / ry.coerceAtLeast(0.02f)
                val nz = if (r == 0) 0.8f else if (r == rings.lastIndex) -0.4f else 0f
                val inv = 1f / sqrt(nx * nx + ny * ny + nz * nz).coerceAtLeast(1e-4f)
                verts.add(vx); verts.add(vy); verts.add(z)
                verts.add(nx * inv); verts.add(ny * inv); verts.add(nz * inv)
            }
        }
        for (r in 0 until rings.size - 1) {
            val row0 = r * segs
            val row1 = (r + 1) * segs
            for (s in 0 until segs) {
                val sn = (s + 1) % segs
                indices.add(row0 + s); indices.add(row1 + s); indices.add(row0 + sn)
                indices.add(row0 + sn); indices.add(row1 + s); indices.add(row1 + sn)
            }
        }

        // Forked caudal tail fin (double-sided thin triangles)
        appendDoubleTri(verts, indices, 0f, 0f, -0.40f, 0f, 0.22f, -0.68f, 0f, 0.02f, -0.56f, 1f, 0f, 0f)
        appendDoubleTri(verts, indices, 0f, 0f, -0.40f, 0f, -0.02f, -0.56f, 0f, -0.21f, -0.68f, 1f, 0f, 0f)
        // Dorsal fin
        appendDoubleTri(verts, indices, 0f, 0.21f, 0.16f, 0f, 0.36f, -0.10f, 0f, 0.13f, -0.24f, 1f, 0f, 0f)

        return MeshBuilder.uploadPosNormalMesh(verts.toFloatArray(), indices.toIntArray())
    }

    private fun appendDoubleTri(
        verts: ArrayList<Float>,
        indices: ArrayList<Int>,
        x0: Float, y0: Float, z0: Float,
        x1: Float, y1: Float, z1: Float,
        x2: Float, y2: Float, z2: Float,
        nx: Float, ny: Float, nz: Float
    ) {
        val base = verts.size / 6
        verts.add(x0); verts.add(y0); verts.add(z0); verts.add(nx); verts.add(ny); verts.add(nz)
        verts.add(x1); verts.add(y1); verts.add(z1); verts.add(nx); verts.add(ny); verts.add(nz)
        verts.add(x2); verts.add(y2); verts.add(z2); verts.add(nx); verts.add(ny); verts.add(nz)
        indices.add(base); indices.add(base + 1); indices.add(base + 2)

        val back = verts.size / 6
        verts.add(x0); verts.add(y0); verts.add(z0); verts.add(-nx); verts.add(-ny); verts.add(-nz)
        verts.add(x2); verts.add(y2); verts.add(z2); verts.add(-nx); verts.add(-ny); verts.add(-nz)
        verts.add(x1); verts.add(y1); verts.add(z1); verts.add(-nx); verts.add(-ny); verts.add(-nz)
        indices.add(back); indices.add(back + 1); indices.add(back + 2)
    }

    private fun appendBox(
        verts: ArrayList<Float>,
        indices: ArrayList<Int>,
        cx: Float, cy: Float, cz: Float,
        sx: Float, sy: Float, sz: Float
    ) {
        val hx = sx * 0.5f; val hy = sy * 0.5f; val hz = sz * 0.5f
        val faces = arrayOf(
            // +Y top
            floatArrayOf(
                cx - hx, cy + hy, cz - hz, cx - hx, cy + hy, cz + hz,
                cx + hx, cy + hy, cz + hz, cx + hx, cy + hy, cz - hz, 0f, 1f, 0f
            ),
            // -Y bottom
            floatArrayOf(
                cx - hx, cy - hy, cz + hz, cx - hx, cy - hy, cz - hz,
                cx + hx, cy - hy, cz - hz, cx + hx, cy - hy, cz + hz, 0f, -1f, 0f
            ),
            // +Z front
            floatArrayOf(
                cx - hx, cy - hy, cz + hz, cx + hx, cy - hy, cz + hz,
                cx + hx, cy + hy, cz + hz, cx - hx, cy + hy, cz + hz, 0f, 0f, 1f
            ),
            // -Z back
            floatArrayOf(
                cx + hx, cy - hy, cz - hz, cx - hx, cy - hy, cz - hz,
                cx - hx, cy + hy, cz - hz, cx + hx, cy + hy, cz - hz, 0f, 0f, -1f
            ),
            // +X right
            floatArrayOf(
                cx + hx, cy - hy, cz + hz, cx + hx, cy - hy, cz - hz,
                cx + hx, cy + hy, cz - hz, cx + hx, cy + hy, cz + hz, 1f, 0f, 0f
            ),
            // -X left
            floatArrayOf(
                cx - hx, cy - hy, cz - hz, cx - hx, cy - hy, cz + hz,
                cx - hx, cy + hy, cz + hz, cx - hx, cy + hy, cz - hz, -1f, 0f, 0f
            )
        )
        for (f in faces) {
            val base = verts.size / 6
            val nx = f[12]; val ny = f[13]; val nz = f[14]
            for (v in 0 until 4) {
                verts.add(f[v * 3]); verts.add(f[v * 3 + 1]); verts.add(f[v * 3 + 2])
                verts.add(nx); verts.add(ny); verts.add(nz)
            }
            indices.add(base); indices.add(base + 1); indices.add(base + 2)
            indices.add(base); indices.add(base + 2); indices.add(base + 3)
        }
    }

    private fun appendCylinder(
        verts: ArrayList<Float>,
        indices: ArrayList<Int>,
        cx: Float, y0: Float, y1: Float, cz: Float,
        radiusBottom: Float, radiusTop: Float, segments: Int
    ) {
        val base = verts.size / 6
        for (s in 0 until segments) {
            val a = (2.0 * PI * s / segments).toFloat()
            val ca = cos(a)
            val sa = sin(a)
            verts.add(cx + ca * radiusBottom); verts.add(y0); verts.add(cz + sa * radiusBottom)
            verts.add(ca); verts.add(0f); verts.add(sa)
            verts.add(cx + ca * radiusTop); verts.add(y1); verts.add(cz + sa * radiusTop)
            verts.add(ca); verts.add(0f); verts.add(sa)
        }
        for (s in 0 until segments) {
            val sn = (s + 1) % segments
            val b0 = base + s * 2
            val t0 = b0 + 1
            val b1 = base + sn * 2
            val t1 = b1 + 1
            indices.add(b0); indices.add(b1); indices.add(t0)
            indices.add(t0); indices.add(b1); indices.add(t1)
        }
        // Top cap
        val capCenter = verts.size / 6
        verts.add(cx); verts.add(y1); verts.add(cz)
        verts.add(0f); verts.add(1f); verts.add(0f)
        for (s in 0 until segments) {
            val a = (2.0 * PI * s / segments).toFloat()
            verts.add(cx + cos(a) * radiusTop); verts.add(y1); verts.add(cz + sin(a) * radiusTop)
            verts.add(0f); verts.add(1f); verts.add(0f)
        }
        for (s in 0 until segments) {
            val sn = (s + 1) % segments
            indices.add(capCenter); indices.add(capCenter + 1 + sn); indices.add(capCenter + 1 + s)
        }
    }
}
