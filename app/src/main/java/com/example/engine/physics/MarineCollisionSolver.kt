package com.example.engine.physics

import com.example.engine.model.PropKind
import com.example.engine.model.SimulationMode
import com.example.engine.model.SimulationParams
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

data class RockObstacle(
    val x: Float,
    val z: Float,
    val radius: Float
)

data class BoatControlInput(
    val throttle: Float = 0f, // -1 (full reverse) .. +1 (full ahead)
    val steer: Float = 0f     // -1 (port/left) .. +1 (starboard/right)
)

/**
 * Resolves realistic marine rigid-body interactions:
 *  - Oriented twin-sphere hull vs. crate/buoy/boat collisions with mass-weighted impulse & yaw torque
 *  - Solid bounce-off collisions against coastal volcanic boulders
 *  - Progressive coastal sand beaching friction, beach slope resting, and clean reverse-off recovery
 */
internal object MarineCollisionSolver {

    private data class ColliderCircle(
        val x: Float,
        val z: Float,
        val r: Float,
        val relX: Float,
        val relZ: Float
    )

    private fun circlesFor(body: BuoyantBody): Array<ColliderCircle> {
        if (body.kind == PropKind.BOAT) {
            val sinY = sin(body.yaw)
            val cosY = cos(body.yaw)
            val r = (body.halfWidth * 1.05f).coerceIn(0.75f, 4.2f)
            if (body.halfLength > 10.0f) {
                // 5-circle hull collider for the 41.5m Container Freighter
                val sOuter = body.halfLength * 0.82f
                val sInner = body.halfLength * 0.41f
                return arrayOf(
                    ColliderCircle(body.x + sinY * sOuter, body.z + cosY * sOuter, r * 0.86f, sinY * sOuter, cosY * sOuter),
                    ColliderCircle(body.x + sinY * sInner, body.z + cosY * sInner, r, sinY * sInner, cosY * sInner),
                    ColliderCircle(body.x, body.z, r, 0f, 0f),
                    ColliderCircle(body.x - sinY * sInner, body.z - cosY * sInner, r, -sinY * sInner, -cosY * sInner),
                    ColliderCircle(body.x - sinY * sOuter, body.z - cosY * sOuter, r * 0.90f, -sinY * sOuter, -cosY * sOuter)
                )
            }
            if (body.halfLength > 4.5f) {
                // 4-circle hull collider for the 16.6m Luxury Superyacht
                val sOuter = body.halfLength * 0.78f
                val sInner = body.halfLength * 0.26f
                return arrayOf(
                    ColliderCircle(body.x + sinY * sOuter, body.z + cosY * sOuter, r * 0.88f, sinY * sOuter, cosY * sOuter),
                    ColliderCircle(body.x + sinY * sInner, body.z + cosY * sInner, r, sinY * sInner, cosY * sInner),
                    ColliderCircle(body.x - sinY * sInner, body.z - cosY * sInner, r, -sinY * sInner, -cosY * sInner),
                    ColliderCircle(body.x - sinY * sOuter, body.z - cosY * sOuter, r * 0.92f, -sinY * sOuter, -cosY * sOuter)
                )
            }
            val span = (body.halfLength * 0.58f).coerceAtLeast(0.84f)
            val fx = sinY * span
            val fz = cosY * span
            return arrayOf(
                ColliderCircle(body.x + fx, body.z + fz, r.coerceAtLeast(0.76f), fx, fz),
                ColliderCircle(body.x - fx, body.z - fz, r.coerceAtLeast(0.78f), -fx, -fz)
            )
        }
        val r = when (body.kind) {
            PropKind.BUOY -> 0.62f
            PropKind.CRATE -> 0.72f
            PropKind.BOAT -> 0.84f
        }
        return arrayOf(ColliderCircle(body.x, body.z, r, 0f, 0f))
    }

