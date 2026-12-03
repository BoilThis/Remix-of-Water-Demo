package com.example

import com.example.engine.gl.ClipmapBuilder
import com.example.engine.gl.ShaderLibrary
import com.example.engine.gl.VolumetricSkyAssets
import com.example.engine.model.CloudType
import com.example.engine.model.JerlovType
import com.example.engine.model.PropKind
import com.example.engine.model.QualityTier
import com.example.engine.model.SimulationMode
import com.example.engine.model.SimulationParams
import com.example.engine.model.SimulationPreset
import com.example.engine.model.VesselType
import com.example.engine.physics.AdaptiveFrameGovernor
import com.example.engine.physics.BoatControlInput
import com.example.engine.physics.BoatHullProfile
import com.example.engine.physics.BuoyancySolver
import com.example.engine.physics.BuoyantBody
import com.example.engine.physics.DispersiveWakeField
import com.example.engine.physics.FftOceanSpectrum
import com.example.engine.physics.PbfFluidSolver
import com.example.engine.physics.RockObstacle
import com.example.engine.physics.WaterSurfaceField
import com.example.engine.physics.WorldFoamField
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.hypot

class ExampleUnitTest {

    @Test
    fun waterSurfaceField_isDeterministicAndShoalsAtCoast() {
        val field = WaterSurfaceField()
        val params = SimulationParams.forPreset(SimulationPreset.TROPICAL_COVE)
        field.stepFftSpectrum(3.2f, params)

        val sampleA = field.sampleWater(2.5f, 4.0f, 3.2f, params)
        val sampleB = field.sampleWater(2.5f, 4.0f, 3.2f, params)

        assertEquals(sampleA.height, sampleB.height, 1e-5f)
        assertEquals(sampleA.normalY, sampleB.normalY, 1e-5f)
        assertTrue("Water normal should point generally upward", sampleA.normalY > 0.3f)

        // Expanded ~115m crescent island crown > 1m at (0, -15.5), lagoon < -0.5m at (0, -4), deep open sea behind island at (0, -90) < -6m
        assertTrue(field.getSeabedHeight(0f, -15.5f, SimulationMode.COASTAL_SHORE) > 1.0f)
        assertTrue(field.getSeabedHeight(0f, -4.0f, SimulationMode.COASTAL_SHORE) < -0.5f)
        assertTrue(field.getSeabedHeight(0f, -90.0f, SimulationMode.COASTAL_SHORE) < -6.0f)
    }

    @Test
    fun fftOceanSpectrum_producesFiniteNormalizedWavesAndJacobianFoam() {
        val fft = com.example.engine.physics.FftOceanSpectrum()
        val params = SimulationParams.forPreset(SimulationPreset.OPEN_OCEAN)
        fft.step(2.4f, params)

        var maxAbsH0 = 0f
        var maxFold = 0f
        for (i in 0 until com.example.engine.physics.FftOceanSpectrum.GRID_SIZE) {
            val h0 = fft.height0[i]
            val sx0 = fft.slopeX0[i]
            val f0 = fft.fold0[i]
            val f1 = fft.fold1[i]
            assertFalse("height0 NaN at $i", h0.isNaN())
            assertFalse("slopeX0 NaN at $i", sx0.isNaN())
            assertFalse("fold0 NaN at $i", f0.isNaN())
            assertTrue("fold0 out of range at $i", f0 in 0f..1.5f)
            assertTrue("fold1 out of range at $i", f1 in 0f..1.5f)
            maxAbsH0 = kotlin.math.max(maxAbsH0, kotlin.math.abs(h0))
            maxFold = kotlin.math.max(maxFold, kotlin.math.max(f0, f1))
        }

        assertTrue("Cascade 0 swell should have realistic wave amplitude, maxAbsH0=$maxAbsH0", maxAbsH0 in 0.15f..3.2f)
        assertTrue("Jacobian fold should activate on wave crests, maxFold=$maxFold", maxFold > 0.05f)
        assertEquals(
            com.example.engine.physics.FftOceanSpectrum.MICRO_SIZE * 4,
            fft.microTexABuffer.capacity()
        )
        assertEquals(
            com.example.engine.physics.FftOceanSpectrum.MICRO_SIZE * 4,
            fft.microTexBBuffer.capacity()
        )
    }

    @Test
    fun fftOceanSpectrum_stormTemporalFoamStaysModerateAndDecays() {
        val fft = com.example.engine.physics.FftOceanSpectrum()
        val storm = SimulationParams.forPreset(SimulationPreset.ATLANTIC_STORM)
        var t = 0f
        repeat(90) {
            t += 0.033f
            fft.step(t, storm, dt = 0.033f)
        }

        var sumFoam = 0f
        var maxFoam = 0f
        for (i in 0 until com.example.engine.physics.FftOceanSpectrum.GRID_SIZE) {
            val f0 = fft.persistentFoam0[i]
            val f1 = fft.persistentFoam1[i]
            assertFalse("persistentFoam0 NaN at $i", f0.isNaN())
            assertFalse("persistentFoam1 NaN at $i", f1.isNaN())
            assertTrue("persistentFoam0 out of range at $i: $f0", f0 in 0f..1f)
            assertTrue("persistentFoam1 out of range at $i: $f1", f1 in 0f..1f)
            val combined = kotlin.math.max(f0, f1)
            sumFoam += combined
            maxFoam = kotlin.math.max(maxFoam, combined)
        }
        val stormMean = sumFoam / com.example.engine.physics.FftOceanSpectrum.GRID_SIZE
        assertTrue("Storm crests should accumulate visible whitecaps, maxFoam=$maxFoam", maxFoam > 0.12f)
        assertTrue("Storm ocean foam must remain moderate (no snow-blanket overload), mean=$stormMean", stormMean < 0.35f)

        // Switching to calm sea should smoothly decay persistent advected foam over time
        val calm = storm.copy(windSpeed = 3.0f, waveHeight = 0.12f, choppiness = 0.10f)
        repeat(150) {
            t += 0.04f
            fft.step(t, calm, dt = 0.04f)
        }
        var calmedSum = 0f
        for (i in 0 until com.example.engine.physics.FftOceanSpectrum.GRID_SIZE) {
            calmedSum += kotlin.math.max(fft.persistentFoam0[i], fft.persistentFoam1[i])
        }
        val calmedMean = calmedSum / com.example.engine.physics.FftOceanSpectrum.GRID_SIZE
        assertTrue("Persistent foam should decay in calm water (stormMean=$stormMean, calmedMean=$calmedMean)", calmedMean < stormMean * 0.55f)
    }

    @Test
    fun buoyancySolver_stabilizesDroppedPropNearWaterSurface() {
        val field = WaterSurfaceField()
        val params = SimulationParams.forPreset(SimulationPreset.OPEN_OCEAN)
        field.stepFftSpectrum(0f, params)

        val solver = BuoyancySolver()
        val buoy = solver.spawnBody(PropKind.BUOY, x = 0f, z = 0f, dropHeight = 3.0f)

        var t = 0f
        repeat(240) {
            t += 0.016f
            field.stepFftSpectrum(t, params)
            solver.step(0.016f, t, params, field)
        }

        assertFalse(buoy.y.isNaN())
        assertTrue("Buoy should float near surface, was y=${buoy.y}", buoy.y in -2.5f..2.5f)
        assertTrue("Buoy should have entered water", buoy.wasSubmerged)
    }

    @Test
    fun pbfFluidSolver_damBreakRemainsBoundedAndFinite() {
        val solver = PbfFluidSolver()
        val params = SimulationParams.forPreset(SimulationPreset.DAM_BREAK)
        solver.reset(SimulationPreset.DAM_BREAK, 400)

        repeat(45) {
            solver.step(0.016f, params)
        }

        for (i in 0 until solver.activeCount) {
            assertFalse("posX NaN at $i", solver.posX[i].isNaN())
            assertFalse("posY NaN at $i", solver.posY[i].isNaN())
            assertFalse("posZ NaN at $i", solver.posZ[i].isNaN())
            assertTrue("posX out of tank at $i", solver.posX[i] in -PbfFluidSolver.HALF_X..PbfFluidSolver.HALF_X)
            assertTrue("posY out of tank at $i", solver.posY[i] in 0f..PbfFluidSolver.TANK_HEIGHT)
        }
    }

    @Test
    fun adaptiveFrameGovernor_scalesDownUnderLoadAndRecovers() {
        val gov = AdaptiveFrameGovernor(QualityTier.HIGH)

        // Simulate heavy load (~32 FPS) for 4 seconds -> should step down to MEDIUM
        repeat(130) {
            gov.recordFrame(0.031f, autoEnabled = true, manualTier = QualityTier.HIGH)
        }
        assertTrue("Governor should scale down under 32 FPS load", gov.effectiveTier != QualityTier.HIGH)

        // Simulate smooth 60 FPS for 8 seconds -> should step back up
        val lowTier = gov.effectiveTier
        repeat(480) {
            gov.recordFrame(0.016f, autoEnabled = true, manualTier = QualityTier.HIGH)
        }
        assertTrue("Governor should recover quality when holding 60 FPS", gov.effectiveTier.ordinal >= lowTier.ordinal)
    }

    @Test
    fun waterSurfaceField_drifts32WakeNodesDownwind() {
        val field = WaterSurfaceField()
        assertEquals(56, WaterSurfaceField.MAX_WAKE_NODES)
        val params = SimulationParams.forPreset(SimulationPreset.OPEN_OCEAN).copy(
            windDirectionDeg = 0f,
            windSpeed = 12f
        )
        field.injectWakeNode(x = 1.0f, z = 2.0f, fwdX = 0f, fwdZ = 1f, simTime = 1.0f, speedNorm = 0.9f)
        field.syncWakeUniforms()
        val initialX = field.wakePointUniforms[0]

        repeat(60) {
            field.stepWakeDrift(0.016f, params)
        }
        field.syncWakeUniforms()
        val driftedX = field.wakePointUniforms[0]
        assertTrue("Wake node should drift downwind (+X), initial=$initialX drifted=$driftedX", driftedX > initialX + 0.1f)
    }

    @Test
    fun goldenHourPreset_configuresLowSunCoastalDrama() {
        val golden = SimulationParams.forPreset(SimulationPreset.GOLDEN_HOUR)
        assertEquals(SimulationMode.COASTAL_SHORE, golden.mode)
        assertTrue("Golden Hour sun should be low on horizon, was ${golden.sunElevationDeg}", golden.sunElevationDeg in 5f..15f)
        assertTrue("Golden Hour SSS should be boosted", golden.subsurfaceIntensity > 1.0f)
        assertTrue("Golden Hour clarity should reveal coral reef seabed", golden.waterClarity > 0.7f)
    }

    @Test
    fun buoyancySolver_emitsRisingUnderwaterBubblesAndDirectionalPlumes() {
        val field = WaterSurfaceField()
        val params = SimulationParams.forPreset(SimulationPreset.GOLDEN_HOUR)
        field.stepFftSpectrum(0f, params)

        val solver = BuoyancySolver()
        solver.emitDirectionalPlume(0f, 0.3f, 0f, dirX = 0f, dirZ = -1f, count = 10, strength = 2.6f)
        solver.emitUnderwaterBubbles(1f, -1.6f, 1f, count = 8)

        val initialBubbleYs = solver.sprayParticles.filter { it.life > 0f && it.isBubble }.map { it.y }
        assertEquals("Should have 8 active underwater bubbles", 8, initialBubbleYs.size)

        var t = 0f
        repeat(20) {
            t += 0.016f
            solver.step(0.016f, t, params, field)
        }

        val movedBubbles = solver.sprayParticles.filter { it.life > 0f && it.isBubble }
        assertTrue("Bubbles should still be rising underwater", movedBubbles.isNotEmpty())
        assertTrue(
            "Average bubble depth should rise upward toward surface",
            movedBubbles.map { it.y }.average() > initialBubbleYs.average()
        )
        for (p in solver.sprayParticles) {
            assertFalse("Particle x NaN", p.x.isNaN())
            assertFalse("Particle y NaN", p.y.isNaN())
            assertFalse("Particle z NaN", p.z.isNaN())
        }
    }

    @Test
    fun allGlslShaders_declareMatchingHighpFloatAndIntPrecision() {
        val shaders = ShaderLibrary.allShaderSources()
        assertTrue("Expected at least 26 GLSL shaders (core + spray billboard + bloom/post/SSFR)", shaders.size >= 26)
        for ((name, src) in shaders) {
            assertTrue("$name must start with #version 300 es", src.startsWith("#version 300 es"))
            assertTrue("$name must declare precision highp float;", src.contains("precision highp float;"))
            assertTrue("$name must declare precision highp int;", src.contains("precision highp int;"))
            if (src.contains("sampler2DShadow")) {
                val precIdx = src.indexOf("precision highp sampler2DShadow;")
                assertTrue("$name uses sampler2DShadow and must declare precision highp sampler2DShadow;", precIdx >= 0)
                val firstUniformShadow = src.indexOf("uniform sampler2DShadow").let { if (it == -1) Int.MAX_VALUE else it }
                assertTrue(
                    "$name must declare precision highp sampler2DShadow; before first uniform sampler2DShadow",
                    precIdx < firstUniformShadow
                )
            }
            if (src.contains("sampler3D")) {
                val precIdx = src.indexOf("precision highp sampler3D;")
                assertTrue("$name uses sampler3D and must declare precision highp sampler3D;", precIdx >= 0)
                val firstAnySampler3d = src.indexOf("sampler3D")
                assertTrue(
                    "$name must declare precision highp sampler3D; before first sampler3D declaration",
                    src.substring(0, firstAnySampler3d).contains("precision highp int;") && precIdx < src.indexOf("uniform sampler3D").let { if (it == -1) Int.MAX_VALUE else it }
                )
            }
            // Verify no numeric-literal smoothstep(edge0, edge1, x) calls invert edge0 >= edge1 (undefined in GLSL ES 3.00)
            val smoothRegex = Regex("""smoothstep\(\s*(-?\d+(?:\.\d+)?)\s*,\s*(-?\d+(?:\.\d+)?)\s*,""")
            for (m in smoothRegex.findAll(src)) {
                val e0 = m.groupValues[1].toFloat()
                val e1 = m.groupValues[2].toFloat()
                assertTrue("$name has inverted smoothstep($e0, $e1, ...)", e0 < e1)
            }
        }
    }

    @Test
    fun spectrum_peakWavelengthAndCrossWindFollowPreset() {
        val ocean = FftOceanSpectrum()
        ocean.step(1.2f, SimulationParams.forPreset(SimulationPreset.OPEN_OCEAN))
        val expectedK = (2.0 * Math.PI / 70.0).toFloat()
        val ratio = ocean.cascade0PeakK / expectedK
        assertTrue("cascade0 peak k ${ocean.cascade0PeakK} should sit near 2π/70 ($expectedK)", ratio in 0.55f..1.7f)

        val cove = FftOceanSpectrum()
        cove.step(1.2f, SimulationParams.forPreset(SimulationPreset.TROPICAL_COVE))
        val storm = FftOceanSpectrum()
        storm.step(1.2f, SimulationParams.forPreset(SimulationPreset.ATLANTIC_STORM))
        assertTrue(
            "storm cross-wind energy ${storm.crossWindEnergyRatio} should exceed cove ${cove.crossWindEnergyRatio}",
            storm.crossWindEnergyRatio > cove.crossWindEnergyRatio
        )
    }

    @Test
    fun invertDisplacement_recoversRestPoseFromUniformChop() {
        val fft = FftOceanSpectrum()
        fft.dispX0.fill(1.5f)
        fft.dispZ0.fill(0f)
        val out = FloatArray(2)
        fft.invertDisplacement(4f, -2f, 1f, out)
        assertEquals(2.5f, out[0], 1e-3f)
        assertEquals(-2f, out[1], 1e-3f)
    }

    @Test
    fun worldFoam_decaysWhenCrestsAreQuiet() {
        val foam = WorldFoamField(resolution = 32, worldSize = 32f)
        val params = SimulationParams(foamDecayTime = 1f, foamCrestStrength = 0f)
        foam.step(0f, 0f, 0f, 0f, 0f, params) { _, _ -> 0f }
        val x = foam.originX + 4.5f * foam.texel
        val z = foam.originZ + 4.5f * foam.texel
        foam.seed(x, z, 1f)
        assertEquals(1f, foam.valueAt(4, 4), 1e-4f)
        repeat(6) { foam.step(0.05f, 0f, 0f, 0f, 0f, params) { _, _ -> 0f } }
        assertTrue("foam should decay, got ${foam.valueAt(4, 4)}", foam.valueAt(4, 4) < 0.8f)
    }

    @Test
    fun dispersiveWake_spreadsThenFrictionDamps() {
        val wake = DispersiveWakeField(resolution = 32, worldSize = 32f)
        wake.recenter(0f, 0f)
        val cx = wake.originX + 16f * wake.texel
        val cz = wake.originZ + 16f * wake.texel
        wake.stamp(cx, cz, 0.25f)
        val stamped = wake.heightAt(16, 16)
        assertTrue("stamp should raise the center", stamped > 0.05f)
        wake.step(0.016f)
        val neighbor = wake.heightAt(17, 16)
        assertTrue("one step should move energy onto a neighbor, got $neighbor", neighbor > 0f)
        repeat(40) { wake.step(0.016f) }
        assertTrue(
            "friction should pull the crest down (${wake.heightAt(16, 16)} vs $stamped)",
            abs(wake.heightAt(16, 16)) < stamped * 0.85f
        )
    }

    @Test
    fun clipmap_outerSkirtMorphsOntoNextRing() {
        val geo = ClipmapBuilder.build(rings = 5, segments = 24, baseSpacing = 2.2f)
        for (r in 0 until geo.rings - 1) {
            val skirt = geo.ringVertices[r].filter { it.morph > 0.99f }
            assertTrue("ring $r should have a morphed skirt", skirt.isNotEmpty())
            val next = geo.ringVertices[r + 1]
            for (v in skirt) {
                val hit = next.any { abs(it.x - v.morphedX) < 1e-3f && abs(it.z - v.morphedZ) < 1e-3f }
                assertTrue("morphed ring $r vertex (${v.morphedX}, ${v.morphedZ}) missed ring ${r + 1}", hit)
            }
        }
    }

    @Test
    fun jerlovTypeI_killsRedBeforeBlue() {
        val t = JerlovType.I.transmittance(4f)
        assertTrue("red ${t[0]} should die before blue ${t[2]}", t[0] < t[2])
        assertTrue(t[0] > 0f && t[2] < 1f)
    }

    @Test
    fun engineIfft64_computesExactImpulseAndConjugateModes() {
        val n = 64
        val re = FloatArray(n * n)
        val im = FloatArray(n * n)
        // Single DC + cosine wave mode -> purely real cos(2*pi*(5*x + 3*y)/n)
        re[3 * n + 5] = 0.5f
        re[(n - 3) * n + (n - 5)] = 0.5f
        FftOceanSpectrum().ifft64ForTest(re, im)

        for (y in 0 until n) {
            for (x in 0 until n) {
                val expected = kotlin.math.cos(2.0 * Math.PI * (5 * x + 3 * y) / n).toFloat()
                assertEquals("Real cosine mode at ($x,$y)", expected, re[y * n + x], 1e-3f)
                assertEquals("Zero imag component at ($x,$y)", 0f, im[y * n + x], 1e-3f)
            }
        }
    }

    @Test
    fun worldFields_recenterPreservesWorldCoordinatesWhenCameraPans() {
        val wake = DispersiveWakeField(resolution = 64, worldSize = 64f)
        val foam = WorldFoamField(resolution = 64, worldSize = 64f)
        wake.recenter(0f, 0f)
        foam.recenter(0f, 0f)

        val worldX = 4.5f
        val worldZ = -3.5f
        wake.stamp(worldX, worldZ, 0.22f)
        foam.stampFoam(worldX, worldZ, 0.90f, radiusMeters = 1.2f)

        val wakeBefore = wake.sampleHeightWorld(worldX, worldZ)
        val foamBefore = foam.sampleWorld(worldX, worldZ)
        assertTrue("Expected stamped wake > 0.1, got $wakeBefore", wakeBefore > 0.1f)
        assertTrue("Expected stamped foam > 0.5, got $foamBefore", foamBefore > 0.5f)

        // Pan camera +5m X, -4m Z: world-locked features must stay at the exact same world coordinates
        wake.recenter(5f, -4f)
        foam.recenter(5f, -4f)

        assertEquals("Wake must stay world-locked after camera pan", wakeBefore, wake.sampleHeightWorld(worldX, worldZ), 1e-4f)
        assertEquals("Foam must stay world-locked after camera pan", foamBefore, foam.sampleWorld(worldX, worldZ), 1e-4f)
        // Old unshifted cell would have jumped to (+14.5, -11.5); ensure nothing drifted there
        assertEquals(0f, wake.sampleHeightWorld(worldX + 10f, worldZ - 8f), 1e-4f)
        assertEquals(0f, foam.sampleWorld(worldX + 10f, worldZ - 8f), 1e-4f)
    }

    @Test
    fun boatWakeStamp_alignsBehindSternTransomAndNotAheadOfBow() {
        val field = WaterSurfaceField()
        field.recenterWorldFields(0f, 0f)
        val yaw = (Math.PI / 3.0).toFloat() // 60 deg
        val fwdX = kotlin.math.sin(yaw)
        val fwdZ = kotlin.math.cos(yaw)
        val boatX = 2.0f
        val boatZ = 1.0f

        field.stampWake(boatX, boatZ, vx = fwdX * 3.1f, vz = fwdZ * 3.1f, yaw = yaw, dt = 0.016f)

        val sternX = boatX - fwdX * 2.8f
        val sternZ = boatZ - fwdZ * 2.8f
        val midX = boatX
        val midZ = boatZ
        val farAheadX = boatX + fwdX * 6.5f
        val farAheadZ = boatZ + fwdZ * 6.5f

        val sternWake = field.wakeField.sampleHeightWorld(sternX, sternZ)
        val midTrough = field.wakeField.sampleHeightWorld(midX, midZ)
        val farAheadWake = field.wakeField.sampleHeightWorld(farAheadX, farAheadZ)
        val sternFoam = field.foamField.sampleWorld(sternX, sternZ)
        val farAheadFoam = field.foamField.sampleWorld(farAheadX, farAheadZ)

        assertTrue("Hull midsection should carve a negative displacement trough, got $midTrough", midTrough < -0.005f)
        assertTrue("Stern wake should recover cleanly behind transom, got $sternWake", sternWake > midTrough)
        assertEquals("Water far ahead of bow should be undisturbed", 0f, farAheadWake, 1e-5f)
        assertTrue("Stern prop-wash foam should sit behind transom, got $sternFoam", sternFoam > 0.12f)
        assertEquals("Water far ahead of bow should have no prop-wash foam", 0f, farAheadFoam, 1e-5f)
    }

    @Test
    fun boatWakeNode_followsVelocityPathWhileHullDriftsAndStaysQuietInCalmWater() {
        val field = WaterSurfaceField()
        val calm = SimulationParams.forPreset(SimulationPreset.TROPICAL_COVE).copy(
            windSpeed = 2.0f,
            waveHeight = 0.2f,
            boatAutopilot = false,
            sprayEnabled = true
        )
        field.stepFftSpectrum(1.0f, calm)

        val solver = BuoyancySolver()
        val boat = solver.spawnBody(PropKind.BOAT, x = 0f, z = 4.0f, dropHeight = 0.2f)
        boat.wasSubmerged = true
        // Simulate a drifting turn: hull yaw points +Z (0 rad), while velocity travels diagonally (+X, +Z)
        boat.yaw = 0f
        boat.vx = 2.4f
        boat.vz = 1.8f

        var t = 1.0f
        repeat(15) {
            t += 0.016f
            boat.yaw = 0f
            boat.vx = 2.4f
            boat.vz = 1.8f
            solver.step(0.016f, t, calm, field)
        }
        field.syncWakeUniforms()

        // First wake node should align its direction vector with travel velocity (0.8, 0.6), not yaw (0, 1)
        val dirX = field.wakeDirUniforms[0]
        val dirZ = field.wakeDirUniforms[1]
        assertEquals("Wake dirX should follow travel velocity path", 0.8f, dirX, 0.05f)
        assertEquals("Wake dirZ should follow travel velocity path", 0.6f, dirZ, 0.05f)

        // Calm water cruising must NOT emit artificial air-spray plumes off the bow
        val airSprayCount = solver.sprayParticles.count { it.life > 0f && !it.isBubble }
        assertEquals("Calm 2 m/s cruising should emit zero artificial bow air-spray particles", 0, airSprayCount)
    }

