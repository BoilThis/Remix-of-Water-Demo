package com.example.engine.gl

import android.opengl.GLES30
import com.example.engine.physics.HullStation
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Shared procedural mesh primitives, hull lofting helpers, cockpit furniture,
 * and articulated helm control builders used across all vessel classes.
 */
internal object VesselMeshBuilder {

    fun addHelmSeat(
        b: TriBuilder,
        cx: Float,
        floorY: Float,
        cz: Float,
        width: Float,
        scale: Float
    ) {
        val pedH = 0.17f * scale
        val seatY = floorY + pedH
        b.addTube(cx, floorY, cz, cx, seatY, cz, radius = 0.042f * scale, segments = 8)
        b.addBox(cx, floorY + 0.014f * scale, cz, width * 0.52f, 0.024f * scale, width * 0.52f)
        b.addBox(cx, seatY + 0.032f * scale, cz + 0.02f * scale, width, 0.065f * scale, width * 0.92f)
        b.addSlopedPrism(
            xBot = width * 0.46f,
            xTop = width * 0.40f,
            yBot = seatY + 0.05f * scale,
            yTop = seatY + 0.34f * scale,
            zBotFront = cz - width * 0.32f,
            zBotBack = cz - width * 0.46f,
            zTopFront = cz - width * 0.39f,
            zTopBack = cz - width * 0.52f,
            cx = cx
        )
        for (s in floatArrayOf(-1f, 1f)) {
            b.addBox(
                cx + s * width * 0.50f,
                seatY + 0.13f * scale,
                cz - 0.03f * scale,
                0.04f * scale,
                0.032f * scale,
                width * 0.72f
            )
        }
    }

    fun createHelmWheelMesh(
        radius: Float,
        spokeCount: Int,
        rimRadius: Float,
        hubDepth: Float
    ): GlMesh {
        val b = TriBuilder()
        b.addTube(0f, 0f, -hubDepth * 0.32f, 0f, 0f, hubDepth, radius = rimRadius * 1.65f, segments = 8)
        b.addSphere(0f, 0f, -hubDepth * 0.28f, rimRadius * 1.9f, stacks = 5, slices = 8)

        for (i in 0 until spokeCount) {
            val ang = (PI * 0.5 + 2.0 * PI * i / spokeCount).toFloat()
            b.addTube(
                0f, 0f, 0f,
                cos(ang) * radius, sin(ang) * radius, 0f,
                radius = rimRadius * 0.72f,
                segments = 6
            )
        }

        val rimSegs = 20
        for (i in 0 until rimSegs) {
            val a0 = (2.0 * PI * i / rimSegs).toFloat()
            val a1 = (2.0 * PI * (i + 1) / rimSegs).toFloat()
            b.addTube(
                cos(a0) * radius, sin(a0) * radius, 0f,
                cos(a1) * radius, sin(a1) * radius, 0f,
                radius = rimRadius,
                segments = 6
            )
        }
        return b.upload()
    }

    fun createRaceYokeMesh(halfWidth: Float, halfHeight: Float): GlMesh {
        val b = TriBuilder()
        b.addTube(0f, 0f, -0.025f, 0f, 0f, 0.08f, radius = 0.024f, segments = 8)
        b.addBox(0f, 0f, -0.008f, halfWidth * 1.65f, halfHeight * 0.56f, 0.020f)
        for (s in floatArrayOf(-1f, 1f)) {
            b.addTube(
                s * halfWidth, -halfHeight, 0f,
                s * halfWidth, halfHeight, 0f,
                radius = 0.015f,
                segments = 6
            )
        }
        return b.upload()
    }

    fun createThrottleMesh(
        leverCount: Int,
        leverHeight: Float,
        spacing: Float,
        knobWidth: Float
    ): GlMesh {
        val b = TriBuilder()
        val baseW = if (leverCount > 1) spacing + knobWidth * 0.9f else knobWidth * 0.85f
        b.addBox(0f, 0f, 0f, baseW, 0.032f, 0.08f)
        val offsets = if (leverCount > 1) floatArrayOf(-spacing * 0.5f, spacing * 0.5f) else floatArrayOf(0f)
        for (ox in offsets) {
            b.addTube(ox, 0f, 0f, ox, leverHeight, 0f, radius = 0.010f, segments = 6)
            b.addBox(ox, leverHeight, 0f, knobWidth * 0.65f, 0.024f, 0.028f)
        }
        return b.upload()
    }

