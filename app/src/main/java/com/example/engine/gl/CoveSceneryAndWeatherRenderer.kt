package com.example.engine.gl

import android.opengl.GLES30
import android.opengl.Matrix
import com.example.engine.model.SimulationMode
import com.example.engine.model.SimulationParams
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

internal class CoveSceneryAndWeatherRenderer(private val state: RendererState) {

    private val covePalmsY: FloatArray by lazy {
        FloatArray(CovePlacements.covePalms.size) { i ->
            val p = CovePlacements.covePalms[i]
            state.waterSurface.getSeabedHeight(p.x, p.z, SimulationMode.COASTAL_SHORE)
        }
    }

    private val coveRocksY: FloatArray by lazy {
        FloatArray(CovePlacements.coveRocks.size) { i ->
            val r = CovePlacements.coveRocks[i]
            state.waterSurface.getSeabedHeight(r.x, r.z, SimulationMode.COASTAL_SHORE)
        }
    }

    private val coveGrasses: List<GrassPlacement> by lazy {
        CovePlacements.createCoveGrasses(state.waterSurface)
    }

    private val coveSmallRocks: List<RockPlacement> by lazy {
        CovePlacements.createCoveSmallRocks(state.waterSurface)
    }

    private val frustum = FrustumCuller()
    private val rockPrevWaveY = FloatArray(CovePlacements.coveRocks.size)
    private val rockHasPrevWave = BooleanArray(CovePlacements.coveRocks.size)
    private val rockSplashCooldown = FloatArray(CovePlacements.coveRocks.size)

    fun initRainDrops() {
        for (i in 0 until state.rainCount) {
            state.rainPos[i * 3] = (state.nextRand() - 0.5f) * 30f
            state.rainPos[i * 3 + 1] = state.nextRand() * 14f
            state.rainPos[i * 3 + 2] = (state.nextRand() - 0.5f) * 30f
        }
    }

    fun stepRain(dt: Float, params: SimulationParams) {
        if (!params.rainEnabled) return
        val windRad = Math.toRadians(params.windDirectionDeg.toDouble()).toFloat()
        val wx = cos(windRad) * params.windSpeed * 0.22f
        val wz = sin(windRad) * params.windSpeed * 0.22f
        val camX = state.camera.camPos[0]
        val camZ = state.camera.camPos[2]
        val halfBox = 14f

        for (i in 0 until state.rainCount) {
            val base = i * 3
            state.rainPos[base] += wx * dt
            state.rainPos[base + 1] -= (15.5f + params.rainIntensity * 7.0f) * dt
            state.rainPos[base + 2] += wz * dt
            val outOfBox = abs(state.rainPos[base] - camX) > halfBox ||
                abs(state.rainPos[base + 2] - camZ) > halfBox
            if (state.rainPos[base + 1] < 0f || outOfBox) {
                state.rainPos[base] = camX + (state.nextRand() - 0.5f) * (halfBox * 2f)
                state.rainPos[base + 1] = 8f + state.nextRand() * 8f
                state.rainPos[base + 2] = camZ + (state.nextRand() - 0.5f) * (halfBox * 2f)
            }
        }
        // Raindrop surface ripples are evaluated by the procedural capillary rain field in WATER_FRAG
        // rather than injecting oversized macro splash rings into uRipples[24].
    }