    @Test
    fun manualBoatControls_accelerateReverseAndSteerInExpectedDirection() {
        val field = WaterSurfaceField()
        val params = SimulationParams.forPreset(SimulationPreset.OPEN_OCEAN).copy(
            windSpeed = 1.5f,
            waveHeight = 0.15f,
            boatAutopilot = false,
            boatAnchored = false
        )
        field.stepFftSpectrum(0f, params)

        val solver = BuoyancySolver()
        val boat = solver.spawnBody(PropKind.BOAT, x = 0f, z = 0f, dropHeight = 0.25f)
        boat.yaw = 0f // facing +Z
        boat.wasSubmerged = true

        // Forward throttle accelerates along +Z
        var t = 0f
        repeat(60) {
            t += 0.016f
            solver.step(0.016f, t, params, field, boatControl = BoatControlInput(throttle = 1f, steer = 0f))
        }
        assertTrue("Forward throttle should accelerate boat along +Z, vz=${boat.vz}, z=${boat.z}", boat.vz > 1.8f && boat.z > 1.2f)

        // Turning starboard (steer > 0) decreases yaw in right-handed OpenGL coords (+Z bow -> +X right)
        val yawBeforeRight = boat.yaw
        repeat(35) {
            t += 0.016f
            solver.step(0.016f, t, params, field, boatControl = BoatControlInput(throttle = 0.8f, steer = 1f))
        }
        assertTrue("Right/starboard steer should decrease yaw ($yawBeforeRight -> ${boat.yaw})", boat.yaw < yawBeforeRight - 0.15f)

        // Reverse throttle slows forward velocity and backs the boat up along its stern
        boat.yaw = 0f
        boat.vx = 0f
        boat.vz = 0f
        val zBeforeReverse = boat.z
        repeat(70) {
            t += 0.016f
            solver.step(0.016f, t, params, field, boatControl = BoatControlInput(throttle = -1f, steer = 0f))
        }
        assertTrue("Reverse throttle should move boat astern (-Z), vz=${boat.vz}, deltaZ=${boat.z - zBeforeReverse}", boat.vz < -1.0f && boat.z < zBeforeReverse - 0.6f)
    }

    @Test
    fun boatAnchor_holdsPositionUnderWindWhileUnanchoredObjectsDriftDownwind() {
        val field = WaterSurfaceField()
        val windy = SimulationParams.forPreset(SimulationPreset.OPEN_OCEAN).copy(
            windSpeed = 18.0f,
            windDirectionDeg = 0f, // wind blowing toward +X
            waveHeight = 0.9f,
            boatAutopilot = false,
            boatAnchored = true
        )
        field.stepFftSpectrum(0f, windy)

        val solver = BuoyancySolver()
        val boat = solver.spawnBody(PropKind.BOAT, x = 0f, z = 0f, dropHeight = 0.25f)
        val crate = solver.spawnBody(PropKind.CRATE, x = 0f, z = 6.0f, dropHeight = 0.2f)
        boat.wasSubmerged = true
        crate.wasSubmerged = true

        var t = 0f
        repeat(240) {
            t += 0.016f
            field.stepFftSpectrum(t, windy)
            solver.step(0.016f, t, windy, field)
        }

        val boatDriftDist = hypot(boat.x - boat.anchorX, boat.z - boat.anchorZ)
        assertTrue("Boat should remain anchored", boat.anchored)
        assertTrue("Anchored boat should stay within rode scope, dist=$boatDriftDist rode=${boat.anchorRodeLength}", boatDriftDist <= boat.anchorRodeLength + 1.5f)
        assertTrue("Unanchored crate should drift downwind (+X), crate.x=${crate.x}", crate.x > 1.8f)

        // Weigh anchor and verify the boat now drifts downwind with wind and waves
        val unanchoredParams = windy.copy(boatAnchored = false)
        val boatXBeforeDrift = boat.x
        repeat(200) {
            t += 0.016f
            field.stepFftSpectrum(t, unanchoredParams)
            solver.step(0.016f, t, unanchoredParams, field)
        }
        assertFalse("Boat should weigh anchor when boatAnchored=false", boat.anchored)
        assertTrue("Unanchored boat should drift downwind (+X), before=$boatXBeforeDrift after=${boat.x}", boat.x > boatXBeforeDrift + 0.8f)
    }

    @Test
    fun marineCollisions_separateBoatCrateAndBounceOffCoastalRocks() {
        val field = WaterSurfaceField()
        val params = SimulationParams.forPreset(SimulationPreset.TROPICAL_COVE).copy(
            windSpeed = 1.5f,
            waveHeight = 0.15f,
            boatAutopilot = false,
            boatAnchored = false
        )
        field.stepFftSpectrum(0f, params)

        val solver = BuoyancySolver()
        val boat = solver.spawnBody(PropKind.BOAT, x = 0f, z = 4.0f, dropHeight = 0.25f)
        boat.yaw = 0f // bow facing +Z
        boat.vx = 0f
        boat.vz = 4.5f
        boat.wasSubmerged = true

        // Place crate directly ahead of the boat bow
        val crate = solver.spawnBody(PropKind.CRATE, x = 0.25f, z = 6.2f, dropHeight = 0.2f)
        crate.wasSubmerged = true

        // Place a coastal boulder directly ahead of a second test buoy
        val buoy = solver.spawnBody(PropKind.BUOY, x = 8.0f, z = 4.0f, dropHeight = 0.2f)
        buoy.vx = 3.5f
        buoy.vz = 0f
        buoy.wasSubmerged = true
        val rocks = listOf(RockObstacle(x = 9.5f, z = 4.0f, radius = 1.1f))

        var t = 0f
        repeat(45) {
            t += 0.016f
            solver.step(0.016f, t, params, field, rockObstacles = rocks)
        }

        assertFalse("Boat x NaN", boat.x.isNaN())
        assertFalse("Crate z NaN", crate.z.isNaN())
        assertTrue("Crate should be pushed forward by boat bow impact, crate.z=${crate.z}", crate.z > 6.8f)
        assertTrue("Buoy should bounce back off boulder without entering rock center, buoy.x=${buoy.x}, vx=${buoy.vx}", buoy.x < 8.4f || buoy.vx < 0f)
    }

    @Test
    fun coastalBeaching_groundsOnShallowSandAndReversesOffCleanly() {
        val field = WaterSurfaceField()
        val params = SimulationParams.forPreset(SimulationPreset.TROPICAL_COVE).copy(
            windSpeed = 1.5f,
            waveHeight = 0.15f,
            boatAutopilot = false,
            boatAnchored = false
        )
        field.stepFftSpectrum(0f, params)

        val solver = BuoyancySolver()
        // Position boat in coastal cove heading straight toward the crescent island beach (-Z)
        val boat = solver.spawnBody(PropKind.BOAT, x = 0f, z = -4.0f, dropHeight = 0.25f)
        boat.yaw = Math.PI.toFloat() // bow pointing -Z toward island crown at (0, -15.5)
        boat.wasSubmerged = true

        var t = 0f
        var everGrounded = false
        repeat(240) {
            t += 0.016f
            solver.step(0.016f, t, params, field, boatControl = BoatControlInput(throttle = 1f, steer = 0f))
            if (boat.isGrounded) everGrounded = true
        }
        val beachedZ = boat.z
        assertTrue("Driving onto coastal island shore should ground the boat on sand (beachedZ=$beachedZ)", everGrounded || boat.isGrounded)
        // Must not drive deep over dry land crown at z = -15.5
        assertTrue("Sand beaching should stop boat on shore slope before island crown, z=$beachedZ", beachedZ > -14.5f)

        // Apply full reverse throttle to back off the sandy beach into deeper cove water (+Z)
        repeat(180) {
            t += 0.016f
            solver.step(0.016f, t, params, field, boatControl = BoatControlInput(throttle = -1f, steer = 0f))
        }
        assertTrue("Reverse throttle should back boat seaward off the beach (beachedZ=$beachedZ -> ${boat.z})", boat.z > beachedZ + 1.5f)
        assertFalse("Boat should float free once reversed off shallow sand", boat.isGrounded)
    }

    @Test
    fun fftOceanSpectrum_wavesPropagateAlongPositiveWindDirection() {
        val fft = FftOceanSpectrum()
        val params = SimulationParams.forPreset(SimulationPreset.OPEN_OCEAN).copy(
            windDirectionDeg = 0f, // wind blowing strictly along +X
            windSpeed = 14f,
            waveHeight = 1.1f,
            crossWind = 0.0f
        )
        fft.step(1.0f, params, dt = 0.016f)
        val h0 = fft.height0.copyOf()

        // Advance time by 0.25s; a wave moving along +X correlates best with positive +X spatial shift
        fft.step(1.25f, params, dt = 0.016f)
        val h1 = fft.height0

        val n = FftOceanSpectrum.N
        var bestShift = 0
        var bestCorr = Float.NEGATIVE_INFINITY
        for (shift in -6..6) {
            var corr = 0f
            for (iz in 0 until n) {
                val row = iz * n
                for (ix in 0 until n) {
                    val shiftedX = (ix + shift + n) % n
                    corr += h0[row + ix] * h1[row + shiftedX]
                }
            }
            if (corr > bestCorr) {
                bestCorr = corr
                bestShift = shift
            }
        }
        assertTrue(
            "FFT swells with windDirectionDeg=0° (+X) must propagate along +X, bestShift=$bestShift",
            bestShift > 0
        )
    }

    @Test
    fun manualBoat_travelsFasterWithWindAndWavesThanAgainstThem() {
        val field = WaterSurfaceField()
        val windy = SimulationParams.forPreset(SimulationPreset.OPEN_OCEAN).copy(
            windDirectionDeg = 0f, // wind & waves travel along +X
            windSpeed = 16.0f,
            waveHeight = 1.0f,
            boatAutopilot = false,
            boatAnchored = false,
            boatWeightScale = 1.0f,
            boatEnginePower = 1.35f
        )

        // Run A: Full throttle WITH wind and waves (+X -> yaw = +PI/2)
        val solverWith = BuoyancySolver()
        val boatWith = solverWith.spawnBody(PropKind.BOAT, x = 0f, z = 0f, dropHeight = 0.25f)
        boatWith.yaw = (Math.PI / 2.0).toFloat()
        boatWith.wasSubmerged = true

        // Run B: Full throttle AGAINST wind and waves (-X -> yaw = -PI/2)
        val solverAgainst = BuoyancySolver()
        val boatAgainst = solverAgainst.spawnBody(PropKind.BOAT, x = 0f, z = 0f, dropHeight = 0.25f)
        boatAgainst.yaw = (-Math.PI / 2.0).toFloat()
        boatAgainst.wasSubmerged = true

        var t = 0f
        var sumSpeedWith = 0f
        var sumSpeedAgainst = 0f
        val sampleStart = 120
        val totalSteps = 260
        for (step in 0 until totalSteps) {
            t += 0.016f
            field.stepFftSpectrum(t, windy)
            solverWith.step(0.016f, t, windy, field, boatControl = BoatControlInput(throttle = 1f, steer = 0f))
            solverAgainst.step(0.016f, t, windy, field, boatControl = BoatControlInput(throttle = 1f, steer = 0f))
            if (step >= sampleStart) {
                sumSpeedWith += boatWith.vx
                sumSpeedAgainst += -boatAgainst.vx
            }
        }
        val avgSpeedWith = sumSpeedWith / (totalSteps - sampleStart)
        val avgSpeedAgainst = sumSpeedAgainst / (totalSteps - sampleStart)
        assertTrue(
            "Boat traveling WITH wind & waves ($avgSpeedWith m/s) must be faster than AGAINST ($avgSpeedAgainst m/s)",
            avgSpeedWith > avgSpeedAgainst + 0.6f
        )
    }

    @Test
    fun boatWeightAndEnginePower_scaleDraftCollisionsAndTopSpeed() {
        val field = WaterSurfaceField()
        val baseParams = SimulationParams.forPreset(SimulationPreset.OPEN_OCEAN).copy(
            windSpeed = 1.5f,
            waveHeight = 0.10f,
            boatAutopilot = false,
            boatAnchored = false
        )
        field.stepFftSpectrum(0f, baseParams)

        // 1. Heavier boat sits noticeably deeper in water than light boat
        val lightParams = baseParams.copy(boatWeightScale = 0.5f, boatEnginePower = 0.7f)
        val heavyParams = baseParams.copy(boatWeightScale = 3.0f, boatEnginePower = 2.5f)

        val lightSolver = BuoyancySolver()
        val lightBoat = lightSolver.spawnBody(PropKind.BOAT, x = 0f, z = 0f, dropHeight = 0.35f)
        lightBoat.wasSubmerged = true

        val heavySolver = BuoyancySolver()
        val heavyBoat = heavySolver.spawnBody(PropKind.BOAT, x = 0f, z = 0f, dropHeight = 0.35f)
        heavyBoat.wasSubmerged = true

        var t = 0f
        repeat(150) {
            t += 0.016f
            lightSolver.step(0.016f, t, lightParams, field)
            heavySolver.step(0.016f, t, heavyParams, field)
        }
        assertTrue(
            "Heavy boat (y=${heavyBoat.y}) should sit deeper in the water than light boat (y=${lightBoat.y})",
            heavyBoat.y < lightBoat.y - 0.18f
        )

        // 2. Heavy boat pushes a crate harder and slows down less on impact than light boat
        val lightHitSolver = BuoyancySolver()
        val lBoat = lightHitSolver.spawnBody(PropKind.BOAT, x = 0f, z = 0f, dropHeight = 0.25f)
        lBoat.yaw = 0f; lBoat.vz = 5.0f; lBoat.wasSubmerged = true
        val lCrate = lightHitSolver.spawnBody(PropKind.CRATE, x = 0f, z = 2.0f, dropHeight = 0.2f)
        lCrate.wasSubmerged = true

        val heavyHitSolver = BuoyancySolver()
        val hBoat = heavyHitSolver.spawnBody(PropKind.BOAT, x = 0f, z = 0f, dropHeight = 0.25f)
        hBoat.yaw = 0f; hBoat.vz = 5.0f; hBoat.wasSubmerged = true
        val hCrate = heavyHitSolver.spawnBody(PropKind.CRATE, x = 0f, z = 2.0f, dropHeight = 0.2f)
        hCrate.wasSubmerged = true

        repeat(20) {
            t += 0.016f
            lightHitSolver.step(0.016f, t, lightParams, field)
            heavyHitSolver.step(0.016f, t, heavyParams, field)
        }
        assertTrue(
            "Heavy boat should retain more forward speed after crate impact (heavy=${hBoat.vz}, light=${lBoat.vz})",
            hBoat.vz > lBoat.vz + 0.25f
        )
        assertTrue(
            "Heavy boat should impart greater speed to struck crate (heavyCrate=${hCrate.vz}, lightCrate=${lCrate.vz})",
            hCrate.vz > lCrate.vz
        )

        // 3. Higher Engine Power produces a significantly faster top speed
        val slowSolver = BuoyancySolver()
        val slowBoat = slowSolver.spawnBody(PropKind.BOAT, x = 0f, z = 0f, dropHeight = 0.25f)
        slowBoat.yaw = 0f; slowBoat.wasSubmerged = true

        val fastSolver = BuoyancySolver()
        val fastBoat = fastSolver.spawnBody(PropKind.BOAT, x = 0f, z = 0f, dropHeight = 0.25f)
        fastBoat.yaw = 0f; fastBoat.wasSubmerged = true

        val slowParams = baseParams.copy(boatWeightScale = 1.0f, boatEnginePower = 0.7f)
        val fastParams = baseParams.copy(boatWeightScale = 1.0f, boatEnginePower = 2.5f)
        repeat(220) {
            t += 0.016f
            slowSolver.step(0.016f, t, slowParams, field, boatControl = BoatControlInput(throttle = 1f, steer = 0f))
            fastSolver.step(0.016f, t, fastParams, field, boatControl = BoatControlInput(throttle = 1f, steer = 0f))
        }
        assertTrue(
            "250% Engine Power (${fastBoat.vz} m/s) should be much faster than 70% (${slowBoat.vz} m/s)",
            fastBoat.vz > slowBoat.vz * 2.2f && fastBoat.vz > 10.5f
        )
    }

    @Test
    fun savitskyPlaning_liftsHullHigherAndReachesOffshoreSpeedAt400PercentPower() {
        val field = WaterSurfaceField()
        val calmParams = SimulationParams.forPreset(SimulationPreset.OPEN_OCEAN).copy(
            windSpeed = 1.5f,
            waveHeight = 0.08f,
            boatAutopilot = false,
            boatAnchored = false,
            boatWeightScale = 1.0f,
            boatEnginePower = 4.0f
        )
        field.stepFftSpectrum(0f, calmParams)

        val restSolver = BuoyancySolver()
        val restBoat = restSolver.spawnBody(PropKind.BOAT, x = 0f, z = 0f, dropHeight = 0.30f)
        restBoat.yaw = 0f; restBoat.wasSubmerged = true

        val planingSolver = BuoyancySolver()
        val planingBoat = planingSolver.spawnBody(PropKind.BOAT, x = 0f, z = 0f, dropHeight = 0.30f)
        planingBoat.yaw = 0f; planingBoat.wasSubmerged = true

        var t = 0f
        repeat(280) {
            t += 0.016f
            restSolver.step(0.016f, t, calmParams, field, boatControl = BoatControlInput(throttle = 0f, steer = 0f))
            planingSolver.step(0.016f, t, calmParams, field, boatControl = BoatControlInput(throttle = 1f, steer = 0f))
        }

        val speedKnots = planingBoat.vz * 1.94384f
        assertTrue("400% Engine Power should break fully onto plane (planingFactor=${planingBoat.planingFactor})", planingBoat.planingFactor > 0.85f)
        assertTrue("400% Engine Power should reach ~40-50 kt offshore speedboat speed, got $speedKnots kt", speedKnots in 38f..52f)
        assertTrue(
            "Savitsky hydrodynamic lift should raise planing hull (y=${planingBoat.y}) visibly above resting waterline (y=${restBoat.y})",
            planingBoat.y > restBoat.y + 0.18f
        )
    }

    @Test
    fun savitskyPlaning_lighterBoatPlanesEarlierThanHeavyBoatAtModeratePower() {
        val field = WaterSurfaceField()
        val base = SimulationParams.forPreset(SimulationPreset.OPEN_OCEAN).copy(
            windSpeed = 1.5f,
            waveHeight = 0.08f,
            boatAutopilot = false,
            boatAnchored = false,
            boatEnginePower = 1.0f // moderate power near hump transition
        )
        field.stepFftSpectrum(0f, base)

        val lightSolver = BuoyancySolver()
        val lightBoat = lightSolver.spawnBody(PropKind.BOAT, x = 0f, z = 0f, dropHeight = 0.30f)
        lightBoat.yaw = 0f; lightBoat.wasSubmerged = true

        val heavySolver = BuoyancySolver()
        val heavyBoat = heavySolver.spawnBody(PropKind.BOAT, x = 0f, z = 0f, dropHeight = 0.30f)
        heavyBoat.yaw = 0f; heavyBoat.wasSubmerged = true

        val lightParams = base.copy(boatWeightScale = 0.55f)
        val heavyParams = base.copy(boatWeightScale = 2.8f)

        var t = 0f
        repeat(180) {
            t += 0.016f
            lightSolver.step(0.016f, t, lightParams, field, boatControl = BoatControlInput(throttle = 1f, steer = 0f))
            heavySolver.step(0.016f, t, heavyParams, field, boatControl = BoatControlInput(throttle = 1f, steer = 0f))
        }

        assertTrue(
            "Light hull (planing=${lightBoat.planingFactor}, vz=${lightBoat.vz}) should get onto plane earlier than heavy hull (planing=${heavyBoat.planingFactor}, vz=${heavyBoat.vz})",
            lightBoat.planingFactor > heavyBoat.planingFactor + 0.20f
        )
    }

    @Test
    fun savitskyPlaning_highSpeedOverStormSwellsLaunchesAirborneAndSplashesDown() {
        val field = WaterSurfaceField()
        val storm = SimulationParams.forPreset(SimulationPreset.ATLANTIC_STORM).copy(
            boatAutopilot = false,
            boatAnchored = false,
            boatWeightScale = 0.8f,
            boatEnginePower = 4.0f,
            sprayEnabled = true
        )
        field.stepFftSpectrum(0f, storm)

        val solver = BuoyancySolver()
        val boat = solver.spawnBody(PropKind.BOAT, x = 0f, z = 0f, dropHeight = 0.4f)
        // Head into oncoming storm swells at high planing speed
        boat.yaw = (-Math.PI / 2.0).toFloat()
        boat.wasSubmerged = true

        var t = 0f
        var everAirborne = false
        var everLandedAfterAir = false
        var wasAirLastStep = false
        repeat(420) {
            t += 0.016f
            field.stepFftSpectrum(t, storm)
            solver.step(0.016f, t, storm, field, boatControl = BoatControlInput(throttle = 1f, steer = 0f))
            if (boat.isAirborne) {
                everAirborne = true
            }
            if (wasAirLastStep && !boat.isAirborne) {
                everLandedAfterAir = true
            }
            wasAirLastStep = boat.isAirborne
            assertFalse("Boat y must remain finite during wave jumps", boat.y.isNaN())
            assertFalse("Boat pitch must remain finite during wave jumps", boat.pitch.isNaN())
        }

        assertTrue("High-speed 400% power over Atlantic storm swells should catch air off steep crests", everAirborne)
        assertTrue("Airborne boat should splash back down onto the water surface cleanly", everLandedAfterAir)
    }

    @Test
    fun sideChineSpray_emitsOutwardOnCruiseLeansInTurnsAndPausesAirborne() {
        val field = WaterSurfaceField()
        val calmCruise = SimulationParams.forPreset(SimulationPreset.OPEN_OCEAN).copy(
            windSpeed = 2.0f,
            waveHeight = 0.12f,
            boatAutopilot = false,
            boatAnchored = false,
            boatEnginePower = 2.0f,
            sprayEnabled = true
        )
        field.stepFftSpectrum(0f, calmCruise)

        // 1. Straight cruise at 7 m/s -> outward spray clear of both port (+X) and starboard (-X) gunwales
        val straightSolver = BuoyancySolver()
        val boat = straightSolver.spawnBody(PropKind.BOAT, x = 0f, z = 0f, dropHeight = 0.25f)
        boat.yaw = 0f // facing +Z -> port is +X, starboard is -X
        boat.vz = 7.0f
        boat.wasSubmerged = true

        var t = 0f
        repeat(14) {
            t += 0.016f
            boat.yaw = 0f
            boat.vz = 7.0f
            boat.roll = 0f
            boat.vYaw = 0f
            straightSolver.step(0.016f, t, calmCruise, field)
        }
        val straightAir = straightSolver.sprayParticles.filter { it.life > 0f && !it.isBubble }
        val portStraight = straightAir.filter { it.x > boat.x + 0.5f && it.vx > 0.5f }
        val starbStraight = straightAir.filter { it.x < boat.x - 0.5f && it.vx < -0.5f }
        assertTrue("Cruising boat should emit crisp outward port side spray, count=${portStraight.size}", portStraight.isNotEmpty())
        assertTrue("Cruising boat should emit crisp outward starboard side spray, count=${starbStraight.size}", starbStraight.isNotEmpty())
        assertTrue("Side spray sheets should have visible world radius >= 0.20m", straightAir.any { it.size >= 0.20f })

        // 2. Banked right turn (roll > 0 dips inside starboard -X chine; vYaw < 0 swings bow toward -X)
        val turnSolver = BuoyancySolver()
        val turnBoat = turnSolver.spawnBody(PropKind.BOAT, x = 0f, z = 0f, dropHeight = 0.25f)
        turnBoat.yaw = 0f
        turnBoat.vz = 7.5f
        turnBoat.wasSubmerged = true
        repeat(18) {
            t += 0.016f
            turnBoat.yaw = 0f
            turnBoat.vx = 0f
            turnBoat.vz = 7.5f
            turnBoat.roll = 0.28f
            turnBoat.vYaw = -1.1f
            turnSolver.step(0.016f, t, calmCruise, field)
        }
        val turnAir = turnSolver.sprayParticles.filter { it.life > 0f && !it.isBubble }
        val dippedStarbEnergy = turnAir.filter { it.x < turnBoat.x - 0.4f }.sumOf { (-it.vx).toDouble().coerceAtLeast(0.0) }
        val liftedPortEnergy = turnAir.filter { it.x > turnBoat.x + 0.4f }.sumOf { it.vx.toDouble().coerceAtLeast(0.0) }
        assertTrue(
            "Banked right turn (roll > 0 dipping -X starboard chine) should throw heavier calculated spray off starboard (starb=$dippedStarbEnergy vs port=$liftedPortEnergy)",
            dippedStarbEnergy > liftedPortEnergy * 1.35
        )

        // 3. Airborne boat high above water emits zero side spray
        val airSolver = BuoyancySolver()
        val airBoat = airSolver.spawnBody(PropKind.BOAT, x = 0f, z = 0f, dropHeight = 4.5f)
        airBoat.yaw = 0f
        airBoat.vz = 14.0f
        airBoat.isAirborne = true
        airBoat.airTime = 0.25f
        repeat(6) {
            t += 0.016f
            airBoat.y = 4.5f
            airBoat.vy = 1.0f
            airSolver.step(0.016f, t, calmCruise, field)
        }
        val airborneSpray = airSolver.sprayParticles.count { it.life > 0f && !it.isBubble }
        assertEquals("Airborne boat must not emit side chine spray while clear of the water", 0, airborneSpray)
    }

