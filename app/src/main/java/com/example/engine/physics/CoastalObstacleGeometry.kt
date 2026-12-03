package com.example.engine.physics

import com.example.engine.model.SimulationMode
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pure geometric coastal obstacle footprint shared by the 2D Saint-Venant SWE bed,
 * the 256x256 sub-grid potential-flow obstacle deflection map, and the 3-stage impact splash solver.
 */
data class CoastalObstacleFootprint(
    val x: Float,
    val z: Float,
    val rx: Float,
    val rz: Float,
    val crownY: Float,
    val baseY: Float,
    val yawRad: Float = 0f,
    val isVerticalWall: Boolean = false
) {
    /** Approximate slope steepness [0=flat cobble .. 1=vertical piling/wall] derived from geometry. */
    val verticality: Float
        get() {
            if (isVerticalWall) return 1.0f
            val h = (crownY - baseY).coerceAtLeast(0.05f)
            val r = ((rx + rz) * 0.5f).coerceAtLeast(0.15f)
            return (h / (h + r * 0.85f)).coerceIn(0.18f, 0.96f)
        }
}

/**
 * Canonical geometry generator for coastal boulders, shoreline cobbles, and timber pier pilings
 * in the Coastal Shore domain so both the GPU renderer and headless JVM physics tests share
 * identical obstacle topography with zero hardcoded splash/flow presets.
 */
object CoastalObstacleGeometry {

    const val PIER_CENTER_X = 18.5f
    const val PIER_DECK_Y = 1.18f

    private data class RawBoulder(val x: Float, val z: Float, val sx: Float, val sy: Float, val sz: Float, val yawDeg: Float)

    private val rawBoulders = listOf(
        RawBoulder(-33.5f, -7.2f, 2.20f, 1.35f, 1.85f, 18f),
        RawBoulder(-38.8f, -9.4f, 2.65f, 1.60f, 2.15f, 74f),
        RawBoulder(-43.5f, -12.6f, 2.10f, 1.28f, 1.75f, 132f),
        RawBoulder(34.2f, -6.8f, 2.25f, 1.38f, 1.90f, 142f),
        RawBoulder(39.6f, -8.8f, 2.70f, 1.65f, 2.20f, 210f),
        RawBoulder(44.2f, -12.2f, 2.05f, 1.24f, 1.70f, 265f),
        RawBoulder(-22.5f, -12.8f, 1.45f, 0.88f, 1.25f, 45f),
        RawBoulder(23.5f, -12.2f, 1.55f, 0.94f, 1.30f, 300f),
        RawBoulder(-27.8f, -5.6f, 1.85f, 1.25f, 1.65f, 35f),
        RawBoulder(-32.8f, -4.4f, 2.25f, 1.48f, 1.95f, 112f),
        RawBoulder(28.2f, -5.4f, 1.90f, 1.28f, 1.70f, 224f),
        RawBoulder(33.2f, -4.2f, 2.30f, 1.50f, 2.00f, 308f),
        RawBoulder(-47.2f, 23.8f, 2.45f, 1.55f, 2.05f, 42f),
        RawBoulder(-63.4f, 10.6f, 2.55f, 1.58f, 2.15f, 195f),
        RawBoulder(-43.2f, 17.8f, 2.05f, 1.38f, 1.80f, 88f),
        RawBoulder(-45.8f, 26.8f, 2.15f, 1.45f, 1.85f, 156f),
        RawBoulder(-64.2f, 19.2f, 2.20f, 1.42f, 1.90f, 250f),
        RawBoulder(49.2f, 12.2f, 2.25f, 1.45f, 1.90f, 115f),
        RawBoulder(66.2f, 9.4f, 2.40f, 1.52f, 2.05f, 280f),
        RawBoulder(45.4f, 14.6f, 2.00f, 1.35f, 1.78f, 64f),
        RawBoulder(52.4f, 20.6f, 2.20f, 1.44f, 1.88f, 174f),
        RawBoulder(68.2f, 15.6f, 2.10f, 1.38f, 1.82f, 322f)
    )

