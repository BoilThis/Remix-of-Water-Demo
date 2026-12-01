package com.example.engine.gl

import android.opengl.GLES30
import android.opengl.Matrix
import com.example.engine.model.VesselType
import com.example.engine.physics.BoatHullProfile
import com.example.engine.physics.BuoyantBody
import kotlin.math.acos
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Modular OpenGL ES 3.0 renderer for all 4 vessels in TideForge Water Lab, including
 * realistic marine materials, COLREGs-accurate navigation lights (Port +X RED, Starboard -X GREEN),
 * and vessel-specific anchor rode tethers.
 */
object VesselRenderer {

    fun drawBoatOpaque(
        body: BuoyantBody,
        meshes: VesselMeshBundle,
        sphereMesh: GlMesh,
        cylinderMesh: GlMesh,
        modelMatrix: FloatArray,
        tempMatrix: FloatArray,
        locModel: Int,
        locColor: Int,
        locAccent: Int,
        locPattern: Int
    ) {
        when (body.vesselType) {
            VesselType.PATROL_CRUISER -> drawPatrolCruiserOpaque(
                body, meshes, sphereMesh, modelMatrix, tempMatrix, locModel, locColor, locAccent, locPattern
            )
            VesselType.RACING_HYDROPLANE -> drawRacingHydroplaneOpaque(
                body, meshes, sphereMesh, modelMatrix, tempMatrix, locModel, locColor, locAccent, locPattern
            )
            VesselType.LUXURY_YACHT -> drawLuxuryYachtOpaque(
                body, meshes, sphereMesh, modelMatrix, tempMatrix, locModel, locColor, locAccent, locPattern
            )
            VesselType.CONTAINER_FREIGHTER -> drawContainerFreighterOpaque(
                body, meshes, sphereMesh, modelMatrix, tempMatrix, locModel, locColor, locAccent, locPattern
            )
        }

        if (body.anchored) {
            drawAnchorRode(body, cylinderMesh, tempMatrix, locModel, locColor, locPattern)
        }
    }

    fun drawBoatGlass(
        body: BuoyantBody,
        meshes: VesselMeshBundle,
        modelMatrix: FloatArray,
        locModel: Int,
        locColor: Int,
        locAccent: Int,
        locPattern: Int
    ) {
        GLES30.glUniformMatrix4fv(locModel, 1, false, modelMatrix, 0)
        GLES30.glUniform1i(locPattern, 14)
        GLES30.glUniform3f(locAccent, 0.85f, 0.96f, 1.0f)
        when (body.vesselType) {
            VesselType.PATROL_CRUISER -> {
                GLES30.glUniform4f(locColor, 0.64f, 0.88f, 0.90f, 0.16f)
                drawMesh(meshes.cruiserCabinGlass)
            }
            VesselType.RACING_HYDROPLANE -> {
                GLES30.glUniform4f(locColor, 0.56f, 0.82f, 0.88f, 0.20f)
                drawMesh(meshes.hydroCanopyGlass)
            }
            VesselType.LUXURY_YACHT -> {
                GLES30.glUniform4f(locColor, 0.66f, 0.89f, 0.91f, 0.15f)
                drawMesh(meshes.yachtBridgeGlass)
            }
            VesselType.CONTAINER_FREIGHTER -> {
                GLES30.glUniform4f(locColor, 0.66f, 0.88f, 0.90f, 0.15f)
                drawMesh(meshes.freighterBridgeGlass)
            }
        }
    }

