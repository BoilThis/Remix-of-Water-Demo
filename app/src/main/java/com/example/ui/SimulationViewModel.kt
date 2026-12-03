package com.example.ui

import androidx.lifecycle.ViewModel
import com.example.engine.gl.EngineCommand
import com.example.engine.gl.WaterEngineRenderer
import com.example.engine.model.CameraViewMode
import com.example.engine.model.EngineTelemetry
import com.example.engine.model.PropKind
import com.example.engine.model.QualityTier
import com.example.engine.model.SimulationMode
import com.example.engine.model.SimulationParams
import com.example.engine.model.SimulationPreset
import com.example.engine.model.TouchMode
import com.example.engine.model.VesselType
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlin.math.abs

enum class ControlTab {
    PRESETS,
    PHYSICS,
    OPTICS,
    OBJECTS
}

data class SimulationUiState(
    val params: SimulationParams = SimulationParams.forPreset(SimulationPreset.TROPICAL_COVE),
    val touchMode: TouchMode = TouchMode.ORBIT_CAMERA,
    val telemetry: EngineTelemetry = EngineTelemetry(),
    val sheetExpanded: Boolean = false,
    val activeTab: ControlTab = ControlTab.PRESETS
)

class SimulationViewModel : ViewModel() {

    private val _uiState = MutableStateFlow(SimulationUiState())
    val uiState: StateFlow<SimulationUiState> = _uiState.asStateFlow()

    val renderer: WaterEngineRenderer = WaterEngineRenderer(
        onTelemetry = { t ->
            _uiState.update { it.copy(telemetry = t) }
        }
    )

    init {
        renderer.updateParams(_uiState.value.params)
    }

    fun selectMode(mode: SimulationMode) {
        val cur = _uiState.value.params
        if (cur.mode == mode) return
        val targetPreset = when (mode) {
            SimulationMode.COASTAL_SHORE -> SimulationPreset.TROPICAL_COVE
            SimulationMode.OPEN_OCEAN -> SimulationPreset.OPEN_OCEAN
            SimulationMode.PARTICLE_TANK -> SimulationPreset.DAM_BREAK
        }
        renderer.setBoatControl(0f, 0f)
        renderer.setSkyFlightControl(0f, 0f, 0f, false)
        val baseParams = SimulationParams.forPreset(
            preset = targetPreset,
            currentQuality = cur.qualityTier,
            autoQuality = cur.autoQualityEnabled,
            vesselType = cur.vesselType
        )
        // Preserve user atmosphere, lighting, cloud, water optics, and weather tuning across mode switches
        val nextParams = baseParams.copy(
            sunElevationDeg = cur.sunElevationDeg,
            sunAzimuthDeg = cur.sunAzimuthDeg,
            cloudCoverage = cur.cloudCoverage,
            cloudType = cur.cloudType,
            cloudAltitude = cur.cloudAltitude,
            atmosphereHaze = cur.atmosphereHaze,
            cloudShadowsEnabled = cur.cloudShadowsEnabled,
            fresnelStrength = cur.fresnelStrength,
            foamThreshold = cur.foamThreshold,
            foamDecayTime = cur.foamDecayTime,
            surfaceDetail = cur.surfaceDetail,
            subsurfaceIntensity = cur.subsurfaceIntensity,
            causticIntensity = cur.causticIntensity,
            waterClarity = cur.waterClarity,
            godRaysIntensity = cur.godRaysIntensity,
            colorMode = cur.colorMode,
            jerlov = cur.jerlov,
            ssrEnabled = cur.ssrEnabled,
            rainEnabled = cur.rainEnabled,
            rainIntensity = cur.rainIntensity,
            sprayEnabled = cur.sprayEnabled
        )
        applyParams(nextParams)
    }

