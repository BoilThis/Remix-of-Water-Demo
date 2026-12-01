package com.example.engine.gl

import com.example.engine.gl.VesselMeshBuilder.TriBuilder
import com.example.engine.gl.VesselMeshBuilder.addBoxLoft
import com.example.engine.gl.VesselMeshBuilder.addHelmSeat
import com.example.engine.gl.VesselMeshBuilder.addLoftedHullShell
import com.example.engine.gl.VesselMeshBuilder.addSponsonLoft
import com.example.engine.gl.VesselMeshBuilder.buildLineRailMesh
import com.example.engine.model.VesselType
import com.example.engine.physics.BoatHullProfile

/**
 * Procedural 3D mesh builders for the Patrol Cruiser and Unlimited Racing Hydroplane.
 */
internal object CruiserAndHydroMeshes {

    // =========================================================================
    // 1. OVERHAULED OFFSHORE PILOTHOUSE PATROL CRUISER / SPORTFISHER
    // =========================================================================

    fun createPatrolCruiserHull(): GlMesh {
        val spec = BoatHullProfile.specFor(VesselType.PATROL_CRUISER)
        val b = TriBuilder()
        addLoftedHullShell(b, spec.stations, capTop = false)

        for (i in 0 until 3) {
            val a = spec.stations[i]
            val c = spec.stations[i + 1]
            b.addQuad(
                floatArrayOf(-a.deckHalfW, a.deckY, a.z),
                floatArrayOf(a.deckHalfW, a.deckY, a.z),
                floatArrayOf(c.deckHalfW, c.deckY, c.z),
                floatArrayOf(-c.deckHalfW, c.deckY, c.z)
            )
        }

        val gunwaleThickness = 0.13f
        val cockpitFloorY = 0.25f
        for (i in 3 until spec.stations.size - 1) {
            val a = spec.stations[i]
            val c = spec.stations[i + 1]
            val aInW = (a.deckHalfW - gunwaleThickness).coerceAtLeast(0.45f)
            val cInW = (c.deckHalfW - gunwaleThickness).coerceAtLeast(0.42f)
            val aCoamY = a.deckY + 0.13f
            val cCoamY = c.deckY + 0.13f

            b.addQuad(
                floatArrayOf(-aInW, cockpitFloorY, a.z),
                floatArrayOf(aInW, cockpitFloorY, a.z),
                floatArrayOf(cInW, cockpitFloorY, c.z),
                floatArrayOf(-cInW, cockpitFloorY, c.z)
            )

            for (sSign in floatArrayOf(1f, -1f)) {
                val axOut = sSign * a.deckHalfW
                val axIn = sSign * aInW
                val cxOut = sSign * c.deckHalfW
                val cxIn = sSign * cInW
                b.addOrientedQuad(
                    floatArrayOf(axOut, a.deckY, a.z),
                    floatArrayOf(axOut, aCoamY, a.z),
                    floatArrayOf(cxOut, cCoamY, c.z),
                    floatArrayOf(cxOut, c.deckY, c.z),
                    outwardHintX = sSign
                )
                b.addQuad(
                    floatArrayOf(if (sSign > 0) axIn else axOut, aCoamY, a.z),
                    floatArrayOf(if (sSign > 0) axOut else axIn, aCoamY, a.z),
                    floatArrayOf(if (sSign > 0) cxOut else cxIn, cCoamY, c.z),
                    floatArrayOf(if (sSign > 0) cxIn else cxOut, cCoamY, c.z)
                )
                b.addOrientedQuad(
                    floatArrayOf(axIn, aCoamY, a.z),
                    floatArrayOf(axIn, cockpitFloorY, a.z),
                    floatArrayOf(cxIn, cockpitFloorY, c.z),
                    floatArrayOf(cxIn, cCoamY, c.z),
                    outwardHintX = -sSign
                )
            }
        }

        val stern = spec.stations.last()
        b.addBox(0f, 0.40f, stern.z + 0.08f, stern.deckHalfW * 1.94f, 0.28f, 0.16f)
        b.addBox(0f, 0.17f, stern.z - 0.14f, stern.chineHalfW * 1.88f, 0.10f, 0.28f)
        b.addTaperedBox(
            cx = 0f,
            yBot = 0.69f, yTop = 0.76f,
            zFront = 2.54f, zBack = 2.04f,
            wFront = 0.14f, wBack = 0.34f
        )
        return b.upload()
    }