    private fun drawHelmControls(
        body: BuoyantBody,
        wheelMesh: GlMesh,
        throttleMesh: GlMesh,
        modelMatrix: FloatArray,
        tempMatrix: FloatArray,
        locModel: Int,
        locColor: Int,
        locAccent: Int,
        locPattern: Int,
        wheelColorR: Float = 0.84f,
        wheelColorG: Float = 0.88f,
        wheelColorB: Float = 0.93f
    ) {
        val helm = BoatHullProfile.specFor(body.vesselType).captainHelm

        // Steering wheel / racing yoke tilted toward captain and rotated by live helm steer angle
        Matrix.translateM(tempMatrix, 0, modelMatrix, 0, helm.wheelPivotX, helm.wheelPivotY, helm.wheelPivotZ)
        Matrix.rotateM(tempMatrix, 0, helm.wheelTiltDeg, 1f, 0f, 0f)
        Matrix.rotateM(tempMatrix, 0, body.helmSteerSmoothed * helm.wheelMaxTurnDeg, 0f, 0f, 1f)
        GLES30.glUniformMatrix4fv(locModel, 1, false, tempMatrix, 0)
        GLES30.glUniform4f(locColor, wheelColorR, wheelColorG, wheelColorB, 1f)
        GLES30.glUniform3f(locAccent, 0.22f, 0.25f, 0.29f)
        GLES30.glUniform1i(locPattern, 0)
        drawMesh(wheelMesh)

        // Throttle lever(s) tilted ahead (+throttle) or astern (-throttle)
        Matrix.translateM(tempMatrix, 0, modelMatrix, 0, helm.throttlePivotX, helm.throttlePivotY, helm.throttlePivotZ)
        Matrix.rotateM(tempMatrix, 0, body.helmThrottleSmoothed * 38f, 1f, 0f, 0f)
        GLES30.glUniformMatrix4fv(locModel, 1, false, tempMatrix, 0)
        GLES30.glUniform4f(locColor, 0.88f, 0.90f, 0.94f, 1f)
        GLES30.glUniform1i(locPattern, 0)
        drawMesh(throttleMesh)
    }

    private fun drawPatrolCruiserOpaque(
        body: BuoyantBody,
        m: VesselMeshBundle,
        sphere: GlMesh,
        modelMatrix: FloatArray,
        tempMatrix: FloatArray,
        locModel: Int,
        locColor: Int,
        locAccent: Int,
        locPattern: Int
    ) {
        // 1. Carolina-flared deep-V hull with recessed teak cockpit & molded swim platform
        GLES30.glUniformMatrix4fv(locModel, 1, false, modelMatrix, 0)
        GLES30.glUniform4f(locColor, 0.96f, 0.97f, 0.99f, 1f)
        GLES30.glUniform3f(locAccent, 0.06f, 0.24f, 0.48f)
        GLES30.glUniform1i(locPattern, 3)
        drawMesh(m.cruiserHull)

        // 2. Hollowed reverse-raked offshore pilothouse structure & mullions
        GLES30.glUniform4f(locColor, 0.94f, 0.96f, 0.98f, 1f)
        GLES30.glUniform1i(locPattern, 0)
        drawMesh(m.cruiserCabin)

        // 3. Sculpted helm dash, bolster seats & backlit chartplotter
        GLES30.glUniform4f(locColor, 0.88f, 0.84f, 0.76f, 1f)
        GLES30.glUniform3f(locAccent, 0.42f, 0.28f, 0.16f)
        GLES30.glUniform1i(locPattern, 13)
        drawMesh(m.cruiserInterior)

        GLES30.glUniform4f(locColor, 0.10f, 0.82f, 0.92f, 1f)
        GLES30.glUniform3f(locAccent, 0.04f, 0.22f, 0.34f)
        GLES30.glUniform1i(locPattern, 12)
        drawMesh(m.cruiserDisplays)

        drawHelmControls(
            body, m.cruiserWheel, m.cruiserThrottle, modelMatrix, tempMatrix,
            locModel, locColor, locAccent, locPattern
        )

        // 4. Sculpted extended white hardtop visor
        GLES30.glUniformMatrix4fv(locModel, 1, false, modelMatrix, 0)
        GLES30.glUniform4f(locColor, 0.96f, 0.97f, 0.99f, 1f)
        GLES30.glUniform1i(locPattern, 0)
        drawMesh(m.cruiserHardtop)

        // 5. Aluminum hardtop stanchions, swept radar arch, open-array radar bar & fishing outriggers
        GLES30.glUniform4f(locColor, 0.84f, 0.88f, 0.93f, 1f)
        drawMesh(m.cruiserRigging)

        // 6. Twin sculpted modern 300hp cowled outboards on stern transom
        for (side in floatArrayOf(-0.28f, 0.28f)) {
            Matrix.translateM(tempMatrix, 0, modelMatrix, 0, side, 0.36f, -1.94f)
            GLES30.glUniformMatrix4fv(locModel, 1, false, tempMatrix, 0)
            GLES30.glUniform4f(locColor, 0.13f, 0.16f, 0.22f, 1f)
            drawMesh(m.cruiserOutboard)
        }

        // 7. Brushed stainless bow pulpit rails
        GLES30.glUniformMatrix4fv(locModel, 1, false, modelMatrix, 0)
        GLES30.glUniform4f(locColor, 0.86f, 0.90f, 0.95f, 1f)
        GLES30.glLineWidth(2.2f)
        drawLines(m.cruiserRails)

        // 8. COLREGs Nav Lights: Port (+X) RED, Starboard (-X) GREEN, Masthead WHITE
        drawNavLights(
            sphere = sphere,
            modelMatrix = modelMatrix,
            tempMatrix = tempMatrix,
            locModel = locModel,
            locColor = locColor,
            locPattern = locPattern,
            portPos = floatArrayOf(0.58f, 1.21f, 0.42f),
            starbPos = floatArrayOf(-0.58f, 1.21f, 0.42f),
            mastPos = floatArrayOf(0f, 2.04f, -0.92f),
            lightRadius = 0.055f
        )
    }