    /**
     * Resolves pairwise object-to-object collisions and static coastal rock bounces.
     */
    fun resolveAll(
        bodies: List<BuoyantBody>,
        rocks: List<RockObstacle>,
        simTime: Float,
        params: SimulationParams,
        surface: WaterSurfaceField,
        onImpact: (x: Float, y: Float, z: Float, speed: Float) -> Unit
    ) {
        val count = bodies.size
        if (count == 0) return

        // Two solver passes stabilize multi-object piles (e.g. boat pushing two crates against a rock)
        repeat(2) { pass ->
            // 1. Pairwise floating body collisions (Boat <-> Crate/Buoy/Boat, Crate <-> Buoy/Crate)
            for (i in 0 until count) {
                val a = bodies[i]
                val circlesA = circlesFor(a)
                for (j in i + 1 until count) {
                    val b = bodies[j]
                    val circlesB = circlesFor(b)
                    resolveBodyPair(a, circlesA, b, circlesB, pass == 0, onImpact)
                }
            }

            // 2. Static coastal rock obstacle collisions
            if (params.mode == SimulationMode.COASTAL_SHORE && rocks.isNotEmpty()) {
                for (body in bodies) {
                    val circles = circlesFor(body)
                    for (rock in rocks) {
                        resolveBodyRock(body, circles, rock, pass == 0, onImpact)
                    }
                }
            }
        }
    }

    private fun resolveBodyPair(
        a: BuoyantBody,
        circlesA: Array<ColliderCircle>,
        b: BuoyantBody,
        circlesB: Array<ColliderCircle>,
        emitEffects: Boolean,
        onImpact: (x: Float, y: Float, z: Float, speed: Float) -> Unit
    ) {
        // Ignore objects that are far apart vertically (e.g. freshly dropped prop still high in air)
        if (kotlin.math.abs(a.y - b.y) > max(1.8f, a.halfWidth + b.halfWidth)) return

        var bestPen = 0f
        var bestNx = 0f
        var bestNz = 0f
        var bestCa: ColliderCircle? = null
        var bestCb: ColliderCircle? = null

        for (ca in circlesA) {
            for (cb in circlesB) {
                val dx = cb.x - ca.x
                val dz = cb.z - ca.z
                val minDist = ca.r + cb.r
                val distSq = dx * dx + dz * dz
                if (distSq < minDist * minDist) {
                    val dist = sqrt(distSq).coerceAtLeast(0.0001f)
                    val pen = minDist - dist
                    if (pen > bestPen) {
                        bestPen = pen
                        bestNx = dx / dist
                        bestNz = dz / dist
                        bestCa = ca
                        bestCb = cb
                    }
                }
            }
        }

        val ca = bestCa ?: return
        val cb = bestCb ?: return

        val invMassA = 1f / a.mass
        val invMassB = 1f / b.mass
        val invMassSum = invMassA + invMassB

        // Positional separation weighted by inverse mass
        val corr = bestPen * 0.85f
        a.x -= bestNx * corr * (invMassA / invMassSum)
        a.z -= bestNz * corr * (invMassA / invMassSum)
        b.x += bestNx * corr * (invMassB / invMassSum)
        b.z += bestNz * corr * (invMassB / invMassSum)

        // Contact-point velocities including yaw angular velocity (OpenGL +Y rotation: v_rot = (vYaw * relZ, -vYaw * relX))
        val vax = a.vx + a.vYaw * ca.relZ
        val vaz = a.vz - a.vYaw * ca.relX
        val vbx = b.vx + b.vYaw * cb.relZ
        val vbz = b.vz - b.vYaw * cb.relX

        val rvx = vbx - vax
        val rvz = vbz - vaz
        val vn = rvx * bestNx + rvz * bestNz
        if (vn >= 0f) return

        val invInertiaA = 1f / (a.mass * max(a.halfLength * a.halfLength, 0.4f))
        val invInertiaB = 1f / (b.mass * max(b.halfLength * b.halfLength, 0.4f))

        // Lever arm cross products about +Y: tau = relZ * fx - relX * fz
        val raCrossN = ca.relZ * bestNx - ca.relX * bestNz
        val rbCrossN = cb.relZ * bestNx - cb.relX * bestNz

        val restitution = if (a.kind == PropKind.BOAT || b.kind == PropKind.BOAT) 0.34f else 0.40f
        val denom = invMassSum + raCrossN * raCrossN * invInertiaA + rbCrossN * rbCrossN * invInertiaB
        val j = (-(1f + restitution) * vn / max(denom, 0.001f)).coerceAtLeast(0f)

        val impX = bestNx * j
        val impZ = bestNz * j

        a.vx -= impX * invMassA
        a.vz -= impZ * invMassA
        b.vx += impX * invMassB
        b.vz += impZ * invMassB

        // Rotational torque transfer (glancing blows spin crates, buoys, and deflect bows)
        a.vYaw = (a.vYaw - raCrossN * j * invInertiaA * 0.65f).coerceIn(-3.5f, 3.5f)
        b.vYaw = (b.vYaw + rbCrossN * j * invInertiaB * 0.65f).coerceIn(-4.5f, 4.5f)

        // Mild tangential scrape friction so rubbing hulls spin crates naturally
        val tx = -bestNz
        val tz = bestNx
        val vt = rvx * tx + rvz * tz
        val jt = (-vt * 0.22f / max(invMassSum, 0.001f)).coerceIn(-j * 0.35f, j * 0.35f)
        a.vx -= tx * jt * invMassA
        a.vz -= tz * jt * invMassA
        b.vx += tx * jt * invMassB
        b.vz += tz * jt * invMassB

        val impactSpeed = -vn
        if (emitEffects && impactSpeed > 1.15f) {
            val cx = (ca.x + cb.x) * 0.5f
            val cz = (ca.z + cb.z) * 0.5f
            val cy = (a.y + b.y) * 0.5f
            onImpact(cx, cy, cz, impactSpeed)
        }
    }