    fun createPatrolCruiserCabin(): GlMesh {
        val b = TriBuilder()
        b.addBox(0f, 0.285f, 0.04f, 1.14f, 0.05f, 1.24f)
        b.addSlopedPrism(
            xBot = 0.62f, xTop = 0.44f,
            yBot = 0.45f, yTop = 0.67f,
            zBotFront = 1.38f, zBotBack = 0.62f,
            zTopFront = 1.24f, zTopBack = 0.66f
        )
        b.addSlopedPrism(
            xBot = 0.60f, xTop = 0.60f,
            yBot = 0.31f, yTop = 0.68f,
            zBotFront = 0.64f, zBotBack = 0.52f,
            zTopFront = 0.67f, zTopBack = 0.54f
        )
        for (s in floatArrayOf(-1f, 1f)) {
            b.addBox(s * 0.59f, 0.495f, 0.02f, 0.06f, 0.37f, 1.24f)
            b.addBox(s * 0.41f, 0.73f, -0.57f, 0.36f, 0.84f, 0.06f)
            b.addTube(s * 0.57f, 0.67f, 0.65f, s * 0.54f, 1.15f, 0.75f, radius = 0.026f, segments = 6)
            b.addTube(s * 0.58f, 0.67f, 0.04f, s * 0.55f, 1.15f, 0.06f, radius = 0.022f, segments = 6)
            b.addTube(s * 0.57f, 0.67f, -0.55f, s * 0.54f, 1.15f, -0.53f, radius = 0.026f, segments = 6)
            b.addTube(s * 0.54f, 1.14f, 0.75f, s * 0.54f, 1.14f, -0.55f, radius = 0.025f, segments = 6)
        }
        b.addTube(0f, 0.67f, 0.66f, 0f, 1.15f, 0.76f, radius = 0.018f, segments = 6)
        b.addTube(-0.55f, 1.14f, 0.75f, 0.55f, 1.14f, 0.75f, radius = 0.026f, segments = 6)
        return b.upload()
    }

    fun createPatrolCruiserGlass(): GlMesh {
        val b = TriBuilder()
        for (s in floatArrayOf(-1f, 1f)) {
            val xIn = s * 0.018f
            val xOutB = s * 0.55f
            val xOutT = s * 0.525f
            val bIn = floatArrayOf(xIn, 0.68f, 0.66f)
            val bOut = floatArrayOf(xOutB, 0.68f, 0.65f)
            val tOut = floatArrayOf(xOutT, 1.14f, 0.75f)
            val tIn = floatArrayOf(xIn, 1.14f, 0.76f)
            b.addOrientedQuad(bIn, bOut, tOut, tIn, outwardHintZ = 1f)

            val fBot = floatArrayOf(s * 0.58f, 0.68f, 0.62f)
            val mBot = floatArrayOf(s * 0.58f, 0.68f, 0.05f)
            val aBot = floatArrayOf(s * 0.58f, 0.68f, -0.52f)
            val fTop = floatArrayOf(s * 0.545f, 1.14f, 0.72f)
            val mTop = floatArrayOf(s * 0.545f, 1.14f, 0.07f)
            val aTop = floatArrayOf(s * 0.545f, 1.14f, -0.51f)
            b.addOrientedQuad(fBot, mBot, mTop, fTop, outwardHintX = s)
            b.addOrientedQuad(mBot, aBot, aTop, mTop, outwardHintX = s)
        }
        return b.upload()
    }

    fun createPatrolCruiserInterior(): GlMesh {
        val b = TriBuilder()
        b.addSlopedPrism(
            xBot = 0.28f, xTop = 0.26f,
            yBot = 0.31f, yTop = 0.67f,
            zBotFront = 0.56f, zBotBack = 0.22f,
            zTopFront = 0.58f, zTopBack = 0.26f,
            cx = -0.26f
        )
        b.addSlopedPrism(
            xBot = 0.22f, xTop = 0.20f,
            yBot = 0.65f, yTop = 0.76f,
            zBotFront = 0.54f, zBotBack = 0.31f,
            zTopFront = 0.54f, zTopBack = 0.42f,
            cx = -0.22f
        )
        b.addBox(0.36f, 0.49f, 0.40f, 0.34f, 0.36f, 0.30f)

        addHelmSeat(b, cx = -0.22f, floorY = 0.31f, cz = -0.18f, width = 0.28f, scale = 1.0f)
        addHelmSeat(b, cx = 0.28f, floorY = 0.31f, cz = -0.16f, width = 0.26f, scale = 0.94f)
        return b.upload()
    }