    private fun drawRacingHydroplaneOpaque(
        body: BuoyantBody,
        m: VesselMeshBundle,
        sphere: GlMesh,
        modelMatrix: FloatArray,
        tempMatrix: FloatArray,
        locModel: Int,
        locColor: Int,
        locAccent: Int,
        locPattern: Int
    ) {
        // 1. Picklefork 3-point sponson hull with recessed carbon cockpit tub + twin rear tail fins
        GLES30.glUniformMatrix4fv(locModel, 1, false, modelMatrix, 0)
        GLES30.glUniform4f(locColor, 0.88f, 0.14f, 0.14f, 1f)
        GLES30.glUniform3f(locAccent, 0.97f, 0.98f, 1.0f)
        GLES30.glUniform1i(locPattern, 11)
        drawMesh(m.hydroHull)

        // 2. Carbon bucket seat, dash pod, backlit telemetry & F1 steering yoke
        GLES30.glUniform4f(locColor, 0.16f, 0.18f, 0.21f, 1f)
        GLES30.glUniform3f(locAccent, 0.82f, 0.18f, 0.18f)
        GLES30.glUniform1i(locPattern, 13)
        drawMesh(m.hydroInterior)

        GLES30.glUniform4f(locColor, 0.18f, 0.92f, 0.72f, 1f)
        GLES30.glUniform3f(locAccent, 0.05f, 0.18f, 0.14f)
        GLES30.glUniform1i(locPattern, 12)
        drawMesh(m.hydroDisplays)

        drawHelmControls(
            body, m.hydroWheel, m.hydroThrottle, modelMatrix, tempMatrix,
            locModel, locColor, locAccent, locPattern,
            wheelColorR = 0.14f, wheelColorG = 0.16f, wheelColorB = 0.19f
        )

        // 3. Carbon canopy roll-cage frame ribs
        GLES30.glUniformMatrix4fv(locModel, 1, false, modelMatrix, 0)
        GLES30.glUniform4f(locColor, 0.11f, 0.13f, 0.16f, 1f)
        GLES30.glUniform1i(locPattern, 0)
        drawMesh(m.hydroCanopy)

        // 4. Rear airfoil stabilizer wing & forward picklefork canard wing
        GLES30.glUniform4f(locColor, 0.96f, 0.97f, 0.99f, 1f)
        GLES30.glUniform1i(locPattern, 0)
        drawMesh(m.hydroWings)

        // 5. Flush-mounted CNC brushed-steel racing turn-fin embedded solidly into port sponson
        GLES30.glUniform4f(locColor, 0.80f, 0.84f, 0.89f, 1f)
        GLES30.glUniform1i(locPattern, 0)
        drawMesh(m.hydroTurnFin)

        // Subtle racing tail-tip strobe
        drawNavLights(
            sphere = sphere,
            modelMatrix = modelMatrix,
            tempMatrix = tempMatrix,
            locModel = locModel,
            locColor = locColor,
            locPattern = locPattern,
            portPos = floatArrayOf(0.45f, 0.73f, -1.18f),
            starbPos = floatArrayOf(-0.45f, 0.73f, -1.18f),
            mastPos = null,
            lightRadius = 0.032f
        )
    }

