package com.example.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.WaterDrop
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.engine.model.CloudType
import com.example.engine.model.PropKind
import com.example.engine.model.SimulationMode
import com.example.engine.model.SimulationParams
import com.example.engine.model.VesselType
import com.example.engine.model.WaterColorMode
import com.example.engine.physics.BoatHullProfile
import com.example.ui.theme.AbyssalSlate
import com.example.ui.theme.BuoySafetyAmber
import com.example.ui.theme.GlassHairlineBorder
import com.example.ui.theme.IceWhite
import com.example.ui.theme.OceanicCyan
import com.example.ui.theme.SeaMist
import com.example.ui.theme.ShallowReefTeal
import kotlin.math.abs
import kotlin.math.roundToInt

internal enum class OpticsSubSection {
    SKY,
    CLOUDS,
    WATER
}

@Composable
internal fun OpticsSubTabBar(
    activeSection: OpticsSubSection,
    onSelectSection: (OpticsSubSection) -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        val sections = listOf(
            Triple(OpticsSubSection.SKY, stringResource(R.string.optics_tab_sky), "optics_subtab_sky"),
            Triple(OpticsSubSection.CLOUDS, stringResource(R.string.optics_tab_clouds), "optics_subtab_clouds"),
            Triple(OpticsSubSection.WATER, stringResource(R.string.optics_tab_water), "optics_subtab_water")
        )
        sections.forEach { (section, label, tag) ->
            val selected = activeSection == section
            Surface(
                color = if (selected) OceanicCyan.copy(alpha = 0.22f) else AbyssalSlate.copy(alpha = 0.56f),
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, if (selected) OceanicCyan else GlassHairlineBorder),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .testTag(tag)
                    .clip(RoundedCornerShape(12.dp))
                    .clickable { onSelectSection(section) }
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 8.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelLarge,
                        color = if (selected) OceanicCyan else SeaMist,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                        maxLines = 1
                    )
                }
            }
        }
    }
}

