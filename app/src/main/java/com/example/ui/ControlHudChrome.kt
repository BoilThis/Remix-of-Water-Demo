package com.example.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AddBox
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.DirectionsBoat
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.Flight
import androidx.compose.material.icons.filled.Grain
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Pool
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Science
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material.icons.filled.Water
import androidx.compose.material.icons.filled.Waves
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.engine.model.CameraViewMode
import com.example.engine.model.SimulationMode
import com.example.engine.model.SimulationPreset
import com.example.engine.model.TouchMode
import com.example.ui.theme.AbyssalSlate
import com.example.ui.theme.BuoySafetyAmber
import com.example.ui.theme.GlassHairlineBorder
import com.example.ui.theme.GlassPanelSurface
import com.example.ui.theme.IceWhite
import com.example.ui.theme.OceanicCyan
import com.example.ui.theme.SeaMist
import com.example.ui.theme.ShallowReefTeal

@Composable
internal fun TopTelemetryBar(
    state: SimulationUiState,
    onSelectMode: (SimulationMode) -> Unit,
    onCycleQuality: () -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        // Segmented Mode Pill
        Surface(
            color = GlassPanelSurface,
            shape = RoundedCornerShape(24.dp),
            border = BorderStroke(1.dp, GlassHairlineBorder)
        ) {
            Row(
                modifier = Modifier.padding(4.dp),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                ModeChip(
                    label = stringResource(R.string.mode_coastal),
                    icon = Icons.Filled.Water,
                    selected = state.params.mode == SimulationMode.COASTAL_SHORE,
                    testTag = "mode_coastal_button",
                    onClick = { onSelectMode(SimulationMode.COASTAL_SHORE) }
                )
                ModeChip(
                    label = stringResource(R.string.mode_ocean),
                    icon = Icons.Filled.Waves,
                    selected = state.params.mode == SimulationMode.OPEN_OCEAN,
                    testTag = "mode_ocean_button",
                    onClick = { onSelectMode(SimulationMode.OPEN_OCEAN) }
                )
                ModeChip(
                    label = stringResource(R.string.mode_particle_tank),
                    icon = Icons.Filled.Science,
                    selected = state.params.mode == SimulationMode.PARTICLE_TANK,
                    testTag = "mode_tank_button",
                    onClick = { onSelectMode(SimulationMode.PARTICLE_TANK) }
                )
            }
        }

        Spacer(modifier = Modifier.width(8.dp))

        // Compact FPS + Quality Tier Telemetry Badge
        Surface(
            color = GlassPanelSurface,
            shape = RoundedCornerShape(20.dp),
            border = BorderStroke(1.dp, GlassHairlineBorder),
            modifier = Modifier
                .testTag("quality_telemetry_pill")
                .clip(RoundedCornerShape(20.dp))
                .clickable(onClick = onCycleQuality)
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                val fpsColor = when {
                    state.telemetry.fps >= 45 -> ShallowReefTeal
                    state.telemetry.fps >= 28 -> BuoySafetyAmber
                    else -> MaterialTheme.colorScheme.error
                }
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(fpsColor)
                )
                Text(
                    text = "${state.telemetry.fps} FPS",
                    style = MaterialTheme.typography.labelMedium,
                    color = IceWhite
                )
                val tierLabel = if (state.params.autoQualityEnabled) {
                    "AUTO·${state.telemetry.qualityTier.label}"
                } else {
                    state.params.qualityTier.label
                }
                Text(
                    text = tierLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = OceanicCyan
                )
            }
        }
    }
}

@Composable
private fun ModeChip(
    label: String,
    icon: ImageVector,
    selected: Boolean,
    testTag: String,
    onClick: () -> Unit
) {
    val bgColor = if (selected) OceanicCyan else Color.Transparent
    val contentColor = if (selected) AbyssalSlate else SeaMist
    Row(
        modifier = Modifier
            .testTag(testTag)
            .heightIn(min = 40.dp)
            .clip(RoundedCornerShape(20.dp))
            .background(bgColor)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = contentColor,
            modifier = Modifier.size(16.dp)
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            color = contentColor,
            maxLines = 1
        )
    }
}

