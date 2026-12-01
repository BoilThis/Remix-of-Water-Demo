package com.example.engine.gl

import com.example.engine.model.SimulationMode
import com.example.engine.physics.RockObstacle
import com.example.engine.physics.WaterSurfaceField
import kotlin.math.cos
import kotlin.math.sin

internal data class PalmPlacement(val x: Float, val z: Float, val scale: Float, val yawDeg: Float, val phase: Float, val variant: Int = 0)
internal data class GrassPlacement(val x: Float, val z: Float, val groundY: Float, val scaleXZ: Float, val scaleY: Float, val yawDeg: Float, val phase: Float, val tone: Float)
internal data class RockPlacement(val x: Float, val z: Float, val sx: Float, val sy: Float, val sz: Float, val yawDeg: Float, val variant: Int = 0, val tone: Float = 0.5f, val groundY: Float = 0f)

internal object CovePlacements {

    // Expanded ~115m crescent tropical island palms, dune grass tufts, headland boulders & scattered stones
    val covePalms = listOf(
        // Front gentle beach berm & swaying shoreline fringe
        PalmPlacement(-22.5f, -16.8f, 0.98f, 28f, 0.3f, variant = 1),
        PalmPlacement(-16.2f, -18.2f, 1.06f, 72f, 1.1f, variant = 0),
        PalmPlacement(-10.4f, -17.6f, 0.92f, 140f, 2.2f, variant = 2),
        PalmPlacement(-4.2f, -18.5f, 1.14f, 195f, 0.8f, variant = 1),
        PalmPlacement(3.6f, -18.2f, 1.08f, 312f, 1.7f, variant = 0),
        PalmPlacement(9.8f, -17.4f, 0.94f, 54f, 2.9f, variant = 1),
        PalmPlacement(16.4f, -17.8f, 1.02f, 240f, 3.6f, variant = 0),
        PalmPlacement(23.0f, -16.2f, 0.88f, 118f, 4.4f, variant = 2),
        // Mid-island dune ridge & groves
        PalmPlacement(-27.0f, -23.5f, 1.16f, 46f, 1.5f, variant = 0),
        PalmPlacement(-18.5f, -25.0f, 1.22f, 165f, 3.1f, variant = 1),
        PalmPlacement(-9.2f, -26.5f, 1.12f, 285f, 4.2f, variant = 0),
        PalmPlacement(-1.5f, -25.8f, 1.25f, 92f, 0.5f, variant = 1),
        PalmPlacement(6.8f, -27.2f, 1.08f, 205f, 2.4f, variant = 0),
        PalmPlacement(15.2f, -25.4f, 1.18f, 340f, 5.0f, variant = 1),
        PalmPlacement(25.4f, -23.0f, 1.05f, 124f, 1.9f, variant = 2),
        // Sweeping left & right headland palm groves
        PalmPlacement(-35.5f, -16.8f, 1.04f, 55f, 0.9f, variant = 1),
        PalmPlacement(-40.2f, -20.5f, 0.96f, 188f, 2.6f, variant = 0),
        PalmPlacement(-33.0f, -22.2f, 0.86f, 274f, 4.8f, variant = 2),
        PalmPlacement(36.0f, -15.8f, 1.06f, 220f, 1.3f, variant = 1),
        PalmPlacement(41.0f, -19.6f, 0.95f, 305f, 3.4f, variant = 0),
        PalmPlacement(33.5f, -21.5f, 0.85f, 82f, 5.5f, variant = 2),
        // Upper highland palm crown
        PalmPlacement(-21.0f, -35.0f, 1.20f, 12f, 2.1f, variant = 0),
        PalmPlacement(-11.5f, -38.5f, 1.28f, 152f, 3.8f, variant = 1),
        PalmPlacement(-2.0f, -41.0f, 1.24f, 248f, 0.7f, variant = 0),
        PalmPlacement(8.5f, -39.0f, 1.22f, 326f, 4.6f, variant = 1),
        PalmPlacement(19.5f, -34.5f, 1.14f, 95f, 1.6f, variant = 0),
        PalmPlacement(0.8f, -32.0f, 0.96f, 178f, 5.2f, variant = 2),
        // Reshaped wide irregular West Islet palms along ridge & cove margins
        PalmPlacement(-55.8f, 14.2f, 1.02f, 34f, 1.4f, variant = 1),
        PalmPlacement(-61.2f, 11.4f, 0.94f, 118f, 2.3f, variant = 0),
        PalmPlacement(-51.4f, 16.8f, 0.90f, 185f, 3.5f, variant = 2),
        PalmPlacement(-48.6f, 22.8f, 0.86f, 265f, 4.1f, variant = 1),
        PalmPlacement(-58.8f, 15.8f, 0.84f, 312f, 0.7f, variant = 2),
        PalmPlacement(-53.5f, 13.0f, 0.98f, 76f, 5.1f, variant = 0),
        // Reshaped wide irregular East Islet palms along ridge & spur
        PalmPlacement(58.4f, 12.8f, 0.98f, 210f, 0.9f, variant = 1),
        PalmPlacement(64.8f, 9.6f, 0.92f, 76f, 3.3f, variant = 0),
        PalmPlacement(53.2f, 13.4f, 0.88f, 148f, 2.1f, variant = 2),
        PalmPlacement(50.0f, 11.8f, 0.82f, 294f, 4.4f, variant = 1),
        PalmPlacement(61.6f, 11.2f, 0.86f, 28f, 1.8f, variant = 2)
    )