@Composable
internal fun OpticsTabContent(
    params: SimulationParams,
    activeSection: OpticsSubSection,
    onUpdateParams: ((SimulationParams) -> SimulationParams) -> Unit
) {
    when (activeSection) {
        OpticsSubSection.SKY -> {
            SectionHeaderText(text = stringResource(R.string.section_sky_atmosphere))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                val presetsTod = listOf(
                    Triple("Dawn", "tod_dawn_button", Triple(3f, 92f, 0.54f)),
                    Triple("Noon", "tod_noon_button", Triple(54f, 195f, 0.34f)),
                    Triple("Golden", "tod_golden_button", Triple(8f, 228f, 0.62f)),
                    Triple("Dusk", "tod_dusk_button", Triple(-2.5f, 248f, 0.66f)),
                    Triple("Night", "tod_night_button", Triple(-13f, 275f, 0.38f))
                )
                presetsTod.forEach { (label, tag, cfg) ->
                    val selected = abs(params.sunElevationDeg - cfg.first) < 4.5f
                    OpticsChoiceChip(
                        label = label,
                        selected = selected,
                        accentColor = if (cfg.first < 0f) ShallowReefTeal else BuoySafetyAmber,
                        testTag = tag,
                        onClick = {
                            onUpdateParams {
                                it.copy(
                                    sunElevationDeg = cfg.first,
                                    sunAzimuthDeg = cfg.second,
                                    atmosphereHaze = cfg.third
                                )
                            }
                        }
                    )
                }
            }

            val sunPhase = when {
                params.sunElevationDeg < -6f -> "Night"
                params.sunElevationDeg < 3f -> "Twilight"
                params.sunElevationDeg < 15f -> "Golden"
                else -> "Day"
            }
            ParamSliderRow(
                label = stringResource(R.string.label_sun_elevation),
                valueText = "${params.sunElevationDeg.roundToInt()}° · $sunPhase",
                value = params.sunElevationDeg,
                range = -18f..80f,
                testTag = "slider_sun_elevation",
                onValueChange = { v -> onUpdateParams { it.copy(sunElevationDeg = v) } }
            )
            ParamSliderRow(
                label = stringResource(R.string.label_sun_azimuth),
                valueText = "${params.sunAzimuthDeg.roundToInt()}°",
                value = params.sunAzimuthDeg,
                range = 0f..360f,
                testTag = "slider_sun_azimuth",
                onValueChange = { v -> onUpdateParams { it.copy(sunAzimuthDeg = v) } }
            )
            ParamSliderRow(
                label = stringResource(R.string.label_atmosphere_haze),
                valueText = "${(params.atmosphereHaze * 100).roundToInt()}%",
                value = params.atmosphereHaze,
                range = 0.0f..1.0f,
                testTag = "slider_atmosphere_haze",
                onValueChange = { v -> onUpdateParams { it.copy(atmosphereHaze = v) } }
            )
        }

        OpticsSubSection.CLOUDS -> {
            SectionHeaderText(text = stringResource(R.string.section_volumetric_clouds))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                CloudType.entries.forEach { type ->
                    val selected = params.cloudType == type
                    OpticsChoiceChip(
                        label = type.label,
                        selected = selected,
                        accentColor = OceanicCyan,
                        testTag = "cloud_type_${type.name.lowercase()}_button",
                        onClick = { onUpdateParams { it.copy(cloudType = type) } }
                    )
                }
            }
            ParamSliderRow(
                label = stringResource(R.string.label_cloud_coverage),
                valueText = "${(params.cloudCoverage * 100).roundToInt()}%",
                value = params.cloudCoverage,
                range = 0.0f..1.0f,
                testTag = "slider_cloud_coverage",
                onValueChange = { v -> onUpdateParams { it.copy(cloudCoverage = v) } }
            )
            ParamSliderRow(
                label = stringResource(R.string.label_cloud_altitude),
                valueText = "${(params.cloudAltitude * 100).roundToInt()}%",
                value = params.cloudAltitude,
                range = 0.0f..1.0f,
                testTag = "slider_cloud_altitude",
                onValueChange = { v -> onUpdateParams { it.copy(cloudAltitude = v) } }
            )
            ToggleRow(
                label = stringResource(R.string.label_cloud_shadows),
                checked = params.cloudShadowsEnabled,
                testTag = "switch_cloud_shadows",
                onCheckedChange = { on -> onUpdateParams { it.copy(cloudShadowsEnabled = on) } }
            )
        }

        OpticsSubSection.WATER -> {
            SectionHeaderText(text = stringResource(R.string.section_water_optics))
            ParamSliderRow(
                label = stringResource(R.string.label_fresnel),
                valueText = "${(params.fresnelStrength * 100).roundToInt()}%",
                value = params.fresnelStrength,
                range = 0.2f..1.4f,
                testTag = "slider_fresnel",
                onValueChange = { v -> onUpdateParams { it.copy(fresnelStrength = v) } }
            )
            ParamSliderRow(
                label = stringResource(R.string.label_surface_detail),
                valueText = "${(params.surfaceDetail * 100).roundToInt()}%",
                value = params.surfaceDetail,
                range = 0.0f..1.0f,
                testTag = "slider_surface_detail",
                onValueChange = { v -> onUpdateParams { it.copy(surfaceDetail = v) } }
            )
            ParamSliderRow(
                label = stringResource(R.string.label_foam_threshold),
                valueText = "${((1f - params.foamThreshold) * 100).roundToInt()}%",
                value = 1f - params.foamThreshold,
                range = 0.08f..0.85f,
                testTag = "slider_foam_lace",
                onValueChange = { v -> onUpdateParams { it.copy(foamThreshold = (1f - v).coerceIn(0.15f, 0.92f)) } }
            )
            ParamSliderRow(
                label = stringResource(R.string.label_sss),
                valueText = "${(params.subsurfaceIntensity * 100).roundToInt()}%",
                value = params.subsurfaceIntensity,
                range = 0f..1.5f,
                testTag = "slider_sss",
                onValueChange = { v -> onUpdateParams { it.copy(subsurfaceIntensity = v) } }
            )
            ParamSliderRow(
                label = stringResource(R.string.label_caustics),
                valueText = "${(params.causticIntensity * 100).roundToInt()}%",
                value = params.causticIntensity,
                range = 0f..1.8f,
                testTag = "slider_caustics",
                onValueChange = { v -> onUpdateParams { it.copy(causticIntensity = v) } }
            )
            ParamSliderRow(
                label = stringResource(R.string.label_water_clarity),
                valueText = "${(params.waterClarity * 100).roundToInt()}%",
                value = params.waterClarity,
                range = 0.2f..1.0f,
                testTag = "slider_water_clarity",
                onValueChange = { v -> onUpdateParams { it.copy(waterClarity = v) } }
            )
            ParamSliderRow(
                label = stringResource(R.string.label_god_rays),
                valueText = "${(params.godRaysIntensity * 100).roundToInt()}%",
                value = params.godRaysIntensity,
                range = 0f..1.5f,
                testTag = "slider_god_rays",
                onValueChange = { v -> onUpdateParams { it.copy(godRaysIntensity = v) } }
            )
            ToggleRow(
                label = stringResource(R.string.label_jerlov),
                checked = params.colorMode == WaterColorMode.JERLOV,
                testTag = "switch_jerlov",
                onCheckedChange = { on ->
                    onUpdateParams {
                        it.copy(colorMode = if (on) WaterColorMode.JERLOV else WaterColorMode.ARTIST)
                    }
                }
            )
            ToggleRow(
                label = stringResource(R.string.label_ssr),
                checked = params.ssrEnabled,
                testTag = "switch_ssr",
                onCheckedChange = { on -> onUpdateParams { it.copy(ssrEnabled = on) } }
            )
        }
    }
}