    fun addLoftedHullShell(b: TriBuilder, stations: List<HullStation>, capTop: Boolean) {
        for (i in 0 until stations.size - 1) {
            val a = stations[i]
            val c = stations[i + 1]

            val aKeel = floatArrayOf(0f, a.keelY, a.z)
            val cKeel = floatArrayOf(0f, c.keelY, c.z)
            val aPortChine = floatArrayOf(a.chineHalfW, a.chineY, a.z)
            val cPortChine = floatArrayOf(c.chineHalfW, c.chineY, c.z)
            val aPortDeck = floatArrayOf(a.deckHalfW, a.deckY, a.z)
            val cPortDeck = floatArrayOf(c.deckHalfW, c.deckY, c.z)
            val aStarChine = floatArrayOf(-a.chineHalfW, a.chineY, a.z)
            val cStarChine = floatArrayOf(-c.chineHalfW, c.chineY, c.z)
            val aStarDeck = floatArrayOf(-a.deckHalfW, a.deckY, a.z)
            val cStarDeck = floatArrayOf(-c.deckHalfW, c.deckY, c.z)

            b.addOrientedQuad(aKeel, cKeel, cPortChine, aPortChine, outwardHintX = 1f, outwardHintY = -1f)
            b.addOrientedQuad(aPortChine, cPortChine, cPortDeck, aPortDeck, outwardHintX = 1f)

            b.addOrientedQuad(aKeel, aStarChine, cStarChine, cKeel, outwardHintX = -1f, outwardHintY = -1f)
            b.addOrientedQuad(aStarChine, aStarDeck, cStarDeck, cStarChine, outwardHintX = -1f)

            if (capTop) {
                b.addQuad(aStarDeck, aPortDeck, cPortDeck, cStarDeck)
            }
        }

        val bow = stations.first()
        if (bow.deckHalfW > 0.03f || bow.chineHalfW > 0.03f) {
            b.addOrientedQuad(
                floatArrayOf(-bow.chineHalfW, bow.chineY, bow.z),
                floatArrayOf(bow.chineHalfW, bow.chineY, bow.z),
                floatArrayOf(bow.deckHalfW, bow.deckY, bow.z),
                floatArrayOf(-bow.deckHalfW, bow.deckY, bow.z),
                outwardHintZ = 1f
            )
            b.addOrientedTri(
                floatArrayOf(0f, bow.keelY, bow.z),
                floatArrayOf(bow.chineHalfW, bow.chineY, bow.z),
                floatArrayOf(-bow.chineHalfW, bow.chineY, bow.z),
                outwardHintZ = 1f
            )
        }

        val stern = stations.last()
        b.addOrientedQuad(
            floatArrayOf(-stern.chineHalfW, stern.chineY, stern.z),
            floatArrayOf(-stern.deckHalfW, stern.deckY, stern.z),
            floatArrayOf(stern.deckHalfW, stern.deckY, stern.z),
            floatArrayOf(stern.chineHalfW, stern.chineY, stern.z),
            outwardHintZ = -1f
        )
        b.addOrientedTri(
            floatArrayOf(0f, stern.keelY, stern.z),
            floatArrayOf(-stern.chineHalfW, stern.chineY, stern.z),
            floatArrayOf(stern.chineHalfW, stern.chineY, stern.z),
            outwardHintZ = -1f
        )
    }