    fun createPatrolCruiserDisplays(): GlMesh {
        val b = TriBuilder()
        b.addSlopedPrism(
            xBot = 0.085f, xTop = 0.085f,
            yBot = 0.68f, yTop = 0.75f,
            zBotFront = 0.385f, zBotBack = 0.355f,
            zTopFront = 0.425f, zTopBack = 0.395f,
            cx = -0.20f
        )
        b.addSlopedPrism(
            xBot = 0.042f, xTop = 0.042f,
            yBot = 0.68f, yTop = 0.735f,
            zBotFront = 0.385f, zBotBack = 0.36f,
            zTopFront = 0.42f, zTopBack = 0.395f,
            cx = -0.35f
        )
        return b.upload()
    }

    fun createPatrolCruiserHardtop(): GlMesh {
        val b = TriBuilder()
        b.addSlopedPrism(
            xBot = 0.66f, xTop = 0.58f,
            yBot = 1.15f, yTop = 1.23f,
            zBotFront = 0.90f, zBotBack = -1.16f,
            zTopFront = 0.80f, zTopBack = -1.08f
        )
        b.addSlopedPrism(
            xBot = 0.34f, xTop = 0.28f,
            yBot = 1.23f, yTop = 1.31f,
            zBotFront = 0.42f, zBotBack = -0.35f,
            zTopFront = 0.34f, zTopBack = -0.30f
        )
        return b.upload()
    }

    fun createPatrolCruiserRigging(): GlMesh {
        val b = TriBuilder()
        for (s in floatArrayOf(-1f, 1f)) {
            b.addTube(
                s * 0.76f, 0.54f, -1.26f,
                s * 0.58f, 1.16f, -1.06f,
                radius = 0.026f, segments = 6
            )
            b.addTube(
                s * 0.52f, 1.22f, -0.52f,
                s * 0.36f, 1.56f, -0.76f,
                radius = 0.032f, segments = 6
            )
            b.addTube(
                s * 0.60f, 1.21f, -0.32f,
                s * 1.48f, 1.76f, -1.68f,
                radius = 0.016f, segments = 5
            )
        }
        b.addTube(-0.38f, 1.56f, -0.76f, 0.38f, 1.56f, -0.76f, radius = 0.032f, segments = 6)
        b.addBox(0f, 1.64f, -0.76f, 0.22f, 0.11f, 0.16f)
        b.addBox(0f, 1.72f, -0.76f, 0.74f, 0.06f, 0.09f)
        b.addTube(0f, 1.56f, -0.82f, 0f, 2.02f, -0.92f, radius = 0.015f, segments = 5)
        return b.upload()
    }

    fun createPatrolCruiserRails(): GlMesh {
        val pts = arrayOf(
            floatArrayOf(0f, 0.96f, 2.48f),
            floatArrayOf(0.46f, 0.88f, 1.76f),
            floatArrayOf(0.78f, 0.79f, 1.08f),
            floatArrayOf(0.92f, 0.72f, 0.35f)
        )
        val deckY = floatArrayOf(0.75f, 0.66f, 0.58f, 0.50f)
        return buildLineRailMesh(pts, deckY)
    }

    fun createSculptedOutboard(): GlMesh {
        val b = TriBuilder()
        b.addSlopedPrism(
            xBot = 0.12f, xTop = 0.10f,
            yBot = 0.06f, yTop = 0.34f,
            zBotFront = 0.17f, zBotBack = -0.17f,
            zTopFront = 0.13f, zTopBack = -0.14f
        )
        b.addTaperedBox(0f, -0.34f, 0.06f, 0.08f, -0.10f, 0.09f, 0.12f)
        b.addBox(0f, -0.22f, -0.02f, 0.22f, 0.025f, 0.24f)
        b.addBox(0f, -0.36f, -0.04f, 0.09f, 0.10f, 0.26f)
        return b.upload()
    }

    // =========================================================================
    // 2. UNLIMITED RACING HYDROPLANE (~0.75x CRUISER — 3.10m COMPACT PICKLEFORK)
    // =========================================================================