    fun selectPreset(preset: SimulationPreset) {
        val cur = _uiState.value.params
        renderer.setBoatControl(0f, 0f)
        renderer.setSkyFlightControl(0f, 0f, 0f, false)
        val nextParams = SimulationParams.forPreset(
            preset = preset,
            currentQuality = cur.qualityTier,
            autoQuality = cur.autoQualityEnabled,
            vesselType = cur.vesselType
        )
        applyParams(nextParams)
        renderer.enqueue(EngineCommand.ResetScene)
    }

    fun selectVessel(vessel: VesselType) {
        if (_uiState.value.params.vesselType == vessel) return
        updateParams { it.copy(vesselType = vessel) }
    }

    fun updateParams(transform: (SimulationParams) -> SimulationParams) {
        val updated = transform(_uiState.value.params)
        applyParams(updated)
    }

    /** Cycles AUTO -> HIGH -> MED -> LOW -> AUTO directly from the telemetry pill. */
    fun cycleQualityTier() {
        val cur = _uiState.value.params
        when {
            cur.autoQualityEnabled -> updateParams { it.copy(autoQualityEnabled = false, qualityTier = QualityTier.HIGH) }
            cur.qualityTier == QualityTier.HIGH -> updateParams { it.copy(autoQualityEnabled = false, qualityTier = QualityTier.MEDIUM) }
            cur.qualityTier == QualityTier.MEDIUM -> updateParams { it.copy(autoQualityEnabled = false, qualityTier = QualityTier.LOW) }
            else -> updateParams { it.copy(autoQualityEnabled = true, qualityTier = QualityTier.HIGH) }
        }
    }

    fun setQualityTier(tier: QualityTier) {
        updateParams { it.copy(autoQualityEnabled = false, qualityTier = tier) }
    }

    fun enableAutoQuality() {
        updateParams { it.copy(autoQualityEnabled = true) }
    }

    /** Cycles Orbit -> Boat Chase -> Captain Helm -> Sky Free-Flight -> Waterline Split -> Underwater Dive camera views smoothly. */
    fun cycleCameraViewMode() {
        val cur = _uiState.value.params
        if (cur.mode == SimulationMode.PARTICLE_TANK) return
        val next = when (cur.cameraViewMode) {
            CameraViewMode.ORBIT -> CameraViewMode.BOAT_CHASE
            CameraViewMode.BOAT_CHASE -> CameraViewMode.CAPTAIN_FPV
            CameraViewMode.CAPTAIN_FPV -> CameraViewMode.SKY_FLY
            CameraViewMode.SKY_FLY -> CameraViewMode.WATERLINE_SPLIT
            CameraViewMode.WATERLINE_SPLIT -> CameraViewMode.UNDERWATER
            CameraViewMode.UNDERWATER -> CameraViewMode.ORBIT
        }
        if (cur.cameraViewMode == CameraViewMode.SKY_FLY && next != CameraViewMode.SKY_FLY) {
            renderer.setSkyFlightControl(0f, 0f, 0f, false)
        }
        updateParams {
            it.copy(
                cameraViewMode = next,
                followBoatCamera = next == CameraViewMode.BOAT_CHASE
            )
        }
        renderer.enqueue(EngineCommand.SetCameraViewMode(next))
    }

    fun toggleTouchMode() {
        _uiState.update {
            val next = if (it.touchMode == TouchMode.ORBIT_CAMERA) TouchMode.STIR_WATER else TouchMode.ORBIT_CAMERA
            it.copy(touchMode = next)
        }
    }

    fun togglePause() {
        updateParams { it.copy(paused = !it.paused) }
    }

    fun toggleRain() {
        updateParams { it.copy(rainEnabled = !it.rainEnabled) }
    }

    fun toggleBoatAutopilot() {
        val enabling = !_uiState.value.params.boatAutopilot
        if (enabling) {
            renderer.setBoatControl(0f, 0f)
        }
        updateParams {
            it.copy(
                boatAutopilot = enabling,
                boatAnchored = if (enabling) false else it.boatAnchored
            )
        }
    }

