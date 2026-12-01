package com.example.engine.gl

import com.example.engine.gl.VesselMeshBuilder.TriBuilder
import com.example.engine.gl.VesselMeshBuilder.addHelmSeat
import com.example.engine.gl.VesselMeshBuilder.addLoftedHullShell
import com.example.engine.gl.VesselMeshBuilder.buildLineRailMesh
import com.example.engine.model.VesselType
import com.example.engine.physics.BoatHullProfile

/**
 * Procedural 3D mesh builders for the Luxury Motor Superyacht and Container Freighter.
 */
internal object YachtAndFreighterMeshes {

    // =========================================================================
    // 3. MODERN LUXURY MOTOR SUPERYACHT (~4.0x CRUISER — 16.6m TRI-DECK)
    // =========================================================================

    fun createLuxuryYachtHull(): GlMesh {
        val spec = BoatHullProfile.specFor(VesselType.LUXURY_YACHT)
        val b = TriBuilder()
        addLoftedHullShell(b, spec.stations, capTop = true)

        b.addBox(0f, 0.64f, -8.36f, 3.40f, 0.44f, 0.92f)
        for (s in floatArrayOf(-1f, 1f)) {
            b.addBox(s * 1.66f, 1.06f, -7.65f, 0.34f, 0.76f, 1.32f)
        }
        for (i in 0 until 2) {
            val a = spec.stations[i]
            val c = spec.stations[i + 1]
            for (s in floatArrayOf(-1f, 1f)) {
                b.addOrientedQuad(
                    floatArrayOf(s * a.deckHalfW, a.deckY, a.z),
                    floatArrayOf(s * a.deckHalfW, a.deckY + 0.30f, a.z),
                    floatArrayOf(s * c.deckHalfW, c.deckY + 0.30f, c.z),
                    floatArrayOf(s * c.deckHalfW, c.deckY, c.z),
                    outwardHintX = s
                )
            }
        }
        return b.upload()
    }

    fun createLuxuryYachtSuperstructure(): GlMesh {
        val b = TriBuilder()
        b.addSlopedPrism(
            xBot = 1.84f, xTop = 1.72f,
            yBot = 1.60f, yTop = 2.94f,
            zBotFront = 4.05f, zBotBack = -5.65f,
            zTopFront = 3.45f, zTopBack = -6.55f
        )

        b.addBox(0f, 2.97f, -0.96f, 3.22f, 0.08f, 7.30f)
        b.addSlopedPrism(
            xBot = 1.62f, xTop = 1.56f,
            yBot = 2.94f, yTop = 3.34f,
            zBotFront = 2.75f, zBotBack = 2.25f,
            zTopFront = 2.49f, zTopBack = 2.15f
        )
        for (s in floatArrayOf(-1f, 1f)) {
            b.addBox(s * 1.55f, 3.14f, -1.05f, 0.14f, 0.40f, 7.10f)
            b.addBox(s * 1.24f, 3.51f, -4.56f, 0.62f, 1.14f, 0.16f)
            b.addTube(s * 1.53f, 3.33f, 2.46f, s * 1.44f, 4.08f, 1.98f, radius = 0.065f, segments = 6)
            b.addTube(s * 1.54f, 3.33f, 0.60f, s * 1.46f, 4.08f, 0.45f, radius = 0.055f, segments = 6)
            b.addTube(s * 1.54f, 3.33f, -1.55f, s * 1.46f, 4.08f, -1.70f, radius = 0.055f, segments = 6)
            b.addTube(s * 1.54f, 3.33f, -3.55f, s * 1.46f, 4.08f, -3.70f, radius = 0.055f, segments = 6)
            b.addTube(s * 1.44f, 4.06f, 1.98f, s * 1.46f, 4.06f, -4.56f, radius = 0.062f, segments = 6)
        }
        b.addTube(0f, 3.33f, 2.49f, 0f, 4.08f, 2.00f, radius = 0.042f, segments = 6)
        b.addTube(-1.45f, 4.06f, 1.98f, 1.45f, 4.06f, 1.98f, radius = 0.064f, segments = 6)

        b.addSlopedPrism(
            xBot = 1.52f, xTop = 1.48f,
            yBot = 4.04f, yTop = 4.15f,
            zBotFront = 2.04f, zBotBack = -5.45f,
            zTopFront = 1.98f, zTopBack = -5.45f
        )

        b.addSlopedPrism(
            xBot = 1.28f, xTop = 1.14f,
            yBot = 4.14f, yTop = 5.06f,
            zBotFront = 1.18f, zBotBack = -3.45f,
            zTopFront = 0.64f, zTopBack = -3.96f
        )
        b.addSlopedPrism(
            xBot = 1.38f, xTop = 1.24f,
            yBot = 5.06f, yTop = 5.24f,
            zBotFront = 0.88f, zBotBack = -4.38f,
            zTopFront = 0.72f, zTopBack = -4.18f
        )
        return b.upload()
    }