    fun createHydroplaneHull(): GlMesh {
        val b = TriBuilder()
        for (s in floatArrayOf(1f, -1f)) {
            val sStations = arrayOf(
                floatArrayOf( 1.70f, 0.39f, 0.65f, 0.15f, 0.06f,  0.00f),
                floatArrayOf( 1.22f, 0.35f, 0.77f, 0.21f, 0.03f, -0.10f),
                floatArrayOf( 0.62f, 0.32f, 0.79f, 0.23f, 0.02f, -0.12f),
                floatArrayOf( 0.08f, 0.31f, 0.66f, 0.22f, 0.04f, -0.05f),
                floatArrayOf(-0.36f, 0.30f, 0.50f, 0.19f, 0.07f,  0.01f)
            )
            addSponsonLoft(b, sStations, s)
        }

        val noseStations = arrayOf(
            floatArrayOf(0.94f, 0.38f, 0.17f, 0.04f),
            floatArrayOf(0.52f, 0.40f, 0.24f, 0.03f)
        )
        addBoxLoft(b, noseStations)

        b.addSlopedPrism(
            xBot = 0.25f, xTop = 0.25f,
            yBot = 0.01f, yTop = 0.075f,
            zBotFront = 0.54f, zBotBack = -0.22f,
            zTopFront = 0.54f, zTopBack = -0.22f
        )
        for (s in floatArrayOf(-1f, 1f)) {
            b.addSlopedPrism(
                xBot = 0.105f, xTop = 0.10f,
                yBot = 0.02f, yTop = 0.25f,
                zBotFront = 0.54f, zBotBack = -0.24f,
                zTopFront = 0.54f, zTopBack = -0.24f,
                cx = s * 0.31f
            )
        }

        val aftFuselageStations = arrayOf(
            floatArrayOf(-0.22f, 0.42f, 0.28f, -0.01f),
            floatArrayOf(-0.50f, 0.45f, 0.32f, -0.05f),
            floatArrayOf(-0.98f, 0.48f, 0.29f, -0.08f),
            floatArrayOf(-1.40f, 0.45f, 0.21f, -0.07f)
        )
        addBoxLoft(b, aftFuselageStations)

        b.addSlopedPrism(
            xBot = 0.18f, xTop = 0.13f,
            yBot = 0.19f, yTop = 0.43f,
            zBotFront = -0.24f, zBotBack = -1.20f,
            zTopFront = -0.30f, zTopBack = -1.10f
        )

        for (s in floatArrayOf(-1f, 1f)) {
            val xIn = s * 0.41f
            val xOut = s * 0.47f
            val xMin = minOf(xIn, xOut)
            val xMax = maxOf(xIn, xOut)
            val p00 = floatArrayOf(xMin, 0.17f, -0.48f)
            val p10 = floatArrayOf(xMax, 0.17f, -0.48f)
            val p01 = floatArrayOf(xMin, 0.17f, -1.40f)
            val p11 = floatArrayOf(xMax, 0.17f, -1.40f)
            val t00 = floatArrayOf(xMin, 0.72f, -0.96f)
            val t10 = floatArrayOf(xMax, 0.72f, -0.96f)
            val t01 = floatArrayOf(xMin, 0.72f, -1.40f)
            val t11 = floatArrayOf(xMax, 0.72f, -1.40f)
            b.addOrientedQuad(p00, p01, t01, t00, outwardHintX = -1f)
            b.addOrientedQuad(p10, t10, t11, p11, outwardHintX = 1f)
            b.addQuad(t00, t10, t11, t01)
            b.addOrientedQuad(p00, t00, t10, p10, outwardHintZ = 1f)
            b.addOrientedQuad(p01, p11, t11, t01, outwardHintZ = -1f)
        }
        return b.upload()
    }

    fun createHydroplaneTurnFin(): GlMesh {
        val b = TriBuilder()
        b.addBox(cx = 0.49f, cy = -0.05f, cz = 0.58f, sx = 0.08f, sy = 0.11f, sz = 0.28f)
        val xMin = 0.48f
        val xMax = 0.505f
        val tF = floatArrayOf(xMin, -0.06f, 0.70f); val tFR = floatArrayOf(xMax, -0.06f, 0.70f)
        val tB = floatArrayOf(xMin, -0.06f, 0.45f); val tBR = floatArrayOf(xMax, -0.06f, 0.45f)
        val bF = floatArrayOf(xMin, -0.22f, 0.62f); val bFR = floatArrayOf(xMax, -0.22f, 0.62f)
        val bB = floatArrayOf(xMin, -0.22f, 0.44f); val bBR = floatArrayOf(xMax, -0.22f, 0.44f)
        b.addOrientedQuad(tF, tB, bB, bF, outwardHintX = -1f)
        b.addOrientedQuad(tFR, bFR, bBR, tBR, outwardHintX = 1f)
        b.addOrientedQuad(bF, bB, bBR, bFR, outwardHintY = -1f)
        b.addOrientedQuad(tF, bF, bFR, tFR, outwardHintZ = 1f)
        b.addOrientedQuad(tB, tBR, bBR, bB, outwardHintZ = -1f)
        return b.upload()
    }

