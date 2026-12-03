package com.example.engine.physics

import com.example.engine.model.SimulationParams
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

internal class BuoyancySprayEmitter {

    companion object {
        private const val GRAVITY = 9.81f
        private const val MAX_SPLASHDOWN_RIPPLES_PER_STEP = 3
    }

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
            d.diameterMm = 3.8f
            d.canSplashdown = true
        }
    }

    /**
     * Emits Stage 2 heavy ballistic droplets (`d ~ 4mm`, re-entry splashdown ripples enabled)
     * and Stage 3 fine wind-sheared backlit mist (`d ~ 0.22mm`) driven strictly by the physical
     * impact launch velocities `(launchVy, launchHoriz)`.
     */
    fun emitImpactSprayStages(
        x: Float,
        y: Float,
        z: Float,
        outX: Float,
        outZ: Float,
        launchVy: Float,
        launchHoriz: Float,
        spanWidth: Float,
        dropletCount: Int,
        mistCount: Int
    ) {
        val tanX = -outZ
        val tanZ = outX
        val halfSpan = spanWidth * 0.5f

        // Stage 2: Heavy ballistic water droplet streaks (d ~ 3.5..4.8 mm)
        for (i in 0 until dropletCount) {
            val d = nextSlot()
            val spanOff = (nextRand() - 0.5f) * 2f * halfSpan
            val fanSpread = (nextRand() - 0.5f) * 1.15f
            val speedJitter = 0.72f + nextRand() * 0.58f
            d.x = x + tanX * spanOff + outX * (nextRand() * 0.18f)
            d.y = y + 0.06f + nextRand() * 0.20f
            d.z = z + tanZ * spanOff + outZ * (nextRand() * 0.18f)
            d.vx = (outX * launchHoriz + tanX * (launchHoriz * fanSpread * 0.55f)) * speedJitter
            d.vy = launchVy * (0.78f + nextRand() * 0.46f)
            d.vz = (outZ * launchHoriz + tanZ * (launchHoriz * fanSpread * 0.55f)) * speedJitter
            d.maxLife = ((2f * d.vy / GRAVITY) * 1.25f).coerceIn(0.35f, 2.2f)
            d.life = d.maxLife
            d.size = (0.11f + nextRand() * 0.11f) * (0.85f + (launchVy / 6.5f).coerceAtMost(0.6f))
            d.isBubble = false
            d.isDroplet = true
            d.diameterMm = 3.5f + nextRand() * 1.3f
            d.canSplashdown = true
        }

        // Stage 3: Fine atomized backlit mist (d ~ 0.18..0.32 mm -> shears rapidly with live wind!)
        for (i in 0 until mistCount) {
            val m = nextSlot()
            val spanOff = (nextRand() - 0.5f) * 2f * halfSpan * 1.15f
            val fanSpread = (nextRand() - 0.5f) * 1.35f
            m.x = x + tanX * spanOff + outX * (nextRand() * 0.25f)
            m.y = y + 0.10f + nextRand() * 0.28f
            m.z = z + tanZ * spanOff + outZ * (nextRand() * 0.25f)
            m.vx = (outX * launchHoriz * 0.65f + tanX * (launchHoriz * fanSpread * 0.45f)) * (0.75f + nextRand() * 0.45f)
            m.vy = launchVy * (0.58f + nextRand() * 0.42f)
            m.vz = (outZ * launchHoriz * 0.65f + tanZ * (launchHoriz * fanSpread * 0.45f)) * (0.75f + nextRand() * 0.45f)
            m.maxLife = (0.65f + launchVy * 0.16f + nextRand() * 0.55f).coerceIn(0.65f, 2.4f)
            m.life = m.maxLife
            m.size = (0.26f + nextRand() * 0.28f) * (0.85f + (launchVy / 6.0f).coerceAtMost(0.85f))
            m.isBubble = false
            m.isDroplet = false
            m.diameterMm = 0.18f + nextRand() * 0.14f
            m.canSplashdown = false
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
        windSpeed: Float,
        params: SimulationParams? = null,
        surface: WaterSurfaceField? = null
    ) {
        val safeDt = dt.coerceIn(0f, 0.05f)
        if (safeDt <= 0f) return
        val windVx = windDirX * windSpeed * 0.65f
        val windVz = windDirZ * windSpeed * 0.65f
        var splashdownRipplesThisStep = 0

        for (p in particles) {
            if (p.life <= 0f) continue
            p.life -= safeDt
            if (p.isBubble) {
                p.vy += (1.15f - p.vy) * (safeDt * 2.4f).coerceAtMost(1f)
                p.vx += sin(simTime * 5.0f + p.z * 2.1f) * 0.35f * safeDt
                p.vz += cos(simTime * 4.5f + p.x * 2.1f) * 0.35f * safeDt
                p.x += p.vx * safeDt
                p.y += p.vy * safeDt
                p.z += p.vz * safeDt
                if (p.y > -0.04f) p.life = 0f
            } else {
                // Diameter-dependent quadratic aerodynamic drag against live wind vector:
                //   a_drag = -(3 * Cd * rho_air / (4 * rho_water * d)) * |v_rel| * v_rel
                // Heavy 4mm droplets fly ballistically under -9.81 m/s^2 gravity; 0.2mm mist shears with wind!
                val dMeters = (if (p.diameterMm > 0.05f) p.diameterMm else if (p.isDroplet) 3.8f else 0.25f) * 0.001f
                val kAero = (0.45f * 1.225f) / (1000f * dMeters)
                val relVx = p.vx - windVx
                val relVy = p.vy
                val relVz = p.vz - windVz
                val relSpeed = sqrt(relVx * relVx + relVy * relVy + relVz * relVz)
                // Semi-implicit drag damping guarantees unconditional stability even for ultra-fine 0.18mm mist
                val dragFactor = 1f / (1f + kAero * relSpeed * safeDt)
                val grav = if (p.isDroplet) GRAVITY else (GRAVITY * 0.62f)

                p.vx = windVx + relVx * dragFactor
                p.vz = windVz + relVz * dragFactor
                p.vy = (p.vy - grav * safeDt) * dragFactor

                p.x += p.vx * safeDt
                p.y += p.vy * safeDt
                p.z += p.vz * safeDt

                // Detect heavy ballistic droplet re-entry onto the water surface -> trigger landing ripples & foam
                if (p.canSplashdown && p.vy < -1.1f && p.y <= 0.65f && surface != null && params != null) {
                    val waterY = surface.sampleWater(p.x, p.z, simTime, params).height
                    if (p.y <= waterY) {
                        if (splashdownRipplesThisStep < MAX_SPLASHDOWN_RIPPLES_PER_STEP) {
                            val amp = ((-p.vy) * 0.018f).coerceIn(0.025f, 0.11f)
                            surface.injectRipple(p.x, p.z, simTime, amplitude = amp)
                            surface.foamField.stampFoam(p.x, p.z, amount = (amp * 3.2f).coerceIn(0.14f, 0.48f), radiusMeters = 0.42f)
                            splashdownRipplesThisStep++
                        }
                        p.life = 0f
                    }
                } else if (p.y < -1.45f && p.vy < 0f) {
                    p.life = 0f
                }
            }
        }
    }
}