    private fun resolveBodyRock(
        body: BuoyantBody,
        circles: Array<ColliderCircle>,
        rock: RockObstacle,
        emitEffects: Boolean,
        onImpact: (x: Float, y: Float, z: Float, speed: Float) -> Unit
    ) {
        var bestPen = 0f
        var bestNx = 0f
        var bestNz = 0f
        var bestCircle: ColliderCircle? = null

        for (c in circles) {
            val dx = c.x - rock.x
            val dz = c.z - rock.z
            val minDist = c.r + rock.radius
            val distSq = dx * dx + dz * dz
            if (distSq < minDist * minDist) {
                val dist = sqrt(distSq).coerceAtLeast(0.0001f)
                val pen = minDist - dist
                if (pen > bestPen) {
                    bestPen = pen
                    bestNx = dx / dist
                    bestNz = dz / dist
                    bestCircle = c
                }
            }
        }

        val c = bestCircle ?: return

        // Solid static rock push-out
        body.x += bestNx * bestPen
        body.z += bestNz * bestPen

        val vxAt = body.vx + body.vYaw * c.relZ
        val vzAt = body.vz - body.vYaw * c.relX
        val vn = vxAt * bestNx + vzAt * bestNz
        if (vn >= 0f) return

        val invMass = 1f / body.mass
        val invInertia = 1f / (body.mass * max(body.halfLength * body.halfLength, 0.4f))
        val rCrossN = c.relZ * bestNx - c.relX * bestNz
        val restitution = 0.44f
        val denom = invMass + rCrossN * rCrossN * invInertia
        val j = (-(1f + restitution) * vn / max(denom, 0.001f)).coerceAtLeast(0f)

        body.vx += bestNx * j * invMass
        body.vz += bestNz * j * invMass
        body.vYaw = (body.vYaw + rCrossN * j * invInertia * 0.72f).coerceIn(-3.2f, 3.2f)

        // Scrape friction along the boulder face
        val tx = -bestNz
        val tz = bestNx
        val vt = vxAt * tx + vzAt * tz
        val scrape = (-vt * 0.28f / max(invMass, 0.001f)).coerceIn(-j * 0.40f, j * 0.40f)
        body.vx += tx * scrape * invMass
        body.vz += tz * scrape * invMass

        val impactSpeed = -vn
        if (emitEffects && impactSpeed > 1.25f) {
            onImpact(rock.x + bestNx * rock.radius, body.y + 0.1f, rock.z + bestNz * rock.radius, impactSpeed)
        }
    }

