package com.example.engine.physics

import com.example.engine.model.SimulationParams
import kotlin.math.cos
import kotlin.math.sin

internal class BuoyancySprayEmitter {

    val particles = Array(BuoyancySolver.MAX_SPRAY) { SprayParticle() }
    private var cursor = 0
    private var randState = 0x5A3F1927

    fun nextRand(): Float {
        var x = randState
        x = x xor (x shl 13)
        x = x xor (x ushr 17)
        x = x xor (x shl 5)
        randState = x
        return ((x ushr 8) and 0xFFFFFF) / 16777216f
    }

    fun nextSlot(): SprayParticle {
        val p = particles[cursor]
        cursor = (cursor + 1) % BuoyancySolver.MAX_SPRAY
        return p
    }

    fun clear() {
        for (p in particles) p.life = 0f
    }

    fun emitSplashBurst(x: Float, y: Float, z: Float, count: Int, strength: Float) {
        for (i in 0 until count) {
            val p = nextSlot()
            val angle = nextRand() * 6.28318f
            val radial = (0.45f + nextRand() * 0.85f) * strength
            p.x = x + cos(angle) * (0.14f + nextRand() * 0.24f)
            p.y = y + nextRand() * 0.08f
            p.z = z + sin(angle) * (0.14f + nextRand() * 0.24f)
            p.vx = cos(angle) * radial * 0.85f
            p.vy = (0.55f + nextRand() * 0.85f) * strength
            p.vz = sin(angle) * radial * 0.85f
            p.maxLife = 0.34f + nextRand() * 0.38f
            p.life = p.maxLife
            p.size = 0.09f + nextRand() * 0.13f
            p.isBubble = false
            p.isDroplet = (i and 1) == 1
        }
    }

    fun emitBowSpray(
        x: Float,
        y: Float,
        z: Float,
        fwdX: Float,
        fwdZ: Float,
        boatVx: Float,
        boatVz: Float,
        count: Int,
        strength: Float
    ) {
        val rightX = -fwdZ
        val rightZ = fwdX
        for (i in 0 until count) {
            val p = nextSlot()
            val side = if ((i and 1) == 0) 1f else -1f
            val lateral = (0.85f + nextRand() * 0.75f) * strength * side
            val aft = -(0.20f + nextRand() * 0.45f) * strength
            p.x = x + rightX * (0.28f * side) + (nextRand() - 0.5f) * 0.18f
            p.y = y + nextRand() * 0.06f
            p.z = z + rightZ * (0.28f * side) + (nextRand() - 0.5f) * 0.18f
            p.vx = boatVx * 0.35f + rightX * lateral + fwdX * aft
            p.vy = (0.48f + nextRand() * 0.68f) * strength
            p.vz = boatVz * 0.35f + rightZ * lateral + fwdZ * aft
            p.maxLife = 0.28f + nextRand() * 0.32f
            p.life = p.maxLife
            p.size = 0.08f + nextRand() * 0.11f
            p.isBubble = false
            p.isDroplet = (i and 1) == 1
        }
    }

    fun emitDirectionalPlume(
        x: Float,
        y: Float,
        z: Float,
        dirX: Float,
        dirZ: Float,
        count: Int,
        strength: Float
    ) {
        for (i in 0 until count) {
            val p = nextSlot()
            val spreadAngle = nextRand() * 6.28318f
            val spread = (0.30f + nextRand() * 0.65f) * strength
            p.x = x + (nextRand() - 0.5f) * 0.55f
            p.y = y + nextRand() * 0.16f
            p.z = z + (nextRand() - 0.5f) * 0.55f
            p.vx = dirX * (0.55f + nextRand() * 0.75f) * strength + cos(spreadAngle) * spread * 0.42f
            p.vy = (0.68f + nextRand() * 0.85f) * strength
            p.vz = dirZ * (0.55f + nextRand() * 0.75f) * strength + sin(spreadAngle) * spread * 0.42f
            p.maxLife = 0.42f + nextRand() * 0.48f
            p.life = p.maxLife
            p.size = 0.12f + nextRand() * 0.18f
            p.isBubble = false
            p.isDroplet = false
        }
    }