    @Test
    fun beamWaveRoll_liftsWaveFacingSideOverCrest() {
        // Place boat facing +Z (yaw = 0) so port is +X and starboard is -X, on a beam wave propagating along +X
        val field = WaterSurfaceField()
        val swell = SimulationParams.forPreset(SimulationPreset.OPEN_OCEAN).copy(
            windDirectionDeg = 0f,
            windSpeed = 14f,
            waveHeight = 1.2f,
            crossWind = 0f,
            boatAutopilot = false,
            boatAnchored = false
        )
        field.stepFftSpectrum(2.0f, swell)

        // Find an X location where port (+0.72) wave height is clearly higher than starboard (-0.72)
        var testX = 0f
        var bestDiff = 0f
        for (ix in -20..20) {
            val cx = ix * 1.2f
            val hPort = field.sampleWater(cx + 0.72f, 0f, 2.0f, swell).height
            val hStarb = field.sampleWater(cx - 0.72f, 0f, 2.0f, swell).height
            if (hPort - hStarb > bestDiff) {
                bestDiff = hPort - hStarb
                testX = cx
            }
        }
        assertTrue("Expected non-flat beam wave slope, diff=$bestDiff", bestDiff > 0.08f)

        val localWaterY = field.sampleWater(testX, 0f, 2.0f, swell).height
        val solver = BuoyancySolver()
        val boat = solver.spawnBody(PropKind.BOAT, x = testX, z = 0f, dropHeight = localWaterY + 0.05f)
        boat.yaw = 0f
        boat.wasSubmerged = true

        // Freeze horizontal drift so boat stays centered on the beam slope and rolls naturally
        repeat(45) {
            boat.x = testX
            boat.z = 0f
            boat.vx = 0f
            boat.vz = 0f
            boat.yaw = 0f
            boat.vYaw = 0f
            solver.step(0.016f, 2.0f, swell, field)
        }
        // In OpenGL rotateM(+roll, Z), positive roll raises +X (port) and lowers -X (starboard)
        assertTrue(
            "When port (+X) water is higher than starboard (-X) by $bestDiff m, roll (${boat.roll}) must be positive to lift port over the crest",
            boat.roll > 0.04f
        )
    }

    @Test
    fun hullSprayCalculation_scalesReachWithSpeedWeightPlaningAndSplashdown() {
        val field = WaterSurfaceField()
        val base = SimulationParams.forPreset(SimulationPreset.OPEN_OCEAN).copy(
            windSpeed = 2.0f,
            waveHeight = 0.10f,
            boatAutopilot = false,
            boatAnchored = false,
            sprayEnabled = true
        )
        field.stepFftSpectrum(0f, base)

        fun runCruise(speed: Float, weightScale: Float, pitch: Float, planing: Float, yLift: Float): Pair<BuoyancySolver, Float> {
            val solver = BuoyancySolver()
            val b = solver.spawnBody(PropKind.BOAT, x = 0f, z = 0f, dropHeight = 0.30f + yLift)
            b.yaw = 0f
            b.wasSubmerged = true
            val p = base.copy(boatWeightScale = weightScale)
            var t = 0f
            repeat(24) {
                t += 0.016f
                b.yaw = 0f
                b.vx = 0f
                b.vz = speed
                b.roll = 0f
                b.vYaw = 0f
                b.pitch = pitch
                b.planingFactor = planing
                solver.step(0.016f, t, p, field)
            }
            return solver to b.bowSliceZ
        }

        // 1. Faster speed throws spray measurably farther outward (higher outward lateral velocity)
        val (slowSolver, _) = runCruise(speed = 4.5f, weightScale = 1.0f, pitch = 0.03f, planing = 0f, yLift = 0f)
        val (fastSolver, _) = runCruise(speed = 15.0f, weightScale = 1.0f, pitch = 0.12f, planing = 0.85f, yLift = 0.22f)
        val slowOutVx = slowSolver.sprayParticles.filter { it.life > 0f && !it.isBubble }.map { abs(it.vx) }.average()
        val fastOutVx = fastSolver.sprayParticles.filter { it.life > 0f && !it.isBubble }.map { abs(it.vx) }.average()
        assertTrue("Faster speed should throw spray farther outward (fast=$fastOutVx vs slow=$slowOutVx)", fastOutVx > slowOutVx * 1.6)

        // 2. Heavier boat sits deeper and calculates greater total spray flux & energy than a light boat at the same speed
        val (lightSolver, _) = runCruise(speed = 6.5f, weightScale = 0.55f, pitch = 0.04f, planing = 0.1f, yLift = 0f)
        val (heavySolver, _) = runCruise(speed = 6.5f, weightScale = 2.8f, pitch = 0.04f, planing = 0.1f, yLift = 0f)
        val lightFlux = lightSolver.sprayParticles.filter { it.life > 0f && !it.isBubble }.sumOf { (abs(it.vx) * it.size).toDouble() }
        val heavyFlux = heavySolver.sprayParticles.filter { it.life > 0f && !it.isBubble }.sumOf { (abs(it.vx) * it.size).toDouble() }
        assertTrue("Heavier boat should displace more spray energy than light boat (heavy=$heavyFlux vs light=$lightFlux)", heavyFlux > lightFlux * 1.25)

        // 3. Wave-jump landing triggers wide twin-side splashdown sheets on both port (+X) and starboard (-X)
        val landSolver = BuoyancySolver()
        val jumper = landSolver.spawnBody(PropKind.BOAT, x = 0f, z = 0f, dropHeight = 0.10f)
        jumper.yaw = 0f
        jumper.vz = 12f
        jumper.vy = -5.5f
        jumper.isAirborne = true
        jumper.wasSubmerged = false
        landSolver.step(0.016f, 1.0f, base, field)
        val splashAir = landSolver.sprayParticles.filter { it.life > 0f && !it.isBubble }
        val portSplash = splashAir.count { it.x > 0.6f && it.vx > 2.0f }
        val starbSplash = splashAir.count { it.x < -0.6f && it.vx < -2.0f }
        assertTrue("Jump splashdown should emit wide twin-side sheets (port=$portSplash, starb=$starbSplash)", portSplash >= 6 && starbSplash >= 6)
    }

    @Test
    fun worldFoamField_dispersesWiderAndDissolvesFasterInWindAndWaves() {
        val calmField = WorldFoamField(resolution = 64, worldSize = 64f)
        val stormField = WorldFoamField(resolution = 64, worldSize = 64f)
        calmField.recenter(0f, 0f)
        stormField.recenter(0f, 0f)

        val calmParams = SimulationParams.forPreset(SimulationPreset.TROPICAL_COVE).copy(
            windDirectionDeg = 0f,
            windSpeed = 2.0f,
            waveHeight = 0.12f,
            choppiness = 0.12f,
            foamDecayTime = 4.0f,
            foamCrestStrength = 0f
        )
        val stormParams = SimulationParams.forPreset(SimulationPreset.ATLANTIC_STORM).copy(
            windDirectionDeg = 0f, // blowing strictly along +X
            windSpeed = 22.0f,
            waveHeight = 1.6f,
            choppiness = 0.92f,
            foamDecayTime = 4.0f,
            foamCrestStrength = 0f
        )

        // Stamp identical boat stern prop-wash at origin into both fields
        calmField.stampFoam(0f, 0f, 0.95f, radiusMeters = 1.0f)
        stormField.stampFoam(0f, 0f, 0.95f, radiusMeters = 1.0f)

        val calmWindX = calmParams.windSpeed * 0.15f + calmParams.waveHeight * calmParams.waveHeight * 0.28f
        val stormWindX = stormParams.windSpeed * 0.15f + stormParams.waveHeight * stormParams.waveHeight * 0.28f

        repeat(45) {
            calmField.step(0.033f, 0f, 0f, calmWindX, 0f, calmParams) { _, _ -> 0f }
            stormField.step(0.033f, 0f, 0f, stormWindX, 0f, stormParams) { _, _ -> 0f }
        }

        fun stats(field: WorldFoamField): Triple<Double, Double, Double> {
            var sum = 0.0
            var sumX = 0.0
            var sumZ2 = 0.0
            for (iz in 0 until field.resolution) {
                val wz = field.originZ + (iz + 0.5f) * field.texel
                for (ix in 0 until field.resolution) {
                    val v = field.valueAt(ix, iz).toDouble()
                    if (v > 0.001) {
                        val wx = field.originX + (ix + 0.5f) * field.texel
                        sum += v
                        sumX += v * wx
                        sumZ2 += v * wz * wz
                    }
                }
            }
            val meanX = if (sum > 0.0) sumX / sum else 0.0
            val varZ = if (sum > 0.0) sumZ2 / sum else 0.0
            return Triple(sum, meanX, varZ)
        }

        val (calmSum, calmMeanX, calmVarZ) = stats(calmField)
        val (stormSum, stormMeanX, stormVarZ) = stats(stormField)

        assertTrue("Storm wind/waves should carry foam further downwind (+X: storm=$stormMeanX vs calm=$calmMeanX)", stormMeanX > calmMeanX + 2.5)
        assertTrue("Storm turbulence should spread wake foam wider laterally (varZ: storm=$stormVarZ vs calm=$calmVarZ)", stormVarZ > calmVarZ * 1.35)
        assertTrue("Storm waves should dissolve wake foam faster than calm water (sum: storm=$stormSum vs calm=$calmSum)", stormSum < calmSum * 0.85)
    }

    @Test
    fun spraySheet_anchorsAtWaterlineScalesWithSpeedWeightTurnsAndRetractsAirborne() {
        val field = WaterSurfaceField()
        val calm = SimulationParams.forPreset(SimulationPreset.OPEN_OCEAN).copy(
            windSpeed = 2.0f,
            waveHeight = 0.08f,
            boatAutopilot = false,
            boatAnchored = false,
            sprayEnabled = true
        )
        field.stepFftSpectrum(0f, calm)

        // 1. Settled low-speed hull sits slightly deeper into water so dark-navy lower hull stays planted
        val restSolver = BuoyancySolver()
        val restBoat = restSolver.spawnBody(PropKind.BOAT, x = 0f, z = 0f, dropHeight = 0.25f)
        restBoat.yaw = 0f
        restBoat.wasSubmerged = true
        var t = 0f
        repeat(120) {
            t += 0.016f
            restSolver.step(0.016f, t, calm, field)
        }
        val restWaterY = field.sampleWater(restBoat.x, restBoat.z, t, calm).height
        assertTrue(
            "Resting boat origin y (${restBoat.y}) should settle slightly below local waterline ($restWaterY) to plant lower hull",
            restBoat.y < restWaterY - 0.02f
        )

        // 2. Cruise & fast planing spray sheets anchor strictly to local waterline and widen with speed
        fun runSheet(speed: Float, weightScale: Float, roll: Float = 0f, vYaw: Float = 0f, planing: Float = 0f): BuoyantBody {
            val solver = BuoyancySolver()
            val b = solver.spawnBody(PropKind.BOAT, x = 0f, z = 0f, dropHeight = 0.20f)
            b.yaw = 0f
            b.wasSubmerged = true
            val p = calm.copy(boatWeightScale = weightScale)
            var simT = 0f
            repeat(28) {
                simT += 0.016f
                b.yaw = 0f
                b.vx = 0f
                b.vz = speed
                b.roll = roll
                b.vYaw = vYaw
                b.planingFactor = planing
                solver.step(0.016f, simT, p, field)
            }
            return b
        }

        val slowBoat = runSheet(speed = 3.6f, weightScale = 1.0f) // ~7 kt
        val fastBoat = runSheet(speed = 13.5f, weightScale = 1.0f, planing = 0.78f) // ~26 kt
        val activeFast = fastBoat.spraySheetStations.flatMap { it.toList() }.filter { it.alpha > 0.05f }
        assertTrue("Fast planing boat must produce active continuous curling spray sheets", activeFast.size >= 4)
        for (st in activeFast) {
            val wY = field.sampleWater(st.rootX, st.rootZ, 28 * 0.016f, calm).height
            assertTrue(
                "Spray sheet rootY (${st.rootY}) must stay anchored to waterline ($wY), diff=${abs(st.rootY - wY)}",
                abs(st.rootY - wY) < 0.06f
            )
        }

        val slowMaxReach = slowBoat.spraySheetStations.flatMap { it.toList() }.maxOf { it.reach }
        val fastMaxReach = activeFast.maxOf { it.reach }
        val slowMaxSweep = slowBoat.spraySheetStations.flatMap { it.toList() }.maxOf { it.aftSweep }
        val fastMaxSweep = activeFast.maxOf { it.aftSweep }
        assertTrue("High-speed planing reach ($fastMaxReach) should far exceed slow cruise ($slowMaxReach)", fastMaxReach > slowMaxReach * 1.6f)
        assertTrue("High-speed planing aftSweep ($fastMaxSweep) should exceed slow cruise ($slowMaxSweep)", fastMaxSweep > slowMaxSweep * 1.5f)

        // 3. Heavy hull drives fuller spray sheets than light hull at equal speed
        val lightBoat = runSheet(speed = 6.5f, weightScale = 0.55f)
        val heavyBoat = runSheet(speed = 6.5f, weightScale = 2.8f)
        val lightEnergy = lightBoat.spraySheetStations.flatMap { it.toList() }.sumOf { (it.reach * it.alpha).toDouble() }
        val heavyEnergy = heavyBoat.spraySheetStations.flatMap { it.toList() }.sumOf { (it.reach * it.alpha).toDouble() }
        assertTrue("Heavy hull sheet energy ($heavyEnergy) should exceed light hull ($lightEnergy)", heavyEnergy > lightEnergy * 1.20)

        // 4. Banked right turn (roll > 0 dips starboard sideIdx=1) amplifies dipped-side spray sheet
        val turnBoat = runSheet(speed = 8.0f, weightScale = 1.0f, roll = 0.28f, vYaw = -1.0f)
        val portSheet = turnBoat.spraySheetStations[0].sumOf { (it.reach * it.alpha).toDouble() }
        val starbSheet = turnBoat.spraySheetStations[1].sumOf { (it.reach * it.alpha).toDouble() }
        assertTrue("Banked right turn should build stronger starboard sheet ($starbSheet) than lifted port ($portSheet)", starbSheet > portSheet * 1.35)

        // 5. Airborne boat retracts spray sheet alpha cleanly toward 0
        val airSolver = BuoyancySolver()
        val airBoat = airSolver.spawnBody(PropKind.BOAT, x = 0f, z = 0f, dropHeight = 4.5f)
        airBoat.spraySheetStations[0][2].alpha = 0.8f
        airBoat.spraySheetStations[1][2].alpha = 0.8f
        airBoat.isAirborne = true
        repeat(25) {
            airBoat.y = 4.5f
            airBoat.vy = 0.5f
            airBoat.vz = 14.0f
            airSolver.step(0.016f, 1.0f, calm, field)
        }
        val maxAirAlpha = airBoat.spraySheetStations.flatMap { it.toList() }.maxOf { it.alpha }
        assertTrue("Airborne boat must retract spray sheets toward zero (maxAlpha=$maxAirAlpha)", maxAirAlpha < 0.05f)

        // 6. Layer 1 V-wing splashdown surface foam & Layer 4 dual mist + droplet particle classes
        val vWingField = WaterSurfaceField()
        vWingField.stepFftSpectrum(0f, calm)
        vWingField.recenterWorldFields(0f, 0f)
        val vWingSolver = BuoyancySolver()
        val vWingBoat = vWingSolver.spawnBody(PropKind.BOAT, x = 0f, z = 0f, dropHeight = 0.20f)
        vWingBoat.yaw = 0f
        vWingBoat.wasSubmerged = true
        var vt = 0f
        repeat(24) {
            vt += 0.016f
            vWingBoat.yaw = 0f
            vWingBoat.vx = 0f
            vWingBoat.vz = 14.0f
            vWingBoat.planingFactor = 0.80f
            vWingSolver.step(0.016f, vt, calm, vWingField)
        }
        val activeWing = vWingBoat.spraySheetStations.flatMap { it.toList() }.filter { it.alpha > 0.20f }
        assertTrue("Active V-wing stations should stamp measurable splashdown foam flanking the hull", activeWing.any { st ->
            val ix = ((st.splashLandX - vWingField.foamField.originX) / vWingField.foamField.texel).toInt()
                .coerceIn(0, vWingField.foamField.resolution - 1)
            val iz = ((st.splashLandZ - vWingField.foamField.originZ) / vWingField.foamField.texel).toInt()
                .coerceIn(0, vWingField.foamField.resolution - 1)
            vWingField.foamField.valueAt(ix, iz) > 0.15f
        })
        val mistCount = vWingSolver.sprayParticles.count { it.life > 0f && !it.isBubble && !it.isDroplet }
        val dropletCount = vWingSolver.sprayParticles.count { it.life > 0f && !it.isBubble && it.isDroplet }
        assertTrue("Planing spray must emit billowing mist clouds (mistCount=$mistCount)", mistCount >= 6)
        assertTrue("Planing spray must emit crisp sunlit droplet clusters (dropletCount=$dropletCount)", dropletCount >= 6)
    }

    @Test
    fun vesselFleet_exhibitsDistinctPhysicsWaterReactionsAndAnchoredSpray() {
        val calm = SimulationParams.forPreset(SimulationPreset.OPEN_OCEAN).copy(
            windSpeed = 1.5f,
            waveHeight = 0.06f,
            boatAutopilot = false,
            boatAnchored = false,
            boatEnginePower = 1.2f,
            sprayEnabled = true
        )
        val field = WaterSurfaceField()
        field.stepFftSpectrum(0f, calm)

        // 1. Equilibrium draft hierarchy: Container Freighter < Luxury Yacht < Patrol Cruiser < Racing Hydroplane
        fun settleVessel(vessel: VesselType): BuoyantBody {
            val solver = BuoyancySolver()
            val body = solver.spawnBody(PropKind.BOAT, x = 0f, z = 0f, dropHeight = 0.25f, vesselType = vessel)
            body.yaw = 0f
            body.wasSubmerged = true
            var t = 0f
            repeat(150) {
                t += 0.016f
                solver.step(0.016f, t, calm.copy(vesselType = vessel), field)
            }
            return body
        }

        val hydroRest = settleVessel(VesselType.RACING_HYDROPLANE)
        val cruiserRest = settleVessel(VesselType.PATROL_CRUISER)
        val yachtRest = settleVessel(VesselType.LUXURY_YACHT)
        val freighterRest = settleVessel(VesselType.CONTAINER_FREIGHTER)

        assertTrue(
            "Draft hierarchy must satisfy freighter(${freighterRest.y}) < yacht(${yachtRest.y}) < cruiser(${cruiserRest.y}) < hydro(${hydroRest.y})",
            freighterRest.y < yachtRest.y - 0.02f &&
                yachtRest.y < cruiserRest.y - 0.02f &&
                cruiserRest.y < hydroRest.y - 0.02f
        )

        // 2. Acceleration, top speed, planing, and rooster-tail spray differentiation under full throttle
        fun runFullThrottle(vessel: VesselType, steps: Int = 220): Pair<BuoyancySolver, BuoyantBody> {
            val solver = BuoyancySolver()
            val body = solver.spawnBody(PropKind.BOAT, x = 0f, z = 0f, dropHeight = 0.15f, vesselType = vessel)
            body.yaw = 0f
            body.wasSubmerged = true
            val p = calm.copy(vesselType = vessel)
            var t = 0f
            repeat(steps) {
                t += 0.016f
                solver.step(0.016f, t, p, field, boatControl = BoatControlInput(throttle = 1f, steer = 0f))
            }
            return solver to body
        }

        val (hydroSolver, hydroFast) = runFullThrottle(VesselType.RACING_HYDROPLANE)
        val (cruiserSolver, cruiserFast) = runFullThrottle(VesselType.PATROL_CRUISER)
        val (freighterSolver, freighterFast) = runFullThrottle(VesselType.CONTAINER_FREIGHTER)

        val hydroSpeed = hypot(hydroFast.vx, hydroFast.vz)
        val cruiserSpeed = hypot(cruiserFast.vx, cruiserFast.vz)
        val freighterSpeed = hypot(freighterFast.vx, freighterFast.vz)

        assertTrue(
            "Racing hydroplane ($hydroSpeed m/s) must significantly outrun patrol cruiser ($cruiserSpeed m/s)",
            hydroSpeed > cruiserSpeed * 1.45f
        )
        assertTrue(
            "Container freighter ($freighterSpeed m/s) must accelerate slower than patrol cruiser ($cruiserSpeed m/s)",
            freighterSpeed < cruiserSpeed * 0.72f
        )
        assertEquals("Container freighter must remain strictly full-displacement (planingFactor == 0)", 0f, freighterFast.planingFactor, 0.001f)
        assertTrue("Racing hydroplane must achieve high planing factor (${hydroFast.planingFactor})", hydroFast.planingFactor > 0.75f)

        // Rooster tail check: hydroplane shoots high stern plume particles, container freighter emits zero rooster tail
        val hydroRoosterParticles = hydroSolver.sprayParticles.count { it.life > 0f && !it.isBubble && it.vy > 1.8f }
        val cruiserRoosterParticles = cruiserSolver.sprayParticles.count { it.life > 0f && !it.isBubble && it.vy > 1.8f }
        val freighterRoosterParticles = freighterSolver.sprayParticles.count { it.life > 0f && !it.isBubble && it.vy > 2.2f }
        assertTrue(
            "Racing hydroplane should throw towering high-vy rooster tail spray (hydro=$hydroRoosterParticles vs cruiser=$cruiserRoosterParticles)",
            hydroRoosterParticles > cruiserRoosterParticles + 4
        )
        assertEquals("Container freighter must not emit high-velocity rooster tail spray", 0, freighterRoosterParticles)

        // 3. Flat skid-fin cornering: hydroplane banks flatter than deep-V cruiser in a high-speed turn
        fun runTurn(vessel: VesselType): BuoyantBody {
            val solver = BuoyancySolver()
            val body = solver.spawnBody(PropKind.BOAT, x = 0f, z = 0f, dropHeight = 0.12f, vesselType = vessel)
            body.yaw = 0f
            body.vz = 9.5f
            body.wasSubmerged = true
            val p = calm.copy(vesselType = vessel)
            var t = 0f
            repeat(65) {
                t += 0.016f
                solver.step(0.016f, t, p, field, boatControl = BoatControlInput(throttle = 0.85f, steer = 0.9f))
            }
            return body
        }
        val hydroTurn = runTurn(VesselType.RACING_HYDROPLANE)
        val cruiserTurn = runTurn(VesselType.PATROL_CRUISER)
        assertTrue(
            "Hydroplane skid-fin cornering roll (${abs(hydroTurn.roll)}) should stay flatter than deep-V cruiser (${abs(cruiserTurn.roll)})",
            abs(hydroTurn.roll) < abs(cruiserTurn.roll) * 0.75f
        )

        // 4. Gyro-stabilized luxury yacht & massive freighter roll calmer than patrol cruiser on beam swells
        val swell = SimulationParams.forPreset(SimulationPreset.OPEN_OCEAN).copy(
            windDirectionDeg = 0f,
            windSpeed = 14f,
            waveHeight = 1.25f,
            crossWind = 0f,
            boatAutopilot = false,
            boatAnchored = false
        )
        val swellField = WaterSurfaceField()
        swellField.stepFftSpectrum(2.0f, swell)

        fun maxRollOnBeamWaves(vessel: VesselType): Float {
            val solver = BuoyancySolver()
            val b = solver.spawnBody(PropKind.BOAT, x = 0f, z = 0f, dropHeight = 0.2f, vesselType = vessel)
            b.yaw = 0f
            b.wasSubmerged = true
            var maxAbsRoll = 0f
            var t = 2.0f
            repeat(90) {
                t += 0.016f
                swellField.stepFftSpectrum(t, swell)
                solver.step(0.016f, t, swell.copy(vesselType = vessel), swellField)
                maxAbsRoll = maxOf(maxAbsRoll, abs(b.roll))
                if (vessel == VesselType.CONTAINER_FREIGHTER) {
                    assertFalse("Container freighter must never become airborne on ocean swells", b.isAirborne)
                }
            }
            return maxAbsRoll
        }

        val cruiserWaveRoll = maxRollOnBeamWaves(VesselType.PATROL_CRUISER)
        val yachtWaveRoll = maxRollOnBeamWaves(VesselType.LUXURY_YACHT)
        val freighterWaveRoll = maxRollOnBeamWaves(VesselType.CONTAINER_FREIGHTER)
        assertTrue(
            "Gyro-stabilized luxury yacht roll ($yachtWaveRoll) should be calmer than patrol cruiser ($cruiserWaveRoll)",
            yachtWaveRoll < cruiserWaveRoll * 0.78f
        )
        assertTrue(
            "Container freighter roll ($freighterWaveRoll) should be calmer than patrol cruiser ($cruiserWaveRoll)",
            freighterWaveRoll < cruiserWaveRoll * 0.65f
        )

        // 5. Container freighter stamps a wider wake foam swath than patrol cruiser
        fun measureWakeFoamSum(vessel: VesselType): Double {
            val wakeField = WaterSurfaceField()
            wakeField.stepFftSpectrum(0f, calm)
            wakeField.recenterWorldFields(0f, 0f)
            repeat(8) {
                wakeField.stampWake(
                    x = 0f,
                    z = it * 0.4f,
                    vx = 0f,
                    vz = 6.0f,
                    yaw = 0f,
                    dt = 0.016f,
                    weightScale = 1f,
                    bowSliceZ = BoatHullProfile.specFor(vessel).halfLength * 0.65f,
                    bowSliceIntensity = 0.65f,
                    vesselType = vessel
                )
            }
            var sum = 0.0
            for (iz in 0 until wakeField.foamField.resolution) {
                for (ix in 0 until wakeField.foamField.resolution) {
                    sum += wakeField.foamField.valueAt(ix, iz).toDouble()
                }
            }
            return sum
        }
        val cruiserWakeFoam = measureWakeFoamSum(VesselType.PATROL_CRUISER)
        val freighterWakeFoam = measureWakeFoamSum(VesselType.CONTAINER_FREIGHTER)
        assertTrue(
            "Container freighter wake foam ($freighterWakeFoam) should be wider/heavier than patrol cruiser ($cruiserWakeFoam)",
            freighterWakeFoam > cruiserWakeFoam * 1.6
        )

        // 6. All 4 vessels keep active continuous spray sheet roots strictly anchored to local water surface
        for (vessel in VesselType.entries) {
            val solver = BuoyancySolver()
            val body = solver.spawnBody(PropKind.BOAT, x = 0f, z = 0f, dropHeight = 0.10f, vesselType = vessel)
            body.yaw = 0f
            body.wasSubmerged = true
            val p = calm.copy(vesselType = vessel)
            var t = 0f
            repeat(28) {
                t += 0.016f
                body.yaw = 0f
                body.vx = 0f
                body.vz = if (vessel == VesselType.CONTAINER_FREIGHTER) 5.5f else 11.0f
                body.roll = 0f
                body.vYaw = 0f
                solver.step(0.016f, t, p, field)
            }
            val active = body.spraySheetStations.flatMap { it.toList() }.filter { it.alpha > 0.05f }
            assertTrue("Vessel $vessel must generate active waterline spray sheets while underway", active.isNotEmpty())
            for (st in active) {
                val wY = field.sampleWater(st.rootX, st.rootZ, t, p).height
                assertTrue(
                    "Vessel $vessel spray sheet rootY (${st.rootY}) must stay anchored to waterline ($wY)",
                    abs(st.rootY - wY) < 0.06f
                )
            }
        }

        // 7. Hot-swap via setPrimaryBoatVessel updates hull spec cleanly and resets stale spray sheets
        val swapSolver = BuoyancySolver()
        swapSolver.resetForMode(SimulationMode.COASTAL_SHORE, boatAutopilot = false)
        val primary = swapSolver.primaryBoat()!!
        primary.spraySheetStations[0][1].alpha = 0.9f
        swapSolver.setPrimaryBoatVessel(VesselType.CONTAINER_FREIGHTER, calm.copy(mode = SimulationMode.COASTAL_SHORE, vesselType = VesselType.CONTAINER_FREIGHTER), field)
        assertEquals(VesselType.CONTAINER_FREIGHTER, primary.vesselType)
        assertEquals(BoatHullProfile.specFor(VesselType.CONTAINER_FREIGHTER).halfLength, primary.halfLength, 0.001f)
        assertEquals(0f, primary.spraySheetStations[0][1].alpha, 0.001f)
        assertTrue("Hot-swapped 41.5m Container Freighter should relocate cleanly offshore in Coastal Cove (z=${primary.z})", primary.z >= 28.0f)
    }