    // Large headland basalt boulders + active surf-zone rocks around headlands and reshaped islets
    // (All kept clear of the central bay cruising & beaching lane |x| < 22m)
    val coveRocks = listOf(
        // Headland coastal boulders
        RockPlacement(-33.5f, -7.2f, 2.20f, 1.35f, 1.85f, 18f),
        RockPlacement(-38.8f, -9.4f, 2.65f, 1.60f, 2.15f, 74f),
        RockPlacement(-43.5f, -12.6f, 2.10f, 1.28f, 1.75f, 132f),
        RockPlacement(34.2f, -6.8f, 2.25f, 1.38f, 1.90f, 142f),
        RockPlacement(39.6f, -8.8f, 2.70f, 1.65f, 2.20f, 210f),
        RockPlacement(44.2f, -12.2f, 2.05f, 1.24f, 1.70f, 265f),
        RockPlacement(-22.5f, -12.8f, 1.45f, 0.88f, 1.25f, 45f),
        RockPlacement(23.5f, -12.2f, 1.55f, 0.94f, 1.30f, 300f),
        // Active surf-zone boulders off West & East main headlands (seated right in wave-wash depth)
        RockPlacement(-27.8f, -5.6f, 1.85f, 1.25f, 1.65f, 35f),
        RockPlacement(-32.8f, -4.4f, 2.25f, 1.48f, 1.95f, 112f),
        RockPlacement(28.2f, -5.4f, 1.90f, 1.28f, 1.70f, 224f),
        RockPlacement(33.2f, -4.2f, 2.30f, 1.50f, 2.00f, 308f),
        // Reshaped wide West Islet coastal ledges & seaward surf-zone rocks
        RockPlacement(-47.2f, 23.8f, 2.45f, 1.55f, 2.05f, 42f),
        RockPlacement(-63.4f, 10.6f, 2.55f, 1.58f, 2.15f, 195f),
        RockPlacement(-43.2f, 17.8f, 2.05f, 1.38f, 1.80f, 88f),
        RockPlacement(-45.8f, 26.8f, 2.15f, 1.45f, 1.85f, 156f),
        RockPlacement(-64.2f, 19.2f, 2.20f, 1.42f, 1.90f, 250f),
        // Reshaped wide East Islet coastal ledges & seaward surf-zone rocks
        RockPlacement(49.2f, 12.2f, 2.25f, 1.45f, 1.90f, 115f),
        RockPlacement(66.2f, 9.4f, 2.40f, 1.52f, 2.05f, 280f),
        RockPlacement(45.4f, 14.6f, 2.00f, 1.35f, 1.78f, 64f),
        RockPlacement(52.4f, 20.6f, 2.20f, 1.44f, 1.88f, 174f),
        RockPlacement(68.2f, 15.6f, 2.10f, 1.38f, 1.82f, 322f)
    )

    val coveRockObstacles: List<RockObstacle> = coveRocks.map {
        RockObstacle(it.x, it.z, maxOf(it.sx, it.sz) * 0.74f)
    } + ArchipelagoProps.pierCollisionObstacles()