    /**
     * Emits an energetic two-layer backlit surf plume when an incoming swell slams a coastal rock:
     *  - Billowing luminous sea-mist veil rising high above the boulder face
     *  - Fast arcing sunlit water droplets fanning outward and upward from the impact crest
     */
    fun emitRockSurfPlume(
        x: Float,
        y: Float,
        z: Float,
        dirX: Float,
        dirZ: Float,
        mistCount: Int,
        dropletCount: Int,
        strength: Float
    ) {
        val rightX = -dirZ
        val rightZ = dirX
        for (i in 0 until mistCount) {
            val p = nextSlot()
            val fan = (nextRand() - 0.5f) * 1.45f
            p.x = x + rightX * (fan * 0.42f) + (nextRand() - 0.5f) * 0.35f
            p.y = y + nextRand() * 0.24f
            p.z = z + rightZ * (fan * 0.42f) + (nextRand() - 0.5f) * 0.35f
            p.vx = (dirX * (0.55f + nextRand() * 0.85f) + rightX * fan * 0.52f) * strength
            p.vy = (1.15f + nextRand() * 1.25f) * strength
            p.vz = (dirZ * (0.55f + nextRand() * 0.85f) + rightZ * fan * 0.52f) * strength
            p.maxLife = 0.58f + nextRand() * 0.56f
            p.life = p.maxLife
            p.size = (0.28f + nextRand() * 0.26f) * (0.85f + strength * 0.14f)
            p.isBubble = false
            p.isDroplet = false
        }
        for (i in 0 until dropletCount) {
            val d = nextSlot()
            val fan = (nextRand() - 0.5f) * 1.85f
            d.x = x + rightX * (fan * 0.35f) + (nextRand() - 0.5f) * 0.28f
            d.y = y + 0.08f + nextRand() * 0.22f
            d.z = z + rightZ * (fan * 0.35f) + (nextRand() - 0.5f) * 0.28f
            d.vx = (dirX * (0.80f + nextRand() * 1.05f) + rightX * fan * 0.68f) * strength
            d.vy = (1.55f + nextRand() * 1.45f) * strength
            d.vz = (dirZ * (0.80f + nextRand() * 1.05f) + rightZ * fan * 0.68f) * strength
            d.maxLife = 0.48f + nextRand() * 0.44f
            d.life = d.maxLife
            d.size = 0.14f + nextRand() * 0.12f
            d.isBubble = false
            d.isDroplet = true
        }
    }

    fun emitUnderwaterBubbles(x: Float, y: Float, z: Float, count: Int) {
        for (i in 0 until count) {
            val p = nextSlot()
            p.x = x + (nextRand() - 0.5f) * 0.85f
            p.y = (y - nextRand() * 0.75f).coerceAtMost(-0.18f)
            p.z = z + (nextRand() - 0.5f) * 0.85f
            p.vx = (nextRand() - 0.5f) * 0.35f
            p.vy = 0.28f + nextRand() * 0.50f
            p.vz = (nextRand() - 0.5f) * 0.35f
            p.maxLife = 1.4f + nextRand() * 1.8f
            p.life = p.maxLife
            p.size = 0.048f + nextRand() * 0.068f
            p.isBubble = true
            p.isDroplet = false
        }
    }