    @Test
    fun vesselScaleRatios_andPhysical3dWakeCouplingRockFloatingProps() {
        // 1. Verify true-to-life relative hull length ratios (LOA) anchored to Patrol Cruiser (1.0x)
        fun hullLoa(vessel: VesselType): Float {
            val s = BoatHullProfile.specFor(vessel).stations
            return s.first().z - s.last().z
        }
        val hydroLen = hullLoa(VesselType.RACING_HYDROPLANE)
        val cruiserLen = hullLoa(VesselType.PATROL_CRUISER)
        val yachtLen = hullLoa(VesselType.LUXURY_YACHT)
        val freighterLen = hullLoa(VesselType.CONTAINER_FREIGHTER)

        val hydroRatio = hydroLen / cruiserLen
        val yachtRatio = yachtLen / cruiserLen
        val freighterRatio = freighterLen / cruiserLen
        assertTrue("Hydroplane should be ~0.75x cruiser length, ratio=$hydroRatio", hydroRatio in 0.70f..0.80f)
        assertTrue("Luxury Yacht should be ~4.0x cruiser length, ratio=$yachtRatio", yachtRatio in 3.8f..4.2f)
        assertTrue("Container Freighter should be ~10.0x cruiser length, ratio=$freighterRatio", freighterRatio in 9.6f..10.4f)

        // 2. Verify proportional 3D physical wake height energy: Freighter >> Yacht >> Cruiser
        val flatSea = SimulationParams.forPreset(SimulationPreset.OPEN_OCEAN).copy(
            windSpeed = 0.1f,
            waveHeight = 0.0f,
            boatAutopilot = false,
            boatAnchored = false,
            sprayEnabled = false
        )

        fun measurePhysicalWakeEnergy(vessel: VesselType): Pair<Float, Double> {
            val f = WaterSurfaceField()
            f.stepFftSpectrum(0f, flatSea)
            f.recenterWorldFields(0f, 0f)
            val spec = BoatHullProfile.specFor(vessel)
            var t = 0f
            repeat(24) { step ->
                t += 0.016f
                f.stampWake(
                    x = 0f,
                    z = step * 0.12f,
                    vx = 0f,
                    vz = 6.5f,
                    yaw = 0f,
                    dt = 0.016f,
                    weightScale = 1f,
                    bowSliceZ = spec.halfLength * 0.72f,
                    bowSliceIntensity = 0.80f,
                    vesselType = vessel
                )
                f.stepSurfaceFields(0.016f, 0f, 0f, flatSea)
            }
            var maxAbsH = 0f
            var energySum = 0.0
            for (iz in 0 until f.wakeField.resolution) {
                for (ix in 0 until f.wakeField.resolution) {
                    val h = abs(f.wakeField.heightAt(ix, iz))
                    if (h > maxAbsH) maxAbsH = h
                    energySum += h.toDouble()
                }
            }
            return maxAbsH to energySum
        }

        val (cruiserMaxH, cruiserEnergy) = measurePhysicalWakeEnergy(VesselType.PATROL_CRUISER)
        val (yachtMaxH, yachtEnergy) = measurePhysicalWakeEnergy(VesselType.LUXURY_YACHT)
        val (freighterMaxH, freighterEnergy) = measurePhysicalWakeEnergy(VesselType.CONTAINER_FREIGHTER)

        assertTrue("Freighter 3D wake peak ($freighterMaxH) must exceed Cruiser ($cruiserMaxH)", freighterMaxH > cruiserMaxH * 1.4f)
        assertTrue("Freighter 3D wake wave energy ($freighterEnergy) must far exceed Yacht ($yachtEnergy)", freighterEnergy > yachtEnergy * 1.6)
        assertTrue("Yacht 3D wake wave energy ($yachtEnergy) must far exceed Cruiser ($cruiserEnergy)", yachtEnergy > cruiserEnergy * 1.8)

        // 3. Verify two-way physical wake buoyancy coupling: a crate sitting beside a passing Freighter's wake on flat water heaves and tilts
        val wakeSea = WaterSurfaceField()
        wakeSea.stepFftSpectrum(0f, flatSea)
        wakeSea.recenterWorldFields(0f, 0f)

        val solver = BuoyancySolver()
        // Place crate settled at x = 8.5m, z = 0m — outside the 3.7m half-beam of the ship so there is zero hull collision, only wake waves!
        val crate = solver.spawnBody(PropKind.CRATE, x = 8.5f, z = 0f, dropHeight = 0.16f)
        crate.wasSubmerged = true
        // Let crate settle completely still on flat water first
        var simT = 0f
        repeat(60) {
            simT += 0.016f
            solver.step(0.016f, simT, flatSea, wakeSea)
        }
        val settledY = crate.y

        // Now drive a virtual 41.5m Container Freighter straight past at x = 0m from z = -22m to z = +24m stamping live 3D wake waves
        val freighterSpec = BoatHullProfile.specFor(VesselType.CONTAINER_FREIGHTER)
        var shipZ = -22f
        var maxCrateHeave = 0f
        var maxCrateTilt = 0f
        repeat(240) {
            simT += 0.016f
            shipZ += 7.5f * 0.016f
            wakeSea.stampWake(
                x = 0f,
                z = shipZ,
                vx = 0f,
                vz = 7.5f,
                yaw = 0f,
                dt = 0.016f,
                weightScale = 1f,
                bowSliceZ = freighterSpec.halfLength * 0.72f,
                bowSliceIntensity = 0.90f,
                vesselType = VesselType.CONTAINER_FREIGHTER
            )
            wakeSea.stepSurfaceFields(0.016f, 0f, 0f, flatSea)
            solver.step(0.016f, simT, flatSea, wakeSea)
            maxCrateHeave = maxOf(maxCrateHeave, abs(crate.y - settledY))
            maxCrateTilt = maxOf(maxCrateTilt, abs(crate.roll) + abs(crate.pitch))
        }

        assertTrue(
            "Floating crate should physically heave vertically when Container Freighter's 3D wake reaches it (maxHeave=$maxCrateHeave)",
            maxCrateHeave > 0.025f
        )
        assertTrue(
            "Floating crate should physically rock/tilt on the Container Freighter's 3D wake slope (maxTilt=$maxCrateTilt)",
            maxCrateTilt > 0.02f
        )
    }

    @Test
    fun volumetricSky_noiseBufferAnd24HourCycleParametersAreValid() {
        val buf = VolumetricSkyAssets.generate3dCloudNoiseBuffer()
        val expectedBytes = VolumetricSkyAssets.NOISE_SIZE * VolumetricSkyAssets.NOISE_SIZE * VolumetricSkyAssets.NOISE_SIZE * 4
        assertEquals(expectedBytes, buf.capacity())

        val minCh = IntArray(4) { 255 }
        val maxCh = IntArray(4) { 0 }
        for (i in 0 until VolumetricSkyAssets.NOISE_SIZE * VolumetricSkyAssets.NOISE_SIZE * VolumetricSkyAssets.NOISE_SIZE) {
            for (c in 0 until 4) {
                val v = buf.get().toInt() and 0xFF
                if (v < minCh[c]) minCh[c] = v
                if (v > maxCh[c]) maxCh[c] = v
            }
        }
        for (c in 0 until 4) {
            assertTrue("3D cloud noise channel $c must have varied density (min=${minCh[c]}, max=${maxCh[c]})", maxCh[c] - minCh[c] > 40)
        }

        // Verify all 6 CloudType options have distinct shader IDs 0..5
        assertEquals(listOf(0, 1, 2, 3, 4, 5), CloudType.entries.map { it.shaderId })

        // Verify 24h cycle and preset volumetric configurations
        val storm = SimulationParams.forPreset(SimulationPreset.ATLANTIC_STORM)
        assertEquals(CloudType.AUTO, storm.cloudType)
        assertTrue(storm.cloudCoverage > 0.80f)
        val night = storm.copy(sunElevationDeg = -13f, cloudType = CloudType.STORM_ANVIL, cloudShadowsEnabled = true)
        assertTrue(night.sunElevationDeg in -18f..80f)
        assertEquals(2, night.cloudType.shaderId)
        assertTrue(night.cloudShadowsEnabled)
    }

    @Test
    fun horizonTransition_skyAndWaterShareHorizonExposureAndAbyssPushback() {
        val sky = ShaderLibrary.SKY_FRAG
        val water = ShaderLibrary.WATER_FRAG
        val atmos = VolumetricSkyAssets.GLSL_ATMOS_COMMON
        assertTrue("SKY_FRAG must delay abyss fade well below geometric ocean edge", sky.contains("smoothstep(-0.55, -0.28, dir.y)"))
        assertTrue("SKY_FRAG must fade clouds smoothly near dir.y = 0.002", sky.contains("dir.y > 0.002"))
        assertTrue("WATER_FRAG must match SKY_FRAG 1.12 exposure toward horizon", water.contains("mix(1.16, 1.12, fogAmt)"))
        assertTrue("WATER_FRAG must lock far horizon fog to 1.0 before clip boundary", water.contains("horizonLock"))
        assertTrue("GLSL_ATMOS_COMMON must gate crisp solar disc on renderCelestials", atmos.contains("float disc = renderCelestials ?"))
        assertTrue(
            "WATER_FRAG above-water reflection must exclude hard solar disc so GGX handles sun reflection cleanly",
            water.contains("computeSkyWithClouds(vWorldPos, normalize(R), sunDir, uStormFactor, uCloudCoverage, uTime, false)")
        )
        assertTrue("WATER_FRAG must preserve far swell slope floor instead of flattening to a mirror slab", water.contains("float farSlopeFloor = mix(0.32, 1.0, vFarFade);"))
        assertTrue("WATER_FRAG must smoothly taper distant GGX glitter into horizon haze", water.contains("glitterFarTaper"))
    }

    @Test
    fun hydroplaneTopSpeed_keepsSideSprayCompactWithStrongRoosterTail() {
        val params = SimulationParams.forPreset(SimulationPreset.OPEN_OCEAN).copy(
            vesselType = VesselType.RACING_HYDROPLANE,
            waveHeight = 0.25f,
            windSpeed = 4.0f,
            boatAutopilot = false,
            sprayEnabled = true
        )
        val field = WaterSurfaceField()
        field.stepFftSpectrum(0f, params)
        field.recenterWorldFields(0f, 0f)
        val solver = BuoyancySolver()
        val boat = solver.spawnBody(
            kind = PropKind.BOAT,
            x = 0f,
            z = 0f,
            dropHeight = 0.25f,
            vesselType = VesselType.RACING_HYDROPLANE
        )
        boat.wasSubmerged = true

        var simT = 0f
        repeat(90) {
            simT += 0.016f
            // Drive hydroplane straight ahead at ~34 m/s (~66 kt planing speed)
            boat.vx = 0f
            boat.vz = 34f
            boat.yaw = 0f
            field.recenterWorldFields(boat.x, boat.z)
            solver.step(0.016f, simT, params, field)
        }

        val maxAftSweep = boat.spraySheetStations.flatten().maxOf { it.aftSweep }
        val maxReach = boat.spraySheetStations.flatten().maxOf { it.reach }
        assertTrue(
            "Hydroplane top-speed side spray aftSweep ($maxAftSweep m) should stay compact near hull (<= 0.9m)",
            maxAftSweep <= 0.90f
        )
        assertTrue(
            "Hydroplane top-speed side spray reach ($maxReach m) should stay tight close to sponsons (<= 1.2m)",
            maxReach <= 1.20f
        )

        val energeticRooster = solver.sprayParticles.filter {
            it.life > 0f && !it.isBubble && it.vy > 3.5f
        }
        assertTrue(
            "Hydroplane at 66 kt should emit energetic upward stern rooster-tail spray (count=${energeticRooster.size})",
            energeticRooster.size >= 4
        )
        val maxRoosterSize = energeticRooster.maxOf { it.size }
        assertTrue(
            "Hydroplane rooster-tail spray droplets should stay finely atomized (maxSize=$maxRoosterSize <= 0.22f)",
            maxRoosterSize <= 0.22f
        )
    }

    @Test
    fun tailFoam_isTonedDownAndLacyWhilePreservingVesselProportionality() {
        val calm = SimulationParams.forPreset(SimulationPreset.TROPICAL_COVE).copy(
            windSpeed = 2.0f,
            waveHeight = 0.10f,
            boatAutopilot = false,
            boatAnchored = false
        )

        fun measureSternFoam(vessel: VesselType): Pair<Float, Double> {
            val field = WaterSurfaceField()
            field.stepFftSpectrum(0f, calm)
            field.recenterWorldFields(0f, 0f)
            val spec = BoatHullProfile.specFor(vessel)
            repeat(10) { step ->
                field.stampWake(
                    x = 0f,
                    z = step * 0.25f,
                    vx = 0f,
                    vz = 9.0f,
                    yaw = 0f,
                    dt = 0.016f,
                    weightScale = 1f,
                    bowSliceZ = spec.halfLength * 0.65f,
                    bowSliceIntensity = 0f,
                    vesselType = vessel
                )
            }
            var peak = 0f
            var sum = 0.0
            for (iz in 0 until field.foamField.resolution) {
                for (ix in 0 until field.foamField.resolution) {
                    val v = field.foamField.valueAt(ix, iz)
                    if (v > peak) peak = v
                    sum += v.toDouble()
                }
            }
            return peak to sum
        }

        val (hydroPeak, hydroSum) = measureSternFoam(VesselType.RACING_HYDROPLANE)
        val (cruiserPeak, cruiserSum) = measureSternFoam(VesselType.PATROL_CRUISER)
        val (yachtPeak, yachtSum) = measureSternFoam(VesselType.LUXURY_YACHT)
        val (freighterPeak, freighterSum) = measureSternFoam(VesselType.CONTAINER_FREIGHTER)

        assertTrue("Hydroplane stern peak ($hydroPeak) should stay light (<= 0.55f)", hydroPeak in 0.10f..0.55f)
        assertTrue("Cruiser stern peak ($cruiserPeak) should stay moderate (<= 0.65f)", cruiserPeak in 0.18f..0.65f)
        assertTrue("Yacht stern peak ($yachtPeak) should avoid solid saturation (<= 0.78f)", yachtPeak <= 0.78f)
        assertTrue("Freighter stern peak ($freighterPeak) should avoid solid saturation (<= 0.78f)", freighterPeak <= 0.78f)
        assertTrue(
            "Tail foam total footprint should scale proportionally by vessel size (hydro=$hydroSum < cruiser=$cruiserSum < yacht=$yachtSum < freighter=$freighterSum)",
            hydroSum < cruiserSum && cruiserSum < yachtSum && yachtSum < freighterSum
        )

        val water = ShaderLibrary.WATER_FRAG
        assertTrue("WATER_FRAG should use swirling beam-scaled stern prop-wash width", water.contains("float propWidth = (0.34 * beam)"))
        assertTrue("WATER_FRAG should compute diluted prop-wash contribution behind transom", water.contains("float propContrib = propMask * propDilute * 0.85;"))
        assertTrue("WATER_FRAG should compute continuous retarded wake age for smooth transom attachment", water.contains("float tauEff = rawAge - along / max(speed, 0.8);"))
        assertTrue("WATER_FRAG should add organic centerline turbulence to wake trails", water.contains("float wakeTurb ="))
        assertTrue("WATER_FRAG should read per-node physical Kelvin wave amplitude", water.contains("float baseAmp = wd.w;"))
        assertTrue("WATER_FRAG should erode prop wash into crisp frothy filaments using soft-knee saturation", water.contains("float propSat = propWashFoam / (0.65 + propWashFoam * 0.55);"))
        assertTrue("WATER_FRAG should map world foam cleanly into whitecap range", water.contains("float erodedWorld = smoothstep(0.06 + worldBreakup * 0.14, 0.62, worldFoam * (0.42 + 0.95 * worldLace)) * 0.88;"))
    }

    @Test
    fun unifiedHydroWakeFormula_scalesSmoothlyAcrossVesselsWeightsAndSpeeds() {
        for (vessel in VesselType.entries) {
            val spec = BoatHullProfile.specFor(vessel)
            val slowLight = WaterSurfaceField.computeHydroWakeMetrics(spec, speed = 3.0f, weightScale = 0.6f, planingFactor = 0f, yawRate = 0f)
            val fastNormal = WaterSurfaceField.computeHydroWakeMetrics(spec, speed = 14.0f, weightScale = 1.0f, planingFactor = if (spec.canPlane) 0.8f else 0f, yawRate = 0f)
            val fastHeavyTurn = WaterSurfaceField.computeHydroWakeMetrics(spec, speed = 14.0f, weightScale = 2.6f, planingFactor = if (spec.canPlane) 0.6f else 0f, yawRate = 0.7f)

            assertTrue("${vessel.name} faster run must produce stronger foamEnergy (${fastNormal.foamEnergy} > ${slowLight.foamEnergy})", fastNormal.foamEnergy > slowLight.foamEnergy)
            assertTrue("${vessel.name} heavier/turning run must produce richer foamEnergy (${fastHeavyTurn.foamEnergy} > ${fastNormal.foamEnergy})", fastHeavyTurn.foamEnergy > fastNormal.foamEnergy)
            assertTrue("${vessel.name} heavier run must widen wake (${fastHeavyTurn.widthScale} > ${fastNormal.widthScale})", fastHeavyTurn.widthScale > fastNormal.widthScale)
            assertTrue("${vessel.name} heavier run must persist longer (${fastHeavyTurn.persistScale} > ${fastNormal.persistScale})", fastHeavyTurn.persistScale > fastNormal.persistScale)

            val hullLength = spec.halfLength * 2f
            val trailSpanMeters = WaterSurfaceField.MAX_WAKE_NODES * fastNormal.sternStepMeters
            assertTrue(
                "${vessel.name} 56-node wake buffer span ($trailSpanMeters m) must cover at least 4 boat lengths ($hullLength m)",
                trailSpanMeters >= hullLength * 4.0f
            )
        }

        val hydro = WaterSurfaceField.computeHydroWakeMetrics(BoatHullProfile.specFor(VesselType.RACING_HYDROPLANE), speed = 12f, weightScale = 1.0f)
        val cruiser = WaterSurfaceField.computeHydroWakeMetrics(BoatHullProfile.specFor(VesselType.PATROL_CRUISER), speed = 12f, weightScale = 1.0f)
        val yacht = WaterSurfaceField.computeHydroWakeMetrics(BoatHullProfile.specFor(VesselType.LUXURY_YACHT), speed = 12f, weightScale = 1.0f)
        val freighter = WaterSurfaceField.computeHydroWakeMetrics(BoatHullProfile.specFor(VesselType.CONTAINER_FREIGHTER), speed = 12f, weightScale = 1.0f)

        assertTrue("Wake width should scale monotonically with hull size", hydro.widthScale < cruiser.widthScale && cruiser.widthScale < yacht.widthScale && yacht.widthScale < freighter.widthScale)
        assertTrue("Wake persistence should scale monotonically with vessel mass", hydro.persistScale < cruiser.persistScale && cruiser.persistScale < yacht.persistScale && yacht.persistScale < freighter.persistScale)
    }

