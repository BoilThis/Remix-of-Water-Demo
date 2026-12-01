package com.example

import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.ui.ControlHud
import com.example.ui.SimulationViewModel
import com.example.ui.WaterViewport
import com.example.ui.theme.TideForgeTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT)
        )
        setContent {
            TideForgeTheme {
                TideForgeScreen()
            }
        }
    }
}

@Composable
fun TideForgeScreen(
    viewModel: SimulationViewModel = viewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    Box(modifier = Modifier.fillMaxSize()) {
        WaterViewport(
            renderer = viewModel.renderer,
            touchMode = state.touchMode,
            cameraViewMode = state.params.cameraViewMode,
            onOrbit = viewModel::onOrbit,
            onZoom = viewModel::onZoom,
            onStir = viewModel::onStir,
            onResetCamera = viewModel::resetCamera
        )

        ControlHud(
            state = state,
            onSelectMode = viewModel::selectMode,
            onSelectPreset = viewModel::selectPreset,
            onSelectVessel = viewModel::selectVessel,
            onUpdateParams = viewModel::updateParams,
            onCycleQuality = viewModel::cycleQualityTier,
            onSetQuality = viewModel::setQualityTier,
            onEnableAutoQuality = viewModel::enableAutoQuality,
            onCycleCameraViewMode = viewModel::cycleCameraViewMode,
            onToggleTouchMode = viewModel::toggleTouchMode,
            onSpawnProp = viewModel::spawnProp,
            onClearProps = viewModel::clearProps,
            onToggleBoat = viewModel::toggleBoatAutopilot,
            onToggleAnchor = viewModel::toggleBoatAnchor,
            onToggleFollowBoat = viewModel::toggleFollowBoatCamera,
            onBoatControl = viewModel::onBoatControl,
            onSkyFlightControl = viewModel::onSkyFlightControl,
            onTogglePaddle = viewModel::togglePaddle,
            onToggleRain = viewModel::toggleRain,
            onTogglePause = viewModel::togglePause,
            onResetScene = viewModel::resetScene,
            onToggleSheet = viewModel::toggleSheet,
            onSelectTab = viewModel::selectTab
        )
    }
}