    fun addSponsonLoft(b: TriBuilder, stations: Array<FloatArray>, sideSign: Float) {
        for (i in 0 until stations.size - 1) {
            val a = stations[i]
            val c = stations[i + 1]
            val aInTop = floatArrayOf(sideSign * a[1], a[3], a[0])
            val aOutTop = floatArrayOf(sideSign * a[2], a[3] * 0.90f, a[0])
            val aOutChine = floatArrayOf(sideSign * a[2], a[4], a[0])
            val aInKeel = floatArrayOf(sideSign * (a[1] + 0.10f), a[5], a[0])

            val cInTop = floatArrayOf(sideSign * c[1], c[3], c[0])
            val cOutTop = floatArrayOf(sideSign * c[2], c[3] * 0.90f, c[0])
            val cOutChine = floatArrayOf(sideSign * c[2], c[4], c[0])
            val cInKeel = floatArrayOf(sideSign * (c[1] + 0.10f), c[5], c[0])

            b.addOrientedQuad(aInTop, aOutTop, cOutTop, cInTop, outwardHintY = 1f)
            b.addOrientedQuad(aOutTop, aOutChine, cOutChine, cOutTop, outwardHintX = sideSign)
            b.addOrientedQuad(aOutChine, aInKeel, cInKeel, cOutChine, outwardHintY = -1f)
            b.addOrientedQuad(aInKeel, aInTop, cInTop, cInKeel, outwardHintX = -sideSign)
        }
        val f = stations.first()
        b.addOrientedQuad(
            floatArrayOf(sideSign * f[1], f[3], f[0]),
            floatArrayOf(sideSign * f[2], f[3] * 0.90f, f[0]),
            floatArrayOf(sideSign * f[2], f[4], f[0]),
            floatArrayOf(sideSign * (f[1] + 0.10f), f[5], f[0]),
            outwardHintZ = 1f
        )
        val l = stations.last()
        b.addOrientedQuad(
            floatArrayOf(sideSign * l[1], l[3], l[0]),
            floatArrayOf(sideSign * (l[1] + 0.10f), l[5], l[0]),
            floatArrayOf(sideSign * l[2], l[4], l[0]),
            floatArrayOf(sideSign * l[2], l[3] * 0.90f, l[0]),
            outwardHintZ = -1f
        )
    }

    fun addBoxLoft(b: TriBuilder, stations: Array<FloatArray>) {
        for (i in 0 until stations.size - 1) {
            val a = stations[i]
            val c = stations[i + 1]
            val aTL = floatArrayOf(-a[1], a[2], a[0])
            val aTR = floatArrayOf(a[1], a[2], a[0])
            val aBL = floatArrayOf(-a[1], a[3], a[0])
            val aBR = floatArrayOf(a[1], a[3], a[0])

            val cTL = floatArrayOf(-c[1], c[2], c[0])
            val cTR = floatArrayOf(c[1], c[2], c[0])
            val cBL = floatArrayOf(-c[1], c[3], c[0])
            val cBR = floatArrayOf(c[1], c[3], c[0])

            b.addOrientedQuad(aTL, aTR, cTR, cTL, outwardHintY = 1f)
            b.addOrientedQuad(aBL, cBL, cBR, aBR, outwardHintY = -1f)
            b.addOrientedQuad(aTR, aBR, cBR, cTR, outwardHintX = 1f)
            b.addOrientedQuad(aTL, cTL, cBL, aBL, outwardHintX = -1f)
        }
        val f = stations.first()
        b.addOrientedQuad(
            floatArrayOf(-f[1], f[3], f[0]), floatArrayOf(f[1], f[3], f[0]),
            floatArrayOf(f[1], f[2], f[0]), floatArrayOf(-f[1], f[2], f[0]),
            outwardHintZ = 1f
        )
        val l = stations.last()
        b.addOrientedQuad(
            floatArrayOf(-l[1], l[3], l[0]), floatArrayOf(-l[1], l[2], l[0]),
            floatArrayOf(l[1], l[2], l[0]), floatArrayOf(l[1], l[3], l[0]),
            outwardHintZ = -1f
        )
    }