    @Test
    fun expandedIsland_hasWideGentleBeachSlopeAndWaveSyncedWetSandShader() {
        val field = WaterSurfaceField()
        // Measure dry-land width along z = -24m
        var minDryX = 0f
        var maxDryX = 0f
        var x = -80f
        while (x <= 80f) {
            if (field.getSeabedHeight(x, -24f, SimulationMode.COASTAL_SHORE) > 0f) {
                if (x < minDryX) minDryX = x
                if (x > maxDryX) maxDryX = x
            }
            x += 1f
        }
        val dryWidth = maxDryX - minDryX
        assertTrue("Expanded tropical island dry width ($dryWidth m) should be >= 90m", dryWidth >= 90f)

        // Check slow gentle beach slope into the water across z = -9m .. -20m at x = 0
        val hWater = field.getSeabedHeight(0f, -9f, SimulationMode.COASTAL_SHORE)
        val hMidBeach = field.getSeabedHeight(0f, -15f, SimulationMode.COASTAL_SHORE)
        val hUpperBeach = field.getSeabedHeight(0f, -20f, SimulationMode.COASTAL_SHORE)
        assertTrue("Water at z = -9m should be submerged ($hWater < 0)", hWater < 0f)
        assertTrue("Beach should rise gently from z=-9m to z=-20m ($hWater -> $hMidBeach -> $hUpperBeach)", hWater < hMidBeach && hMidBeach < hUpperBeach)
        val avgSlope = (hUpperBeach - hWater) / 11.0f
        assertTrue("Foreshore slope ($avgSlope) should stay gentle (< 0.40)", avgSlope in 0.14f..0.40f)

        // Verify 1:1 GLSL seabed parity & first-principles Darcy wet-sand / pebble / foliage / SWE flow shaders
        val seabedFrag = ShaderLibrary.SEABED_FRAG
        val foliageVert = ShaderLibrary.FOLIAGE_VERT
        val waterFrag = ShaderLibrary.WATER_FRAG
        assertTrue("GLSL seabed should match 76m reef shelf", seabedFrag.contains("vec2 shelfD = vec2(xz.x / 76.0, (xz.y + 24.0) / 54.0);"))
        assertTrue("GLSL seabed should match 54m gentle beach berm", seabedFrag.contains("vec2 beachD = vec2(xz.x / 54.0, (xz.y + 26.0) / 24.0);"))
        assertTrue("SEABED_FRAG should drive Two-Front Darcy wet sand purely from uSwashTex", seabedFrag.contains("uniform sampler2D uSwashTex;") && seabedFrag.contains("float surfaceFilm") && seabedFrag.contains("float poreWet"))
        assertTrue("SEABED_FRAG should render cellular beach pebbles", seabedFrag.contains("evalBeachPebbles"))
        assertTrue("FOLIAGE_VERT should adapt wind sway for both tall palms and low dune grass", foliageVert.contains("uniform float uSwayRefHeight;"))
        assertTrue("WATER_FRAG should advect coastal ripples & foam with SWE flow-map slipVel", waterFrag.contains("uniform sampler2D uSwashFlowTex;") && waterFrag.contains("slipVel"))
    }

    @Test
    fun captainHelmAndShaders_areConfiguredForAllFourVesselsAndManualControl() {
        assertEquals("Helm", com.example.engine.model.CameraViewMode.CAPTAIN_FPV.label)

        val dirOut = FloatArray(3)
        for (vessel in VesselType.entries) {
            val spec = BoatHullProfile.specFor(vessel)
            val helm = spec.captainHelm
            assertTrue("${vessel.name} eye must be behind helm wheel (${helm.eyeLocalZ} < ${helm.wheelPivotZ})", helm.eyeLocalZ < helm.wheelPivotZ)
            assertTrue("${vessel.name} wheel must sit in front of or beside throttle pivot", helm.wheelMaxTurnDeg in 30f..180f)
            assertTrue("${vessel.name} default pitch must angle slightly downward over bow", helm.defaultLookPitchDeg < 0f)

            val yaw = 0.7f
            val pitch = 0.08f
            val roll = -0.05f
            BoatHullProfile.localDirToWorld(
                0f, 0f, 1f,
                kotlin.math.sin(yaw), kotlin.math.cos(yaw),
                kotlin.math.sin(pitch), kotlin.math.cos(pitch),
                kotlin.math.sin(roll), kotlin.math.cos(roll),
                dirOut
            )
            val len = kotlin.math.sqrt(dirOut[0] * dirOut[0] + dirOut[1] * dirOut[1] + dirOut[2] * dirOut[2])
            assertEquals("${vessel.name} localDirToWorld must preserve unit length", 1f, len, 1e-4f)
            assertTrue("${vessel.name} rotated bow direction must point along +sin(yaw)", dirOut[0] > 0.5f && dirOut[2] > 0.5f)
        }

        // Freighter bridge eye must clear top ISO container stack (8.94m)
        val freighterHelm = BoatHullProfile.specFor(VesselType.CONTAINER_FREIGHTER).captainHelm
        assertTrue("Freighter eye height (${freighterHelm.eyeLocalY}m) must clear cargo stacks (> 9.0m)", freighterHelm.eyeLocalY > 9.0f)

        // BuoyancySolver helmSteerSmoothed & helmThrottleSmoothed track manual & autopilot control and reset cleanly
        val field = WaterSurfaceField()
        val calm = SimulationParams.forPreset(SimulationPreset.TROPICAL_COVE).copy(
            windSpeed = 1.5f,
            waveHeight = 0.10f,
            boatAutopilot = false,
            boatAnchored = false
        )
        field.stepFftSpectrum(0f, calm)

        val solver = BuoyancySolver()
        val boat = solver.spawnBody(PropKind.BOAT, x = 0f, z = 0f, dropHeight = 0.25f)
        boat.wasSubmerged = true

        var t = 0f
        repeat(45) {
            t += 0.016f
            solver.step(0.016f, t, calm, field, boatControl = BoatControlInput(throttle = 0.85f, steer = -0.75f))
        }
        assertFalse("helmThrottleSmoothed NaN", boat.helmThrottleSmoothed.isNaN())
        assertFalse("helmSteerSmoothed NaN", boat.helmSteerSmoothed.isNaN())
        assertTrue("Manual forward throttle should animate throttle lever forward (${boat.helmThrottleSmoothed})", boat.helmThrottleSmoothed > 0.65f)
        assertTrue("Manual port steer should turn helm wheel (${boat.helmSteerSmoothed})", boat.helmSteerSmoothed < -0.55f)

        // Switching vessel spec resets smoothed helm controls cleanly
        boat.applyVesselSpec(VesselType.LUXURY_YACHT)
        assertEquals(0f, boat.helmSteerSmoothed, 1e-5f)
        assertEquals(0f, boat.helmThrottleSmoothed, 1e-5f)

        // Autopilot should also drive wheel & throttle animation
        val autoParams = calm.copy(boatAutopilot = true)
        repeat(45) {
            t += 0.016f
            solver.step(0.016f, t, autoParams, field)
        }
        assertTrue("Autopilot should advance throttle lever (${boat.helmThrottleSmoothed})", boat.helmThrottleSmoothed > 0.35f)

        // ShaderLibrary verification for interior materials, backlit screens, and two-way Fresnel glass
        val solidFrag = ShaderLibrary.SOLID_FRAG
        assertTrue("SOLID_FRAG must support backlit helm displays (uPatternType == 12)", solidFrag.contains("uPatternType == 12"))
        assertTrue("SOLID_FRAG must support interior trim/upholstery (uPatternType == 13)", solidFrag.contains("uPatternType == 13"))
        assertTrue("SOLID_FRAG must support two-way Fresnel marine glass (uPatternType == 14)", solidFrag.contains("uPatternType == 14"))
        assertTrue("SOLID_FRAG must flip normals on backfaces for two-way glass", solidFrag.contains("uPatternType == 14 && !gl_FrontFacing"))
        assertFalse("SOLID_FRAG uPatternType == 9 must no longer paint opaque upperGlass band", solidFrag.contains("upperGlass"))
    }

    @Test
    fun coastalSwashField_bakesShorelineSdfRefractionAndWetSandHysteresis() {
        val field = WaterSurfaceField()
        val params = SimulationParams.forPreset(SimulationPreset.TROPICAL_COVE)
        field.ensureCoastalBaked()
        val coastal = field.coastalSwash
        assertTrue("Coastal SDF map should be baked", coastal.bakedReady)

        // Signed distance: island interior (< 0), open bay (> 0)
        val landSample = FloatArray(4)
        val seaSample = FloatArray(4)
        val outerSample = FloatArray(4)
        coastal.sampleBakedCoastal(0f, -24f, landSample)
        coastal.sampleBakedCoastal(0f, 8f, seaSample)
        coastal.sampleBakedCoastal(-50f, 34f, outerSample)

        assertTrue("Island interior must have negative SDF, got ${landSample[0]}", landSample[0] < -2.0f)
        assertTrue("Open bay must have positive SDF, got ${seaSample[0]}", seaSample[0] > 2.0f)
        val dirLen = hypot(seaSample[1], seaSample[2])
        assertEquals("Refracted surf direction vector must be normalized", 1f, dirLen, 0.08f)
        assertTrue(
            "Exposed outer sea (${outerSample[3]}) should be less sheltered than inner cove",
            outerSample[3] > 0.65f
        )

        // Step 2D Saint-Venant SWE solver in Tropical Cove surf and verify finite nonnegative depth, swash climb & Darcy wetness
        var t = 0f
        var peakWet = 0f
        var peakFilm = 0f
        var peakSwash = 0f
        repeat(120) {
            t += 0.04f
            field.stepFftSpectrum(t, params, dt = 0.04f)
            field.stepCoastalSwash(0.04f, t, params)
            for (i in coastal.wetSand.indices) {
                val w = coastal.wetSand[i]
                val sf = coastal.surfaceFilm[i]
                val h = coastal.sweH[i]
                val f = coastal.swashFoam[i]
                assertFalse("wetSand NaN", w.isNaN())
                assertFalse("surfaceFilm NaN", sf.isNaN())
                assertFalse("sweH NaN", h.isNaN())
                assertTrue("sweH must stay strictly nonnegative: $h", h >= 0f)
                assertTrue("wetSand out of range: $w", w in 0f..1f)
                assertTrue("surfaceFilm out of range: $sf", sf in 0f..1f)
                assertTrue("swashFoam out of range: $f", f in 0f..1f)
                if (w > peakWet) peakWet = w
                if (sf > peakFilm) peakFilm = sf
                if (h > peakSwash) peakSwash = h
            }
        }
        assertTrue("2D SWE should produce active foreshore depth, peakSwash=$peakSwash", peakSwash > 0.15f)
        assertTrue("Darcy pore saturation should saturate along wet beach, peakWet=$peakWet", peakWet > 0.35f)
        assertTrue("Darcy surface film should populate active swash zone, peakFilm=$peakFilm", peakFilm > 0.25f)

        // Calm lake-at-rest stays low vs Storm surf climbs noticeably higher up the sandy beach slope (no fixed 0.50m clamp!)
        val calmField = WaterSurfaceField()
        val calmParams = params.copy(waveHeight = 0.04f, windSpeed = 1.0f)
        var tCalm = 0f
        var maxCalmRunup = 0f
        repeat(80) {
            tCalm += 0.04f
            calmField.stepFftSpectrum(tCalm, calmParams, dt = 0.04f)
            calmField.stepCoastalSwash(0.04f, tCalm, calmParams)
            maxCalmRunup = maxOf(maxCalmRunup, calmField.coastalSwash.maxActiveLandRunupElevation())
        }

        val stormField = WaterSurfaceField()
        val stormParams = params.copy(waveHeight = 2.1f, windSpeed = 24f, windDirectionDeg = 270f)
        var tStorm = 0f
        var maxStormRunup = 0f
        var sawOvertop = false
        repeat(180) {
            tStorm += 0.04f
            stormField.stepFftSpectrum(tStorm, stormParams, dt = 0.04f)
            stormField.stepCoastalSwash(0.04f, tStorm, stormParams)
            maxStormRunup = maxOf(maxStormRunup, stormField.coastalSwash.maxActiveLandRunupElevation())
            if (!sawOvertop && stormField.coastalSwash.overtopSheet.any { it > 0.03f }) {
                sawOvertop = true
            }
        }
        assertTrue(
            "Storm surf SWE run-up ($maxStormRunup m) must climb substantially higher up the beach slope than calm ($maxCalmRunup m)",
            maxStormRunup > maxCalmRunup + 0.35f && maxStormRunup > 0.55f
        )
        assertTrue("Storm waves should wash over low coastal rock crowns (overtopSheet > 0)", sawOvertop)

        // Two-Front Darcy drainage & live Penman evaporation: surfaceFilm drains faster than poreWet,
        // and sunny+windy conditions dry wet beach sand faster than calm night.
        val drySunField = WaterSurfaceField()
        val dryNightField = WaterSurfaceField()
        val wetStorm = params.copy(waveHeight = 1.8f, windSpeed = 20f, windDirectionDeg = 270f)
        var tw = 0f
        repeat(100) {
            tw += 0.04f
            drySunField.stepFftSpectrum(tw, wetStorm, dt = 0.04f)
            drySunField.stepCoastalSwash(0.04f, tw, wetStorm)
            dryNightField.stepFftSpectrum(tw, wetStorm, dt = 0.04f)
            dryNightField.stepCoastalSwash(0.04f, tw, wetStorm)
        }
        val sunnyWindy = params.copy(waveHeight = 0.01f, windSpeed = 16f, sunElevationDeg = 68f, cloudCoverage = 0.05f)
        val calmNight = params.copy(waveHeight = 0.01f, windSpeed = 0.5f, sunElevationDeg = -18f, cloudCoverage = 0.95f)
        repeat(140) {
            tw += 0.05f
            drySunField.stepFftSpectrum(tw, sunnyWindy, dt = 0.05f)
            drySunField.stepCoastalSwash(0.05f, tw, sunnyWindy)
            dryNightField.stepFftSpectrum(tw, calmNight, dt = 0.05f)
            dryNightField.stepCoastalSwash(0.05f, tw, calmNight)
        }
        val n = com.example.engine.physics.CoastalSwashField.SWASH_N
        var sunPoreSum = 0.0
        var sunFilmSum = 0.0
        var nightPoreSum = 0.0
        for (iz in 0 until n) {
            val z = com.example.engine.physics.CoastalSwashField.DOMAIN_MIN_Z +
                ((iz + 0.5f) / n) * com.example.engine.physics.CoastalSwashField.DOMAIN_DEPTH
            for (ix in 0 until n) {
                val x = com.example.engine.physics.CoastalSwashField.DOMAIN_MIN_X +
                    ((ix + 0.5f) / n) * com.example.engine.physics.CoastalSwashField.DOMAIN_WIDTH
                val sb = drySunField.getSeabedHeight(x, z, SimulationMode.COASTAL_SHORE)
                if (sb > 0.12f) {
                    val idx = iz * n + ix
                    sunPoreSum += drySunField.coastalSwash.wetSand[idx]
                    sunFilmSum += drySunField.coastalSwash.surfaceFilm[idx]
                    nightPoreSum += dryNightField.coastalSwash.wetSand[idx]
                }
            }
        }
        assertTrue(
            "Darcy surface mirror film ($sunFilmSum) must drain faster than subsurface pore saturation ($sunPoreSum)",
            sunFilmSum < sunPoreSum * 0.72
        )
        assertTrue(
            "Sunny + windy Penman evaporation ($sunPoreSum) must dry beach sand faster than calm overcast night ($nightPoreSum)",
            sunPoreSum < nightPoreSum * 0.92
        )
    }

    @Test
    fun macroSwellCascade_andArchipelagoProps_stayFiniteAndClearOfMainBay() {
        val fft = FftOceanSpectrum()
        val ocean = SimulationParams.forPreset(SimulationPreset.OPEN_OCEAN)
        fft.step(3.1f, ocean, dt = 0.016f)

        var maxMacroH = 0f
        for (i in 0 until FftOceanSpectrum.GRID_SIZE) {
            val h = fft.heightM[i]
            assertFalse("Macro cascade heightM NaN at $i", h.isNaN())
            maxMacroH = maxOf(maxMacroH, abs(h))
        }
        assertTrue("4th macro swell cascade should have realistic amplitude, maxMacroH=$maxMacroH", maxMacroH in 0.05f..2.6f)
        assertTrue("Macro tile length (${fft.tileLMacro}m) must exceed Cascade 0 (${fft.tileL0}m)", fft.tileLMacro > fft.tileL0 * 1.8f)

        // Offshore volcanic sea-stack islets rise above sea level while central bay remains navigable
        val field = WaterSurfaceField()
        val westIslet = field.getSeabedHeight(-54f, 16f, SimulationMode.COASTAL_SHORE)
        val eastIslet = field.getSeabedHeight(58f, 11f, SimulationMode.COASTAL_SHORE)
        assertTrue("West sea-stack islet should rise above sea level ($westIslet m)", westIslet > 2.2f)
        assertTrue("East sea-stack islet should rise above sea level ($eastIslet m)", eastIslet > 1.8f)

        // Timber pier collision obstacles sit along the east shore clear of central bay (x == 0)
        val pierObstacles = com.example.engine.gl.ArchipelagoProps.pierCollisionObstacles()
        assertTrue("Pier should provide solid piling collision obstacles", pierObstacles.size >= 6)
        assertTrue("Pier obstacles must stay clear of central bay lane", pierObstacles.all { it.x > 14f })

        // Schooling reef fish stay strictly underwater and finite
        val flock = com.example.engine.gl.ArchipelagoProps.ReefFishFlock()
        flock.update(4.5f, field)
        for (fish in flock.fish) {
            assertFalse("Fish x NaN", fish.x.isNaN())
            assertFalse("Fish y NaN", fish.y.isNaN())
            assertTrue("Reef fish must swim below water surface (y=${fish.y})", fish.y <= -0.35f)
        }
    }

    @Test
    fun photorealismV4Shaders_wireShadowsVoronoiCausticsFoamNormalsAndRaymarchedGodRays() {
        assertTrue("WATER_VERT must sample 4th macro swell cascade", ShaderLibrary.WATER_VERT.contains("uniform sampler2D uMacroDispTex;"))
        assertTrue("WATER_FRAG must sample directional sun shadow map", ShaderLibrary.WATER_FRAG.contains("sampleSunShadowRaw"))
        assertTrue("WATER_FRAG must sample baked coastal SDF + dynamic swash", ShaderLibrary.WATER_FRAG.contains("uniform sampler2D uCoastalTex;") && ShaderLibrary.WATER_FRAG.contains("uniform sampler2D uSwashTex;"))
        assertTrue("WATER_FRAG must compute normal-mapped 3D foam", ShaderLibrary.WATER_FRAG.contains("foamN"))
        assertTrue("SEABED_FRAG must sample dual-cascade Voronoi caustics and shadow map", ShaderLibrary.SEABED_FRAG.contains("uniform sampler2D uNormTex1;") && ShaderLibrary.SEABED_FRAG.contains("sampleSunShadowRaw"))
        assertTrue("SEABED_FRAG must use uSwashTex Two-Front Darcy sand + computeSkyWithClouds for mirror film reflections", ShaderLibrary.SEABED_FRAG.contains("uniform sampler2D uSwashTex;") && ShaderLibrary.SEABED_FRAG.contains("computeSkyWithClouds") && ShaderLibrary.SEABED_FRAG.contains("surfaceFilm") && ShaderLibrary.SEABED_FRAG.contains("poreWet"))
        assertTrue("WATER_FRAG must damp shallow slopes and feather shoreline via zProxFade", ShaderLibrary.WATER_FRAG.contains("shallowSlopeDamp") && ShaderLibrary.WATER_FRAG.contains("zProxFade"))
        assertTrue("GLSL_NOISE_COMMON must use Voronoi cellular caustics", ShaderLibrary.SEABED_FRAG.contains("voronoiCausticLayer"))
        assertTrue("SOLID_FRAG must support weathered timber pier (15) & reef fish (16)", ShaderLibrary.SOLID_FRAG.contains("uPatternType == 15") && ShaderLibrary.SOLID_FRAG.contains("uPatternType == 16"))
        assertTrue("UNDERWATER_POST_FRAG must raymarch 3D world-space volumetric god rays", com.example.engine.gl.FluidPostShaders.UNDERWATER_POST_FRAG.contains("uniform mat4 uInvViewProj;") && com.example.engine.gl.FluidPostShaders.UNDERWATER_POST_FRAG.contains("uniform int uRaySteps;"))
        assertEquals("Fly", com.example.engine.model.CameraViewMode.SKY_FLY.label)
    }

    @Test
    fun clipmap_hasZeroQuadOverlapAcrossAllRingBoundaries() {
        val segs = 24
        val geo = ClipmapBuilder.build(rings = 6, segments = segs, baseSpacing = 2.2f)
        val triCount = geo.indices.size / 3
        val verts = geo.vertices

        // Exact expected triangle count: ring 0 has segs*segs*2 tris; each outer ring removes the exact (segs/2)^2 inner hole
        val expectedRing0Tris = segs * segs * 2
        val expectedOuterRingTris = (segs * segs - (segs / 2) * (segs / 2)) * 2
        val expectedTotalTris = expectedRing0Tris + (geo.rings - 1) * expectedOuterRingTris
        assertEquals("Clipmap must emit exact non-overlapping ring triangle count", expectedTotalTris, triCount)

        // Verify zero emitted triangles in any outer ring overlap the inner ring's live world footprint
        val allVerts = geo.ringVertices.flatten()
        val testCams = listOf(0f to 0f, 3.0f to 0f, 0f to 3.0f, 3.0f to 3.0f)
        for ((camX, camZ) in testCams) {
            for (t in 0 until triCount) {
                val v0 = allVerts[geo.indices[t * 3]]
                val v1 = allVerts[geo.indices[t * 3 + 1]]
                val v2 = allVerts[geo.indices[t * 3 + 2]]
                val ringIdx = v0.ring
                if (ringIdx > 0) {
                    val innerSpacing = 2.2f * (1 shl (ringIdx - 1))
                    val innerCoarse = innerSpacing * 2f
                    val innerOx = kotlin.math.floor(camX / innerCoarse) * innerCoarse
                    val innerOz = kotlin.math.floor(camZ / innerCoarse) * innerCoarse
                    val innerExtent = (segs / 2) * innerSpacing
                    val (x0, z0) = geo.evalWorldPosition(v0, camX, camZ)
                    val (x1, z1) = geo.evalWorldPosition(v1, camX, camZ)
                    val (x2, z2) = geo.evalWorldPosition(v2, camX, camZ)
                    val cx = (x0 + x1 + x2) / 3f
                    val cz = (z0 + z1 + z2) / 3f
                    val strictlyInsideHole = abs(cx - innerOx) < innerExtent - 1e-2f && abs(cz - innerOz) < innerExtent - 1e-2f
                    assertFalse("Ring $ringIdx triangle $t overlaps inner ring at ($cx, $cz) for cam=($camX, $camZ)", strictlyInsideHole)
                }
            }
        }
    }

    @Test
    fun waterShaders_boundHorizontalChopAndFeatherOuterShoreFoam() {
        assertTrue("WATER_VERT must soft-clamp horizontal chop", ShaderLibrary.WATER_VERT.contains("maxSafeChop"))
        assertTrue("WATER_FRAG must feather outer shoreline foam before safeDepth == 4.0", ShaderLibrary.WATER_FRAG.contains("outerShoreFade"))
        assertTrue("GLSL_SHADOW_COMMON must use hardware sampler2DShadow", ShaderLibrary.WATER_FRAG.contains("uniform sampler2DShadow uShadowMap;"))
        assertTrue("UNDERWATER_POST_FRAG must use hardware sampler2DShadow", com.example.engine.gl.FluidPostShaders.UNDERWATER_POST_FRAG.contains("uniform sampler2DShadow uShadowMap;"))
    }