    private fun drawLuxuryYachtOpaque(
        body: BuoyantBody,
        m: VesselMeshBundle,
        sphere: GlMesh,
        modelMatrix: FloatArray,
        tempMatrix: FloatArray,
        locModel: Int,
        locColor: Int,
        locAccent: Int,
        locPattern: Int
    ) {
        // 1. Elongated plumb-bow pearl-white hull with dark boot-stripe, hull windows & teak aft beach club
        GLES30.glUniformMatrix4fv(locModel, 1, false, modelMatrix, 0)
        GLES30.glUniform4f(locColor, 0.97f, 0.98f, 0.99f, 1f)
        GLES30.glUniform3f(locAccent, 0.07f, 0.14f, 0.24f)
        GLES30.glUniform1i(locPattern, 9)
        drawMesh(m.yachtHull)

        // 2. Three-tier architectural superstructure with hollowed walk-in Tier 2 Upper Bridge
        drawMesh(m.yachtSuperstructure)

        // 3. Walnut console, cream leather captain chairs, aft sky-lounge sofa & dual backlit MFD displays
        GLES30.glUniform4f(locColor, 0.86f, 0.80f, 0.71f, 1f)
        GLES30.glUniform3f(locAccent, 0.36f, 0.21f, 0.11f)
        GLES30.glUniform1i(locPattern, 13)
        drawMesh(m.yachtInterior)

        GLES30.glUniform4f(locColor, 0.12f, 0.84f, 0.94f, 1f)
        GLES30.glUniform3f(locAccent, 0.04f, 0.20f, 0.32f)
        GLES30.glUniform1i(locPattern, 12)
        drawMesh(m.yachtDisplays)

        drawHelmControls(
            body, m.yachtWheel, m.yachtThrottle, modelMatrix, tempMatrix,
            locModel, locColor, locAccent, locPattern,
            wheelColorR = 0.88f, wheelColorG = 0.90f, wheelColorB = 0.94f
        )

        // 4. Radar arch, SATCOM domes, aft deck stanchions & foredeck lounge sunpad
        GLES30.glUniformMatrix4fv(locModel, 1, false, modelMatrix, 0)
        GLES30.glUniform4f(locColor, 0.95f, 0.96f, 0.98f, 1f)
        GLES30.glUniform1i(locPattern, 0)
        drawMesh(m.yachtDetails)

        // 5. Stainless steel foredeck bow guardrails
        GLES30.glUniform4f(locColor, 0.88f, 0.91f, 0.96f, 1f)
        GLES30.glLineWidth(2.0f)
        drawLines(m.yachtRails)

        // 6. COLREGs bridge-wing nav lights + masthead white light
        drawNavLights(
            sphere = sphere,
            modelMatrix = modelMatrix,
            tempMatrix = tempMatrix,
            locModel = locModel,
            locColor = locColor,
            locPattern = locPattern,
            portPos = floatArrayOf(1.68f, 4.02f, 1.85f),
            starbPos = floatArrayOf(-1.68f, 4.02f, 1.85f),
            mastPos = floatArrayOf(0f, 7.50f, -2.22f),
            lightRadius = 0.14f
        )
    }