    fun emitRoosterTail(
        x: Float,
        y: Float,
        z: Float,
        fwdX: Float,
        fwdZ: Float,
        boatVx: Float,
        boatVz: Float,
        count: Int,
        strength: Float,
        roosterScale: Float = 1.0f
    ) {
        val rightX = -fwdZ
        val rightZ = fwdX
        val isHydro = roosterScale > 2.0f
        for (i in 0 until count) {
            val p = nextSlot()
            val spread = (nextRand() - 0.5f) * (if (isHydro) 0.18f else 0.60f)
            val nozzleTaper = nextRand()
            p.x = x + rightX * spread * 0.22f - fwdX * nozzleTaper * 0.18f
            p.y = y + nextRand() * 0.05f
            p.z = z + rightZ * spread * 0.22f - fwdZ * nozzleTaper * 0.18f
            val aftThrow = if (isHydro) (1.60f + nextRand() * 1.75f) else (1.15f + nextRand() * 0.85f)
            val vertLift = if (isHydro) (1.30f + nextRand() * 2.05f) else (0.70f + nextRand() * 0.72f)
            p.vx = boatVx * 0.18f - fwdX * aftThrow * strength + rightX * spread * 0.40f
            p.vy = vertLift * strength
            p.vz = boatVz * 0.18f - fwdZ * aftThrow * strength + rightZ * spread * 0.40f
            p.maxLife = if (isHydro) (0.42f + nextRand() * 0.38f) else (0.28f + nextRand() * 0.22f)
            p.life = p.maxLife
            val isStreak = if (isHydro) (i % 4 != 0) else ((i and 1) == 1)
            p.isBubble = false
            p.isDroplet = isStreak
            p.size = if (isHydro) {
                if (isStreak) (0.068f + nextRand() * 0.068f) else (0.115f + nextRand() * 0.085f)
            } else {
                0.11f + nextRand() * 0.10f
            }
        }
    }

    fun emitStormSpindrift(
        simTime: Float,
        windDirX: Float,
        windDirZ: Float,
        params: SimulationParams,
        surface: WaterSurfaceField
    ) {
        if (params.sprayEnabled && params.windSpeed > 16f) {
            val stormStrength = ((params.windSpeed - 16f) / 14f).coerceIn(0f, 1f)
            if (nextRand() < stormStrength * 0.45f) {
                val sx = (nextRand() - 0.5f) * 24f
                val sz = (nextRand() - 0.5f) * 24f
                val sample = surface.sampleWater(sx, sz, simTime, params)
                if (sample.foamFactor > 0.55f && sample.height > 0.35f) {
                    emitDirectionalPlume(
                        x = sx,
                        y = sample.height + 0.08f,
                        z = sz,
                        dirX = windDirX,
                        dirZ = windDirZ,
                        count = 2,
                        strength = 1.0f + stormStrength * 1.1f
                    )
                }
            }
        }
    }

    fun integrateParticles(
        dt: Float,
        simTime: Float,
        windDirX: Float,
        windDirZ: Float,
        windSpeed: Float
    ) {
        val windX = windDirX * windSpeed * 0.032f
        val windZ = windDirZ * windSpeed * 0.032f
        for (p in particles) {
            if (p.life <= 0f) continue
            p.life -= dt
            if (p.isBubble) {
                p.vy += (1.15f - p.vy) * (dt * 2.4f).coerceAtMost(1f)
                p.vx += sin(simTime * 5.0f + p.z * 2.1f) * 0.35f * dt
                p.vz += cos(simTime * 4.5f + p.x * 2.1f) * 0.35f * dt
                p.x += p.vx * dt
                p.y += p.vy * dt
                p.z += p.vz * dt
                if (p.y > -0.04f) p.life = 0f
            } else if (p.isDroplet) {
                // Crisp water droplet clusters follow snappier ballistic arcs with lighter air drag
                p.vy -= 8.8f * dt
                val drag = (1f - 0.72f * dt).coerceAtLeast(0.45f)
                p.vx = p.vx * drag + windX * dt * 2.2f
                p.vz = p.vz * drag + windZ * dt * 2.2f
                p.x += p.vx * dt
                p.y += p.vy * dt
                p.z += p.vz * dt
                if (p.y < -1.45f && p.vy < 0f) p.life = 0f
            } else {
                // Billowing V-wing mist clouds hang airily and shear smoothly downwind
                p.vy -= 5.2f * dt
                val drag = (1f - 1.45f * dt).coerceAtLeast(0.30f)
                p.vx = p.vx * drag + windX * dt * 4.4f
                p.vz = p.vz * drag + windZ * dt * 4.4f
                p.x += p.vx * dt
                p.y += p.vy * dt
                p.z += p.vz * dt
                if (p.y < -1.45f && p.vy < 0f) p.life = 0f
            }
        }
    }
}