    fun createLuxuryYachtBridgeGlass(): GlMesh {
        val b = TriBuilder()
        for (s in floatArrayOf(-1f, 1f)) {
            val xIn = s * 0.045f
            val bIn = floatArrayOf(xIn, 3.34f, 2.48f)
            val bOut = floatArrayOf(s * 1.48f, 3.34f, 2.44f)
            val tOut = floatArrayOf(s * 1.40f, 4.04f, 1.98f)
            val tIn = floatArrayOf(xIn, 4.04f, 2.00f)
            b.addOrientedQuad(bIn, bOut, tOut, tIn, outwardHintZ = 1f)

            val zPtsBot = floatArrayOf(2.38f, 0.56f, -1.58f, -3.58f, -4.44f)
            val zPtsTop = floatArrayOf(1.94f, 0.42f, -1.72f, -3.72f, -4.44f)
            for (i in 0 until zPtsBot.size - 1) {
                val p0 = floatArrayOf(s * 1.53f, 3.34f, zPtsBot[i])
                val p1 = floatArrayOf(s * 1.53f, 3.34f, zPtsBot[i + 1])
                val q1 = floatArrayOf(s * 1.45f, 4.04f, zPtsTop[i + 1])
                val q0 = floatArrayOf(s * 1.45f, 4.04f, zPtsTop[i])
                b.addOrientedQuad(p0, p1, q1, q0, outwardHintX = s)
            }
        }
        return b.upload()
    }

    fun createLuxuryYachtInterior(): GlMesh {
        val b = TriBuilder()
        b.addSlopedPrism(
            xBot = 1.04f, xTop = 0.98f,
            yBot = 3.01f, yTop = 3.50f,
            zBotFront = 2.08f, zBotBack = 1.18f,
            zTopFront = 2.12f, zTopBack = 1.24f,
            cx = -0.04f
        )
        b.addSlopedPrism(
            xBot = 0.72f, xTop = 0.66f,
            yBot = 3.48f, yTop = 3.64f,
            zBotFront = 1.96f, zBotBack = 1.38f,
            zTopFront = 1.96f, zTopBack = 1.55f,
            cx = -0.34f
        )
        addHelmSeat(b, cx = -0.42f, floorY = 3.01f, cz = 0.45f, width = 0.56f, scale = 1.45f)
        addHelmSeat(b, cx = 0.46f, floorY = 3.01f, cz = 0.45f, width = 0.54f, scale = 1.42f)

        b.addBox(0.95f, 3.22f, -2.35f, 0.72f, 0.42f, 2.55f)
        b.addBox(1.24f, 3.55f, -2.35f, 0.18f, 0.44f, 2.55f)
        b.addBox(0.18f, 3.24f, -2.25f, 0.56f, 0.44f, 1.15f)
        return b.upload()
    }

    fun createLuxuryYachtDisplays(): GlMesh {
        val b = TriBuilder()
        for (dx in floatArrayOf(-0.58f, -0.14f)) {
            b.addSlopedPrism(
                xBot = 0.18f, xTop = 0.18f,
                yBot = 3.50f, yTop = 3.63f,
                zBotFront = 1.50f, zBotBack = 1.44f,
                zTopFront = 1.58f, zTopBack = 1.52f,
                cx = dx
            )
        }
        return b.upload()
    }

    fun createLuxuryYachtDetails(): GlMesh {
        val b = TriBuilder()
        for (s in floatArrayOf(-1f, 1f)) {
            b.addTube(s * 0.76f, 5.20f, -1.45f, s * 0.30f, 6.26f, -1.96f, radius = 0.085f, segments = 6)
        }
        b.addBox(0f, 6.30f, -1.96f, 1.04f, 0.16f, 0.38f)
        b.addSphere(-0.46f, 6.58f, -1.96f, 0.28f, stacks = 6, slices = 8)
        b.addSphere(0.46f, 6.58f, -1.96f, 0.28f, stacks = 6, slices = 8)
        b.addTube(0f, 6.38f, -1.96f, 0f, 7.46f, -2.22f, radius = 0.042f, segments = 5)
        b.addBox(0f, 1.94f, 5.20f, 2.08f, 0.30f, 1.62f)
        for (s in floatArrayOf(-1f, 1f)) {
            b.addTube(s * 1.60f, 1.54f, -6.28f, s * 1.58f, 2.94f, -6.36f, radius = 0.052f, segments = 5)
            b.addTube(s * 1.36f, 2.94f, -5.24f, s * 1.32f, 4.14f, -5.32f, radius = 0.048f, segments = 5)
        }
        return b.upload()
    }