    /**
     * Triggers energetic backlit two-layer surf plumes (billowing mist veils + sparkling droplet arcs +
     * underwater bubbles + persistent rock-base whitewater foam collars) whenever swells hit active
     * surf-zone boulders around the headlands and offshore islets. Stays quiet in flat calm.
     */
    fun stepCoastalRockSplashes(dt: Float, params: SimulationParams) {
        if (params.mode != SimulationMode.COASTAL_SHORE || !params.sprayEnabled || dt <= 0.0001f) return
        val seaEnergy = params.waveHeight * 0.72f + params.windSpeed * 0.036f
        if (params.waveHeight < 0.22f || seaEnergy < 0.30f) return

        val windRad = Math.toRadians(params.windDirectionDeg.toDouble()).toFloat()
        val windX = cos(windRad)
        val windZ = sin(windRad)

        for (i in CovePlacements.coveRocks.indices) {
            rockSplashCooldown[i] = (rockSplashCooldown[i] - dt).coerceAtLeast(0f)
            val r = CovePlacements.coveRocks[i]
            val sbCenter = coveRocksY[i]
            // Skip dry inland boulders and overly deep submerged reefs
            if (sbCenter > 0.45f || sbCenter < -2.6f) continue

            // Analytical local seaward normal (-grad seabed) works accurately on main headlands AND offshore islets
            val gradX = state.waterSurface.getSeabedHeight(r.x + 0.6f, r.z, SimulationMode.COASTAL_SHORE) -
                state.waterSurface.getSeabedHeight(r.x - 0.6f, r.z, SimulationMode.COASTAL_SHORE)
            val gradZ = state.waterSurface.getSeabedHeight(r.x, r.z + 0.6f, SimulationMode.COASTAL_SHORE) -
                state.waterSurface.getSeabedHeight(r.x, r.z - 0.6f, SimulationMode.COASTAL_SHORE)
            val gLen = hypot(gradX, gradZ)
            val seaX: Float
            val seaZ: Float
            if (gLen > 0.005f) {
                seaX = -gradX / gLen
                seaZ = -gradZ / gLen
            } else {
                seaX = -windX
                seaZ = -windZ
            }

            val faceX = r.x + seaX * (r.sx * 0.55f)
            val faceZ = r.z + seaZ * (r.sz * 0.55f)
            val wave = state.waterSurface.sampleWater(faceX, faceZ, state.simTime, params)
            if (!rockHasPrevWave[i]) {
                rockPrevWaveY[i] = wave.height
                rockHasPrevWave[i] = true
                continue
            }
            val prevY = rockPrevWaveY[i]
            rockPrevWaveY[i] = wave.height
            if (wave.waterDepth < 0.08f) continue

            val riseRate = (wave.height - prevY) / dt
            val crestSurge = maxOf(wave.height - 0.04f, 0f)
            val windwardHit = (seaX * (-windX) + seaZ * (-windZ)).coerceIn(-1f, 1f)
            val exposure = (0.48f + 0.52f * ((windwardHit + 1f) * 0.5f)).coerceIn(0.48f, 1.0f)

            val impactScore = (maxOf(riseRate, 0f) * 0.85f + crestSurge * 1.65f + seaEnergy * 0.28f) * exposure
            if (rockSplashCooldown[i] <= 0f && (riseRate > 0.24f || crestSurge > 0.16f) && impactScore > 0.34f) {
                val excess = (impactScore - 0.30f).coerceIn(0.15f, 2.0f)
                val mistCount = (5 + (excess * 4.5f).toInt()).coerceIn(5, 13)
                val dropletCount = (7 + (excess * 6.0f).toInt()).coerceIn(7, 17)
                val burstStrength = (1.35f + excess * 0.90f).coerceIn(1.35f, 3.15f)
                // Splash erupts upward and slightly back over the rock crown + wind shear
                val sprayDirX = (-seaX * 0.52f + windX * 0.48f)
                val sprayDirZ = (-seaZ * 0.52f + windZ * 0.48f)
                state.buoyancy.emitRockSurfPlume(
                    x = faceX,
                    y = wave.height + 0.12f,
                    z = faceZ,
                    dirX = sprayDirX,
                    dirZ = sprayDirZ,
                    mistCount = mistCount,
                    dropletCount = dropletCount,
                    strength = burstStrength
                )
                state.buoyancy.emitUnderwaterBubbles(
                    x = faceX + seaX * 0.25f,
                    y = wave.height - 0.26f,
                    z = faceZ + seaZ * 0.25f,
                    count = 4
                )
                // Persistent frothy whitewater collar stamped into world foam field around rock base
                state.waterSurface.foamField.stampFoam(
                    worldX = faceX,
                    worldZ = faceZ,
                    amount = (0.58f + excess * 0.24f).coerceIn(0.58f, 0.96f),
                    radiusMeters = (maxOf(r.sx, r.sz) * 0.95f).coerceIn(1.4f, 3.2f)
                )
                state.waterSurface.injectRipple(faceX, faceZ, state.simTime, amplitude = (0.09f + excess * 0.04f).coerceAtMost(0.16f))
                rockSplashCooldown[i] = (0.55f + state.nextRand() * 0.72f) / (0.65f + seaEnergy * 0.55f)
            }
        }
    }