@Composable
internal fun ObjectsTabContent(
    params: SimulationParams,
    onSelectVessel: (VesselType) -> Unit,
    onUpdateParams: ((SimulationParams) -> SimulationParams) -> Unit,
    onSpawnProp: (PropKind) -> Unit,
    onClearProps: () -> Unit,
    onToggleBoat: () -> Unit,
    onToggleAnchor: () -> Unit,
    onToggleFollowBoat: () -> Unit,
    onResetScene: () -> Unit
) {
    if (params.mode == SimulationMode.PARTICLE_TANK) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            FilledTonalButton(
                onClick = onResetScene,
                colors = ButtonDefaults.filledTonalButtonColors(
                    containerColor = OceanicCyan.copy(alpha = 0.22f),
                    contentColor = IceWhite
                ),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .testTag("tank_drop_dam_button")
            ) {
                Icon(Icons.Filled.WaterDrop, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.action_trigger_dam))
            }
            OutlinedButton(
                onClick = { onSpawnProp(PropKind.BUOY) },
                border = BorderStroke(1.dp, BuoySafetyAmber),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = BuoySafetyAmber),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .testTag("tank_drop_balls_button")
            ) {
                Text(stringResource(R.string.action_drop_prop))
            }
        }
    } else {
        // Active Vessel Fleet Selector (2x2 Maritime Glass grid)
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = stringResource(R.string.label_active_vessel),
                style = MaterialTheme.typography.bodyMedium,
                color = IceWhite
            )
            val vessels = VesselType.entries
            for (rowIndex in 0 until 2) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    for (colIndex in 0 until 2) {
                        val vessel = vessels[rowIndex * 2 + colIndex]
                        val selected = params.vesselType == vessel
                        Surface(
                            color = if (selected) OceanicCyan.copy(alpha = 0.22f) else AbyssalSlate.copy(alpha = 0.58f),
                            shape = RoundedCornerShape(14.dp),
                            border = BorderStroke(1.dp, if (selected) OceanicCyan else GlassHairlineBorder),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 52.dp)
                                .testTag("sheet_vessel_${vessel.name.lowercase()}")
                                .clip(RoundedCornerShape(14.dp))
                                .clickable { onSelectVessel(vessel) }
                        ) {
                            Column(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalArrangement = Arrangement.Center
                            ) {
                                Text(
                                    text = vessel.displayName,
                                    style = MaterialTheme.typography.labelLarge,
                                    color = if (selected) OceanicCyan else IceWhite,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = vessel.subtitle,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = SeaMist,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            FilledTonalButton(
                onClick = { onSpawnProp(PropKind.BUOY) },
                colors = ButtonDefaults.filledTonalButtonColors(
                    containerColor = BuoySafetyAmber.copy(alpha = 0.22f),
                    contentColor = IceWhite
                ),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("spawn_buoy_button")
            ) {
                Text(stringResource(R.string.action_spawn_buoy))
            }
            FilledTonalButton(
                onClick = { onSpawnProp(PropKind.CRATE) },
                colors = ButtonDefaults.filledTonalButtonColors(
                    containerColor = ShallowReefTeal.copy(alpha = 0.22f),
                    contentColor = IceWhite
                ),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("spawn_crate_button")
            ) {
                Text(stringResource(R.string.action_spawn_crate))
            }
            FilledTonalButton(
                onClick = { onSpawnProp(PropKind.BOAT) },
                colors = ButtonDefaults.filledTonalButtonColors(
                    containerColor = OceanicCyan.copy(alpha = 0.22f),
                    contentColor = IceWhite
                ),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("spawn_boat_button")
            ) {
                Text(stringResource(R.string.action_spawn_boat))
            }
            OutlinedButton(
                onClick = onClearProps,
                border = BorderStroke(1.dp, GlassHairlineBorder),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = SeaMist),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("clear_props_button")
            ) {
                Text(stringResource(R.string.action_clear_props))
            }
        }

        ToggleRow(
            label = stringResource(R.string.label_boat_autopilot),
            checked = params.boatAutopilot,
            testTag = "switch_boat_autopilot",
            onCheckedChange = { onToggleBoat() }
        )
        ToggleRow(
            label = stringResource(R.string.label_boat_anchor),
            checked = params.boatAnchored,
            testTag = "switch_boat_anchor",
            onCheckedChange = { onToggleAnchor() }
        )
        ToggleRow(
            label = stringResource(R.string.label_follow_boat),
            checked = params.followBoatCamera,
            testTag = "switch_follow_boat",
            onCheckedChange = { onToggleFollowBoat() }
        )
        val vesselTons = BoatHullProfile.specFor(params.vesselType).displayTonsAt1x * params.boatWeightScale
        val tonsText = when {
            vesselTons >= 1000f -> "${"%,.0f".format(vesselTons)} t"
            vesselTons >= 50f -> "${"%.0f".format(vesselTons)} t"
            else -> "${"%.1f".format(vesselTons)} t"
        }
        ParamSliderRow(
            label = stringResource(R.string.label_boat_weight),
            valueText = tonsText,
            value = params.boatWeightScale,
            range = 0.5f..3.0f,
            testTag = "slider_boat_weight",
            onValueChange = { v -> onUpdateParams { it.copy(boatWeightScale = v) } }
        )
        ParamSliderRow(
            label = stringResource(R.string.label_boat_engine_power),
            valueText = "${(params.boatEnginePower * 100).roundToInt()}%",
            value = params.boatEnginePower,
            range = 0.6f..4.0f,
            testTag = "slider_boat_engine_power",
            onValueChange = { v -> onUpdateParams { it.copy(boatEnginePower = v) } }
        )
        ToggleRow(
            label = stringResource(R.string.label_spray),
            checked = params.sprayEnabled,
            testTag = "switch_spray_enabled",
            onCheckedChange = { on -> onUpdateParams { it.copy(sprayEnabled = on) } }
        )
        ToggleRow(
            label = stringResource(R.string.action_rain),
            checked = params.rainEnabled,
            testTag = "switch_rain_enabled",
            onCheckedChange = { on -> onUpdateParams { it.copy(rainEnabled = on) } }
        )
        if (params.rainEnabled) {
            ParamSliderRow(
                label = stringResource(R.string.label_rain_intensity),
                valueText = "${(params.rainIntensity * 100).roundToInt()}%",
                value = params.rainIntensity,
                range = 0.2f..1.0f,
                testTag = "slider_rain_intensity",
                onValueChange = { v -> onUpdateParams { it.copy(rainIntensity = v) } }
            )
        }
    }
}