    private fun drawContainerFreighterOpaque(
        body: BuoyantBody,
        m: VesselMeshBundle,
        sphere: GlMesh,
        modelMatrix: FloatArray,
        tempMatrix: FloatArray,
        locModel: Int,
        locColor: Int,
        locAccent: Int,
        locPattern: Int
    ) {
        // 1. Massive commercial steel hull + bulbous bow
        GLES30.glUniformMatrix4fv(locModel, 1, false, modelMatrix, 0)
        GLES30.glUniform4f(locColor, 0.08f, 0.14f, 0.22f, 1f)
        GLES30.glUniform3f(locAccent, 0.56f, 0.14f, 0.10f)
        GLES30.glUniform1i(locPattern, 8)
        drawMesh(m.freighterHull)

        // 2. Aft 7-deck white accommodation tower & hollowed cantilevered navigation bridge house
        GLES30.glUniform4f(locColor, 0.93f, 0.94f, 0.96f, 1f)
        GLES30.glUniform1i(locPattern, 0)
        drawMesh(m.freighterBridge)

        // 3. Lower tower cabin window strips (opaque)
        GLES30.glUniform4f(locColor, 0.05f, 0.09f, 0.15f, 1f)
        GLES30.glUniform1i(locPattern, 5)
        drawMesh(m.freighterHullWindows)

        // 4. Full-beam bridge command console, wing thruster pods, chairs & backlit ECDIS/radar monitors
        GLES30.glUniform4f(locColor, 0.22f, 0.26f, 0.30f, 1f)
        GLES30.glUniform3f(locAccent, 0.14f, 0.18f, 0.22f)
        GLES30.glUniform1i(locPattern, 13)
        drawMesh(m.freighterInterior)

        GLES30.glUniform4f(locColor, 0.14f, 0.88f, 0.68f, 1f)
        GLES30.glUniform3f(locAccent, 0.03f, 0.18f, 0.16f)
        GLES30.glUniform1i(locPattern, 12)
        drawMesh(m.freighterDisplays)

        drawHelmControls(
            body, m.freighterWheel, m.freighterThrottle, modelMatrix, tempMatrix,
            locModel, locColor, locAccent, locPattern,
            wheelColorR = 0.78f, wheelColorG = 0.82f, wheelColorB = 0.86f
        )

        // 5. Exhaust smokestack funnel in marine orange-red
        GLES30.glUniformMatrix4fv(locModel, 1, false, modelMatrix, 0)
        GLES30.glUniform4f(locColor, 0.82f, 0.24f, 0.14f, 1f)
        GLES30.glUniform1i(locPattern, 0)
        drawMesh(m.freighterFunnel)

        // 6. Four batched multi-tier corrugated ISO shipping container stacks
        GLES30.glUniform1i(locPattern, 10)
        GLES30.glUniform4f(locColor, 0.72f, 0.17f, 0.15f, 1f)
        drawMesh(m.freighterCargoA)
        GLES30.glUniform4f(locColor, 0.14f, 0.45f, 0.66f, 1f)
        drawMesh(m.freighterCargoB)
        GLES30.glUniform4f(locColor, 0.86f, 0.42f, 0.12f, 1f)
        drawMesh(m.freighterCargoC)
        GLES30.glUniform4f(locColor, 0.16f, 0.46f, 0.30f, 1f)
        drawMesh(m.freighterCargoD)

        // 7. COLREGs bridge-wing nav lights + towering masthead light
        drawNavLights(
            sphere = sphere,
            modelMatrix = modelMatrix,
            tempMatrix = tempMatrix,
            locModel = locModel,
            locColor = locColor,
            locPattern = locPattern,
            portPos = floatArrayOf(4.42f, 10.35f, -13.60f),
            starbPos = floatArrayOf(-4.42f, 10.35f, -13.60f),
            mastPos = floatArrayOf(0f, 13.58f, -14.55f),
            lightRadius = 0.24f
        )
    }

    private fun drawNavLights(
        sphere: GlMesh,
        modelMatrix: FloatArray,
        tempMatrix: FloatArray,
        locModel: Int,
        locColor: Int,
        locPattern: Int,
        portPos: FloatArray,
        starbPos: FloatArray,
        mastPos: FloatArray?,
        lightRadius: Float
    ) {
        GLES30.glBindVertexArray(sphere.vao)
        GLES30.glUniform1i(locPattern, 7)

        // Port (+X) RED
        Matrix.translateM(tempMatrix, 0, modelMatrix, 0, portPos[0], portPos[1], portPos[2])
        Matrix.scaleM(tempMatrix, 0, lightRadius, lightRadius, lightRadius)
        GLES30.glUniformMatrix4fv(locModel, 1, false, tempMatrix, 0)
        GLES30.glUniform4f(locColor, 1.0f, 0.18f, 0.14f, 1f)
        GLES30.glDrawElements(GLES30.GL_TRIANGLES, sphere.indexCount, GLES30.GL_UNSIGNED_INT, 0)

        // Starboard (-X) GREEN
        Matrix.translateM(tempMatrix, 0, modelMatrix, 0, starbPos[0], starbPos[1], starbPos[2])
        Matrix.scaleM(tempMatrix, 0, lightRadius, lightRadius, lightRadius)
        GLES30.glUniformMatrix4fv(locModel, 1, false, tempMatrix, 0)
        GLES30.glUniform4f(locColor, 0.18f, 1.0f, 0.42f, 1f)
        GLES30.glDrawElements(GLES30.GL_TRIANGLES, sphere.indexCount, GLES30.GL_UNSIGNED_INT, 0)

        // Masthead WHITE
        if (mastPos != null) {
            Matrix.translateM(tempMatrix, 0, modelMatrix, 0, mastPos[0], mastPos[1], mastPos[2])
            Matrix.scaleM(tempMatrix, 0, lightRadius * 0.92f, lightRadius * 0.92f, lightRadius * 0.92f)
            GLES30.glUniformMatrix4fv(locModel, 1, false, tempMatrix, 0)
            GLES30.glUniform4f(locColor, 1.0f, 0.96f, 0.86f, 1f)
            GLES30.glDrawElements(GLES30.GL_TRIANGLES, sphere.indexCount, GLES30.GL_UNSIGNED_INT, 0)
        }
    }