    fun createLuxuryYachtRails(): GlMesh {
        val pts = arrayOf(
            floatArrayOf(0f, 2.52f, 8.48f),
            floatArrayOf(1.18f, 2.40f, 6.55f),
            floatArrayOf(1.86f, 2.26f, 3.95f),
            floatArrayOf(2.08f, 2.16f, 0.85f)
        )
        val deckY = floatArrayOf(1.98f, 1.88f, 1.76f, 1.68f)
        return buildLineRailMesh(pts, deckY)
    }

    // =========================================================================
    // 4. MODERN CONTAINER FREIGHTER (~10.0x CRUISER — 41.5m ULCS CARGO SHIP)
    // =========================================================================

    fun createContainerFreighterHull(): GlMesh {
        val spec = BoatHullProfile.specFor(VesselType.CONTAINER_FREIGHTER)
        val b = TriBuilder()
        addLoftedHullShell(b, spec.stations, capTop = true)

        b.addEllipsoid(
            cx = 0f, cy = -0.82f, cz = 21.55f,
            rx = 0.92f, ry = 0.82f, rz = 1.85f,
            stacks = 7, slices = 10
        )
        b.addSlopedPrism(
            xBot = 2.38f, xTop = 2.18f,
            yBot = 3.10f, yTop = 4.02f,
            zBotFront = 21.25f, zBotBack = 16.40f,
            zTopFront = 20.80f, zTopBack = 16.65f
        )
        for (s in floatArrayOf(-1f, 1f)) {
            b.addBox(s * 3.52f, 3.16f, 1.50f, 0.34f, 0.62f, 28.60f)
        }
        b.addBox(0f, -1.36f, -19.25f, 0.28f, 1.48f, 1.15f)
        b.addSphere(0f, -1.38f, -18.05f, 0.56f, stacks = 6, slices = 8)
        return b.upload()
    }

    fun createFreighterBridgeTower(): GlMesh {
        val b = TriBuilder()
        b.addBox(0f, 6.21f, -14.85f, 6.40f, 6.70f, 4.65f)
        b.addBox(0f, 9.60f, -14.20f, 8.80f, 0.12f, 2.85f)
        b.addBox(0f, 9.86f, -12.84f, 8.80f, 0.40f, 0.14f)
        b.addBox(0f, 10.23f, -15.54f, 8.80f, 1.14f, 0.16f)
        for (s in floatArrayOf(-1f, 1f)) {
            b.addBox(s * 4.33f, 9.86f, -14.20f, 0.14f, 0.40f, 2.84f)
        }
        for (mx in floatArrayOf(-4.33f, -2.90f, -1.45f, 0f, 1.45f, 2.90f, 4.33f)) {
            b.addBox(mx, 10.42f, -12.84f, 0.12f, 0.74f, 0.12f)
        }
        for (s in floatArrayOf(-1f, 1f)) {
            b.addBox(s * 4.33f, 10.42f, -14.18f, 0.12f, 0.74f, 0.14f)
        }
        b.addBox(0f, 10.92f, -14.24f, 8.96f, 0.26f, 2.98f)
        b.addTube(0f, 11.00f, -14.35f, 0f, 13.50f, -14.55f, radius = 0.14f, segments = 6)
        b.addBox(0f, 12.65f, -14.42f, 2.40f, 0.16f, 0.22f)
        for (s in floatArrayOf(-1f, 1f)) {
            b.addBox(s * 3.48f, 5.40f, -14.95f, 0.58f, 0.62f, 2.15f)
        }
        return b.upload()
    }

    fun createFreighterHullWindows(): GlMesh {
        val b = TriBuilder()
        for (wy in floatArrayOf(8.65f, 7.45f, 6.25f, 5.05f)) {
            b.addBox(0f, wy, -12.50f, 5.65f, 0.36f, 0.12f)
        }
        return b.upload()
    }