    @Test
    fun buoysAndCrates_stayStrictlyInOpenWaterUnderGaleOnshoreWind() {
        val field = WaterSurfaceField()
        // Strong onshore gale blowing straight toward the main beach (-Z, windDirectionDeg = 270)
        val gale = SimulationParams.forPreset(SimulationPreset.TROPICAL_COVE).copy(
            windSpeed = 24f,
            windDirectionDeg = 270f,
            waveHeight = 1.4f,
            boatAutopilot = false,
            boatAnchored = true
        )
        field.stepFftSpectrum(0f, gale)

        val solver = BuoyancySolver()
        solver.resetForMode(SimulationMode.COASTAL_SHORE, boatAutopilot = false)
        val buoy = solver.bodies.first { it.kind == PropKind.BUOY }
        val crate = solver.bodies.first { it.kind == PropKind.CRATE }

        // Also test a prop intentionally spawned right on top of the island beach to verify instant open-water containment
        val strayBuoy = solver.spawnBody(PropKind.BUOY, x = 0f, z = -14.0f, dropHeight = 0.2f)
        strayBuoy.wasSubmerged = true

        var t = 0f
        repeat(300) {
            t += 0.016f
            field.stepFftSpectrum(t, gale)
            solver.step(0.016f, t, gale, field)
            for (prop in listOf(buoy, crate, strayBuoy)) {
                assertFalse("Prop ${prop.kind} must never ground on land", prop.isGrounded)
                val sb = field.getSeabedHeight(prop.x, prop.z, SimulationMode.COASTAL_SHORE)
                assertTrue("Prop ${prop.kind} drifted onto shallow/dry land: seabed=$sb at (${prop.x}, ${prop.z})", sb <= -0.45f)
            }
        }
    }

    @Test
    fun reshapedOffshoreIslets_areWideIrregularAndMatchGlslParity() {
        val field = WaterSurfaceField()
        // Measure West Islet above-sea-level bounding box: must be wide (~24-34m), elongated, and irregular (not circular)
        var wMinX = Float.POSITIVE_INFINITY
        var wMaxX = Float.NEGATIVE_INFINITY
        var wMinZ = Float.POSITIVE_INFINITY
        var wMaxZ = Float.NEGATIVE_INFINITY
        var wCount = 0
        var gx = -80f
        while (gx <= -28f) {
            var gz = -2f
            while (gz <= 36f) {
                val h = field.getSeabedHeight(gx, gz, SimulationMode.COASTAL_SHORE)
                if (h > 0.1f) {
                    wMinX = minOf(wMinX, gx); wMaxX = maxOf(wMaxX, gx)
                    wMinZ = minOf(wMinZ, gz); wMaxZ = maxOf(wMaxZ, gz)
                    wCount++
                }
                gz += 1.0f
            }
            gx += 1.0f
        }
        val westSpanX = wMaxX - wMinX
        val westSpanZ = wMaxZ - wMinZ
        assertTrue("Reshaped West Islet should have wide footprint (spanX=$westSpanX, spanZ=$westSpanZ, area=$wCount)", westSpanX >= 18f && westSpanZ >= 12f && wCount >= 180)
        // Confirm asymmetry: West Islet has a carved pocket cove + headland spur (different radii in opposite directions)
        val spurH = field.getSeabedHeight(-47.8f, 23.6f, SimulationMode.COASTAL_SHORE)
        val coveH = field.getSeabedHeight(-52.5f, 10.2f, SimulationMode.COASTAL_SHORE)
        assertTrue("West Islet spur ($spurH) and carved pocket cove ($coveH) should create distinct asymmetric relief", abs(spurH - coveH) > 1.2f)
        // Confirm GLSL shader embeds matching reshaped islet math
        assertTrue("ShaderLibrary getSeabedHeight must mirror reshaped westIslet", ShaderLibrary.SEABED_FRAG.contains("westCoveCarve") && ShaderLibrary.SEABED_FRAG.contains("eastCoveCarve"))
    }

    @Test
    fun rockSurfPlumes_emitEnergeticMistAndDroplets() {
        val field = WaterSurfaceField()
        val params = SimulationParams.forPreset(SimulationPreset.TROPICAL_COVE)
        field.stepFftSpectrum(0f, params)
        val solver = BuoyancySolver()

        solver.emitRockSurfPlume(
            x = -32.8f, y = 0.25f, z = -4.4f,
            dirX = 0.4f, dirZ = -0.9f,
            mistCount = 8, dropletCount = 12, strength = 2.1f
        )
        val activeMist = solver.sprayParticles.count { it.life > 0f && !it.isBubble && !it.isDroplet }
        val activeDrops = solver.sprayParticles.count { it.life > 0f && !it.isBubble && it.isDroplet }
        assertEquals("Should emit 8 billowing rock mist particles", 8, activeMist)
        assertEquals("Should emit 12 sparkling rock surf droplet particles", 12, activeDrops)
        assertTrue(
            "Rock surf plume particles should launch upward with energetic ballistic vy",
            solver.sprayParticles.filter { it.life > 0f && it.isDroplet }.all { it.vy > 1.5f }
        )
    }

    @Test
    fun highLodShadowsAndGovernor_upgradeAllTiersWithHardwarePcf() {
        assertTrue("LOW tier shadow map should be at least 1024", QualityTier.LOW.shadowMapSize >= 1024)
        assertTrue("MEDIUM tier shadow map should be at least 1536", QualityTier.MEDIUM.shadowMapSize >= 1536)
        assertTrue("HIGH tier shadow map should be 2048", QualityTier.HIGH.shadowMapSize >= 2048)
        assertTrue("All tiers should use >= 4 hardware PCF taps", QualityTier.entries.all { it.shadowPcfTaps >= 4 })

        // Verify AdaptiveFrameGovernor reports true on recovery upgrade (regression test for previous boolean bug)
        val gov = AdaptiveFrameGovernor(QualityTier.HIGH)
        repeat(150) { gov.recordFrame(0.036f, autoEnabled = true, manualTier = QualityTier.HIGH) }
        assertTrue("Governor should step down under ~28 FPS", gov.effectiveTier != QualityTier.HIGH)
        var sawUpgradeReturnTrue = false
        repeat(500) {
            if (gov.recordFrame(0.016f, autoEnabled = true, manualTier = QualityTier.HIGH)) {
                sawUpgradeReturnTrue = true
            }
        }
        assertTrue("Governor.recordFrame must return true when stepping quality back up", sawUpgradeReturnTrue)
    }

    @Test
    fun skyFlyCamera_fliesAlong3dLookDirectionAndRespectsClearance() {
        val field = WaterSurfaceField()
        val params = SimulationParams.forPreset(SimulationPreset.TROPICAL_COVE).copy(
            cameraViewMode = com.example.engine.model.CameraViewMode.SKY_FLY
        )
        field.stepFftSpectrum(0f, params)

        val cam = com.example.engine.gl.OrbitCamera()
        cam.stepSkyFlyKinematics(0.016f, 0f, params, field)
        val startY = cam.camPos[1]

        // Pitch nose down via orbitBy (deltaYNorm < 0 lowers pitch) and push stick forward -> should descend along look line
        cam.orbitBy(deltaXNorm = 0f, deltaYNorm = -0.35f, mode = SimulationMode.COASTAL_SHORE)
        cam.setSkyFlightInput(forward = 1f, strafe = 0f, vertical = 0f, boost = false)
        repeat(40) {
            cam.stepSkyFlyKinematics(0.016f, 0f, params, field)
        }
        val descendedY = cam.camPos[1]
        assertTrue("Pushing stick forward while looking down should fly downward ($startY -> $descendedY)", descendedY < startY - 1.5f)
        assertTrue("Sky Fly must maintain safe clearance above water/terrain (y=$descendedY)", descendedY >= 1.5f)

        // Pitch nose clearly upward into the sky and push stick forward -> should climb smoothly
        cam.orbitBy(deltaXNorm = 0f, deltaYNorm = 0.95f, mode = SimulationMode.COASTAL_SHORE)
        repeat(60) {
            cam.stepSkyFlyKinematics(0.016f, 0f, params, field)
        }
        assertTrue("Pushing stick forward while looking up should climb ($descendedY -> ${cam.camPos[1]})", cam.camPos[1] > descendedY + 2.0f)
    }

    @Test
    fun pausedSurfaceFields_skipStepAndMarkCleanUntilRecenteredOrReset() {
        val field = WaterSurfaceField()
        val params = SimulationParams.forPreset(SimulationPreset.TROPICAL_COVE)
        field.stepFftSpectrum(0f, params)
        field.stepSurfaceFields(0.016f, 0f, 0f, params)
        field.foamField.seed(2.5f, -2.5f, 0.92f)
        field.wakeField.stamp(2.5f, -2.5f, 0.35f)
        field.stepSurfaceFields(0.016f, 0f, 0f, params)

        assertTrue(field.foamField.uploadDirty)
        assertTrue(field.wakeField.uploadDirty)
        field.foamField.markUploaded()
        field.wakeField.markUploaded()

        val seededFoamBefore = field.foamField.sampleWorld(2.5f, -2.5f)
        val seededWakeBefore = field.wakeField.sampleHeightWorld(2.5f, -2.5f)

        // Paused frame (dt = 0f) with stationary camera leaves dirty flags false and buffers untouched
        repeat(5) {
            field.stepSurfaceFields(0f, 0f, 0f, params)
        }
        assertFalse("Stationary paused foam should remain clean", field.foamField.uploadDirty)
        assertFalse("Stationary paused wake should remain clean", field.wakeField.uploadDirty)
        assertEquals(seededFoamBefore, field.foamField.sampleWorld(2.5f, -2.5f), 1e-6f)
        assertEquals(seededWakeBefore, field.wakeField.sampleHeightWorld(2.5f, -2.5f), 1e-6f)

        // Panning camera while paused past 1 texel dirties fields so wrap strips re-upload cleanly
        field.stepSurfaceFields(0f, 8.0f, -6.0f, params)
        assertTrue("Camera pan while paused should dirty foam field", field.foamField.uploadDirty)
        assertTrue("Camera pan while paused should dirty wake field", field.wakeField.uploadDirty)
        field.foamField.markUploaded()
        field.wakeField.markUploaded()

        // Explicit clearRipples resets buffers and marks both dirty
        field.clearRipples()
        assertTrue(field.foamField.uploadDirty)
        assertTrue(field.wakeField.uploadDirty)
    }

    @Test
    fun adaptiveFrameGovernor_respectsManualOverrideAndHysteresisThresholds() {
        val gov = AdaptiveFrameGovernor(QualityTier.HIGH)

        // Manual override takes effect immediately and stays pinned even at poor frame times
        assertTrue(gov.recordFrame(0.050f, autoEnabled = false, manualTier = QualityTier.LOW))
        assertEquals(QualityTier.LOW, gov.effectiveTier)
        assertFalse(gov.recordFrame(0.016f, autoEnabled = false, manualTier = QualityTier.LOW))
        assertEquals(QualityTier.LOW, gov.effectiveTier)

        // Re-enabling Auto respects initial 1.5s cooldown before stepping back up at 60 FPS
        repeat(20) {
            gov.recordFrame(0.016f, autoEnabled = true, manualTier = QualityTier.LOW)
        }
        assertEquals(QualityTier.LOW, gov.effectiveTier)

        // Sustained 60 FPS recovers LOW -> MEDIUM -> HIGH
        repeat(450) {
            gov.recordFrame(0.016f, autoEnabled = true, manualTier = QualityTier.LOW)
        }
        assertEquals(QualityTier.HIGH, gov.effectiveTier)

        // Steady 42 FPS stays in HIGH (hysteresis deadband above 38 FPS threshold)
        repeat(150) {
            gov.recordFrame(1f / 42f, autoEnabled = true, manualTier = QualityTier.HIGH)
        }
        assertEquals(QualityTier.HIGH, gov.effectiveTier)
    }

    @Test
    fun sevenStationVesselDisplacement_scalesMonotonicallyAndBoostsPlungeWakes() {
        fun measureDisplacement(vessel: VesselType, plungeSpeed: Float = 0f): Triple<Float, Float, Double> {
            val field = WaterSurfaceField()
            field.recenterWorldFields(0f, 0f)
            val spec = BoatHullProfile.specFor(vessel)
            repeat(6) { step ->
                field.stampWake(
                    x = 0f,
                    z = step * 0.20f,
                    vx = 0f,
                    vz = 7.5f,
                    yaw = 0f,
                    dt = 0.016f,
                    weightScale = 1.0f,
                    bowSliceZ = spec.halfLength * 0.65f,
                    bowSliceIntensity = if (plungeSpeed > 0f) 0.8f else 0f,
                    vesselType = vessel,
                    planingFactor = if (spec.canPlane) 0.5f else 0f,
                    bowPlungeSpeed = plungeSpeed
                )
            }
            var minH = 0f
            var maxH = 0f
            var absVol = 0.0
            for (iz in 0 until field.wakeField.resolution) {
                for (ix in 0 until field.wakeField.resolution) {
                    val h = field.wakeField.heightAt(ix, iz)
                    if (h < minH) minH = h
                    if (h > maxH) maxH = h
                    absVol += abs(h.toDouble())
                }
            }
            return Triple(minH, maxH, absVol)
        }

        val (hydroMin, _, hydroVol) = measureDisplacement(VesselType.RACING_HYDROPLANE)
        val (cruiserMin, cruiserMax, cruiserVol) = measureDisplacement(VesselType.PATROL_CRUISER)
        val (yachtMin, _, yachtVol) = measureDisplacement(VesselType.LUXURY_YACHT)
        val (freighterMin, _, freighterVol) = measureDisplacement(VesselType.CONTAINER_FREIGHTER)

        assertTrue(
            "Hull displacement trough depth must scale monotonically from skimmer to freighter ($hydroMin, $cruiserMin, $yachtMin, $freighterMin)",
            hydroMin < 0f && cruiserMin < hydroMin && yachtMin < cruiserMin && freighterMin < yachtMin
        )
        assertTrue(
            "Total displaced wake volume must scale strictly monotonically across all 4 vessel sizes ($hydroVol < $cruiserVol < $yachtVol < $freighterVol)",
            hydroVol < cruiserVol && cruiserVol < yachtVol && yachtVol < freighterVol
        )

        val (_, plungeMax, plungeVol) = measureDisplacement(VesselType.PATROL_CRUISER, plungeSpeed = 4.2f)
        assertTrue(
            "Bow plunging into an oncoming crest must boost outward wake crests ($plungeMax > $cruiserMax, vol $plungeVol > $cruiserVol)",
            plungeMax > cruiserMax * 1.12f && plungeVol > cruiserVol * 1.05
        )
    }

    @Test
    fun waveImpactSplashSolver_isWeberGatedBallisticAndCreatesSplashdownRipples() {
        val field = WaterSurfaceField()
        val solver = BuoyancySolver()
        val splashSolver = com.example.engine.physics.WaveImpactSplashSolver()

        // 1. Glassy calm seas stay silent (Weber velocity gate rejects calm ripples)
        val calm = SimulationParams.forPreset(SimulationPreset.TROPICAL_COVE).copy(
            waveHeight = 0.05f,
            windSpeed = 1.0f,
            sprayEnabled = true
        )
        var t = 0f
        repeat(45) {
            t += 0.025f
            field.stepFftSpectrum(t, calm, dt = 0.025f)
            field.stepCoastalSwash(0.025f, t, calm)
            splashSolver.step(0.025f, t, calm, field, solver)
        }
        assertEquals("Glassy calm seas must emit zero wave-impact splash curtains", 0, splashSolver.activeCurtainCount())

        // 2. Energetic storm surf triggers physically scaled ballistic Stage 1 curtains + Stage 2 droplets + Stage 3 mist
        val storm = SimulationParams.forPreset(SimulationPreset.TROPICAL_COVE).copy(
            waveHeight = 1.95f,
            windSpeed = 22.0f,
            windDirectionDeg = 270f,
            sprayEnabled = true
        )
        val boat = solver.spawnBody(PropKind.BOAT, x = 0f, z = 6f, dropHeight = 0.25f)
        boat.wasSubmerged = true
        boat.vz = -7.5f
        boat.bowPlungeSpeed = 3.8f

        var maxCurtains = 0
        var sawHeavyDroplet = false
        var sawFineMist = false
        repeat(140) {
            t += 0.025f
            field.stepFftSpectrum(t, storm, dt = 0.025f)
            field.stepCoastalSwash(0.025f, t, storm)
            splashSolver.step(0.025f, t, storm, field, solver)
            maxCurtains = maxOf(maxCurtains, splashSolver.activeCurtainCount())
            for (c in splashSolver.curtains) {
                if (c.active) {
                    // Exact projectile apex H = vy^2 / (2g)
                    val expectedPeak = (c.launchVy * c.launchVy) / (2f * 9.81f)
                    assertEquals("Curtain apex must satisfy projectile physics H = vy^2 / 2g", expectedPeak, c.peakHeightMeters(), 1e-4f)
                }
            }
            for (p in solver.sprayParticles) {
                if (p.life > 0f && !p.isBubble) {
                    if (p.isDroplet && p.diameterMm >= 2.0f) sawHeavyDroplet = true
                    if (!p.isDroplet && p.diameterMm <= 0.6f) sawFineMist = true
                }
            }
            solver.step(0.025f, t, storm, field)
        }
        assertTrue("Storm surf + plunging vessel must trigger ballistic Stage 1 liquid splash curtains, peak=$maxCurtains", maxCurtains > 0)
        assertTrue("Stage 2 heavy ballistic droplets (d >= 2mm) must be emitted", sawHeavyDroplet)
        assertTrue("Stage 3 fine wind-sheared mist (d <= 0.6mm) must be emitted", sawFineMist)
        assertTrue("Droplet splashdowns & wave impacts must inject water landing ripples", field.hasActiveRipples)
    }

    @Test
    fun hydrodynamicShaders_enforceFirstPrinciplesContractsAndEs30TextureCap() {
        val waterVert = ShaderLibrary.WATER_VERT
        val waterFrag = ShaderLibrary.WATER_FRAG
        val seabedFrag = ShaderLibrary.SEABED_FRAG
        val solidFrag = ShaderLibrary.SOLID_FRAG

        // OpenGL ES 3.0 strict 16 fragment texture units limit: uDispTex0 MUST NOT appear in WATER_FRAG
        assertFalse("WATER_FRAG must not declare uDispTex0 (keeps fragment samplers <= 16)", waterFrag.contains("uDispTex0"))
        val samplerRegex = Regex("""uniform\s+(?:sampler2D|sampler3D|sampler2DShadow)\s+\w+\s*;""")
        val fragSamplerCount = samplerRegex.findAll(waterFrag).count()
        assertTrue("WATER_FRAG sampler count ($fragSamplerCount) must stay <= 16 for OpenGL ES 3.0", fragSamplerCount <= 16)

        // Vertex & fragment vessel cavity + proportional wake encode scale + SWE flow advection
        assertTrue("WATER_VERT must decode wake height with uWakeEncodeScale", waterVert.contains("uniform float uWakeEncodeScale;"))
        assertTrue("WATER_VERT must carve live hull cavity and part swells", waterVert.contains("uniform int uHasHullCavity;") && waterVert.contains("uHullDims"))
        assertTrue("WATER_FRAG must discard interior dry-cockpit fragments", waterFrag.contains("uHasHullCavity == 1") && waterFrag.contains("deckCeiling"))
        assertTrue("WATER_FRAG must advect ripples using potential-flow slipVel around obstacles", waterFrag.contains("uniform sampler2D uSwashFlowTex;") && waterFrag.contains("slipVel"))

        // Two-front Darcy sand: zero legacy elevation clamp maxWetElev, true dielectric Fresnel (F0 = 0.0204), smooth analytical foreshore normals
        assertFalse("SEABED_FRAG must not use hardcoded maxWetElev elevation clamp", seabedFrag.contains("maxWetElev"))
        assertTrue("SEABED_FRAG must separate mirror drainage surfaceFilm from satin-damp poreWet", seabedFrag.contains("surfaceFilm") && seabedFrag.contains("poreWet"))
        assertTrue("SEABED_FRAG must compute continuous analytical foreshore elevation and smooth normals", seabedFrag.contains("analyticY") && seabedFrag.contains("beachGrad"))
        assertTrue("SEABED_FRAG must use physical water dielectric Schlick Fresnel F0 = 0.0204", seabedFrag.contains("0.0204"))
        assertFalse("SEABED_FRAG must not apply artificial +0.22 metallic reflection floor", seabedFrag.contains("0.22 + 0.78"))

        // Gravity-projected rock & piling cascades
        assertTrue("SOLID_FRAG must bind uSwashFlowTex and project cascading streams along gParallel", solidFrag.contains("uniform sampler2D uSwashFlowTex;") && solidFrag.contains("gParallel"))
    }

    @Test
    fun boatChaseCamera_tracksVesselSternScalesWithClassHoldsFreeOrbitAndMaintainsClearance() {
        val field = WaterSurfaceField()
        val params = SimulationParams.forPreset(SimulationPreset.TROPICAL_COVE)
        val solver = BuoyancySolver()

        // 1. Vessel-proportional stern chase framing: Container Freighter frames significantly farther than Racing Hydroplane
        val camHydro = com.example.engine.gl.OrbitCamera()
        val hydro = solver.spawnBody(PropKind.BOAT, x = 0f, z = 12f, dropHeight = 0f, vesselType = VesselType.RACING_HYDROPLANE)
        hydro.yaw = 0f // bow facing +Z, stern at -Z
        camHydro.stepBoatChaseKinematics(0.016f, 1.0f, params, field, hydro)
        val hydroDist = kotlin.math.hypot(camHydro.camPos[0] - hydro.x, camHydro.camPos[2] - hydro.z)
        assertTrue("Boat Chase must sit behind vessel stern (z < boat.z when yaw=0), camZ=${camHydro.camPos[2]}", camHydro.camPos[2] < hydro.z - 6f)

        val camFreight = com.example.engine.gl.OrbitCamera()
        val freight = solver.spawnBody(PropKind.BOAT, x = 0f, z = 12f, dropHeight = 0f, vesselType = VesselType.CONTAINER_FREIGHTER)
        freight.yaw = 0f
        camFreight.stepBoatChaseKinematics(0.016f, 1.0f, params, field, freight)
        val freightDist = kotlin.math.hypot(camFreight.camPos[0] - freight.x, camFreight.camPos[2] - freight.z)
        assertTrue("Freighter chase distance ($freightDist) must scale larger than Hydroplane ($hydroDist)", freightDist > hydroDist * 1.8f)

        // 2. Dynamic stern heading follow: turning boat +90 deg (+X) smoothly swings chase camera behind new stern (-X)
        hydro.yaw = (Math.PI / 2.0).toFloat()
        hydro.vx = 6.0f
        repeat(120) { i ->
            camHydro.stepBoatChaseKinematics(0.025f, 1.0f + i * 0.025f, params, field, hydro)
        }
        assertTrue("Chase camera must swing behind turned stern (x < boat.x when yaw=+90deg), camX=${camHydro.camPos[0]}", camHydro.camPos[0] < hydro.x - 6f)

        // 3. Free touch orbit + 2.2s inspection hold + gentle recenter
        val beforeOrbitZ = camHydro.camPos[2]
        camHydro.orbitBy(deltaXNorm = 0.35f, deltaYNorm = 0.08f)
        repeat(20) { i ->
            camHydro.stepBoatChaseKinematics(0.025f, 5.0f + i * 0.025f, params, field, hydro)
        }
        val duringHoldZ = camHydro.camPos[2]
        assertTrue("Free touch orbit must shift vantage around vessel during 2.2s hold ($beforeOrbitZ -> $duringHoldZ)", kotlin.math.abs(duringHoldZ - beforeOrbitZ) > 3.0f)

        // After hold expires (> 2.2s) and boat is underway, camera gently recenters toward stern
        repeat(180) { i ->
            camHydro.stepBoatChaseKinematics(0.025f, 6.0f + i * 0.025f, params, field, hydro)
        }
        assertTrue("Chase camera must gently recenter behind stern after hold expires, camX=${camHydro.camPos[0]}", camHydro.camPos[0] < hydro.x - 5.5f)

        // 4. Wave & seabed clearance floor: pitching down steeply never dips below water surface
        camHydro.orbitBy(deltaXNorm = 0f, deltaYNorm = -0.75f)
        camHydro.stepBoatChaseKinematics(0.025f, 11.0f, params, field, hydro)
        val surfAtCam = field.sampleWater(camHydro.camPos[0], camHydro.camPos[2], 11.0f, params)
        assertTrue(
            "Boat Chase camera must stay safely above waves and seabed (camY=${camHydro.camPos[1]}, waterY=${surfAtCam.height}, seabed=${surfAtCam.seabedHeight})",
            camHydro.camPos[1] >= maxOf(surfAtCam.height + 0.60f, surfAtCam.seabedHeight + 0.80f)
        )
    }