    private fun drawAnchorRode(
        body: BuoyantBody,
        cyl: GlMesh,
        tempMatrix: FloatArray,
        locModel: Int,
        locColor: Int,
        locPattern: Int
    ) {
        val spec = BoatHullProfile.specFor(body.vesselType)
        val sinY = sin(body.yaw)
        val cosY = cos(body.yaw)
        val bowX = body.x + sinY * spec.bowAnchorZ
        val bowY = body.y + spec.bowAnchorY + sin(body.pitch) * spec.bowAnchorZ
        val bowZ = body.z + cosY * spec.bowAnchorZ
        val dx = body.anchorX - bowX
        val dy = body.anchorY - bowY
        val dz = body.anchorZ - bowZ
        val segLen = sqrt(dx * dx + dy * dy + dz * dz).coerceAtLeast(0.05f)
        val midX = (bowX + body.anchorX) * 0.5f
        val midY = (bowY + body.anchorY) * 0.5f
        val midZ = (bowZ + body.anchorZ) * 0.5f

        val ux = dx / segLen
        val uy = dy / segLen
        val uz = dz / segLen
        Matrix.setIdentityM(tempMatrix, 0)
        Matrix.translateM(tempMatrix, 0, midX, midY, midZ)
        val dotUp = uy.coerceIn(-1f, 1f)
        val angleDeg = Math.toDegrees(acos(dotUp.toDouble())).toFloat()
        val axisX = uz
        val axisZ = -ux
        val axisLen = hypot(axisX, axisZ)
        if (axisLen > 1e-4f) {
            Matrix.rotateM(tempMatrix, 0, angleDeg, axisX / axisLen, 0f, axisZ / axisLen)
        } else if (dotUp < 0f) {
            Matrix.rotateM(tempMatrix, 0, 180f, 1f, 0f, 0f)
        }
        val rodeRadius = when (body.vesselType) {
            VesselType.CONTAINER_FREIGHTER -> 0.18f
            VesselType.LUXURY_YACHT -> 0.095f
            else -> 0.045f
        }
        Matrix.scaleM(tempMatrix, 0, rodeRadius, segLen, rodeRadius)
        GLES30.glUniformMatrix4fv(locModel, 1, false, tempMatrix, 0)
        GLES30.glUniform4f(locColor, 0.24f, 0.27f, 0.30f, 1f)
        GLES30.glUniform1i(locPattern, 0)
        GLES30.glBindVertexArray(cyl.vao)
        GLES30.glDrawElements(GLES30.GL_TRIANGLES, cyl.indexCount, GLES30.GL_UNSIGNED_INT, 0)
    }

    private fun drawMesh(mesh: GlMesh) {
        GLES30.glBindVertexArray(mesh.vao)
        GLES30.glDrawElements(GLES30.GL_TRIANGLES, mesh.indexCount, GLES30.GL_UNSIGNED_INT, 0)
    }

    private fun drawLines(mesh: GlMesh) {
        GLES30.glBindVertexArray(mesh.vao)
        GLES30.glDrawElements(GLES30.GL_LINES, mesh.indexCount, GLES30.GL_UNSIGNED_INT, 0)
    }
}
