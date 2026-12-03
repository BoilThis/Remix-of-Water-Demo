package com.example.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Sailing
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Waves
import androidx.compose.material.icons.filled.WbSunny
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.BuildConfig
import com.example.R
import com.example.engine.model.CameraViewMode
import com.example.engine.model.PropKind
import com.example.engine.model.QualityTier
import com.example.engine.model.SimulationMode
import com.example.engine.model.SimulationParams
import com.example.engine.model.SimulationPreset
import com.example.engine.model.VesselType
import com.example.ui.theme.AbyssalSlate
import com.example.ui.theme.GlassHairlineBorder
import com.example.ui.theme.GlassPanelElevated
import com.example.ui.theme.IceWhite
import com.example.ui.theme.OceanicCyan
import com.example.ui.theme.SeaMist
import kotlin.math.roundToInt

/**
 * Maritime Instrument Glass HUD overlay floating cleanly over the full-screen 3D viewport.
 */
@Composable
fun ControlHud(
    state: SimulationUiState,
    onSelectMode: (SimulationMode) -> Unit,
    onSelectPreset: (SimulationPreset) -> Unit,
    onSelectVessel: (VesselType) -> Unit,
    onUpdateParams: ((SimulationParams) -> SimulationParams) -> Unit,
    onCycleQuality: () -> Unit,
    onSetQuality: (QualityTier) -> Unit,
    onEnableAutoQuality: () -> Unit,
    onCycleCameraViewMode: () -> Unit,
    onToggleTouchMode: () -> Unit,
    onSpawnProp: (PropKind) -> Unit,
    onClearProps: () -> Unit,
    onToggleBoat: () -> Unit,
    onToggleAnchor: () -> Unit,
    onToggleFollowBoat: () -> Unit,
    onBoatControl: (Float, Float) -> Unit,
    onSkyFlightControl: (Float, Float, Float, Boolean) -> Unit,
    onTogglePaddle: () -> Unit,
    onTogglePause: () -> Unit,
    onResetScene: () -> Unit,
    onToggleSheet: () -> Unit,
    onSelectTab: (ControlTab) -> Unit,
    modifier: Modifier = Modifier
) {
    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val isWideScreen = maxWidth >= 680.dp
        val isTank = state.params.mode == SimulationMode.PARTICLE_TANK
        val maxSheetHeight = (maxHeight - 104.dp).coerceAtLeast(210.dp)
        val maxSheetBodyHeight = (maxHeight * 0.42f).coerceIn(160.dp, 265.dp)
        var showReleaseNotes by rememberSaveable { mutableStateOf(false) }

        // 1. Top Mode Switcher & Live Telemetry Bar
        TopTelemetryBar(
            state = state,
            onSelectMode = onSelectMode,
            onCycleQuality = onCycleQuality,
            modifier = Modifier
                .align(Alignment.TopCenter)
                .statusBarsPadding()
                .padding(horizontal = 12.dp, vertical = 10.dp)
                .fillMaxWidth()
        )

        // 2. Floating Right Quick-Action Rail
        QuickActionRail(
            state = state,
            onToggleTouchMode = onToggleTouchMode,
            onCycleCameraViewMode = onCycleCameraViewMode,
            onDropProp = {
                val nextKind = if (state.telemetry.propCount % 2 == 0) PropKind.BUOY else PropKind.CRATE
                onSpawnProp(nextKind)
            },
            onToggleBoatOrPaddle = {
                if (isTank) onTogglePaddle() else onToggleBoat()
            },
            onTogglePause = onTogglePause,
            onResetScene = onResetScene,
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .padding(end = 12.dp, top = 48.dp, bottom = 88.dp)
        )

        // 2b. Floating Bottom-Left Controls (Sky Free-Flight Drone Stick OR Boat Helm Cluster)
        val isSkyFly = state.params.cameraViewMode == CameraViewMode.SKY_FLY
        AnimatedVisibility(
            visible = !isTank && !state.sheetExpanded && (isSkyFly || state.telemetry.hasBoat),
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.BottomStart)
                .navigationBarsPadding()
                .padding(start = 12.dp, bottom = if (isWideScreen) 18.dp else 114.dp)
        ) {
            if (isSkyFly) {
                SkyFlightCluster(
                    altitudeMeters = state.telemetry.cameraAltitudeMeters,
                    onSkyFlightControl = onSkyFlightControl
                )
            } else if (state.telemetry.hasBoat) {
                BoatHelmCluster(
                    activeVessel = state.params.vesselType,
                    anchored = state.params.boatAnchored || state.telemetry.boatAnchored,
                    followingBoat = state.params.cameraViewMode == CameraViewMode.BOAT_CHASE || state.params.followBoatCamera,
                    grounded = state.telemetry.boatGrounded,
                    planing = state.telemetry.boatPlaning,
                    airborne = state.telemetry.boatAirborne,
                    autopilot = state.params.boatAutopilot,
                    speedKnots = state.telemetry.boatSpeedKnots,
                    onSelectVessel = onSelectVessel,
                    onBoatControl = onBoatControl,
                    onToggleAnchor = onToggleAnchor,
                    onToggleFollowBoat = onToggleFollowBoat
                )
            }
        }

        // 3. Collapsible Glass Control Sheet (Bottom on phones, Right-docked panel on wide tablets)
        val sheetAlignment = if (isWideScreen) Alignment.BottomEnd else Alignment.BottomCenter
        Column(
            horizontalAlignment = if (isWideScreen) Alignment.End else Alignment.CenterHorizontally,
            modifier = Modifier
                .align(sheetAlignment)
                .navigationBarsPadding()
                .padding(horizontal = 12.dp, vertical = 10.dp)
                .then(if (isWideScreen) Modifier.widthIn(max = 390.dp) else Modifier.fillMaxWidth())
        ) {
            state.telemetry.shaderError?.let { err ->
                Surface(
                    color = MaterialTheme.colorScheme.error.copy(alpha = 0.88f),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .padding(bottom = 8.dp)
                        .testTag("shader_error_banner")
                ) {
                    Text(
                        text = err,
                        style = MaterialTheme.typography.labelSmall,
                        color = AbyssalSlate,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                    )
                }
            }

            AnimatedVisibility(
                visible = !state.sheetExpanded,
                enter = fadeIn(),
                exit = fadeOut()
            ) {
                GestureHintPill(
                    mode = state.params.mode,
                    touchMode = state.touchMode,
                    cameraViewMode = state.params.cameraViewMode,
                    modifier = Modifier.padding(bottom = 8.dp)
                )
            }

            CollapsibleControlSheet(
                state = state,
                maxSheetHeight = maxSheetHeight,
                maxBodyHeight = maxSheetBodyHeight,
                onToggleSheet = onToggleSheet,
                onSelectTab = onSelectTab,
                onSelectPreset = onSelectPreset,
                onSelectVessel = onSelectVessel,
                onUpdateParams = onUpdateParams,
                onSetQuality = onSetQuality,
                onEnableAutoQuality = onEnableAutoQuality,
                onSpawnProp = onSpawnProp,
                onClearProps = onClearProps,
                onToggleBoat = onToggleBoat,
                onToggleAnchor = onToggleAnchor,
                onToggleFollowBoat = onToggleFollowBoat,
                onResetScene = onResetScene,
                onOpenReleaseNotes = { showReleaseNotes = true }
            )
        }

        if (showReleaseNotes) {
            ReleaseNotesDialog(onDismiss = { showReleaseNotes = false })
        }
    }
}