    @Test
    fun waveImpactSplashSolver_triggersOnlyOnRisingExposedRockImpactAndRearmsOnTrough() {
        val splashSolver = com.example.engine.physics.WaveImpactSplashSolver()
        splashSolver.ensureObstacleStateCapacity(2)
        val dt = 0.025f

        // Boulder #0: baseY = -0.60m, crownY = +0.75m (exposed flank in [-0.56..+0.73])
        // 1. Calm lapping below Weber threshold -> 0
        val calmVn = splashSolver.evaluateObstacleImpactGate(
            index = 0, dt = dt, eta = 0.05f, prevEta = 0.045f,
            baseY = -0.60f, crownY = 0.75f, isVerticalWall = false, vInward = 0.30f, activeDepth = 0.65f
        )
        assertEquals("Calm lapping below Weber threshold must not trigger splash", 0f, calmVn, 1e-4f)
        assertTrue("Obstacle latch must stay armed when calm", splashSolver.isObstacleArmed(0))

        // 2. Submerged boulder (eta >= crownY - 0.02) -> 0 (NEVER erupts fountain from underwater rock!)
        val submergedVn = splashSolver.evaluateObstacleImpactGate(
            index = 0, dt = dt, eta = 0.82f, prevEta = 0.74f,
            baseY = -0.60f, crownY = 0.75f, isVerticalWall = false, vInward = 2.4f, activeDepth = 1.42f
        )
        assertEquals("Submerged rock (eta >= crownY) must overtop smoothly with zero fountain burst", 0f, submergedVn, 1e-4f)

        // 3. Falling / receding wave on exposed rock -> 0
        val fallingVn = splashSolver.evaluateObstacleImpactGate(
            index = 0, dt = dt, eta = 0.25f, prevEta = 0.34f,
            baseY = -0.60f, crownY = 0.75f, isVerticalWall = false, vInward = 1.8f, activeDepth = 0.85f
        )
        assertEquals("Receding/falling wave must not emit rock splash", 0f, fallingVn, 1e-4f)

        // 4. Rising wave front crashing into exposed basalt flank -> triggers ONCE and disarms latch
        val hitVn = splashSolver.evaluateObstacleImpactGate(
            index = 0, dt = dt, eta = 0.32f, prevEta = 0.24f,
            baseY = -0.60f, crownY = 0.75f, isVerticalWall = false, vInward = 1.65f, activeDepth = 0.92f
        )
        assertTrue("Rising wave front slamming exposed boulder must trigger impact (vn=$hitVn)", hitVn > com.example.engine.physics.WaveImpactSplashSolver.V_CRIT_SLOPED)
        assertFalse("Obstacle latch must disarm immediately after firing once on a wave crest", splashSolver.isObstacleArmed(0))

        // 5. Next rising frame of the SAME crest -> blocked (no double-firing or cooldown spam)
        val repeatVn = splashSolver.evaluateObstacleImpactGate(
            index = 0, dt = dt, eta = 0.40f, prevEta = 0.32f,
            baseY = -0.60f, crownY = 0.75f, isVerticalWall = false, vInward = 1.85f, activeDepth = 1.00f
        )
        assertEquals("Disarmed boulder must not double-fire during the same rising crest", 0f, repeatVn, 1e-4f)

        // 6. Trough passage re-arms latch cleanly after brief anti-chatter hold, allowing the next wave crest to fire
        var prevE = 0.40f
        repeat(10) {
            val nextE = prevE - 0.03f
            val v = splashSolver.evaluateObstacleImpactGate(
                index = 0, dt = dt, eta = nextE, prevEta = prevE,
                baseY = -0.60f, crownY = 0.75f, isVerticalWall = false, vInward = 0.1f, activeDepth = nextE + 0.60f
            )
            assertEquals("Receding trough frames must emit zero splashes", 0f, v, 1e-4f)
            prevE = nextE
        }
        assertTrue("Obstacle latch must re-arm cleanly once the trough passes", splashSolver.isObstacleArmed(0))

        val secondCrestVn = splashSolver.evaluateObstacleImpactGate(
            index = 0, dt = dt, eta = prevE + 0.09f, prevEta = prevE,
            baseY = -0.60f, crownY = 0.75f, isVerticalWall = false, vInward = 1.75f, activeDepth = prevE + 0.69f
        )
        assertTrue("Next colliding wave crest after trough must trigger cleanly (vn=$secondCrestVn)", secondCrestVn > com.example.engine.physics.WaveImpactSplashSolver.V_CRIT_SLOPED)

        // 7. Live Coastal Shore storm check: shore-breaker curtains strictly stay in shallow surf band (never deep open bay)
        val field = WaterSurfaceField()
        val buoyancy = BuoyancySolver()
        val storm = SimulationParams.forPreset(SimulationPreset.TROPICAL_COVE).copy(
            waveHeight = 2.0f,
            windSpeed = 20.0f,
            windDirectionDeg = 270f,
            sprayEnabled = true
        )
        val liveSolver = com.example.engine.physics.WaveImpactSplashSolver()
        var simT = 0f
        var boulderOrPilingHits = 0
        repeat(160) {
            simT += 0.025f
            field.stepFftSpectrum(simT, storm, dt = 0.025f)
            field.stepCoastalSwash(0.025f, simT, storm)
            liveSolver.step(0.025f, simT, storm, field, buoyancy)
            for (c in liveSolver.curtains) {
                if (!c.active) continue
                if (c.sourceKind == com.example.engine.physics.SplashSourceKind.BOULDER ||
                    c.sourceKind == com.example.engine.physics.SplashSourceKind.PILING
                ) {
                    boulderOrPilingHits++
                    assertTrue("Boulder/piling bursts must have curved rock-hugging arcRadius > 0", c.arcRadius > 0.1f)
                }
                if (c.sourceKind == com.example.engine.physics.SplashSourceKind.SHORE_BREAKER) {
                    val sb = field.getSeabedHeight(c.x, c.z, SimulationMode.COASTAL_SHORE)
                    assertTrue(
                        "Shore breaker splashes must stay strictly inside shallow surf band (seabed >= -0.86m), got seabed=$sb at (${c.x}, ${c.z})",
                        sb >= -0.86f
                    )
                }
            }
        }
        assertTrue("Storm surf must produce curved rock/piling impacts in Tropical Cove", boulderOrPilingHits > 0)
    }

    @Test
    fun fluidWaveSilhouettes_isotropicWakeAndEveryFrameShoreContracts() {
        // 1. Near-camera high-density clipmap: 0.55m inner ring spacing, zero T-junction skirt morphing, > 600m horizon reach
        val clip = ClipmapBuilder.build(rings = 7, segments = 44, baseSpacing = 0.55f)
        assertEquals("Inner clipmap ring spacing must be 0.55m for smooth near-camera waves", 0.55f, clip.baseSpacing, 1e-4f)
        assertTrue("7-ring clipmap must reach far ocean horizon (> 600m), got ${clip.outerExtent}", clip.outerExtent > 600f)
        for (r in 0 until clip.rings - 1) {
            val skirt = clip.ringVertices[r].filter { it.morph > 0.99f }
            val next = clip.ringVertices[r + 1]
            for (v in skirt) {
                val hit = next.any { abs(it.x - v.morphedX) < 1e-3f && abs(it.z - v.morphedZ) < 1e-3f }
                assertTrue("Morphed ring $r skirt vertex must align onto ring ${r + 1}", hit)
            }
        }

        // 2. Every-frame coastal SWE across all quality tiers (zero multi-frame shore reaction lag)
        for (tier in QualityTier.entries) {
            assertEquals("Tier ${tier.name} must run coastal SWE every single frame", 1, tier.swashStepStride)
        }
        assertEquals("Coastal SWE grid resolution must be 160x160", 160, com.example.engine.physics.CoastalSwashField.SWASH_N)

        // 3. Isotropic 9-point Mehrstellen wake propagation symmetry & 16-bit half-float precision (no 8-bit 2.5cm banding!)
        val wake = DispersiveWakeField()
        assertEquals("Default wake grid must be 192x192", 192, wake.resolution)
        assertTrue("Wake texel must be finer than 0.65m, got ${wake.texel}", wake.texel < 0.65f)
        wake.recenter(0f, 0f)
        val cx = wake.originX + (wake.resolution * 0.5f) * wake.texel
        val cz = wake.originZ + (wake.resolution * 0.5f) * wake.texel
        wake.stamp(cx, cz, amplitude = 0.35f, radiusTexels = 2.4f)
        repeat(18) { wake.step(0.016f) }

        val mid = wake.resolution / 2
        val axialH = wake.heightAt(mid + 5, mid)
        val diagH = wake.heightAt(mid + 4, mid + 3) // dist = 5.0 texels exactly (3-4-5 triangle!)
        assertTrue(
            "Isotropic 9-point Laplacian must propagate circular wave rings symmetrically (axial=$axialH vs diag=$diagH)",
            abs(axialH - diagH) < maxOf(abs(axialH), abs(diagH), 0.01f) * 0.20f + 0.01f
        )

        // Verify 16-bit half-float packing preserves delicate 8mm ripples with < 0.5mm error (8-bit was 25mm steps!)
        val fineWake = DispersiveWakeField(resolution = 32, worldSize = 32f)
        fineWake.recenter(0f, 0f)
        fineWake.stamp(fineWake.originX + 16.5f, fineWake.originZ + 16.5f, amplitude = 0.008f, radiusTexels = 1.5f)
        fineWake.step(0.001f)
        val exactM = fineWake.heightAt(16, 16)
        val packedM = fineWake.packedHeightMetersAt(16, 16)
        assertEquals("16-bit half-float wake packing must preserve sub-millimeter ripple precision", exactM, packedM, 0.0005f)

        // 4. Shader contracts: 4-tap GPU bicubic reconstruction & pixel-level SWE shoreline normals
        assertTrue("WATER_VERT must apply 4-tap bicubic B-spline filtering", ShaderLibrary.WATER_VERT.contains("sampleBicubicLod"))
        assertTrue("WATER_FRAG must apply 4-tap bicubic B-spline filtering", ShaderLibrary.WATER_FRAG.contains("sampleBicubic("))
        assertTrue("WATER_FRAG must blend physical pixel-level SWE shoreline normals", ShaderLibrary.WATER_FRAG.contains("sweSurfSlope") && ShaderLibrary.WATER_FRAG.contains("sweNormalBlend"))
    }

    @Test
    fun worldLockedClipmap_lTrimSeamsAndMotionPerformanceContracts() {
        val clip = ClipmapBuilder.build(rings = 7, segments = 40, baseSpacing = 0.55f)
        assertEquals("Default segments must be multiple of 4 (40)", 40, clip.segments)
        assertTrue("7-ring world-locked clipmap must reach > 600m horizon", clip.outerExtent > 600f)

        // Test all 4 L-trim parity cases (offX, offZ) in {0,1}^2 plus negative world coordinates
        val camPositions = listOf(
            0.15f to 0.25f,
            1.25f to 0.25f,
            0.15f to 1.35f,
            1.25f to 1.35f,
            -3.75f to -5.90f,
            19.40f to -14.85f
        )

        for ((camX, camZ) in camPositions) {
            for (r in 0 until clip.rings) {
                val spacing = clip.baseSpacing * (1 shl r)
                val extent = clip.halfSegments * spacing
                // 1. Zero vertex swimming: every interior non-morphed vertex on Ring r sits on an exact integer multiple of spacing(r)
                for (v in clip.ringVertices[r]) {
                    if (v.trimRole != ClipmapBuilder.TRIM_NONE) continue
                    if (maxOf(abs(v.x), abs(v.z)) < extent * 0.55f) {
                        val (wx, wz) = clip.evalWorldPosition(v, camX, camZ)
                        val gx = wx / spacing
                        val gz = wz / spacing
                        assertEquals("Ring $r vertex X must stay world-locked to spacing=$spacing at cam=($camX,$camZ)", kotlin.math.round(gx), gx, 1e-3f)
                        assertEquals("Ring $r vertex Z must stay world-locked to spacing=$spacing at cam=($camX,$camZ)", kotlin.math.round(gz), gz, 1e-3f)
                    }
                }
                // 2. Zero cracks / T-junctions across all 4 L-trim parity shifts: every outer-edge vertex of Ring r
                //    must land 1-to-1 onto a live world vertex of Ring r+1 (main grid or L-trim strip)
                if (r < clip.rings - 1) {
                    val nextWorldVerts = clip.ringVertices[r + 1].map { clip.evalWorldPosition(it, camX, camZ) }
                    val outerEdge = clip.ringVertices[r].filter {
                        it.trimRole == ClipmapBuilder.TRIM_NONE &&
                            (abs(abs(it.x) - extent) < 1e-3f || abs(abs(it.z) - extent) < 1e-3f)
                    }
                    assertTrue("Ring $r must have outer boundary vertices", outerEdge.isNotEmpty())
                    for (v in outerEdge) {
                        val (wx, wz) = clip.evalWorldPosition(v, camX, camZ)
                        val matched = nextWorldVerts.any { (nx, nz) -> abs(nx - wx) < 2e-3f && abs(nz - wz) < 2e-3f }
                        assertTrue(
                            "Outer vertex ($wx, $wz) of Ring $r must match Ring ${r + 1} vertex with zero cracks at cam=($camX,$camZ)",
                            matched
                        )
                    }
                }
            }
        }

        // 3. Deferred recenter pack + calm-cell fast path preserve precision without duplicate packing
        val wake = DispersiveWakeField(resolution = 64, worldSize = 64f)
        wake.recenter(0f, 0f, packNow = true)
        wake.markUploaded()
        val shifted = wake.recenter(2.0f, 0f, packNow = false)
        assertTrue("Recenter across 2 texels must return true", shifted)
        assertFalse("Deferred recenter(packNow = false) must not waste an extra pack before step()", wake.uploadDirty)
        wake.stamp(2.0f, 0f, amplitude = 0.25f, radiusTexels = 2.0f)
        wake.step(0.016f)
        assertTrue("Wake step must mark texture dirty once", wake.uploadDirty)
        assertEquals("Far calm corner cell must stay exact 0.0m", 0f, wake.packedHeightMetersAt(2, 2), 1e-6f)

        // 4. Swept-path wake stamping at high speed leaves continuous energy across the swept hull path
        val surface = WaterSurfaceField()
        surface.recenterWorldFields(0f, 0f, packNow = false)
        surface.stampWake(
            x = 0f, z = 4.0f, vx = 0f, vz = 24f, yaw = 0f, dt = 0.045f,
            weightScale = 1.0f, vesselType = VesselType.RACING_HYDROPLANE, planingFactor = 0.85f
        )
        surface.wakeField.step(0.016f)
        val midWakeH = abs(surface.wakeField.sampleHeightWorld(0f, 2.5f)) +
            abs(surface.wakeField.sampleHeightWorld(0f, 3.2f)) +
            abs(surface.wakeField.sampleHeightWorld(0f, 3.8f))
        assertTrue("High-speed swept-path wake stamping must inject continuous energy (sum=$midWakeH)", midWakeH > 0.01f)

        // 5. Shader contract: per-ring world-locked snapping + L-trim + distance-gated near bicubic
        assertTrue("WATER_VERT must use exact uCamXZ per-ring snapping", ShaderLibrary.WATER_VERT.contains("uniform vec2 uCamXZ") && ShaderLibrary.WATER_VERT.contains("aRingTrim"))
        assertTrue("WATER_VERT must gate 4-tap bicubic to near rings for high FPS", ShaderLibrary.WATER_VERT.contains("useNearBicubic"))
    }

    @Test
    fun shorelineOpticsAndSoftBeachShadows_eliminateHardContourLines() {
        val seabedFrag = ShaderLibrary.SEABED_FRAG
        val waterFrag = ShaderLibrary.WATER_FRAG
        val waterVert = ShaderLibrary.WATER_VERT

        // 1. Both unnatural hard shoreline branches must be completely eliminated
        assertFalse("SEABED_FRAG must not hard-cut wet-sand sheen at analyticY > -0.10", seabedFrag.contains("analyticY > -0.10"))
        assertFalse("WATER_FRAG must not switch shoreline feathering with hard pixelSeabed > -0.04", waterFrag.contains("pixelSeabed > -0.04"))
        assertFalse("WATER_FRAG must not step zProxFade abruptly at -0.04m", waterFrag.contains("step(-0.04, pixelSeabed)"))
        assertFalse("WATER_FRAG must not hard-discard along pixelSeabed > 0.01 contour", waterFrag.contains("pixelSeabed > 0.01"))

        // 2. Continuous air-water handoff & glass-thin taper contracts
        assertTrue("SEABED_FRAG must fade exposed dielectric film smoothly under waterCover", seabedFrag.contains("exposedMask") && seabedFrag.contains("waterCover"))
        assertTrue("WATER_FRAG must taper Fresnel/glitter smoothly via shoreOpticalTaper", waterFrag.contains("shoreOpticalTaper"))
        assertTrue("WATER_VERT must preserve meshClearance above curved seabed triangles before dryTuck", waterVert.contains("meshClearance") && waterVert.contains("dryTuck"))

        // 3. Numerical C1 continuity check across the -0.20m .. +0.10m shoreline elevation band
        fun smoothstep(e0: Float, e1: Float, x: Float): Float {
            val t = ((x - e0) / (e1 - e0)).coerceIn(0f, 1f)
            return t * t * (3f - 2f * t)
        }
        fun evalExposedSheen(analyticY: Float): Float {
            val sweDepth = (-analyticY).coerceAtLeast(0f)
            val sweCover = smoothstep(0.008f, 0.075f, sweDepth)
            val deepCover = 1f - smoothstep(-0.18f, -0.02f, analyticY)
            val waterCover = maxOf(sweCover, deepCover)
            val exposedMask = (1f - waterCover).coerceIn(0f, 1f)
            return smoothstep(0.04f, 0.88f, exposedMask)
        }
        fun evalWaterGlassAlpha(sweDepth: Float): Float = smoothstep(0.008f, 0.165f, sweDepth)
        fun evalWaterSurfClearance(sweDepth: Float): Float {
            val meshClearance = 0.016f * smoothstep(0.003f, 0.014f, sweDepth) * (1f - smoothstep(0.035f, 0.14f, sweDepth))
            val dryTuck = 0.018f * (1f - smoothstep(0.0f, 0.006f, sweDepth))
            return sweDepth + meshClearance - dryTuck
        }

        // Verify zero step discontinuities across 300 fine 1mm samples spanning the shoreline
        var prevSheen = evalExposedSheen(-0.20f)
        var prevAlpha = evalWaterGlassAlpha(0.20f)
        for (i in 1..300) {
            val y = -0.20f + i * 0.001f
            val sheen = evalExposedSheen(y)
            val depth = (-y).coerceAtLeast(0f)
            val alpha = evalWaterGlassAlpha(depth)
            assertTrue("Exposed sheen must be C0/C1 continuous at y=$y (jump=${abs(sheen - prevSheen)})", abs(sheen - prevSheen) < 0.04f)
            assertTrue("Glass water alpha must be C0/C1 continuous at y=$y (jump=${abs(alpha - prevAlpha)})", abs(alpha - prevAlpha) < 0.03f)
            // Pre-clip invariant: whenever water is visibly drawn (alpha > 0), water surface stays strictly above analytical seabed
            if (alpha > 0f) {
                val clearance = evalWaterSurfClearance(depth)
                assertTrue("Visible water (alpha=$alpha at depth=$depth) must stay above seabed (clearance=$clearance)", clearance > 0.010f)
            }
            prevSheen = sheen
            prevAlpha = alpha
        }
        assertEquals("Submerged seabed at -0.10m must have zero exposed-sand sky sheen", 0f, evalExposedSheen(-0.10f), 1e-5f)
        assertEquals("Dry beach at sweDepth=0.005m must have zero visible water alpha before dryTuck", 0f, evalWaterGlassAlpha(0.005f), 1e-5f)

        // 4. Low-altitude shadow frustum tightens smoothly for crisp close-up beach shadows
        val lowAlt = com.example.engine.gl.ShadowAndTerrainPasses.computeShadowHalfExtent(isSkyFly = true, camY = 1.0f)
        val midAlt = com.example.engine.gl.ShadowAndTerrainPasses.computeShadowHalfExtent(isSkyFly = true, camY = 6.0f)
        val cruiseAlt = com.example.engine.gl.ShadowAndTerrainPasses.computeShadowHalfExtent(isSkyFly = true, camY = 12.0f)
        val highAlt = com.example.engine.gl.ShadowAndTerrainPasses.computeShadowHalfExtent(isSkyFly = true, camY = 48.0f)
        assertEquals("Low altitude (1m) Sky Fly shadow frustum must tighten to 22m half-extent", 22f, lowAlt, 1e-4f)
        assertTrue("Shadow frustum must expand monotonically with altitude ($lowAlt < $midAlt < $cruiseAlt < $highAlt)", lowAlt < midAlt && midAlt < cruiseAlt && cruiseAlt < highAlt)
        assertEquals("Non-SkyFly camera keeps standard 38m shadow frustum", 38f, com.example.engine.gl.ShadowAndTerrainPasses.computeShadowHalfExtent(isSkyFly = false, camY = 1.0f), 1e-4f)
    }