@Composable
internal fun QuickActionRail(
    state: SimulationUiState,
    onToggleTouchMode: () -> Unit,
    onCycleCameraViewMode: () -> Unit,
    onToggleFollowBoat: () -> Unit,
    onDropProp: () -> Unit,
    onToggleBoatOrPaddle: () -> Unit,
    onToggleRain: () -> Unit,
    onTogglePause: () -> Unit,
    onResetScene: () -> Unit,
    modifier: Modifier = Modifier
) {
    val isTank = state.params.mode == SimulationMode.PARTICLE_TANK
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(8.dp),
        horizontalAlignment = Alignment.End
    ) {
        QuickToolButton(
            icon = if (state.touchMode == TouchMode.STIR_WATER) Icons.Filled.TouchApp else Icons.Filled.CameraAlt,
            contentDescription = stringResource(R.string.cd_touch_mode),
            active = state.touchMode == TouchMode.STIR_WATER,
            activeColor = ShallowReefTeal,
            testTag = "quick_touch_mode_button",
            onClick = onToggleTouchMode
        )

        if (!isTank) {
            val camIcon = when (state.params.cameraViewMode) {
                CameraViewMode.CAPTAIN_FPV -> Icons.Filled.Explore
                CameraViewMode.SKY_FLY -> Icons.Filled.Flight
                CameraViewMode.WATERLINE_SPLIT -> Icons.Filled.Water
                else -> Icons.Filled.Pool
            }
            QuickToolButton(
                icon = camIcon,
                contentDescription = stringResource(R.string.cd_camera_view_mode),
                active = state.params.cameraViewMode != CameraViewMode.ORBIT,
                activeColor = ShallowReefTeal,
                testTag = "quick_camera_dive_button",
                onClick = onCycleCameraViewMode
            )

            QuickToolButton(
                icon = Icons.Filled.MyLocation,
                contentDescription = stringResource(R.string.cd_follow_boat),
                active = state.params.followBoatCamera,
                activeColor = ShallowReefTeal,
                testTag = "quick_follow_boat_button",
                onClick = onToggleFollowBoat
            )
        }

        QuickToolButton(
            icon = Icons.Filled.AddBox,
            contentDescription = stringResource(R.string.cd_drop_object),
            active = false,
            activeColor = BuoySafetyAmber,
            iconTint = BuoySafetyAmber,
            testTag = "quick_drop_prop_button",
            onClick = onDropProp
        )

        QuickToolButton(
            icon = if (isTank) Icons.Filled.Waves else Icons.Filled.DirectionsBoat,
            contentDescription = stringResource(R.string.cd_toggle_boat),
            active = if (isTank) state.params.paddleEnabled else state.params.boatAutopilot,
            activeColor = OceanicCyan,
            testTag = "quick_boat_paddle_button",
            onClick = onToggleBoatOrPaddle
        )

        if (!isTank) {
            QuickToolButton(
                icon = Icons.Filled.Grain,
                contentDescription = stringResource(R.string.cd_toggle_rain),
                active = state.params.rainEnabled,
                activeColor = OceanicCyan,
                testTag = "quick_rain_button",
                onClick = onToggleRain
            )
        }

        QuickToolButton(
            icon = if (state.params.paused) Icons.Filled.PlayArrow else Icons.Filled.Pause,
            contentDescription = stringResource(R.string.cd_toggle_pause),
            active = state.params.paused,
            activeColor = BuoySafetyAmber,
            testTag = "quick_pause_button",
            onClick = onTogglePause
        )

        QuickToolButton(
            icon = Icons.Filled.Refresh,
            contentDescription = stringResource(R.string.cd_reset_scene),
            active = false,
            activeColor = OceanicCyan,
            testTag = "quick_reset_button",
            onClick = onResetScene
        )
    }
}

@Composable
private fun QuickToolButton(
    icon: ImageVector,
    contentDescription: String,
    active: Boolean,
    activeColor: Color,
    iconTint: Color = IceWhite,
    testTag: String,
    onClick: () -> Unit
) {
    Surface(
        color = if (active) activeColor else GlassPanelSurface,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, if (active) activeColor else GlassHairlineBorder),
        modifier = Modifier
            .testTag(testTag)
            .size(48.dp)
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onClick)
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                tint = if (active) AbyssalSlate else iconTint,
                modifier = Modifier.size(22.dp)
            )
        }
    }
}