    fun buildLineRailMesh(pts: Array<FloatArray>, deckY: FloatArray): GlMesh {
        val verts = ArrayList<Float>()
        val indices = ArrayList<Int>()
        var idx = 0
        fun addSeg(ax: Float, ay: Float, az: Float, bx: Float, by: Float, bz: Float) {
            verts.add(ax); verts.add(ay); verts.add(az); verts.add(0f); verts.add(1f); verts.add(0f)
            verts.add(bx); verts.add(by); verts.add(bz); verts.add(0f); verts.add(1f); verts.add(0f)
            indices.add(idx++); indices.add(idx++)
        }
        for (side in floatArrayOf(-1f, 1f)) {
            for (i in 0 until pts.size - 1) {
                addSeg(
                    pts[i][0] * side, pts[i][1], pts[i][2],
                    pts[i + 1][0] * side, pts[i + 1][1], pts[i + 1][2]
                )
            }
            for (i in pts.indices) {
                if (i == 0 && side > 0f) continue
                addSeg(
                    pts[i][0] * side, deckY[i], pts[i][2],
                    pts[i][0] * side, pts[i][1], pts[i][2]
                )
            }
        }
        return uploadPosNormalMesh(verts.toFloatArray(), indices.toIntArray(), GLES30.GL_LINES)
    }

    internal class TriBuilder {
        private val verts = ArrayList<Float>(1024)
        private val indices = ArrayList<Int>(512)
        private var vCount = 0

        fun addTri(a: FloatArray, b: FloatArray, c: FloatArray) {
            val ux = b[0] - a[0]; val uy = b[1] - a[1]; val uz = b[2] - a[2]
            val vx = c[0] - a[0]; val vy = c[1] - a[1]; val vz = c[2] - a[2]
            var nx = uy * vz - uz * vy
            var ny = uz * vx - ux * vz
            var nz = ux * vy - uy * vx
            val len = sqrt(nx * nx + ny * ny + nz * nz)
            if (len < 1e-6f) return
            nx /= len; ny /= len; nz /= len
            emit(a, nx, ny, nz)
            emit(b, nx, ny, nz)
            emit(c, nx, ny, nz)
        }

        fun addOrientedTri(
            a: FloatArray,
            b: FloatArray,
            c: FloatArray,
            outwardHintX: Float = 0f,
            outwardHintY: Float = 0f,
            outwardHintZ: Float = 0f
        ) {
            val ux = b[0] - a[0]; val uy = b[1] - a[1]; val uz = b[2] - a[2]
            val vx = c[0] - a[0]; val vy = c[1] - a[1]; val vz = c[2] - a[2]
            val nx = uy * vz - uz * vy
            val ny = uz * vx - ux * vz
            val nz = ux * vy - uy * vx
            val dot = nx * outwardHintX + ny * outwardHintY + nz * outwardHintZ
            if (dot < 0f) addTri(a, c, b) else addTri(a, b, c)
        }

        fun addQuad(a: FloatArray, b: FloatArray, c: FloatArray, d: FloatArray) {
            addOrientedTri(a, b, c, outwardHintY = 1f)
            addOrientedTri(a, c, d, outwardHintY = 1f)
        }

        fun addOrientedQuad(
            a: FloatArray,
            b: FloatArray,
            c: FloatArray,
            d: FloatArray,
            outwardHintX: Float = 0f,
            outwardHintY: Float = 0f,
            outwardHintZ: Float = 0f
        ) {
            addOrientedTri(a, b, c, outwardHintX, outwardHintY, outwardHintZ)
            addOrientedTri(a, c, d, outwardHintX, outwardHintY, outwardHintZ)
        }

        fun addBox(cx: Float, cy: Float, cz: Float, sx: Float, sy: Float, sz: Float) {
            val hx = sx * 0.5f; val hy = sy * 0.5f; val hz = sz * 0.5f
            addSlopedPrism(
                xBot = hx, xTop = hx,
                yBot = cy - hy, yTop = cy + hy,
                zBotFront = cz + hz, zBotBack = cz - hz,
                zTopFront = cz + hz, zTopBack = cz - hz,
                cx = cx
            )
        }