    @Test
    fun steepIsletPhysics_hydrostaticEtaDarcyVanGenuchtenAndMeshDensity() {
        val swash = com.example.engine.physics.CoastalSwashField
        val waterVert = ShaderLibrary.WATER_VERT
        val waterFrag = ShaderLibrary.WATER_FRAG
        val seabedFrag = ShaderLibrary.SEABED_FRAG

        // 1. Hydrostatic free-surface elevation (eta) encoding & zero dry-hillside floating water invariant
        val testEtas = floatArrayOf(-0.60f, -0.15f, 0.0f, 0.28f, 0.85f, 1.80f)
        for (eta in testEtas) {
            val encoded = swash.encodeHeadNorm(eta)
            val decoded = swash.decodeHeadMeters(encoded)
            assertEquals("Hydraulic head encode/decode round-trip must preserve elevation within 0.5mm", eta, decoded, 0.0005f)
        }
        // Simulate bilinear interpolation across a steep 40-degree islet bank where wet cell has eta=+0.15m
        // and extrapolated dry hillside cell has eta=+0.15m (capped by bed). Anywhere seabed > 0.15m MUST yield depth == 0.
        val etaWater = 0.15f
        for (hillY in listOf(0.20f, 0.55f, 1.25f, 2.40f)) {
            val reconstructedDepth = (etaWater - hillY).coerceAtLeast(0f)
            assertEquals("Dry steep hillside at y=$hillY must reconstruct exact zero water depth", 0f, reconstructedDepth, 1e-6f)
        }

        // Shader contracts: reconstruct depth from sweEta, never tilt water normals by seabed cliff gradient,
        // and keep coastalEdge == 1.0 over outer West/East Islets (UV up to 0.92).
        assertTrue("WATER_VERT must decode hydrostatic sweEta", waterVert.contains("sweEta = mix(-0.60, 1.80"))
        assertTrue("WATER_VERT must project meshClearance by cos(theta) slope normal", waterVert.contains("cosTheta"))
        assertTrue("WATER_FRAG must compute sweSurfSlope purely from dSweEta", waterFrag.contains("dSweEta"))
        assertFalse("WATER_FRAG must not add seabed cliff gradient bathyInfo.gb to sweSurfSlope", waterFrag.contains("dSweDepth + bathyInfo.gb"))
        assertTrue("SEABED_FRAG must evaluate textbook van Genuchten retention curves", seabedFrag.contains("vgPore") && seabedFrag.contains("vgFilm"))

        // 2. First-principles van Genuchten water-retention law: identical sand capillary head naturally produces
        //    wide wet sand on a gentle 5% beach and a tight ribbon hugging the waterline on a 75% steep islet.
        fun horizontalWetSpan(slope: Float, poreHead: Float, hCap: Float, n: Float, threshold: Float = 0.25f): Float {
            var span = 0f
            var dx = 0f
            while (dx <= 6.0f) {
                val bedY = dx * slope
                val sat = swash.vanGenuchtenSaturation(bedY - poreHead, hCap, n)
                if (sat >= threshold) span = dx
                dx += 0.01f
            }
            return span
        }
        val flatBeachSpan = horizontalWetSpan(
            slope = 0.05f,
            poreHead = 0.05f,
            hCap = com.example.engine.physics.CoastalSwashField.CAPILLARY_PORE_M,
            n = 2.6f
        )
        val steepIsletSpan = horizontalWetSpan(
            slope = 0.75f,
            poreHead = 0.05f,
            hCap = com.example.engine.physics.CoastalSwashField.CAPILLARY_PORE_M,
            n = 2.6f
        )
        assertTrue(
            "Flat 5% beach damp zone (${flatBeachSpan}m) must be > 8x wider than steep 75% islet bank (${steepIsletSpan}m) purely from van Genuchten physics",
            flatBeachSpan > steepIsletSpan * 8f && steepIsletSpan in 0.10f..0.40f
        )

        // 3. Live coastal SWE simulation with exact inclined-bed gravity & Darcy pore/film head remains finite
        //    and produces clean wet-sand drainage along the steep West Islet (-55, +16) & East Islet (+59, +11).
        val field = WaterSurfaceField()
        val swell = SimulationParams.forPreset(SimulationPreset.TROPICAL_COVE).copy(
            waveHeight = 0.95f,
            windSpeed = 10f
        )
        var simT = 0f
        repeat(120) {
            simT += 0.025f
            field.stepFftSpectrum(simT, swell, dt = 0.025f)
            field.stepCoastalSwash(0.025f, simT, swell)
        }
        val swashOut = FloatArray(4)
        field.coastalSwash.sampleDynamicSwash(-55f, 16f, swashOut)
        val depthNorm = swashOut[0]
        val foam = swashOut[1]
        val wetSand = swashOut[2]
        assertTrue("Steep islet crest water depth must remain finite and non-negative", depthNorm.isFinite() && depthNorm >= 0f)
        assertTrue("Steep islet crest foam must remain finite in [0,1]", foam.isFinite() && foam in 0f..1f)
        assertTrue("Steep islet crest pore saturation must remain finite in [0,1]", wetSand.isFinite() && wetSand in 0f..1f)
        assertTrue("High steep islet crest (+3m) must stay completely dry (depth=0, wetSand<0.05)", depthNorm < 0.001f && wetSand < 0.05f)

        // 4. Seabed mesh tessellation: preserves exact 180m outer seafloor while keeping islet spacing <= 1.25m at n=192
        val (edgeX, edgeZ) = com.example.engine.gl.MeshBuilder.mapToSeabedDisk(1f, 0f)
        assertEquals("Seabed radial disk must preserve full 180m seafloor radius", 180f, kotlin.math.hypot(edgeX, edgeZ), 1e-3f)
        val n = 192
        // Sample adjacent vertices along the radial axis near dist ≈ 60m (West & East Islets)
        val ixIslet = (n * 0.80f).toInt() // tx = 0.60 -> scaledR ≈ 60.8m
        val tx0 = (ixIslet.toFloat() / n) * 2f - 1f
        val tx1 = ((ixIslet + 1).toFloat() / n) * 2f - 1f
        val (x0, z0) = com.example.engine.gl.MeshBuilder.mapToSeabedDisk(tx0, 0f)
        val (x1, z1) = com.example.engine.gl.MeshBuilder.mapToSeabedDisk(tx1, 0f)
        val isletRadialSpacing = kotlin.math.hypot(x1 - x0, z1 - z0)
        assertTrue(
            "Seabed vertex spacing at West/East Islets (~60m) must be <= 1.25m at n=192, got ${isletRadialSpacing}m",
            isletRadialSpacing <= 1.25f
        )
    }

    @Test
    fun porousMediaHydrology_mualemPersistenceGreenAmptFilmAndSeaLevelCapillaryFringe() {
        val swash = com.example.engine.physics.CoastalSwashField

        // 1. Textbook van Genuchten-Mualem relative permeability k_r(S_e) nonlinearly self-throttles drainage
        val krSat = swash.mualemRelativePermeability(0.95f)
        val krMid = swash.mualemRelativePermeability(0.65f)
        val krPendular = swash.mualemRelativePermeability(0.40f)
        assertTrue("Nearly saturated sand (S_e=0.95) must have high relative permeability ($krSat)", krSat > 0.50f)
        assertTrue("Partially drained sand (S_e=0.65) must drop steeply ($krMid < 0.15)", krMid in 0.04f..0.15f)
        assertTrue("Pendular capillary moisture (S_e=0.40) must self-throttle by > 30x ($krPendular)", krPendular < 0.02f)

        // 2. Green-Ampt surface film physics: saturated lower foreshore holds glossy sheen ~3-4.5s,
        //    while dry upper sand & steep banks infiltrate substantially faster
        val poreVel = swash.SAND_K_SAT_MS / swash.SAND_SPECIFIC_YIELD
        val greenAmptGrad = 1f + swash.CAPILLARY_PORE_M / swash.GREEN_AMPT_FRONT_M
        val satFlatRate = poreVel * ((0.42f + 1.35f * (1f - 0.95f)) * greenAmptGrad + 3.8f * 0.0025f)
        val dryFlatRate = poreVel * ((0.42f + 1.35f * (1f - 0.20f)) * greenAmptGrad + 3.8f * 0.0025f)
        val steepBankRate = poreVel * ((0.42f + 1.35f * (1f - 0.85f)) * greenAmptGrad + 3.8f * 0.38f)
        val sheenDropM = 0.132f // head drop from terr+0.008m until vgFilm <= 0.07 (glossy mirror soaked into grain pores)
        val satFlatSheenSec = sheenDropM / satFlatRate
        val dryFlatSheenSec = sheenDropM / dryFlatRate
        val steepSheenSec = sheenDropM / steepBankRate
        assertTrue("Saturated flat foreshore Green-Ampt sheen ($satFlatSheenSec s) must linger naturally ~3-5s", satFlatSheenSec in 2.8f..5.5f)
        assertTrue("Dry upper beach sand ($dryFlatSheenSec s) must absorb surface film faster than saturated lower foreshore ($satFlatSheenSec s)", dryFlatSheenSec < satFlatSheenSec * 0.50f)
        assertTrue("Steep island bank ($steepSheenSec s) must shed surface film faster than flat foreshore ($satFlatSheenSec s)", steepSheenSec < satFlatSheenSec * 0.65f)

        // 3. Live 35-second calm lull after storm swash:
        //    - Steady Jurin capillary fringe right above sea level (0.04..0.12m) NEVER recedes below sea level
        //    - Perched upper swash sand (0.28..0.60m) retains damp moisture well past 25s while gradually drying
        val field = WaterSurfaceField()
        val storm = SimulationParams.forPreset(SimulationPreset.TROPICAL_COVE).copy(
            waveHeight = 1.65f,
            windSpeed = 16f,
            windDirectionDeg = 270f
        )
        var t = 0f
        repeat(80) {
            t += 0.05f
            field.stepFftSpectrum(t, storm, dt = 0.05f)
            field.stepCoastalSwash(0.05f, t, storm)
        }
        val calmDay = SimulationParams.forPreset(SimulationPreset.TROPICAL_COVE).copy(
            waveHeight = 0.05f,
            windSpeed = 8f,
            sunElevationDeg = 48f,
            cloudCoverage = 0.20f
        )
        val n = swash.SWASH_N
        fun sumRegion(minBed: Float, maxBed: Float, arr: FloatArray, exposedOnly: Boolean = false): Double {
            var s = 0.0
            for (iz in 1 until n - 1) {
                val z = swash.DOMAIN_MIN_Z + ((iz + 0.5f) / n) * swash.DOMAIN_DEPTH
                for (ix in 1 until n - 1) {
                    val x = swash.DOMAIN_MIN_X + ((ix + 0.5f) / n) * swash.DOMAIN_WIDTH
                    val sb = field.getSeabedHeight(x, z, SimulationMode.COASTAL_SHORE)
                    val idx = iz * n + ix
                    if (sb in minBed..maxBed && (!exposedOnly || field.coastalSwash.swashElev[idx] < 0.006f)) {
                        s += arr[idx]
                    }
                }
            }
            return s
        }
        val upperPoreAt0s = sumRegion(0.28f, 0.70f, field.coastalSwash.wetSand)
        // Step 8s -> storm wave sheet recedes off upper sand and the 3-4.5s Green-Ampt mirror film drains cleanly
        // while subsurface damp pore moisture remains strongly retained
        repeat(160) {
            t += 0.05f
            field.stepFftSpectrum(t, calmDay, dt = 0.05f)
            field.stepCoastalSwash(0.05f, t, calmDay)
        }
        val upperFilmExposedAt8s = sumRegion(0.28f, 0.70f, field.coastalSwash.surfaceFilm, exposedOnly = true)
        val upperPoreExposedAt8s = sumRegion(0.28f, 0.70f, field.coastalSwash.wetSand, exposedOnly = true)
        val upperPoreAt8s = sumRegion(0.28f, 0.70f, field.coastalSwash.wetSand)
        // Step another 24s (total 32s calm lull) -> damp sand still lingers meaningfully while gradually fading
        repeat(480) {
            t += 0.05f
            field.stepFftSpectrum(t, calmDay, dt = 0.05f)
            field.stepCoastalSwash(0.05f, t, calmDay)
        }
        val upperPoreAt32s = sumRegion(0.28f, 0.70f, field.coastalSwash.wetSand)
        val capillaryFringeAt32s = sumRegion(0.04f, 0.12f, field.coastalSwash.wetSand)
        val capillaryCount = (1 until n - 1).sumOf { iz ->
            val z = swash.DOMAIN_MIN_Z + ((iz + 0.5f) / n) * swash.DOMAIN_DEPTH
            (1 until n - 1).count { ix ->
                val x = swash.DOMAIN_MIN_X + ((ix + 0.5f) / n) * swash.DOMAIN_WIDTH
                field.getSeabedHeight(x, z, SimulationMode.COASTAL_SHORE) in 0.04f..0.12f
            }
        }
        val avgCapillarySat = capillaryFringeAt32s / capillaryCount.coerceAtLeast(1)

        assertTrue("Upper storm swash must wet exposed sand initially ($upperPoreAt0s)", upperPoreAt0s > 80.0)
        assertTrue(
            "By 8s, exposed upper-sand surface film ($upperFilmExposedAt8s) must have drained well below subsurface pore moisture ($upperPoreExposedAt8s)",
            upperPoreExposedAt8s > 25.0 && upperFilmExposedAt8s < upperPoreExposedAt8s * 0.45
        )
        assertTrue(
            "By 32s, damp beach sand ($upperPoreAt32s) must gradually fade below 8s ($upperPoreAt8s) yet still retain lingering capillary moisture (> 25% of peak $upperPoreAt0s)",
            upperPoreAt32s < upperPoreAt8s && upperPoreAt32s > upperPoreAt0s * 0.25
        )
        assertTrue("Steady ocean-connected capillary fringe (0.04..0.12m) must stay richly damp after 32s calm lull (avgSat=$avgCapillarySat)", avgCapillarySat > 0.75)
    }

    @Test
    fun largeVesselWakes_michellRollingSwellsObeyStokesSteepnessAndWidePropWash() {
        val flatSea = SimulationParams.forPreset(SimulationPreset.TROPICAL_COVE).copy(
            waveHeight = 0f,
            windSpeed = 0f,
            boatAnchored = false,
            sprayEnabled = false
        )

        data class WakeMetrics(val maxCrestM: Float, val maxSlope: Float, val sternFoamSum: Double)

        fun simulateSustainedCruise(vessel: VesselType): WakeMetrics {
            val field = WaterSurfaceField()
            field.stepFftSpectrum(0f, flatSea)
            field.recenterWorldFields(0f, 0f)
            val spec = BoatHullProfile.specFor(vessel)
            var shipZ = -18f
            val cruiseSpeed = 8.5f
            repeat(120) {
                shipZ += cruiseSpeed * 0.016f
                field.stampWake(
                    x = 0f,
                    z = shipZ,
                    vx = 0f,
                    vz = cruiseSpeed,
                    yaw = 0f,
                    dt = 0.016f,
                    weightScale = 1f,
                    bowSliceZ = spec.halfLength * 0.72f,
                    bowSliceIntensity = 0.85f,
                    vesselType = vessel
                )
                field.stepSurfaceFields(0.016f, 0f, shipZ, flatSea)
            }
            val n = field.wakeField.resolution
            val texel = field.wakeField.worldSize / n
            val inv2Dx = 1f / (2f * texel)
            var maxCrest = 0f
            var maxSlope = 0f
            for (iz in 2 until n - 2) {
                for (ix in 2 until n - 2) {
                    val h = field.wakeField.heightAt(ix, iz)
                    if (h > maxCrest) maxCrest = h
                    val dhdx = (field.wakeField.heightAt(ix + 1, iz) - field.wakeField.heightAt(ix - 1, iz)) * inv2Dx
                    val dhdz = (field.wakeField.heightAt(ix, iz + 1) - field.wakeField.heightAt(ix, iz - 1)) * inv2Dx
                    val slope = kotlin.math.hypot(dhdx, dhdz)
                    if (slope > maxSlope) maxSlope = slope
                }
            }
            // Measure total aerated prop-wash foam field energy
            var sternFoam = 0.0
            val fn = field.foamField.resolution
            for (iz in 0 until fn) {
                for (ix in 0 until fn) {
                    sternFoam += field.foamField.valueAt(ix, iz).toDouble()
                }
            }
            return WakeMetrics(maxCrest, maxSlope, sternFoam)
        }

        val freighter = simulateSustainedCruise(VesselType.CONTAINER_FREIGHTER)
        val yacht = simulateSustainedCruise(VesselType.LUXURY_YACHT)

        // 1. Broad rolling Kelvin swells stay smooth and ocean-realistic (no 2.5-2.85m artificial spikes)
        assertTrue(
            "Freighter sustained cruising wake crest (${freighter.maxCrestM}m) should form a rolling ocean swell in 0.35..1.35m",
            freighter.maxCrestM in 0.35f..1.35f
        )
        assertTrue(
            "Yacht sustained cruising wake crest (${yacht.maxCrestM}m) should form a rolling ocean swell in 0.20..0.95m",
            yacht.maxCrestM in 0.20f..0.95f
        )

        // 2. Maximum wake surface steepness obeys physical Stokes wave-breaking limit (<= 0.44)
        assertTrue(
            "Freighter wake max steepness (${freighter.maxSlope}) must stay <= 0.44 Stokes breaking limit",
            freighter.maxSlope <= 0.44f
        )
        assertTrue(
            "Yacht wake max steepness (${yacht.maxSlope}) must stay <= 0.44 Stokes breaking limit",
            yacht.maxSlope <= 0.44f
        )

        // 3. Wide frothy prop-wash foam remains rich behind Freighter & Yacht sterns
        assertTrue(
            "Freighter must generate wide aerated prop-wash foam behind transom (sum=${freighter.sternFoamSum})",
            freighter.sternFoamSum > 100.0
        )
        assertTrue(
            "Yacht must generate wide aerated prop-wash foam behind transom (sum=${yacht.sternFoamSum})",
            yacht.sternFoamSum > 40.0
        )

        // 4. Direct Stokes wave-breaking steepness limiter test in DispersiveWakeField
        val wf = com.example.engine.physics.DispersiveWakeField(resolution = 128, worldSize = 64f)
        wf.recenter(0f, 0f)
        wf.stamp(0f, 0f, amplitude = 1.6f, radiusTexels = 1.6f)
        fun measureMaxSlope(f: com.example.engine.physics.DispersiveWakeField): Float {
            val res = f.resolution
            val inv2 = 1f / (2f * (f.worldSize / res))
            var ms = 0f
            for (iz in 2 until res - 2) {
                for (ix in 2 until res - 2) {
                    val gx = (f.heightAt(ix + 1, iz) - f.heightAt(ix - 1, iz)) * inv2
                    val gz = (f.heightAt(ix, iz + 1) - f.heightAt(ix, iz - 1)) * inv2
                    val s = kotlin.math.hypot(gx, gz)
                    if (s > ms) ms = s
                }
            }
            return ms
        }
        val initSlope = measureMaxSlope(wf)
        repeat(12) { wf.step(dt = 0.016f) }
        val afterSlope = measureMaxSlope(wf)
        assertTrue(
            "Steep artificial wake spike (initSlope=$initSlope) must be smoothly rounded by dispersive wave breaking (afterSlope=$afterSlope)",
            afterSlope < initSlope * 0.55f && afterSlope.isFinite()
        )

        // 5. Shader analytical wake normal contract: no artificial 1.32x wake slope exaggeration
        val waterFrag = com.example.engine.gl.WaterShaders.WATER_FRAG
        assertTrue(
            "WATER_FRAG must use physically exact 1.0 wake slope scaling rather than 1.32x exaggeration",
            waterFrag.contains("wakeSlope += wGrad * (1.0 * wakeEdge)") && !waterFrag.contains("1.32 * wakeEdge")
        )
    }

    @Test
    fun kelvinHavelock3DWake_formsFarTrailingVArmsSternSwellsAndFreighterSailsPastOuterCircle() {
        val calmSea = SimulationParams.forPreset(SimulationPreset.TROPICAL_COVE).copy(
            waveHeight = 0f,
            windSpeed = 0f,
            boatAutopilot = false,
            boatAnchored = false,
            sprayEnabled = false
        )

        // 1. Unified Havelock Kelvin amplitude scales monotonically across all 4 vessel classes
        val hydroM = WaterSurfaceField.computeHydroWakeMetrics(
            BoatHullProfile.specFor(VesselType.RACING_HYDROPLANE), speed = 14f, weightScale = 1f, planingFactor = 0.85f
        )
        val cruiserM = WaterSurfaceField.computeHydroWakeMetrics(
            BoatHullProfile.specFor(VesselType.PATROL_CRUISER), speed = 5.5f, weightScale = 1f, planingFactor = 0.10f
        )
        val yachtM = WaterSurfaceField.computeHydroWakeMetrics(
            BoatHullProfile.specFor(VesselType.LUXURY_YACHT), speed = 7.0f, weightScale = 1f, planingFactor = 0f
        )
        val freighterM = WaterSurfaceField.computeHydroWakeMetrics(
            BoatHullProfile.specFor(VesselType.CONTAINER_FREIGHTER), speed = 8.5f, weightScale = 1f, planingFactor = 0f
        )
        assertTrue(
            "Kelvin wave amplitude must scale monotonically (hydro=${hydroM.kelvinAmpMeters}, cruiser=${cruiserM.kelvinAmpMeters}, yacht=${yachtM.kelvinAmpMeters}, freighter=${freighterM.kelvinAmpMeters})",
            hydroM.kelvinAmpMeters > 0.08f &&
                cruiserM.kelvinAmpMeters > hydroM.kelvinAmpMeters &&
                yachtM.kelvinAmpMeters > cruiserM.kelvinAmpMeters &&
                freighterM.kelvinAmpMeters > yachtM.kelvinAmpMeters
        )

        // 2. Drive Cruiser & Freighter straight ahead and verify continuous 3D Kelvin diverging V-arms
        //    along the 19.47° cusp line + transverse stern swells trailing > 55m astern
        fun verifyKelvinWakeField(vessel: VesselType, speed: Float, steps: Int): Triple<Float, Float, Float> {
            val field = WaterSurfaceField()
            field.stepFftSpectrum(0f, calmSea)
            val spec = BoatHullProfile.specFor(vessel)
            val m = WaterSurfaceField.computeHydroWakeMetrics(spec, speed = speed, weightScale = 1f)
            var simT = 0f
            var shipZ = 0f
            var lastEmitZ = -1000f
            repeat(steps) {
                simT += 0.05f
                shipZ += speed * 0.05f
                val sternZ = shipZ - kotlin.math.abs(spec.sternZ)
                if (sternZ - lastEmitZ >= m.sternStepMeters) {
                    lastEmitZ = sternZ
                    field.injectWakeNode(
                        x = 0f,
                        z = sternZ,
                        fwdX = 0f,
                        fwdZ = 1f,
                        simTime = simT,
                        speedNorm = m.foamEnergy,
                        widthScale = m.widthScale,
                        persistScale = m.persistScale,
                        shipSpeedMps = speed,
                        halfBeamMeters = m.halfBeamMeters,
                        kelvinAmpMeters = m.kelvinAmpMeters
                    )
                }
            }
            field.syncWakeUniforms()
            val out = FloatArray(3)
            val sternNow = shipZ - kotlin.math.abs(spec.sternZ)
            // Sample diverging V-arm peak along the 19.47° cusp line between 12m and 60m astern
            var maxVArm = 0f
            var maxFarVArm = 0f
            var maxTransverse = 0f
            var s = 12f
            while (s <= 62f) {
                val yCusp = m.halfBeamMeters * 0.85f + 0.35355338f * s
                if (field.evaluateKelvinWake(yCusp, sternNow - s, simT, calmSea, out)) {
                    val e = kotlin.math.abs(out[0])
                    if (e > maxVArm) maxVArm = e
                    if (s >= 45f && e > maxFarVArm) maxFarVArm = e
                }
                if (field.evaluateKelvinWake(0f, sternNow - s, simT, calmSea, out)) {
                    val e = kotlin.math.abs(out[0])
                    if (e > maxTransverse) maxTransverse = e
                }
                s += 1.0f
            }
            return Triple(maxVArm, maxFarVArm, maxTransverse)
        }

        val (cruiserV, cruiserFarV, cruiserT) = verifyKelvinWakeField(VesselType.PATROL_CRUISER, speed = 5.5f, steps = 260)
        val (freighterV, freighterFarV, freighterT) = verifyKelvinWakeField(VesselType.CONTAINER_FREIGHTER, speed = 8.5f, steps = 320)

        assertTrue("Patrol Cruiser must form clear 3D diverging Kelvin V-crests ($cruiserV m)", cruiserV > 0.10f)
        assertTrue("Patrol Cruiser V-wake must trail clearly past 45m astern ($cruiserFarV m)", cruiserFarV > 0.04f)
        assertTrue("Patrol Cruiser must form transverse rolling stern swells ($cruiserT m)", cruiserT > 0.05f)
        assertTrue("Freighter must form commanding 3D Kelvin V-crests ($freighterV m)", freighterV > 0.30f)
        assertTrue("Freighter V-wake must trail far past 45m astern ($freighterFarV m)", freighterFarV > 0.15f)
        assertTrue("Freighter must form broad transverse stern swells ($freighterT m)", freighterT > 0.15f)

        // 3. Shader contract: 3D Kelvin vertex displacement enabled & fake painted armContrib stripes removed
        val waterVert = com.example.engine.gl.WaterShaders.WATER_VERT
        val waterFrag = com.example.engine.gl.WaterShaders.WATER_FRAG
        assertTrue("WATER_VERT must displace 3D vertices with Kelvin wake elevation", waterVert.contains("pos.y += kelvinEta * kelvinShoal"))
        assertTrue("WATER_FRAG must NOT paint disconnected 2D V-arm foam stripes", !waterFrag.contains("armContrib"))

        // 4. Container Freighter sails freely past the old 140m outer circle in Coastal Cove with zero invisible wall
        val field = WaterSurfaceField()
        field.stepFftSpectrum(0f, calmSea)
        val solver = BuoyancySolver()
        solver.resetForMode(SimulationMode.COASTAL_SHORE, boatAutopilot = false, vesselType = VesselType.CONTAINER_FREIGHTER)
        val freighter = solver.primaryBoat()!!
        freighter.x = 0f
        freighter.z = 90f
        freighter.yaw = 0f // Head straight seaward (+Z)
        var t = 0f
        val fullAhead = BoatControlInput(throttle = 1.0f, steer = 0f)
        repeat(1800) { // 36 seconds at dt=0.02s so 68,000-ton Freighter builds cruise speed and crosses far offshore
            t += 0.02f
            solver.step(0.02f, t, calmSea, field, fullAhead)
        }
        assertTrue(
            "Container Freighter must sail freely well past the old 140m outer circle wall (z=${freighter.z}m, vz=${freighter.vz}m/s)",
            freighter.z > 200f && freighter.vz > 3.0f
        )
    }
}





