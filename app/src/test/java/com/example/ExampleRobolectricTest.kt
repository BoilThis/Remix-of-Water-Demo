package com.example

import android.content.Context
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.example.engine.gl.OrbitCamera
import com.example.engine.model.CameraViewMode
import com.example.engine.model.CloudType
import com.example.engine.model.JerlovType
import com.example.engine.model.PropKind
import com.example.engine.model.SimulationMode
import com.example.engine.model.SimulationParams
import com.example.engine.model.SimulationPreset
import com.example.engine.model.VesselType
import com.example.engine.model.WaterColorMode
import com.example.engine.physics.BoatHullProfile
import com.example.engine.physics.BuoyantBody
import com.example.engine.physics.WaterSurfaceField
import com.example.ui.ControlHud
import com.example.ui.SimulationViewModel
import com.example.ui.theme.TideForgeTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ExampleRobolectricTest {

  @get:Rule
  val composeTestRule = createComposeRule()

  @Test
  fun `read string from context`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val appName = context.getString(R.string.app_name)
    assertEquals("TideForge Water Lab", appName)
  }

  @Test
  fun `viewModel cycles Orbit to Captain Helm to Sky Fly to Split to Dive`() {
    val vm = SimulationViewModel()
    assertEquals(CameraViewMode.ORBIT, vm.uiState.value.params.cameraViewMode)

    vm.cycleCameraViewMode()
    assertEquals(CameraViewMode.CAPTAIN_FPV, vm.uiState.value.params.cameraViewMode)

    vm.cycleCameraViewMode()
    assertEquals(CameraViewMode.SKY_FLY, vm.uiState.value.params.cameraViewMode)

    vm.cycleCameraViewMode()
    assertEquals(CameraViewMode.WATERLINE_SPLIT, vm.uiState.value.params.cameraViewMode)

    vm.cycleCameraViewMode()
    assertEquals(CameraViewMode.UNDERWATER, vm.uiState.value.params.cameraViewMode)

    vm.cycleCameraViewMode()
    assertEquals(CameraViewMode.ORBIT, vm.uiState.value.params.cameraViewMode)
  }

  @Test
  fun `orbitCamera captainFpv locks eye to helm adjusts nearPlane clamps look and autoRecenters`() {
    val camera = OrbitCamera()
    camera.setViewport(1080, 1920)
    val surface = WaterSurfaceField()
    val params = SimulationParams.forPreset(SimulationPreset.TROPICAL_COVE)
    surface.stepFftSpectrum(0f, params)

    assertEquals(OrbitCamera.DEFAULT_NEAR_PLANE, camera.nearPlane, 1e-5f)
    camera.applyViewMode(CameraViewMode.CAPTAIN_FPV, SimulationMode.COASTAL_SHORE)
    assertEquals(OrbitCamera.FPV_NEAR_PLANE, camera.nearPlane, 1e-5f)

    // Verify camera eye matches captainHelm world transform for every vessel class
    val expectedEye = FloatArray(3)
    for (vessel in VesselType.entries) {
      val spec = BoatHullProfile.specFor(vessel)
      val boat = BuoyantBody(
        id = 1,
        kind = PropKind.BOAT,
        x = 6.5f,
        y = 0.2f,
        z = -3.0f,
        yaw = 0.42f,
        pitch = 0.05f,
        roll = -0.04f,
        radius = spec.radius,
        halfLength = spec.halfLength,
        halfWidth = spec.halfWidth,
        buoyancyOffset = spec.baseBuoyancyOffset,
        mass = spec.baseMass,
        vesselType = vessel
      )
      camera.update(0.016f, 0f, params, surface, boat)
      BoatHullProfile.localToWorld(
        spec.captainHelm.eyeLocalX,
        spec.captainHelm.eyeLocalY,
        spec.captainHelm.eyeLocalZ,
        boat.x, boat.y, boat.z,
        sin(boat.yaw), cos(boat.yaw),
        sin(boat.pitch), cos(boat.pitch),
        sin(boat.roll), cos(boat.roll),
        expectedEye
      )
      assertEquals("${vessel.name} FPV eye X", expectedEye[0], camera.camPos[0], 1e-4f)
      assertEquals("${vessel.name} FPV eye Y", expectedEye[1], camera.camPos[1], 1e-4f)
      assertEquals("${vessel.name} FPV eye Z", expectedEye[2], camera.camPos[2], 1e-4f)
    }

    // Head-look clamping & pinch zoom no-op in FPV
    val prevDist = camera.distance
    camera.zoomBy(1.4f, SimulationMode.COASTAL_SHORE)
    assertEquals(prevDist, camera.distance, 1e-5f)

    camera.orbitBy(5.0f, 5.0f, SimulationMode.COASTAL_SHORE)
    assertEquals(115f, camera.fpvLookYawDeg, 1e-3f)
    assertEquals(45f, camera.fpvLookPitchDeg, 1e-3f)

    // After hold timer expires, head look gently recenters forward
    val freighterSpec = BoatHullProfile.specFor(VesselType.CONTAINER_FREIGHTER)
    val freighter = BuoyantBody(
      id = 2,
      kind = PropKind.BOAT,
      x = 0f,
      y = 0.2f,
      z = 0f,
      radius = freighterSpec.radius,
      halfLength = freighterSpec.halfLength,
      halfWidth = freighterSpec.halfWidth,
      buoyancyOffset = freighterSpec.baseBuoyancyOffset,
      mass = freighterSpec.baseMass,
      vesselType = VesselType.CONTAINER_FREIGHTER
    )
    repeat(120) {
      camera.update(0.02f, it * 0.02f, params, surface, freighter)
    }
    assertTrue("FPV yaw should gently recenter near 0 deg, was ${camera.fpvLookYawDeg}", abs(camera.fpvLookYawDeg) < 2.0f)
    val expectedPitch = BoatHullProfile.specFor(VesselType.CONTAINER_FREIGHTER).captainHelm.defaultLookPitchDeg
    assertTrue("FPV pitch should gently recenter toward $expectedPitch, was ${camera.fpvLookPitchDeg}", abs(camera.fpvLookPitchDeg - expectedPitch) < 1.5f)

    // Leaving CAPTAIN_FPV restores DEFAULT_NEAR_PLANE
    camera.applyViewMode(CameraViewMode.ORBIT, SimulationMode.COASTAL_SHORE)
    assertEquals(OrbitCamera.DEFAULT_NEAR_PLANE, camera.nearPlane, 1e-5f)
  }

  @Test
  fun `orbitCamera skyFly flies 6DOF respects boost floor clearance ceiling and farPlane`() {
    val camera = OrbitCamera()
    camera.setViewport(1080, 1920)
    val surface = WaterSurfaceField()
    val params = SimulationParams.forPreset(SimulationPreset.TROPICAL_COVE)
    surface.stepFftSpectrum(0f, params)

    camera.update(0.016f, 0f, params, surface)
    assertEquals(OrbitCamera.FAR_PLANE, camera.farPlane, 1e-3f)

    // Switch into Sky Free-Flight mode
    camera.applyViewMode(CameraViewMode.SKY_FLY, SimulationMode.COASTAL_SHORE)
    camera.update(0.016f, 0.016f, params, surface)
    assertEquals(OrbitCamera.SKY_FAR_PLANE, camera.farPlane, 1e-3f)
    assertTrue("Sky Fly should start well above water (${camera.camPos[1]}m)", camera.camPos[1] >= 12f)

    // 360-degree free-look rotates yaw & pitch smoothly
    val yaw0 = camera.skyYawDeg
    camera.orbitBy(0.25f, -0.15f, SimulationMode.COASTAL_SHORE)
    repeat(30) { camera.update(0.016f, it * 0.016f, params, surface) }
    assertTrue("Drag should rotate Sky Fly yaw", abs(camera.skyYawDeg - yaw0) > 10f)

    // Cruise vs Fast boost speed comparison
    val startX = camera.camPos[0]
    val startZ = camera.camPos[2]
    camera.setSkyFlightInput(forward = 1f, strafe = 0f, vertical = 0f, boost = false)
    repeat(45) { camera.update(0.02f, it * 0.02f, params, surface) }
    val cruiseDist = kotlin.math.hypot(camera.camPos[0] - startX, camera.camPos[2] - startZ)

    val boostStartX = camera.camPos[0]
    val boostStartZ = camera.camPos[2]
    camera.setSkyFlightInput(forward = 1f, strafe = 0f, vertical = 0f, boost = true)
    repeat(45) { camera.update(0.02f, it * 0.02f, params, surface) }
    val boostDist = kotlin.math.hypot(camera.camPos[0] - boostStartX, camera.camPos[2] - boostStartZ)
    assertTrue("Fast boost ($boostDist m) must fly significantly faster than Cruise ($cruiseDist m)", boostDist > cruiseDist * 1.55f)

    // Ascend continuously -> clamps at SKY_MAX_ALTITUDE (160m)
    camera.setSkyFlightInput(forward = 0f, strafe = 0f, vertical = 1f, boost = true)
    repeat(300) { camera.update(0.03f, it * 0.03f, params, surface) }
    assertTrue("Altitude must clamp at <= SKY_MAX_ALTITUDE (${camera.camPos[1]}m)", camera.camPos[1] <= OrbitCamera.SKY_MAX_ALTITUDE + 0.05f)
    assertTrue("Altitude telemetry should match camera Y (${camera.cameraAltitudeMeters}m)", camera.cameraAltitudeMeters >= 150f)

    // Descend continuously over island/water -> clamps safely above terrain & waves
    camera.setSkyFlightInput(forward = 0f, strafe = 0f, vertical = -1f, boost = true)
    repeat(320) { camera.update(0.03f, it * 0.03f, params, surface) }
    val bedY = surface.getSeabedHeight(camera.camPos[0], camera.camPos[2], SimulationMode.COASTAL_SHORE)
    val minSafeY = maxOf(bedY + OrbitCamera.SKY_MIN_TERRAIN_CLEARANCE, camera.localWaterY + OrbitCamera.SKY_MIN_WATER_CLEARANCE)
    assertTrue("Sky Fly must clamp cleanly above terrain & water (camY=${camera.camPos[1]}, minSafeY=$minSafeY)", camera.camPos[1] >= minSafeY - 0.1f)

    // Leaving SKY_FLY restores standard FAR_PLANE
    camera.setSkyFlightInput(0f, 0f, 0f, false)
    camera.applyViewMode(CameraViewMode.ORBIT, SimulationMode.COASTAL_SHORE)
    camera.update(0.016f, 0f, params, surface)
    assertEquals(OrbitCamera.FAR_PLANE, camera.farPlane, 1e-3f)
  }

  @Test
  fun `viewModel selectMode preserves lighting optics and rain while selectPreset applies preset look`() {
    val vm = SimulationViewModel()
    vm.updateParams {
      it.copy(
        sunElevationDeg = 6.5f,
        sunAzimuthDeg = 242f,
        cloudCoverage = 0.77f,
        cloudType = CloudType.CUMULUS,
        atmosphereHaze = 0.71f,
        waterClarity = 0.55f,
        colorMode = WaterColorMode.JERLOV,
        jerlov = JerlovType.III,
        ssrEnabled = false,
        rainEnabled = true,
        rainIntensity = 0.9f
      )
    }

    vm.selectMode(SimulationMode.OPEN_OCEAN)
    val ocean = vm.uiState.value.params
    assertEquals(SimulationMode.OPEN_OCEAN, ocean.mode)
    assertEquals(6.5f, ocean.sunElevationDeg, 1e-4f)
    assertEquals(242f, ocean.sunAzimuthDeg, 1e-4f)
    assertEquals(0.77f, ocean.cloudCoverage, 1e-4f)
    assertEquals(CloudType.CUMULUS, ocean.cloudType)
    assertEquals(0.71f, ocean.atmosphereHaze, 1e-4f)
    assertEquals(0.55f, ocean.waterClarity, 1e-4f)
    assertEquals(WaterColorMode.JERLOV, ocean.colorMode)
    assertEquals(JerlovType.III, ocean.jerlov)
    assertFalse(ocean.ssrEnabled)
    assertTrue(ocean.rainEnabled)

    vm.selectMode(SimulationMode.PARTICLE_TANK)
    assertEquals(SimulationMode.PARTICLE_TANK, vm.uiState.value.params.mode)
    vm.selectMode(SimulationMode.COASTAL_SHORE)
    val returnedCoast = vm.uiState.value.params
    assertEquals(SimulationMode.COASTAL_SHORE, returnedCoast.mode)
    assertEquals(6.5f, returnedCoast.sunElevationDeg, 1e-4f)
    assertTrue(returnedCoast.rainEnabled)

    // Selecting an explicit preset card overrides with that preset's curated atmosphere
    vm.selectPreset(SimulationPreset.ATLANTIC_STORM)
    val storm = vm.uiState.value.params
    assertEquals(SimulationPreset.ATLANTIC_STORM, storm.activePreset)
    assertEquals(14f, storm.sunElevationDeg, 1e-4f)
    assertEquals(CloudType.AUTO, storm.cloudType)
    assertTrue(storm.ssrEnabled)
  }

  @Test
  fun `controlHud declutters right rail segments optics subtabs and removes duplicate tank paddle`() {
    val vm = SimulationViewModel()
    composeTestRule.setContent {
      val state by vm.uiState.collectAsState()
      TideForgeTheme {
        ControlHud(
          state = state,
          onSelectMode = vm::selectMode,
          onSelectPreset = vm::selectPreset,
          onSelectVessel = vm::selectVessel,
          onUpdateParams = vm::updateParams,
          onCycleQuality = vm::cycleQualityTier,
          onSetQuality = vm::setQualityTier,
          onEnableAutoQuality = vm::enableAutoQuality,
          onCycleCameraViewMode = vm::cycleCameraViewMode,
          onToggleTouchMode = vm::toggleTouchMode,
          onSpawnProp = vm::spawnProp,
          onClearProps = vm::clearProps,
          onToggleBoat = vm::toggleBoatAutopilot,
          onToggleAnchor = vm::toggleBoatAnchor,
          onToggleFollowBoat = vm::toggleFollowBoatCamera,
          onBoatControl = vm::onBoatControl,
          onSkyFlightControl = vm::onSkyFlightControl,
          onTogglePaddle = vm::togglePaddle,
          onTogglePause = vm::togglePause,
          onResetScene = vm::resetScene,
          onToggleSheet = vm::toggleSheet,
          onSelectTab = vm::selectTab
        )
      }
    }

    composeTestRule.waitForIdle()
    // Streamlined 6-button quick rail omits removed rain and follow-boat rail icons
    assertTrue(composeTestRule.onAllNodesWithTag("quick_rain_button").fetchSemanticsNodes().isEmpty())
    assertTrue(composeTestRule.onAllNodesWithTag("quick_follow_boat_button").fetchSemanticsNodes().isEmpty())
    composeTestRule.onNodeWithTag("quick_pause_button").assertIsDisplayed()
    composeTestRule.onNodeWithTag("hud_version_badge", useUnmergedTree = true)
      .assertIsDisplayed()
      .assertTextContains("v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")

    // Expand sheet, verify What's New release notes dialog opens and closes cleanly
    composeTestRule.onNodeWithTag("toggle_controls_sheet_button").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("release_notes_button").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("release_notes_dialog").assertIsDisplayed()
    composeTestRule.onNodeWithTag("release_notes_done_button").performClick()
    composeTestRule.waitForIdle()
    assertTrue(composeTestRule.onAllNodesWithTag("release_notes_dialog").fetchSemanticsNodes().isEmpty())

    // Switch through the 3 Optics sub-tabs
    composeTestRule.onNodeWithTag("tab_optics_button").performClick()
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("tod_dawn_button").assertIsDisplayed()
    composeTestRule.onNodeWithTag("optics_subtab_clouds").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("slider_cloud_coverage").performScrollTo().assertIsDisplayed()
    composeTestRule.onNodeWithTag("optics_subtab_water").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("slider_fresnel").performScrollTo().assertIsDisplayed()

    // Switch to Particle Tank and confirm duplicate objects_switch_paddle is removed
    composeTestRule.onNodeWithTag("mode_tank_button").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("tab_objects_button").performClick()
    composeTestRule.waitForIdle()
    assertTrue(composeTestRule.onAllNodesWithTag("objects_switch_paddle").fetchSemanticsNodes().isEmpty())
  }
}