    /**
     * Applies realistic coastal sand beaching physics:
     *  - Progressive sand grounding friction when hull/crate touches shallow beach slope
     *  - Blocks driving further inland onto dry sand while allowing clean reverse-off seaward motion
     *  - Returns a beach-slope pitch hint (radians) for grounded hulls
     */
    fun applyShoreBeaching(
        body: BuoyantBody,
        dt: Float,
        avgWaterY: Float,
        params: SimulationParams,
        surface: WaterSurfaceField
    ): Float {
        if (params.mode != SimulationMode.COASTAL_SHORE) {
            body.isGrounded = false
            return 0f
        }

        val sinY = sin(body.yaw)
        val cosY = cos(body.yaw)
        val spec = if (body.kind == PropKind.BOAT) BoatHullProfile.specFor(body.vesselType) else null
        val probeLen = if (spec != null) (spec.halfLength * 0.94f).coerceAtLeast(1.55f) else body.radius * 0.55f
        val bowX = body.x + sinY * probeLen
        val bowZ = body.z + cosY * probeLen
        val sternX = body.x - sinY * probeLen
        val sternZ = body.z - cosY * probeLen

        val sbCenter = surface.getSeabedHeight(body.x, body.z, params.mode)

        // Floating buoys & wooden crates must stay strictly in navigable open water (never crawl onto dry sand/grass).
        if (body.kind != PropKind.BOAT) {
            body.isGrounded = false
            val pr = body.radius * 0.85f
            val sbProbeMax = max(
                sbCenter,
                max(
                    max(
                        surface.getSeabedHeight(body.x + pr, body.z, params.mode),
                        surface.getSeabedHeight(body.x - pr, body.z, params.mode)
                    ),
                    max(
                        surface.getSeabedHeight(body.x, body.z + pr, params.mode),
                        surface.getSeabedHeight(body.x, body.z - pr, params.mode)
                    )
                )
            )
            // Soft surf-zone backwash cushion begins at 1.15m depth so props naturally bob off the beach
            if (sbProbeMax > -1.15f) {
                val eps = 0.45f
                val gradX = (surface.getSeabedHeight(body.x + eps, body.z, params.mode) - sbCenter) / eps
                val gradZ = (surface.getSeabedHeight(body.x, body.z + eps, params.mode) - sbCenter) / eps
                val gradLen = sqrt(gradX * gradX + gradZ * gradZ)
                val seaX = if (gradLen > 0.001f) -gradX / gradLen else 0f
                val seaZ = if (gradLen > 0.001f) -gradZ / gradLen else 1f

                val cushion = ((sbProbeMax + 1.15f) / 0.65f).coerceIn(0f, 1.5f)
                val backwashAccel = (2.6f + cushion * 7.2f)
                body.vx += seaX * backwashAccel * dt
                body.vz += seaZ * backwashAccel * dt

                // Damp onshore velocity as prop enters shallow surf margin
                val vInland = -(body.vx * seaX + body.vz * seaZ)
                if (vInland > 0f && sbProbeMax > -0.78f) {
                    val deflect = (vInland * (0.45f + cushion * 0.45f)).coerceAtMost(vInland * 1.25f)
                    body.vx += seaX * deflect
                    body.vz += seaZ * deflect
                }
            }
            return 0f
        }

        val sbBow = surface.getSeabedHeight(bowX, bowZ, params.mode)
        val sbStern = surface.getSeabedHeight(sternX, sternZ, params.mode)
        val highestSand = max(sbCenter, max(sbBow, sbStern))

        val baseDraft = spec?.draftDepth ?: 0.44f
        val wDelta = params.boatWeightScale.coerceIn(0.5f, 3.0f) - 1.0f
        val draft = (baseDraft + wDelta * (0.12f * (baseDraft / 0.44f))).coerceIn(0.18f, 3.20f)
        val waterOverSand = avgWaterY - highestSand
        if (waterOverSand >= draft) {
            body.isGrounded = false
            return 0f
        }

        // Contact factor 0 (just brushing sand) -> 1 (firmly beached on wet slope)
        val groundContact = ((draft - waterOverSand) / (draft + 0.22f)).coerceIn(0f, 1f)
        body.isGrounded = groundContact > 0.28f

        // Analytical outward-to-sea beach slope vector: -grad(seabed) points downhill into deeper water
        val eps = 0.45f
        val gradX = (surface.getSeabedHeight(body.x + eps, body.z, params.mode) - sbCenter) / eps
        val gradZ = (surface.getSeabedHeight(body.x, body.z + eps, params.mode) - sbCenter) / eps
        val gradLen = sqrt(gradX * gradX + gradZ * gradZ)
        val seaX = if (gradLen > 0.001f) -gradX / gradLen else 0f
        val seaZ = if (gradLen > 0.001f) -gradZ / gradLen else 1f

        val vTowardSea = body.vx * seaX + body.vz * seaZ
        val vLateralX = body.vx - seaX * vTowardSea
        val vLateralZ = body.vz - seaZ * vTowardSea

        // Progressive sand friction: strong damping moving upslope or laterally, lighter when reversing seaward!
        val sandDrag = if (vTowardSea < 0f) {
            // Driving/sliding upslope onto the beach decelerates briskly
            1.6f + groundContact * 5.8f
        } else {
            // Pulling seaward (reverse-off or backwash) encounters manageable wet-sand drag
            0.75f + groundContact * 2.1f
        }
        val dampFactor = (1f - sandDrag * dt).coerceIn(0.15f, 1f)
        body.vx = seaX * (vTowardSea * dampFactor) + vLateralX * (1f - (1.8f + groundContact * 4.2f) * dt).coerceIn(0.15f, 1f)
        body.vz = seaZ * (vTowardSea * dampFactor) + vLateralZ * (1f - (1.8f + groundContact * 4.2f) * dt).coerceIn(0.15f, 1f)
        body.vYaw *= (1f - groundContact * 4.0f * dt).coerceIn(0.2f, 1f)

        // Hard dry-sand inland stop: never drive past the dry beach berm, while always allowing reverse seaward!
        val maxBeachedSand = 0.20f
        if (highestSand > maxBeachedSand) {
            val overshoot = highestSand - maxBeachedSand
            val vInland = -(body.vx * seaX + body.vz * seaZ)
            if (vInland > 0f) {
                body.vx += seaX * vInland
                body.vz += seaZ * vInland
            }
            // Gently keep hull resting on the wet beach margin rather than climbing dry palm ridge
            val nudge = min(overshoot * 1.4f, 0.25f) * dt * 6.0f
            body.x += seaX * nudge
            body.z += seaZ * nudge
        }

        // Rest boat pitch naturally along the sloping wet sand beach
        return ((sbBow - sbStern) / (probeLen * 2f)).coerceIn(-0.28f, 0.28f) * groundContact
    }