        fun addTaperedBox(
            cx: Float,
            yBot: Float,
            yTop: Float,
            zFront: Float,
            zBack: Float,
            wFront: Float,
            wBack: Float
        ) {
            val hf = wFront * 0.5f
            val hb = wBack * 0.5f
            val bfl = floatArrayOf(cx - hf, yBot, zFront)
            val bfr = floatArrayOf(cx + hf, yBot, zFront)
            val bbl = floatArrayOf(cx - hb, yBot, zBack)
            val bbr = floatArrayOf(cx + hb, yBot, zBack)
            val tfl = floatArrayOf(cx - hf, yTop, zFront)
            val tfr = floatArrayOf(cx + hf, yTop, zFront)
            val tbl = floatArrayOf(cx - hb, yTop, zBack)
            val tbr = floatArrayOf(cx + hb, yTop, zBack)
            addOrientedQuad(tfl, tfr, tbr, tbl, outwardHintY = 1f)
            addOrientedQuad(bfl, bbl, bbr, bfr, outwardHintY = -1f)
            addOrientedQuad(bfl, bfr, tfr, tfl, outwardHintZ = 1f)
            addOrientedQuad(bbl, tbl, tbr, bbr, outwardHintZ = -1f)
            addOrientedQuad(bfr, bbr, tbr, tfr, outwardHintX = 1f)
            addOrientedQuad(bfl, tfl, tbl, bbl, outwardHintX = -1f)
        }

        fun addSlopedPrism(
            xBot: Float,
            xTop: Float,
            yBot: Float,
            yTop: Float,
            zBotFront: Float,
            zBotBack: Float,
            zTopFront: Float,
            zTopBack: Float,
            cx: Float = 0f
        ) {
            val bfl = floatArrayOf(cx - xBot, yBot, zBotFront)
            val bfr = floatArrayOf(cx + xBot, yBot, zBotFront)
            val bbl = floatArrayOf(cx - xBot, yBot, zBotBack)
            val bbr = floatArrayOf(cx + xBot, yBot, zBotBack)
            val tfl = floatArrayOf(cx - xTop, yTop, zTopFront)
            val tfr = floatArrayOf(cx + xTop, yTop, zTopFront)
            val tbl = floatArrayOf(cx - xTop, yTop, zTopBack)
            val tbr = floatArrayOf(cx + xTop, yTop, zTopBack)
            addOrientedQuad(tfl, tfr, tbr, tbl, outwardHintY = 1f)
            addOrientedQuad(bfl, bbl, bbr, bfr, outwardHintY = -1f)
            addOrientedQuad(bfl, bfr, tfr, tfl, outwardHintZ = 1f)
            addOrientedQuad(bbl, tbl, tbr, bbr, outwardHintZ = -1f)
            addOrientedQuad(bfr, bbr, tbr, tfr, outwardHintX = 1f)
            addOrientedQuad(bfl, tfl, tbl, bbl, outwardHintX = -1f)
        }

        fun addTube(
            ax: Float, ay: Float, az: Float,
            bx: Float, by: Float, bz: Float,
            radius: Float,
            segments: Int = 6
        ) {
            val dx = bx - ax; val dy = by - ay; val dz = bz - az
            val len = sqrt(dx * dx + dy * dy + dz * dz)
            if (len < 1e-5f) return
            val ux = dx / len; val uy = dy / len; val uz = dz / len
            val refX = if (kotlin.math.abs(uy) > 0.9f) 1f else 0f
            val refY = if (kotlin.math.abs(uy) > 0.9f) 0f else 1f
            val refZ = 0f
            var sx = uy * refZ - uz * refY
            var sy = uz * refX - ux * refZ
            var sz = ux * refY - uy * refX
            val sLen = sqrt(sx * sx + sy * sy + sz * sz).coerceAtLeast(1e-5f)
            sx /= sLen; sy /= sLen; sz /= sLen
            val tx = uy * sz - uz * sy
            val ty = uz * sx - ux * sz
            val tz = ux * sy - uy * sx

            val ringA = Array(segments) { FloatArray(3) }
            val ringB = Array(segments) { FloatArray(3) }
            for (i in 0 until segments) {
                val ang = (2.0 * PI * i / segments).toFloat()
                val ca = cos(ang) * radius
                val sa = sin(ang) * radius
                val ox = sx * ca + tx * sa
                val oy = sy * ca + ty * sa
                val oz = sz * ca + tz * sa
                ringA[i][0] = ax + ox; ringA[i][1] = ay + oy; ringA[i][2] = az + oz
                ringB[i][0] = bx + ox; ringB[i][1] = by + oy; ringB[i][2] = bz + oz
            }
            for (i in 0 until segments) {
                val next = (i + 1) % segments
                val midX = (ringA[i][0] + ringA[next][0]) * 0.5f - ax
                val midY = (ringA[i][1] + ringA[next][1]) * 0.5f - ay
                val midZ = (ringA[i][2] + ringA[next][2]) * 0.5f - az
                addOrientedQuad(ringA[i], ringA[next], ringB[next], ringB[i], midX, midY, midZ)
            }
        }

