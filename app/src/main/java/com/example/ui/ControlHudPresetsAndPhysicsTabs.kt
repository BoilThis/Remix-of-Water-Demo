package com.example.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.NewReleases
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.BuildConfig
import com.example.R
import com.example.engine.model.QualityTier
import com.example.engine.model.SimulationMode
import com.example.engine.model.SimulationParams
import com.example.engine.model.SimulationPreset
import com.example.ui.theme.AbyssalSlate
import com.example.ui.theme.BuoySafetyAmber
import com.example.ui.theme.GlassHairlineBorder
import com.example.ui.theme.IceWhite
import com.example.ui.theme.OceanicCyan
import com.example.ui.theme.SeaMist
import com.example.ui.theme.ShallowReefTeal
import kotlin.math.roundToInt

@Composable
internal fun PresetsTabContent(
    activePreset: SimulationPreset,
    onSelectPreset: (SimulationPreset) -> Unit,
    onOpenReleaseNotes: () -> Unit
) {
    Surface(
        color = OceanicCyan.copy(alpha = 0.12f),
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, OceanicCyan.copy(alpha = 0.45f)),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .testTag("release_notes_button")
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onOpenReleaseNotes)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                imageVector = Icons.Filled.NewReleases,
                contentDescription = null,
                tint = OceanicCyan,
                modifier = Modifier.size(18.dp)
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(
                        R.string.release_notes_card_title,
                        BuildConfig.VERSION_NAME,
                        BuildConfig.VERSION_CODE
                    ),
                    style = MaterialTheme.typography.titleSmall,
                    color = IceWhite,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = stringResource(R.string.release_notes_card_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = SeaMist
                )
            }
            Icon(
                imageVector = Icons.Filled.ChevronRight,
                contentDescription = null,
                tint = OceanicCyan,
                modifier = Modifier.size(20.dp)
            )
        }
    }

    val items = listOf(
        Triple(SimulationPreset.TROPICAL_COVE, R.string.preset_tropical_cove, R.string.preset_tropical_cove_desc),
        Triple(SimulationPreset.GOLDEN_HOUR, R.string.preset_golden_hour, R.string.preset_golden_hour_desc),
        Triple(SimulationPreset.OPEN_OCEAN, R.string.preset_open_ocean, R.string.preset_open_ocean_desc),
        Triple(SimulationPreset.ATLANTIC_STORM, R.string.preset_atlantic_storm, R.string.preset_atlantic_storm_desc),
        Triple(SimulationPreset.DAM_BREAK, R.string.preset_dam_break, R.string.preset_dam_break_desc),
        Triple(SimulationPreset.WAVE_CHAMBER, R.string.preset_wave_chamber, R.string.preset_wave_chamber_desc)
    )
    items.forEach { (preset, titleRes, descRes) ->
        val selected = preset == activePreset
        val accent = when (preset) {
            SimulationPreset.TROPICAL_COVE -> ShallowReefTeal
            SimulationPreset.GOLDEN_HOUR, SimulationPreset.ATLANTIC_STORM -> BuoySafetyAmber
            else -> OceanicCyan
        }
        Surface(
            color = if (selected) accent.copy(alpha = 0.16f) else AbyssalSlate.copy(alpha = 0.55f),
            shape = RoundedCornerShape(16.dp),
            border = BorderStroke(1.dp, if (selected) accent else GlassHairlineBorder),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("preset_${preset.titleResKey}_card")
                .clip(RoundedCornerShape(16.dp))
                .clickable { onSelectPreset(preset) }
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = stringResource(titleRes),
                            style = MaterialTheme.typography.titleSmall,
                            color = IceWhite,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = preset.mode.name.replace("_", " "),
                            style = MaterialTheme.typography.labelSmall,
                            color = accent
                        )
                    }
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = stringResource(descRes),
                        style = MaterialTheme.typography.bodySmall,
                        color = SeaMist
                    )
                }
                Icon(
                    imageVector = Icons.Filled.ChevronRight,
                    contentDescription = null,
                    tint = if (selected) accent else SeaMist,
                    modifier = Modifier.size(20.dp)
                )
            }
        }
    }
}