@Composable
private fun CollapsibleControlSheet(
    state: SimulationUiState,
    maxSheetHeight: androidx.compose.ui.unit.Dp,
    maxBodyHeight: androidx.compose.ui.unit.Dp,
    onToggleSheet: () -> Unit,
    onSelectTab: (ControlTab) -> Unit,
    onSelectPreset: (SimulationPreset) -> Unit,
    onSelectVessel: (VesselType) -> Unit,
    onUpdateParams: ((SimulationParams) -> SimulationParams) -> Unit,
    onSetQuality: (QualityTier) -> Unit,
    onEnableAutoQuality: () -> Unit,
    onSpawnProp: (PropKind) -> Unit,
    onClearProps: () -> Unit,
    onToggleBoat: () -> Unit,
    onToggleAnchor: () -> Unit,
    onToggleFollowBoat: () -> Unit,
    onResetScene: () -> Unit,
    onOpenReleaseNotes: () -> Unit
) {
    val presetName = presetTitle(state.params.activePreset)

    Surface(
        color = GlassPanelElevated,
        shape = RoundedCornerShape(24.dp),
        border = BorderStroke(1.dp, GlassHairlineBorder),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = maxSheetHeight)
            .animateContentSize(
                animationSpec = spring(
                    dampingRatio = Spring.DampingRatioNoBouncy,
                    stiffness = Spring.StiffnessMediumLow
                )
            )
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            // Sheet Handle Header (Always visible, 48dp+ touch target)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("toggle_controls_sheet_button")
                    .clickable(onClick = onToggleSheet)
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.Tune,
                        contentDescription = stringResource(R.string.cd_toggle_sheet),
                        tint = OceanicCyan,
                        modifier = Modifier.size(20.dp)
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = presetName,
                                style = MaterialTheme.typography.titleMedium,
                                color = IceWhite,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false)
                            )
                            Surface(
                                color = OceanicCyan.copy(alpha = 0.14f),
                                shape = RoundedCornerShape(8.dp),
                                border = BorderStroke(1.dp, OceanicCyan.copy(alpha = 0.35f)),
                                modifier = Modifier.testTag("hud_version_badge")
                            ) {
                                Text(
                                    text = stringResource(
                                        R.string.release_notes_version_pill,
                                        BuildConfig.VERSION_NAME,
                                        BuildConfig.VERSION_CODE
                                    ),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = OceanicCyan,
                                    maxLines = 1,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                )
                            }
                        }
                        val subtitle = if (state.params.mode == SimulationMode.PARTICLE_TANK) {
                            "${state.telemetry.particleCount} PBF Particles • ${state.params.pbfSubsteps} substeps"
                        } else {
                            "Wind ${state.params.windSpeed.roundToInt()} m/s • Wave ${"%.1f".format(state.params.waveHeight)}m • ${state.telemetry.propCount} props"
                        }
                        Text(
                            text = subtitle,
                            style = MaterialTheme.typography.labelSmall,
                            color = SeaMist,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                Icon(
                    imageVector = if (state.sheetExpanded) Icons.Filled.ExpandMore else Icons.Filled.ExpandLess,
                    contentDescription = stringResource(R.string.cd_toggle_sheet),
                    tint = IceWhite,
                    modifier = Modifier.size(24.dp)
                )
            }

            if (state.sheetExpanded) {
                HorizontalDivider(color = GlassHairlineBorder)

                // Four concise tabs
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    SheetTabChip(
                        label = stringResource(R.string.tab_presets),
                        icon = Icons.Filled.Layers,
                        selected = state.activeTab == ControlTab.PRESETS,
                        testTag = "tab_presets_button",
                        modifier = Modifier.weight(1f),
                        onClick = { onSelectTab(ControlTab.PRESETS) }
                    )
                    SheetTabChip(
                        label = stringResource(R.string.tab_waves),
                        icon = Icons.Filled.Waves,
                        selected = state.activeTab == ControlTab.PHYSICS,
                        testTag = "tab_physics_button",
                        modifier = Modifier.weight(1f),
                        onClick = { onSelectTab(ControlTab.PHYSICS) }
                    )
                    SheetTabChip(
                        label = stringResource(R.string.tab_optics),
                        icon = Icons.Filled.WbSunny,
                        selected = state.activeTab == ControlTab.OPTICS,
                        testTag = "tab_optics_button",
                        modifier = Modifier.weight(1f),
                        onClick = { onSelectTab(ControlTab.OPTICS) }
                    )
                    SheetTabChip(
                        label = stringResource(R.string.tab_props),
                        icon = Icons.Filled.Sailing,
                        selected = state.activeTab == ControlTab.OBJECTS,
                        testTag = "tab_objects_button",
                        modifier = Modifier.weight(1f),
                        onClick = { onSelectTab(ControlTab.OBJECTS) }
                    )
                }

                var opticsSection by rememberSaveable { mutableStateOf(OpticsSubSection.SKY) }
                if (state.activeTab == ControlTab.OPTICS) {
                    OpticsSubTabBar(
                        activeSection = opticsSection,
                        onSelectSection = { opticsSection = it },
                        modifier = Modifier.padding(start = 14.dp, end = 14.dp, bottom = 8.dp)
                    )
                }

                // Scrollable Tab Body (capped adaptively so live 3D water & top bar remain unobstructed)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .heightIn(max = maxBodyHeight)
                        .verticalScroll(rememberScrollState())
                        .padding(start = 14.dp, end = 14.dp, bottom = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    when (state.activeTab) {
                        ControlTab.PRESETS -> PresetsTabContent(
                            activePreset = state.params.activePreset,
                            onSelectPreset = onSelectPreset,
                            onOpenReleaseNotes = onOpenReleaseNotes
                        )
                        ControlTab.PHYSICS -> PhysicsTabContent(
                            params = state.params,
                            onUpdateParams = onUpdateParams,
                            onSetQuality = onSetQuality,
                            onEnableAutoQuality = onEnableAutoQuality
                        )
                        ControlTab.OPTICS -> OpticsTabContent(
                            params = state.params,
                            activeSection = opticsSection,
                            onUpdateParams = onUpdateParams
                        )
                        ControlTab.OBJECTS -> ObjectsTabContent(
                            params = state.params,
                            onSelectVessel = onSelectVessel,
                            onUpdateParams = onUpdateParams,
                            onSpawnProp = onSpawnProp,
                            onClearProps = onClearProps,
                            onToggleBoat = onToggleBoat,
                            onToggleAnchor = onToggleAnchor,
                            onToggleFollowBoat = onToggleFollowBoat,
                            onResetScene = onResetScene
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SheetTabChip(
    label: String,
    icon: ImageVector,
    selected: Boolean,
    testTag: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val bg = if (selected) OceanicCyan.copy(alpha = 0.22f) else Color.Transparent
    val border = if (selected) OceanicCyan else Color.Transparent
    val tint = if (selected) OceanicCyan else SeaMist

    Column(
        modifier = modifier
            .testTag(testTag)
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(bg)
            .border(1.dp, border, RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 6.dp, horizontal = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Icon(imageVector = icon, contentDescription = label, tint = tint, modifier = Modifier.size(17.dp))
        Spacer(modifier = Modifier.height(2.dp))
        Text(text = label, style = MaterialTheme.typography.bodySmall, color = tint, maxLines = 1)
    }
}