        fun addSphere(cx: Float, cy: Float, cz: Float, r: Float, stacks: Int, slices: Int) {
            addEllipsoid(cx, cy, cz, r, r, r, stacks, slices)
        }

        fun addEllipsoid(
            cx: Float, cy: Float, cz: Float,
            rx: Float, ry: Float, rz: Float,
            stacks: Int, slices: Int
        ) {
            for (i in 0 until stacks) {
                val p0 = (PI * i / stacks).toFloat()
                val p1 = (PI * (i + 1) / stacks).toFloat()
                for (j in 0 until slices) {
                    val t0 = (2.0 * PI * j / slices).toFloat()
                    val t1 = (2.0 * PI * (j + 1) / slices).toFloat()
                    val v00 = ellipPt(cx, cy, cz, rx, ry, rz, p0, t0)
                    val v10 = ellipPt(cx, cy, cz, rx, ry, rz, p1, t0)
                    val v11 = ellipPt(cx, cy, cz, rx, ry, rz, p1, t1)
                    val v01 = ellipPt(cx, cy, cz, rx, ry, rz, p0, t1)
                    val hx = (v00[0] + v11[0]) * 0.5f - cx
                    val hy = (v00[1] + v11[1]) * 0.5f - cy
                    val hz = (v00[2] + v11[2]) * 0.5f - cz
                    if (i > 0) addOrientedTri(v00, v10, v01, hx, hy, hz)
                    if (i < stacks - 1) addOrientedTri(v10, v11, v01, hx, hy, hz)
                }
            }
        }

        private fun ellipPt(
            cx: Float, cy: Float, cz: Float,
            rx: Float, ry: Float, rz: Float,
            phi: Float, theta: Float
        ): FloatArray {
            val sp = sin(phi)
            return floatArrayOf(
                cx + cos(theta) * sp * rx,
                cy + cos(phi) * ry,
                cz + sin(theta) * sp * rz
            )
        }

        private fun emit(p: FloatArray, nx: Float, ny: Float, nz: Float) {
            verts.add(p[0]); verts.add(p[1]); verts.add(p[2])
            verts.add(nx); verts.add(ny); verts.add(nz)
            indices.add(vCount++)
        }

        fun upload(): GlMesh = uploadPosNormalMesh(verts.toFloatArray(), indices.toIntArray())
    }

    private fun uploadPosNormalMesh(
        verts: FloatArray,
        indices: IntArray,
        drawMode: Int = GLES30.GL_TRIANGLES
    ): GlMesh {
        val vaos = IntArray(1)
        val bufs = IntArray(2)
        GLES30.glGenVertexArrays(1, vaos, 0)
        GLES30.glGenBuffers(2, bufs, 0)

        val fb = ByteBuffer.allocateDirect(verts.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        fb.put(verts).position(0)
        val ib = ByteBuffer.allocateDirect(indices.size * 4).order(ByteOrder.nativeOrder()).asIntBuffer()
        ib.put(indices).position(0)

        GLES30.glBindVertexArray(vaos[0])
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, bufs[0])
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, verts.size * 4, fb, GLES30.GL_STATIC_DRAW)

        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, 24, 0)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(1, 3, GLES30.GL_FLOAT, false, 24, 12)

        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, bufs[1])
        GLES30.glBufferData(GLES30.GL_ELEMENT_ARRAY_BUFFER, indices.size * 4, ib, GLES30.GL_STATIC_DRAW)

        GLES30.glBindVertexArray(0)
        return GlMesh(vaos[0], bufs[0], bufs[1], indices.size, drawMode)
    }
}