    fun drawTropicalCoveScenery(
        sunDir: FloatArray,
        stormFactor: Float,
        params: SimulationParams,
        viewProj: FloatArray,
        camPos: FloatArray,
        clipMode: Int,
        cameraUnderwater: Boolean
    ) {
        val rock = state.coastalRockMesh
        val grassMesh = state.duneGrassMesh
        val windRad = Math.toRadians(params.windDirectionDeg.toDouble()).toFloat()
        frustum.extract(viewProj)
        val cx = camPos[0]
        val cy = camPos[1]
        val cz = camPos[2]

        // 1. Wind-swaying coconut palm trees & coastal dune grass tufts across the expanded crescent island
        if (state.foliageProg != 0 && (state.palmTrunkMeshes[0] != null || grassMesh != null)) {
            val foliageProg = state.foliageProg
            GLES30.glUseProgram(foliageProg)
            GLES30.glUniformMatrix4fv(state.uLoc(foliageProg, "uViewProj"), 1, false, viewProj, 0)
            GLES30.glUniform3fv(state.uLoc(foliageProg, "uCamPos"), 1, camPos, 0)
            GLES30.glUniform3fv(state.uLoc(foliageProg, "uSunDir"), 1, sunDir, 0)
            GLES30.glUniform1f(state.uLoc(foliageProg, "uTime"), state.simTime)
            GLES30.glUniform2f(state.uLoc(foliageProg, "uWindDir"), cos(windRad), sin(windRad))
            GLES30.glUniform1f(state.uLoc(foliageProg, "uWindSpeed"), params.windSpeed)
            GLES30.glUniform1f(state.uLoc(foliageProg, "uStormFactor"), stormFactor)
            GLES30.glUniform1i(state.uLoc(foliageProg, "uClipMode"), clipMode)
            state.bindCloudAtmosphereUniforms(
                program = foliageProg,
                params = params,
                cloudTexUnit = 0,
                includeShadowToggle = true,
                includeWind = false,
                includeCoverage = true
            )
            state.bindSunShadowUniforms(foliageProg, shadowTexUnit = 1)

            val locModel = state.uLoc(foliageProg, "uModel")
            val locPhase = state.uLoc(foliageProg, "uPhaseOffset")
            val locSwayH = state.uLoc(foliageProg, "uSwayRefHeight")
            val locBase = state.uLoc(foliageProg, "uBaseColor")
            val locTip = state.uLoc(foliageProg, "uTipColor")
            val locFrond = state.uLoc(foliageProg, "uIsFrond")

            val maxPalmDist2 = if (clipMode == 1) 115f * 115f else 280f * 280f
            for (i in CovePlacements.covePalms.indices) {
                val palm = CovePlacements.covePalms[i]
                val groundY = covePalmsY[i]
                if (groundY < 0.30f) continue
                val dx = palm.x - cx
                val dz = palm.z - cz
                if (dx * dx + dz * dz > maxPalmDist2) continue
                if (!frustum.intersectsSphere(palm.x, groundY + 2.6f * palm.scale, palm.z, 4.4f * palm.scale)) continue

                val trunk = state.palmTrunkMeshes[palm.variant.coerceIn(0, 2)] ?: continue
                val fronds = state.palmFrondMeshes[palm.variant.coerceIn(0, 2)] ?: continue

                val swayH = when (palm.variant) {
                    1 -> 5.2f
                    2 -> 3.0f
                    else -> 4.1f
                }
                Matrix.setIdentityM(state.modelMatrix, 0)
                Matrix.translateM(state.modelMatrix, 0, palm.x, groundY - 0.16f, palm.z)
                Matrix.rotateM(state.modelMatrix, 0, palm.yawDeg, 0f, 1f, 0f)
                Matrix.scaleM(state.modelMatrix, 0, palm.scale, palm.scale, palm.scale)

                GLES30.glUniformMatrix4fv(locModel, 1, false, state.modelMatrix, 0)
                GLES30.glUniform1f(locPhase, palm.phase)
                GLES30.glUniform1f(locSwayH, swayH)

                // Trunk
                GLES30.glUniform3f(locBase, 0.34f, 0.24f, 0.15f)
                GLES30.glUniform3f(locTip, 0.48f, 0.36f, 0.22f)
                GLES30.glUniform1i(locFrond, 0)
                GLES30.glBindVertexArray(trunk.vao)
                GLES30.glDrawElements(GLES30.GL_TRIANGLES, trunk.indexCount, GLES30.GL_UNSIGNED_INT, 0)

                // Sun-transmissive multi-tier emerald canopy
                GLES30.glUniform3f(locBase, 0.14f, 0.40f, 0.14f)
                GLES30.glUniform3f(locTip, 0.33f, 0.64f, 0.19f)
                GLES30.glUniform1i(locFrond, 1)
                GLES30.glBindVertexArray(fronds.vao)
                GLES30.glDrawElements(GLES30.GL_TRIANGLES, fronds.indexCount, GLES30.GL_UNSIGNED_INT, 0)
            }

            // Skip tiny dune grass tufts in reflection pass & beyond 64m (sub-pixel from Sky Fly)
            if (clipMode == 0 && grassMesh != null) {
                GLES30.glUniform1f(locSwayH, 0.72f)
                GLES30.glUniform1i(locFrond, 2)
                GLES30.glBindVertexArray(grassMesh.vao)
                val maxGrassDist2 = 64f * 64f
                for (g in coveGrasses) {
                    val gy = g.groundY
                    if (gy < 0.85f) continue
                    val dx = g.x - cx
                    val dy = gy - cy
                    val dz = g.z - cz
                    if (dx * dx + dy * dy + dz * dz > maxGrassDist2) continue
                    if (!frustum.intersectsSphere(g.x, gy + 0.35f * g.scaleY, g.z, 1.1f * g.scaleXZ)) continue
                    Matrix.setIdentityM(state.modelMatrix, 0)
                    Matrix.translateM(state.modelMatrix, 0, g.x, gy - 0.04f, g.z)
                    Matrix.rotateM(state.modelMatrix, 0, g.yawDeg, 0f, 1f, 0f)
                    Matrix.scaleM(state.modelMatrix, 0, g.scaleXZ, g.scaleY, g.scaleXZ)
                    GLES30.glUniformMatrix4fv(locModel, 1, false, state.modelMatrix, 0)
                    GLES30.glUniform1f(locPhase, g.phase)
                    // Blend between lush coastal sage and sun-warmed sea-oat gold
                    val rB = 0.16f + g.tone * 0.08f
                    val gB = 0.36f + g.tone * 0.06f
                    val bB = 0.12f + g.tone * 0.03f
                    val rT = 0.36f + g.tone * 0.18f
                    val gT = 0.54f + g.tone * 0.10f
                    val bT = 0.17f + g.tone * 0.06f
                    GLES30.glUniform3f(locBase, rB, gB, bB)
                    GLES30.glUniform3f(locTip, rT, gT, bT)
                    GLES30.glDrawElements(GLES30.GL_TRIANGLES, grassMesh.indexCount, GLES30.GL_UNSIGNED_INT, 0)
                }
            }

            GLES30.glBindVertexArray(0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, 0)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        }

        // 2. Stratified volcanic basalt boulders & scattered small-to-medium coastal rocks
        if ((rock != null || state.coastalStoneMeshes[0] != null) && state.solidProg != 0) {
            val solidProg = state.solidProg
            GLES30.glUseProgram(solidProg)
            GLES30.glUniformMatrix4fv(state.uLoc(solidProg, "uViewProj"), 1, false, viewProj, 0)
            GLES30.glUniform3fv(state.uLoc(solidProg, "uCamPos"), 1, camPos, 0)
            GLES30.glUniform3fv(state.uLoc(solidProg, "uSunDir"), 1, sunDir, 0)
            GLES30.glUniform1f(state.uLoc(solidProg, "uTime"), state.simTime)
            GLES30.glUniform1f(state.uLoc(solidProg, "uStormFactor"), stormFactor)
            GLES30.glUniform1i(state.uLoc(solidProg, "uClipMode"), clipMode)
            GLES30.glUniform1i(state.uLoc(solidProg, "uCameraUnderwater"), if (cameraUnderwater) 1 else 0)
            GLES30.glUniform1f(state.uLoc(solidProg, "uCausticIntensity"), params.causticIntensity)
            GLES30.glUniform1f(state.uLoc(solidProg, "uWaterClarity"), params.waterClarity)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, state.fftNormTex0)
            GLES30.glUniform1i(state.uLoc(solidProg, "uNormTex0"), 0)
            GLES30.glUniform1f(state.uLoc(solidProg, "uTileL0"), state.waterSurface.fftSpectrum.tileL0)
            state.bindCloudAtmosphereUniforms(
                program = solidProg,
                params = params,
                cloudTexUnit = 1,
                includeShadowToggle = true,
                includeWind = true,
                includeCoverage = true
            )
            state.bindSunShadowUniforms(solidProg, shadowTexUnit = 2)
            state.bindSolidWetnessTextures(solidProg, params)

            val locModel = state.uLoc(solidProg, "uModel")
            val locColor = state.uLoc(solidProg, "uColor")
            val locAccent = state.uLoc(solidProg, "uAccentColor")
            val locPattern = state.uLoc(solidProg, "uPatternType")

            GLES30.glUniform1i(locPattern, 6)

            if (rock != null) {
                GLES30.glUniform4f(locColor, 0.44f, 0.43f, 0.40f, 1f)
                GLES30.glUniform3f(locAccent, 0.22f, 0.42f, 0.19f)
                GLES30.glBindVertexArray(rock.vao)
                val maxRockDist2 = if (clipMode == 1) 115f * 115f else 280f * 280f
                for (i in CovePlacements.coveRocks.indices) {
                    val r = CovePlacements.coveRocks[i]
                    val gy = coveRocksY[i]
                    val dx = r.x - cx
                    val dz = r.z - cz
                    if (dx * dx + dz * dz > maxRockDist2) continue
                    val rad = maxOf(r.sx, r.sy, r.sz) * 1.15f
                    if (!frustum.intersectsSphere(r.x, gy + r.sy * 0.22f, r.z, rad)) continue
                    Matrix.setIdentityM(state.modelMatrix, 0)
                    Matrix.translateM(state.modelMatrix, 0, r.x, gy + r.sy * 0.22f, r.z)
                    Matrix.rotateM(state.modelMatrix, 0, r.yawDeg, 0f, 1f, 0f)
                    Matrix.scaleM(state.modelMatrix, 0, r.sx, r.sy, r.sz)
                    GLES30.glUniformMatrix4fv(locModel, 1, false, state.modelMatrix, 0)
                    GLES30.glDrawElements(GLES30.GL_TRIANGLES, rock.indexCount, GLES30.GL_UNSIGNED_INT, 0)
                }
            }

            // Scattered small & medium stones (skip in reflection pass and beyond 74m)
            if (clipMode == 0) {
                val maxStoneDist2 = 74f * 74f
                for (v in 0..1) {
                    val stone = state.coastalStoneMeshes[v] ?: continue
                    GLES30.glBindVertexArray(stone.vao)
                    for (r in coveSmallRocks) {
                        if (r.variant != v) continue
                        val gy = r.groundY
                        val dx = r.x - cx
                        val dy = gy - cy
                        val dz = r.z - cz
                        if (dx * dx + dy * dy + dz * dz > maxStoneDist2) continue
                        val rad = maxOf(r.sx, r.sz) * 1.1f
                        if (!frustum.intersectsSphere(r.x, gy + r.sy * 0.28f, r.z, rad)) continue
                        Matrix.setIdentityM(state.modelMatrix, 0)
                        Matrix.translateM(state.modelMatrix, 0, r.x, gy + r.sy * 0.28f, r.z)
                        Matrix.rotateM(state.modelMatrix, 0, r.yawDeg, 0f, 1f, 0f)
                        Matrix.scaleM(state.modelMatrix, 0, r.sx, r.sy, r.sz)
                        GLES30.glUniformMatrix4fv(locModel, 1, false, state.modelMatrix, 0)
                        val cr = 0.36f + r.tone * 0.22f
                        val cg = 0.34f + r.tone * 0.20f
                        val cb = 0.31f + r.tone * 0.17f
                        GLES30.glUniform4f(locColor, cr, cg, cb, 1f)
                        GLES30.glUniform3f(locAccent, 0.26f, 0.38f, 0.20f)
                        GLES30.glDrawElements(GLES30.GL_TRIANGLES, stone.indexCount, GLES30.GL_UNSIGNED_INT, 0)
                    }
                }
            }

            // 3. Weathered Tropical Timber Pier (deck planks + submerged barnacle-darkened pilings)
            state.pierMeshes?.let { pier ->
                Matrix.setIdentityM(state.modelMatrix, 0)
                GLES30.glUniformMatrix4fv(locModel, 1, false, state.modelMatrix, 0)
                GLES30.glUniform1i(locPattern, 15)
                // Sun-bleached teak planks & stringers
                GLES30.glUniform4f(locColor, 0.62f, 0.50f, 0.36f, 1f)
                GLES30.glUniform3f(locAccent, 0.45f, 0.35f, 0.24f)
                GLES30.glBindVertexArray(pier.deckMesh.vao)
                GLES30.glDrawElements(GLES30.GL_TRIANGLES, pier.deckMesh.indexCount, GLES30.GL_UNSIGNED_INT, 0)
                // Darker wet-tideline pilings & mooring bollards
                GLES30.glUniform4f(locColor, 0.44f, 0.36f, 0.27f, 1f)
                GLES30.glUniform3f(locAccent, 0.23f, 0.28f, 0.20f)
                GLES30.glBindVertexArray(pier.pilingMesh.vao)
                GLES30.glDrawElements(GLES30.GL_TRIANGLES, pier.pilingMesh.indexCount, GLES30.GL_UNSIGNED_INT, 0)
            }

            // 4. Schooling Tropical Reef Fish in crystal-clear sunlit shallows (skip in above-water reflection pass & beyond 48m)
            val fishMesh = state.reefFishMesh
            if (clipMode == 0 && fishMesh != null) {
                GLES30.glUniform1i(locPattern, 16)
                GLES30.glUniform3f(locAccent, 0.94f, 0.98f, 1.0f)
                GLES30.glBindVertexArray(fishMesh.vao)
                val maxFishDist2 = 48f * 48f
                for (f in state.reefFishFlock.fish) {
                    val dx = f.x - cx
                    val dy = f.y - cy
                    val dz = f.z - cz
                    if (dx * dx + dy * dy + dz * dz > maxFishDist2) continue
                    if (!frustum.intersectsSphere(f.x, f.y, f.z, 0.5f)) continue
                    Matrix.setIdentityM(state.modelMatrix, 0)
                    Matrix.translateM(state.modelMatrix, 0, f.x, f.y, f.z)
                    Matrix.rotateM(state.modelMatrix, 0, Math.toDegrees(f.yawRad.toDouble()).toFloat(), 0f, 1f, 0f)
                    Matrix.rotateM(state.modelMatrix, 0, Math.toDegrees(-f.pitchRad.toDouble()).toFloat(), 1f, 0f, 0f)
                    Matrix.scaleM(state.modelMatrix, 0, f.scale, f.scale, f.scale)
                    GLES30.glUniformMatrix4fv(locModel, 1, false, state.modelMatrix, 0)
                    GLES30.glUniform4f(locColor, f.colorR, f.colorG, f.colorB, 1f)
                    GLES30.glDrawElements(GLES30.GL_TRIANGLES, fishMesh.indexCount, GLES30.GL_UNSIGNED_INT, 0)
                }
            }

            GLES30.glBindVertexArray(0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, 0)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        }
    }
}