    fun toggleBoatAnchor() {
        val dropping = !_uiState.value.params.boatAnchored
        if (dropping) {
            renderer.setBoatControl(0f, 0f)
        }
        updateParams {
            it.copy(
                boatAnchored = dropping,
                boatAutopilot = if (dropping) false else it.boatAutopilot
            )
        }
    }

    fun toggleFollowBoatCamera() {
        val cur = _uiState.value.params
        if (cur.mode == SimulationMode.PARTICLE_TANK) return
        val currentlyFollowing = cur.cameraViewMode == CameraViewMode.BOAT_CHASE || cur.followBoatCamera
        val nextMode = if (currentlyFollowing) CameraViewMode.ORBIT else CameraViewMode.BOAT_CHASE
        if (cur.cameraViewMode == CameraViewMode.SKY_FLY) {
            renderer.setSkyFlightControl(0f, 0f, 0f, false)
        }
        updateParams {
            it.copy(
                cameraViewMode = nextMode,
                followBoatCamera = !currentlyFollowing
            )
        }
        renderer.enqueue(EngineCommand.SetCameraViewMode(nextMode, preserveFromChase = currentlyFollowing))
    }

    /**
     * Streams lock-free manual boat throttle (-1..+1) and steer (-1..+1) directly to the GL renderer.
     * Automatically disengages autopilot on first manual helm input so steering responds immediately.
     */
    fun onBoatControl(throttle: Float, steer: Float) {
        renderer.setBoatControl(throttle, steer)
        if ((abs(throttle) > 0.05f || abs(steer) > 0.05f) && _uiState.value.params.boatAutopilot) {
            updateParams { it.copy(boatAutopilot = false) }
        }
    }

    /** Streams lock-free 6-DOF Sky Free-Flight stick/altitude/boost input to the GL renderer. */
    fun onSkyFlightControl(forward: Float, strafe: Float, vertical: Float, boost: Boolean) {
        renderer.setSkyFlightControl(forward, strafe, vertical, boost)
    }

    fun togglePaddle() {
        updateParams { it.copy(paddleEnabled = !it.paddleEnabled) }
    }

    fun toggleSheet() {
        _uiState.update { it.copy(sheetExpanded = !it.sheetExpanded) }
    }

    fun setSheetExpanded(expanded: Boolean) {
        _uiState.update { it.copy(sheetExpanded = expanded) }
    }

    fun selectTab(tab: ControlTab) {
        _uiState.update { it.copy(activeTab = tab, sheetExpanded = true) }
    }

    fun spawnProp(kind: PropKind) {
        renderer.enqueue(EngineCommand.SpawnProp(kind))
    }

    fun clearProps() {
        renderer.enqueue(EngineCommand.ClearProps)
    }

    fun resetScene() {
        renderer.setBoatControl(0f, 0f)
        renderer.setSkyFlightControl(0f, 0f, 0f, false)
        if (_uiState.value.params.boatAnchored) {
            updateParams { it.copy(boatAnchored = false) }
        }
        renderer.enqueue(EngineCommand.ResetScene)
    }

    fun resetCamera() {
        renderer.setSkyFlightControl(0f, 0f, 0f, false)
        updateParams { it.copy(cameraViewMode = CameraViewMode.ORBIT, followBoatCamera = false) }
        renderer.enqueue(EngineCommand.ResetCamera)
    }

    fun onOrbit(dxNorm: Float, dyNorm: Float) {
        renderer.enqueue(EngineCommand.Orbit(dxNorm, dyNorm))
    }

    fun onZoom(scale: Float) {
        renderer.enqueue(EngineCommand.Zoom(scale))
    }

    fun onStir(normX: Float, normY: Float, dxNorm: Float, dyNorm: Float) {
        renderer.enqueue(EngineCommand.Stir(normX, normY, dxNorm, dyNorm))
    }

    private fun applyParams(params: SimulationParams) {
        _uiState.update { it.copy(params = params) }
        renderer.updateParams(params)
    }
}