    /**
     * Hard post-integration open-water containment guard for buoys and crates in Coastal Cove mode.
     * Guarantees no combination of gale onshore wind, wave slope, or boat collisions can push a
     * buoy or crate onto the island beach or offshore rocky islets.
     */
    fun enforcePropOpenWater(
        body: BuoyantBody,
        params: SimulationParams,
        surface: WaterSurfaceField
    ) {
        if (params.mode != SimulationMode.COASTAL_SHORE || body.kind == PropKind.BOAT) return
        val maxPropSeabed = -0.50f
        var sb = surface.getSeabedHeight(body.x, body.z, params.mode)
        if (sb <= maxPropSeabed) return

        val eps = 0.45f
        var lastSeaX = 0f
        var lastSeaZ = 1f
        for (iter in 0 until 8) {
            val gradX = (surface.getSeabedHeight(body.x + eps, body.z, params.mode) - sb) / eps
            val gradZ = (surface.getSeabedHeight(body.x, body.z + eps, params.mode) - sb) / eps
            val gradLen = sqrt(gradX * gradX + gradZ * gradZ)
            val seaX: Float
            val seaZ: Float
            if (gradLen > 0.002f) {
                seaX = -gradX / gradLen
                seaZ = -gradZ / gradLen
            } else {
                // Fallback vector toward open bay center (0, 6)
                val dx = 0f - body.x
                val dz = 6f - body.z
                val dLen = sqrt(dx * dx + dz * dz).coerceAtLeast(0.001f)
                seaX = dx / dLen
                seaZ = dz / dLen
            }
            lastSeaX = seaX
            lastSeaZ = seaZ

            val overshoot = sb - maxPropSeabed
            val stepDist = (overshoot / max(gradLen, 0.22f)).coerceIn(0.18f, 1.35f)
            body.x += seaX * stepDist
            body.z += seaZ * stepDist
            sb = surface.getSeabedHeight(body.x, body.z, params.mode)
            if (sb <= maxPropSeabed) break
        }

        // Reflect any residual landward velocity smoothly back toward open water
        val vInland = -(body.vx * lastSeaX + body.vz * lastSeaZ)
        if (vInland > 0f) {
            body.vx += lastSeaX * (vInland * 1.28f + 0.22f)
            body.vz += lastSeaZ * (vInland * 1.28f + 0.22f)
        }
        body.isGrounded = false
    }
}