@Composable
internal fun GestureHintPill(
    mode: SimulationMode,
    touchMode: TouchMode,
    cameraViewMode: CameraViewMode,
    modifier: Modifier = Modifier
) {
    val hint = when {
        cameraViewMode == CameraViewMode.SKY_FLY -> stringResource(R.string.hint_sky_fly)
        touchMode == TouchMode.STIR_WATER && mode == SimulationMode.PARTICLE_TANK -> stringResource(R.string.hint_stir_tank)
        touchMode == TouchMode.STIR_WATER -> stringResource(R.string.hint_stir_ocean)
        cameraViewMode == CameraViewMode.CAPTAIN_FPV -> stringResource(R.string.hint_captain)
        cameraViewMode == CameraViewMode.WATERLINE_SPLIT -> stringResource(R.string.hint_split)
        cameraViewMode == CameraViewMode.UNDERWATER -> stringResource(R.string.hint_dive)
        else -> stringResource(R.string.hint_orbit)
    }
    Surface(
        color = AbyssalSlate.copy(alpha = 0.62f),
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, GlassHairlineBorder.copy(alpha = 0.5f)),
        modifier = modifier
    ) {
        Text(
            text = hint,
            style = MaterialTheme.typography.bodySmall,
            color = SeaMist,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp)
        )
    }
}

@Composable
internal fun SectionHeaderText(text: String) {
    Text(
        text = text.uppercase(),
        style = MaterialTheme.typography.labelSmall,
        color = OceanicCyan,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(top = 2.dp)
    )
}

@Composable
internal fun OpticsChoiceChip(
    label: String,
    selected: Boolean,
    accentColor: Color,
    testTag: String,
    onClick: () -> Unit
) {
    Surface(
        color = if (selected) accentColor else AbyssalSlate.copy(alpha = 0.62f),
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, if (selected) accentColor else GlassHairlineBorder),
        modifier = Modifier
            .heightIn(min = 48.dp)
            .testTag(testTag)
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = if (selected) AbyssalSlate else IceWhite,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 1
            )
        }
    }
}

@Composable
internal fun ParamSliderRow(
    label: String,
    valueText: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    steps: Int = 0,
    testTag: String,
    onValueChange: (Float) -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(text = label, style = MaterialTheme.typography.bodyMedium, color = IceWhite)
            Text(text = valueText, style = MaterialTheme.typography.labelMedium, color = OceanicCyan)
        }
        Slider(
            value = value.coerceIn(range.start, range.endInclusive),
            onValueChange = onValueChange,
            valueRange = range,
            steps = steps,
            colors = SliderDefaults.colors(
                thumbColor = OceanicCyan,
                activeTrackColor = OceanicCyan,
                inactiveTrackColor = AbyssalSlate.copy(alpha = 0.7f)
            ),
            modifier = Modifier
                .fillMaxWidth()
                .testTag(testTag)
        )
    }
}

@Composable
internal fun ToggleRow(
    label: String,
    checked: Boolean,
    testTag: String,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(text = label, style = MaterialTheme.typography.bodyMedium, color = IceWhite)
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = AbyssalSlate,
                checkedTrackColor = OceanicCyan,
                uncheckedThumbColor = SeaMist,
                uncheckedTrackColor = AbyssalSlate
            ),
            modifier = Modifier.testTag(testTag)
        )
    }
}

@Composable
internal fun presetTitle(preset: SimulationPreset): String = when (preset) {
    SimulationPreset.TROPICAL_COVE -> stringResource(R.string.preset_tropical_cove)
    SimulationPreset.GOLDEN_HOUR -> stringResource(R.string.preset_golden_hour)
    SimulationPreset.OPEN_OCEAN -> stringResource(R.string.preset_open_ocean)
    SimulationPreset.ATLANTIC_STORM -> stringResource(R.string.preset_atlantic_storm)
    SimulationPreset.DAM_BREAK -> stringResource(R.string.preset_dam_break)
    SimulationPreset.WAVE_CHAMBER -> stringResource(R.string.preset_wave_chamber)
}