    /**
     * Builds the complete list of active-zone coastal obstacles (boulders, shoreline cobbles,
     * and cylindrical timber pier pilings) matching CovePlacements & ArchipelagoProps 1:1.
     */
    fun buildDefaultObstacles(surface: WaterSurfaceField): List<CoastalObstacleFootprint> {
        val list = ArrayList<CoastalObstacleFootprint>(128)

        // 1. All 22 headland & surf-zone basalt boulders
        for (b in rawBoulders) {
            val gy = surface.getSeabedHeight(b.x, b.z, SimulationMode.COASTAL_SHORE)
            list.add(
                CoastalObstacleFootprint(
                    x = b.x,
                    z = b.z,
                    rx = b.sx * 0.92f,
                    rz = b.sz * 0.92f,
                    crownY = gy + b.sy * 0.86f,
                    baseY = gy,
                    yawRad = Math.toRadians(b.yawDeg.toDouble()).toFloat(),
                    isVerticalWall = false
                )
            )
        }

        // 2. Cylindrical timber pier pilings (vertical walls rising through the surf zone to the deck)
        val pilingZPositions = floatArrayOf(-14.6f, -12.1f, -9.6f, -7.1f, -5.2f, -4.05f)
        for (zPos in pilingZPositions) {
            val isTHead = zPos >= -5.4f
            val xOffsets = if (isTHead) floatArrayOf(-2.12f, -0.95f, 0.95f, 2.12f) else floatArrayOf(-1.12f, 1.12f)
            for (xOff in xOffsets) {
                val px = PIER_CENTER_X + xOff
                val gy = surface.getSeabedHeight(px, zPos, SimulationMode.COASTAL_SHORE)
                list.add(
                    CoastalObstacleFootprint(
                        x = px,
                        z = zPos,
                        rx = 0.24f,
                        rz = 0.24f,
                        crownY = PIER_DECK_Y + 0.35f,
                        baseY = gy,
                        yawRad = 0f,
                        isVerticalWall = true
                    )
                )
            }
        }

        // 3. Deterministic shoreline & foreshore cobbles (identical PRNG sequence to CovePlacements.createCoveSmallRocks)
        var seed = 0x3B9ACA07
        fun rnd(): Float {
            seed = seed xor (seed shl 13)
            seed = seed xor (seed ushr 17)
            seed = seed xor (seed shl 5)
            return ((seed ushr 8) and 0xFFFFFF) / 16777216f
        }
        for (i in 0 until 64) {
            val side = if (i % 3 == 0) 0 else if (i % 2 == 0) 1 else -1
            val rx = when (side) {
                0 -> (rnd() - 0.5f) * 44f
                -1 -> -18f - rnd() * 28f
                else -> 18f + rnd() * 28f
            }
            val rz = if (side == 0) (-12.2f - rnd() * 22f) else (-6.5f - rnd() * 22f)
            val gy = surface.getSeabedHeight(rx, rz, SimulationMode.COASTAL_SHORE)
            if (gy in -0.55f..4.6f) {
                val isMed = rnd() > 0.64f
                val baseS = if (isMed) (0.48f + rnd() * 0.44f) else (0.18f + rnd() * 0.28f)
                val sx = baseS * (0.88f + rnd() * 0.35f)
                val sy = baseS * (0.52f + rnd() * 0.32f)
                val sz = baseS * (0.85f + rnd() * 0.35f)
                val yawDeg = rnd() * 360f
                rnd() // variant
                rnd() // tone
                if (gy in -0.55f..2.6f) {
                    list.add(
                        CoastalObstacleFootprint(
                            x = rx,
                            z = rz,
                            rx = sx * 0.92f,
                            rz = sz * 0.92f,
                            crownY = gy + sy * 0.78f,
                            baseY = gy,
                            yawRad = Math.toRadians(yawDeg.toDouble()).toFloat(),
                            isVerticalWall = false
                        )
                    )
                }
            }
        }
        for (i in 0 until 28) {
            val isWest = i < 14
            val rx = if (isWest) (-69f + rnd() * 27f) else (45f + rnd() * 26f)
            val rz = if (isWest) (6f + rnd() * 22f) else (2f + rnd() * 20f)
            val gy = surface.getSeabedHeight(rx, rz, SimulationMode.COASTAL_SHORE)
            if (gy in -0.45f..3.8f) {
                val baseS = 0.24f + rnd() * 0.42f
                val sx = baseS * (0.88f + rnd() * 0.35f)
                val sy = baseS * (0.52f + rnd() * 0.32f)
                val sz = baseS * (0.85f + rnd() * 0.35f)
                val yawDeg = rnd() * 360f
                rnd() // variant
                rnd() // tone
                if (gy in -0.45f..2.4f) {
                    list.add(
                        CoastalObstacleFootprint(
                            x = rx,
                            z = rz,
                            rx = sx * 0.92f,
                            rz = sz * 0.92f,
                            crownY = gy + sy * 0.78f,
                            baseY = gy,
                            yawRad = Math.toRadians(yawDeg.toDouble()).toFloat(),
                            isVerticalWall = false
                        )
                    )
                }
            }
        }
        return list
    }

    /**
     * Evaluates signed distance, outward unit normal, and smooth dome elevation for a rotated
     * ellipsoidal obstacle footprint at world (x, z). Writes [signedDist, nx, nz, domeHeight] into [out].
     */
    fun evalObstacleAt(obs: CoastalObstacleFootprint, x: Float, z: Float, out: FloatArray) {
        val dx = x - obs.x
        val dz = z - obs.z
        val c = cos(obs.yawRad)
        val s = sin(obs.yawRad)
        val lx = dx * c + dz * s
        val lz = -dx * s + dz * c
        val invRx = 1f / obs.rx.coerceAtLeast(0.12f)
        val invRz = 1f / obs.rz.coerceAtLeast(0.12f)
        val nxLocal = lx * invRx
        val nzLocal = lz * invRz
        val rNorm = sqrt(nxLocal * nxLocal + nzLocal * nzLocal)
        val avgR = (obs.rx + obs.rz) * 0.5f
        val signedDist = (rNorm - 1f) * avgR

        var gx = 0f
        var gz = 1f
        if (rNorm > 1e-4f) {
            val gLx = (nxLocal * invRx)
            val gLz = (nzLocal * invRz)
            val gLen = sqrt(gLx * gLx + gLz * gLz).coerceAtLeast(1e-4f)
            val uLx = gLx / gLen
            val uLz = gLz / gLen
            gx = uLx * c - uLz * s
            gz = uLx * s + uLz * c
        }

        val domeH = if (rNorm < 1f) {
            if (obs.isVerticalWall) {
                obs.crownY
            } else {
                val arch = sqrt((1f - rNorm * rNorm).coerceAtLeast(0f))
                obs.baseY + (obs.crownY - obs.baseY) * (0.28f + 0.72f * arch)
            }
        } else {
            Float.NEGATIVE_INFINITY
        }

        out[0] = signedDist
        out[1] = gx
        out[2] = gz
        out[3] = domeH
    }
}