@Composable
internal fun PhysicsTabContent(
    params: SimulationParams,
    onUpdateParams: ((SimulationParams) -> SimulationParams) -> Unit,
    onSetQuality: (QualityTier) -> Unit,
    onEnableAutoQuality: () -> Unit
) {
    if (params.mode == SimulationMode.PARTICLE_TANK) {
        ToggleRow(
            label = stringResource(R.string.label_tank_liquid_surface),
            checked = params.tankLiquidSurface,
            testTag = "switch_tank_liquid_surface",
            onCheckedChange = { on -> onUpdateParams { it.copy(tankLiquidSurface = on) } }
        )
        ParamSliderRow(
            label = stringResource(R.string.label_pbf_substeps),
            valueText = "${params.pbfSubsteps}x",
            value = params.pbfSubsteps.toFloat(),
            range = 2f..5f,
            steps = 2,
            testTag = "slider_pbf_substeps",
            onValueChange = { v -> onUpdateParams { it.copy(pbfSubsteps = v.roundToInt()) } }
        )
        ParamSliderRow(
            label = stringResource(R.string.label_surface_tension),
            valueText = "${(params.surfaceTension * 100).roundToInt()}%",
            value = params.surfaceTension,
            range = 0f..1f,
            testTag = "slider_surface_tension",
            onValueChange = { v -> onUpdateParams { it.copy(surfaceTension = v) } }
        )
        ParamSliderRow(
            label = stringResource(R.string.label_viscosity),
            valueText = "${"%.2f".format(params.viscosity)}",
            value = params.viscosity,
            range = 0.02f..0.45f,
            testTag = "slider_viscosity",
            onValueChange = { v -> onUpdateParams { it.copy(viscosity = v) } }
        )
        ToggleRow(
            label = stringResource(R.string.action_toggle_paddle),
            checked = params.paddleEnabled,
            testTag = "switch_wave_paddle",
            onCheckedChange = { on -> onUpdateParams { it.copy(paddleEnabled = on) } }
        )
    } else {
        ParamSliderRow(
            label = stringResource(R.string.label_wind_speed),
            valueText = "${"%.1f".format(params.windSpeed)} m/s",
            value = params.windSpeed,
            range = 1.5f..28f,
            testTag = "slider_wind_speed",
            onValueChange = { v -> onUpdateParams { it.copy(windSpeed = v) } }
        )
        ParamSliderRow(
            label = stringResource(R.string.label_wave_height),
            valueText = "${"%.2f".format(params.waveHeight)} m",
            value = params.waveHeight,
            range = 0.15f..2.3f,
            testTag = "slider_wave_height",
            onValueChange = { v -> onUpdateParams { it.copy(waveHeight = v) } }
        )
        ParamSliderRow(
            label = stringResource(R.string.label_choppiness),
            valueText = "${(params.choppiness * 100).roundToInt()}%",
            value = params.choppiness,
            range = 0.1f..1.35f,
            testTag = "slider_choppiness",
            onValueChange = { v -> onUpdateParams { it.copy(choppiness = v) } }
        )
        ParamSliderRow(
            label = stringResource(R.string.label_wind_dir),
            valueText = "${params.windDirectionDeg.roundToInt()}°",
            value = params.windDirectionDeg,
            range = 0f..360f,
            testTag = "slider_wind_dir",
            onValueChange = { v -> onUpdateParams { it.copy(windDirectionDeg = v) } }
        )
        ParamSliderRow(
            label = stringResource(R.string.label_peak_wavelength),
            valueText = "${params.peakWavelengthM.roundToInt()} m",
            value = params.peakWavelengthM,
            range = 12f..160f,
            testTag = "slider_peak_wavelength",
            onValueChange = { v -> onUpdateParams { it.copy(peakWavelengthM = v) } }
        )
        ParamSliderRow(
            label = stringResource(R.string.label_cross_wind),
            valueText = "${(params.crossWind * 100).roundToInt()}%",
            value = params.crossWind,
            range = 0f..1f,
            testTag = "slider_cross_wind",
            onValueChange = { v -> onUpdateParams { it.copy(crossWind = v) } }
        )
        ParamSliderRow(
            label = stringResource(R.string.label_foam_decay),
            valueText = "${"%.1f".format(params.foamDecayTime)} s",
            value = params.foamDecayTime,
            range = 0.6f..10f,
            testTag = "slider_foam_decay",
            onValueChange = { v -> onUpdateParams { it.copy(foamDecayTime = v) } }
        )
    }

    // Scalable Quality LOD Selector with AUTO 60 FPS Adaptive Mode
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = stringResource(R.string.label_quality_tier),
            style = MaterialTheme.typography.bodyMedium,
            color = IceWhite
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            val autoSelected = params.autoQualityEnabled
            Surface(
                color = if (autoSelected) ShallowReefTeal else AbyssalSlate.copy(alpha = 0.65f),
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, if (autoSelected) ShallowReefTeal else GlassHairlineBorder),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 42.dp)
                    .testTag("quality_auto_button")
                    .clip(RoundedCornerShape(12.dp))
                    .clickable(onClick = onEnableAutoQuality)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text(
                        text = stringResource(R.string.quality_auto).uppercase(),
                        style = MaterialTheme.typography.labelLarge,
                        color = if (autoSelected) AbyssalSlate else IceWhite
                    )
                }
            }
            QualityTier.entries.forEach { tier ->
                val selected = !params.autoQualityEnabled && tier == params.qualityTier
                Surface(
                    color = if (selected) OceanicCyan else AbyssalSlate.copy(alpha = 0.65f),
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, if (selected) OceanicCyan else GlassHairlineBorder),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 42.dp)
                        .testTag("quality_${tier.name.lowercase()}_button")
                        .clip(RoundedCornerShape(12.dp))
                        .clickable { onSetQuality(tier) }
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Text(
                            text = tier.label,
                            style = MaterialTheme.typography.labelLarge,
                            color = if (selected) AbyssalSlate else IceWhite
                        )
                    }
                }
            }
        }
    }
}