    fun createCoveGrasses(waterSurface: WaterSurfaceField): List<GrassPlacement> {
        val list = ArrayList<GrassPlacement>(96)
        // Deterministic coastal sea-oat & dune grass clusters along upper beach berms and palm bases
        var seed = 0x5A17C0DE
        fun rnd(): Float {
            seed = seed xor (seed shl 13)
            seed = seed xor (seed ushr 17)
            seed = seed xor (seed shl 5)
            return ((seed ushr 8) and 0xFFFFFF) / 16777216f
        }
        // Cluster around palms on upper sand
        for (p in covePalms) {
            val tufts = 2 + (rnd() * 2f).toInt()
            for (k in 0 until tufts) {
                val ang = rnd() * 6.283f
                val rad = 0.65f + rnd() * 2.1f
                val gx = p.x + cos(ang) * rad
                val gz = p.z + sin(ang) * rad
                val gy = waterSurface.getSeabedHeight(gx, gz, SimulationMode.COASTAL_SHORE)
                if (gy > 0.92f) {
                    list.add(
                        GrassPlacement(
                            x = gx,
                            z = gz,
                            groundY = gy,
                            scaleXZ = 0.82f + rnd() * 0.62f,
                            scaleY = 0.78f + rnd() * 0.58f,
                            yawDeg = rnd() * 360f,
                            phase = rnd() * 6.28f,
                            tone = rnd()
                        )
                    )
                }
            }
        }
        // Additional natural dune grass patches across the wide crescent ridges
        for (i in 0 until 75) {
            val gx = (rnd() - 0.5f) * 86f
            val gz = -13.5f - rnd() * 30f
            val gy = waterSurface.getSeabedHeight(gx, gz, SimulationMode.COASTAL_SHORE)
            if (gy > 1.05f) {
                list.add(
                    GrassPlacement(
                        x = gx,
                        z = gz,
                        groundY = gy,
                        scaleXZ = 0.75f + rnd() * 0.70f,
                        scaleY = 0.72f + rnd() * 0.65f,
                        yawDeg = rnd() * 360f,
                        phase = rnd() * 6.28f,
                        tone = rnd()
                    )
                )
            }
        }
        // Natural dune grass tufts across the reshaped wide West & East offshore islet ridges
        for (i in 0 until 32) {
            val isWest = i < 16
            val gx = if (isWest) (-68f + rnd() * 24f) else (46f + rnd() * 24f)
            val gz = if (isWest) (7f + rnd() * 19f) else (3f + rnd() * 17f)
            val gy = waterSurface.getSeabedHeight(gx, gz, SimulationMode.COASTAL_SHORE)
            if (gy > 0.95f) {
                list.add(
                    GrassPlacement(
                        x = gx,
                        z = gz,
                        groundY = gy,
                        scaleXZ = 0.72f + rnd() * 0.62f,
                        scaleY = 0.70f + rnd() * 0.58f,
                        yawDeg = rnd() * 360f,
                        phase = rnd() * 6.28f,
                        tone = rnd()
                    )
                )
            }
        }
        return list
    }

    fun createCoveSmallRocks(waterSurface: WaterSurfaceField): List<RockPlacement> {
        val list = ArrayList<RockPlacement>(72)
        var seed = 0x3B9ACA07
        fun rnd(): Float {
            seed = seed xor (seed shl 13)
            seed = seed xor (seed ushr 17)
            seed = seed xor (seed shl 5)
            return ((seed ushr 8) and 0xFFFFFF) / 16777216f
        }
        // Scatter small & medium stones around headland toes and gentle beach margins
        for (i in 0 until 64) {
            val side = if (i % 3 == 0) 0 else if (i % 2 == 0) 1 else -1
            val rx = when (side) {
                0 -> (rnd() - 0.5f) * 44f
                -1 -> -18f - rnd() * 28f
                else -> 18f + rnd() * 28f
            }
            val rz = if (side == 0) (-12.2f - rnd() * 22f) else (-6.5f - rnd() * 22f)
            val gy = waterSurface.getSeabedHeight(rx, rz, SimulationMode.COASTAL_SHORE)
            if (gy in -0.55f..4.6f) {
                val isMed = rnd() > 0.64f
                val baseS = if (isMed) (0.48f + rnd() * 0.44f) else (0.18f + rnd() * 0.28f)
                list.add(
                    RockPlacement(
                        x = rx,
                        z = rz,
                        sx = baseS * (0.88f + rnd() * 0.35f),
                        sy = baseS * (0.52f + rnd() * 0.32f),
                        sz = baseS * (0.85f + rnd() * 0.35f),
                        yawDeg = rnd() * 360f,
                        variant = if (rnd() > 0.45f) 0 else 1,
                        tone = rnd(),
                        groundY = gy
                    )
                )
            }
        }
        // Scatter coastal cobbles along the reshaped West & East offshore islet shorelines
        for (i in 0 until 28) {
            val isWest = i < 14
            val rx = if (isWest) (-69f + rnd() * 27f) else (45f + rnd() * 26f)
            val rz = if (isWest) (6f + rnd() * 22f) else (2f + rnd() * 20f)
            val gy = waterSurface.getSeabedHeight(rx, rz, SimulationMode.COASTAL_SHORE)
            if (gy in -0.45f..3.8f) {
                val baseS = 0.24f + rnd() * 0.42f
                list.add(
                    RockPlacement(
                        x = rx,
                        z = rz,
                        sx = baseS * (0.88f + rnd() * 0.35f),
                        sy = baseS * (0.52f + rnd() * 0.32f),
                        sz = baseS * (0.85f + rnd() * 0.35f),
                        yawDeg = rnd() * 360f,
                        variant = if (rnd() > 0.45f) 0 else 1,
                        tone = rnd(),
                        groundY = gy
                    )
                )
            }
        }
        return list
    }
}