    fun createFreighterBridgeGlass(): GlMesh {
        val b = TriBuilder()
        val frontXSects = arrayOf(-4.26f to -2.97f, -2.83f to -1.52f, -1.38f to -0.07f, 0.07f to 1.38f, 1.52f to 2.83f, 2.97f to 4.26f)
        for ((x0, x1) in frontXSects) {
            b.addOrientedQuad(
                floatArrayOf(x0, 10.06f, -12.83f),
                floatArrayOf(x1, 10.06f, -12.83f),
                floatArrayOf(x1, 10.78f, -12.83f),
                floatArrayOf(x0, 10.78f, -12.83f),
                outwardHintZ = 1f
            )
        }
        for (s in floatArrayOf(-1f, 1f)) {
            val zSects = arrayOf(-12.90f to -14.10f, -14.26f to -15.46f)
            for ((z0, z1) in zSects) {
                b.addOrientedQuad(
                    floatArrayOf(s * 4.33f, 10.06f, z0),
                    floatArrayOf(s * 4.33f, 10.06f, z1),
                    floatArrayOf(s * 4.33f, 10.78f, z1),
                    floatArrayOf(s * 4.33f, 10.78f, z0),
                    outwardHintX = s
                )
            }
        }
        return b.upload()
    }

    fun createFreighterInterior(): GlMesh {
        val b = TriBuilder()
        b.addBox(0f, 9.86f, -13.18f, 4.90f, 0.40f, 0.56f)
        b.addSlopedPrism(
            xBot = 2.38f, xTop = 2.34f,
            yBot = 10.04f, yTop = 10.18f,
            zBotFront = -12.92f, zBotBack = -13.44f,
            zTopFront = -12.94f, zTopBack = -13.24f
        )
        for (s in floatArrayOf(-1f, 1f)) {
            b.addBox(s * 3.78f, 9.88f, -13.45f, 0.56f, 0.44f, 0.42f)
        }
        addHelmSeat(b, cx = 0f, floorY = 9.66f, cz = -13.95f, width = 0.58f, scale = 1.55f)
        addHelmSeat(b, cx = 1.45f, floorY = 9.66f, cz = -13.95f, width = 0.54f, scale = 1.45f)
        b.addBox(-1.65f, 9.86f, -14.95f, 1.30f, 0.40f, 0.72f)
        return b.upload()
    }

    fun createFreighterDisplays(): GlMesh {
        val b = TriBuilder()
        for (dx in floatArrayOf(-1.10f, 0.0f, 1.10f)) {
            b.addSlopedPrism(
                xBot = 0.24f, xTop = 0.24f,
                yBot = 10.08f, yTop = 10.22f,
                zBotFront = -13.16f, zBotBack = -13.22f,
                zTopFront = -13.08f, zTopBack = -13.14f,
                cx = dx
            )
        }
        return b.upload()
    }

    fun createFreighterFunnel(): GlMesh {
        val b = TriBuilder()
        b.addSlopedPrism(
            xBot = 1.45f, xTop = 1.12f,
            yBot = 4.60f, yTop = 11.65f,
            zBotFront = -16.85f, zBotBack = -19.10f,
            zTopFront = -17.25f, zTopBack = -19.40f
        )
        return b.upload()
    }

    fun createFreighterCargoStacks(): List<GlMesh> {
        val builders = Array(4) { TriBuilder() }
        val bayCount = 11
        val bayPitch = 2.54f
        val bayLen = 2.38f
        val startZ = -11.20f
        val colWidth = 1.04f
        val colPitch = 1.12f
        val tierH = 0.96f
        val tierPitch = 1.00f
        val baseDeckY = 2.94f

        for (bayIdx in 0 until bayCount) {
            val zc = startZ + bayIdx * bayPitch
            val cols = when (bayIdx) {
                10 -> 4
                9 -> 5
                else -> 6
            }
            val maxTiers = when {
                bayIdx == 0 -> 4
                bayIdx in 1..6 -> 6
                bayIdx in 7..8 -> 5
                bayIdx == 9 -> 4
                else -> 3
            }
            for (c in 0 until cols) {
                val xc = (c - (cols - 1) * 0.5f) * colPitch
                val edgeDrop = if (c == 0 || c == cols - 1) 1 else 0
                val stackH = (maxTiers - edgeDrop - ((bayIdx * 3 + c * 5) % 2)).coerceAtLeast(2)
                for (t in 0 until stackH) {
                    val yc = baseDeckY + (t + 0.5f) * tierPitch
                    val colorSlot = (bayIdx * 7 + c * 3 + t * 5) and 3
                    builders[colorSlot].addBox(xc, yc, zc, colWidth, tierH, bayLen)
                }
            }
        }
        return builders.map { it.upload() }
    }
}