    fun createHydroplaneCanopyFrame(): GlMesh {
        val b = TriBuilder()
        for (s in floatArrayOf(-1f, 1f)) {
            b.addTube(s * 0.21f, 0.23f, 0.68f, s * 0.21f, 0.23f, -0.24f, radius = 0.015f, segments = 6)
            b.addTube(s * 0.205f, 0.23f, 0.44f, s * 0.125f, 0.475f, 0.34f, radius = 0.013f, segments = 6)
            b.addTube(s * 0.205f, 0.23f, -0.22f, s * 0.125f, 0.475f, -0.14f, radius = 0.016f, segments = 6)
        }
        b.addTube(-0.125f, 0.475f, 0.34f, 0.125f, 0.475f, 0.34f, radius = 0.013f, segments = 6)
        b.addTube(-0.125f, 0.475f, -0.14f, 0.125f, 0.475f, -0.14f, radius = 0.016f, segments = 6)
        return b.upload()
    }

    fun createHydroplaneCanopyGlass(): GlMesh {
        val b = TriBuilder()
        val bfl = floatArrayOf(-0.205f, 0.225f, 0.68f)
        val bfr = floatArrayOf( 0.205f, 0.225f, 0.68f)
        val bbl = floatArrayOf(-0.205f, 0.225f, -0.24f)
        val bbr = floatArrayOf( 0.205f, 0.225f, -0.24f)
        val tfl = floatArrayOf(-0.12f, 0.475f, 0.38f)
        val tfr = floatArrayOf( 0.12f, 0.475f, 0.38f)
        val tbl = floatArrayOf(-0.12f, 0.475f, -0.14f)
        val tbr = floatArrayOf( 0.12f, 0.475f, -0.14f)
        b.addOrientedQuad(tfl, tfr, tbr, tbl, outwardHintY = 1f)
        b.addOrientedQuad(bfl, bfr, tfr, tfl, outwardHintZ = 1f)
        b.addOrientedQuad(bfr, bbr, tbr, tfr, outwardHintX = 1f)
        b.addOrientedQuad(bfl, tfl, tbl, bbl, outwardHintX = -1f)
        b.addOrientedQuad(bbl, tbl, tbr, bbr, outwardHintZ = -1f)
        return b.upload()
    }

    fun createHydroplaneInterior(): GlMesh {
        val b = TriBuilder()
        b.addBox(0f, 0.105f, -0.02f, 0.24f, 0.055f, 0.24f)
        b.addSlopedPrism(
            xBot = 0.12f, xTop = 0.10f,
            yBot = 0.11f, yTop = 0.34f,
            zBotFront = -0.09f, zBotBack = -0.16f,
            zTopFront = -0.14f, zTopBack = -0.20f
        )
        for (s in floatArrayOf(-1f, 1f)) {
            b.addBox(s * 0.145f, 0.15f, 0.04f, 0.045f, 0.09f, 0.28f)
        }
        b.addSlopedPrism(
            xBot = 0.17f, xTop = 0.14f,
            yBot = 0.12f, yTop = 0.26f,
            zBotFront = 0.50f, zBotBack = 0.31f,
            zTopFront = 0.48f, zTopBack = 0.34f
        )
        return b.upload()
    }

    fun createHydroplaneDisplays(): GlMesh {
        val b = TriBuilder()
        b.addSlopedPrism(
            xBot = 0.068f, xTop = 0.068f,
            yBot = 0.225f, yTop = 0.275f,
            zBotFront = 0.345f, zBotBack = 0.32f,
            zTopFront = 0.365f, zTopBack = 0.34f,
            cx = 0f
        )
        return b.upload()
    }

    fun createHydroplaneWings(): GlMesh {
        val b = TriBuilder()
        b.addSlopedPrism(
            xBot = 0.51f, xTop = 0.49f,
            yBot = 0.65f, yTop = 0.71f,
            zBotFront = -0.97f, zBotBack = -1.37f,
            zTopFront = -1.02f, zTopBack = -1.37f
        )
        b.addSlopedPrism(
            xBot = 0.44f, xTop = 0.42f,
            yBot = 0.10f, yTop = 0.15f,
            zBotFront = 1.44f, zBotBack = 1.17f,
            zTopFront = 1.40f, zTopBack = 1.17f
        )
        return b.upload()
    }
}
