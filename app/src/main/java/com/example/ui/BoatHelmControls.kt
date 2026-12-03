package com.example.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.spring
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Anchor
import androidx.compose.material.icons.filled.DirectionsBoat
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.engine.model.VesselType
import com.example.ui.theme.AbyssalSlate
import com.example.ui.theme.BuoySafetyAmber
import com.example.ui.theme.DeepHullNavy
import com.example.ui.theme.GlassHairlineBorder
import com.example.ui.theme.GlassPanelSurface
import com.example.ui.theme.IceWhite
import com.example.ui.theme.OceanicCyan
import com.example.ui.theme.SeaMist
import com.example.ui.theme.ShallowReefTeal
import kotlin.math.hypot

/**
 * Floating bottom-left Maritime Instrument Glass helm controls:
 *  - Expandable quick vessel switcher (Cruiser / Hydro / Yacht / Freighter)
 *  - Anchor toggle button + active vessel pill + live vessel status pill
 *  - Tactile virtual thumbstick (up/down = forward/reverse throttle, left/right = port/starboard steering)
 */
@Composable
fun BoatHelmCluster(
    activeVessel: VesselType,
    anchored: Boolean,
    followingBoat: Boolean,
    grounded: Boolean,
    planing: Boolean,
    airborne: Boolean,
    autopilot: Boolean,
    speedKnots: Float,
    onSelectVessel: (VesselType) -> Unit,
    onBoatControl: (throttle: Float, steer: Float) -> Unit,
    onToggleAnchor: () -> Unit,
    onToggleFollowBoat: () -> Unit,
    modifier: Modifier = Modifier
) {
    var switcherExpanded by remember { mutableStateOf(false) }

    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.Start,
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // Expandable 4-Vessel Quick Switcher Bar right above the helm
        AnimatedVisibility(
            visible = switcherExpanded,
            enter = fadeIn() + expandVertically(),
            exit = fadeOut() + shrinkVertically()
        ) {
            Surface(
                color = GlassPanelSurface,
                shape = RoundedCornerShape(18.dp),
                border = BorderStroke(1.dp, GlassHairlineBorder),
                modifier = Modifier.testTag("vessel_helm_switcher_bar")
            ) {
                Row(
                    modifier = Modifier.padding(4.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    VesselType.entries.forEach { vessel ->
                        val selected = vessel == activeVessel
                        Surface(
                            color = if (selected) OceanicCyan else AbyssalSlate.copy(alpha = 0.55f),
                            shape = RoundedCornerShape(14.dp),
                            border = BorderStroke(
                                1.dp,
                                if (selected) OceanicCyan else GlassHairlineBorder.copy(alpha = 0.6f)
                            ),
                            modifier = Modifier
                                .testTag("helm_vessel_${vessel.name.lowercase()}")
                                .heightIn(min = 44.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .clickable {
                                    onSelectVessel(vessel)
                                    switcherExpanded = false
                                }
                        ) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)
                            ) {
                                Text(
                                    text = vessel.shortLabel,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = if (selected) AbyssalSlate else IceWhite,
                                    maxLines = 1
                                )
                            }
                        }
                    }
                }
            }
        }

        // Anchor toggle + quick vessel switcher pill + live vessel status badge
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Surface(
                color = if (anchored) BuoySafetyAmber else GlassPanelSurface,
                shape = RoundedCornerShape(16.dp),
                border = BorderStroke(1.dp, if (anchored) BuoySafetyAmber else GlassHairlineBorder),
                modifier = Modifier
                    .testTag("boat_anchor_button")
                    .size(48.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .clickable(onClick = onToggleAnchor)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Filled.Anchor,
                        contentDescription = stringResource(R.string.cd_toggle_anchor),
                        tint = if (anchored) AbyssalSlate else IceWhite,
                        modifier = Modifier.size(22.dp)
                    )
                }
            }

            Surface(
                color = if (followingBoat) ShallowReefTeal else GlassPanelSurface,
                shape = RoundedCornerShape(16.dp),
                border = BorderStroke(1.dp, if (followingBoat) ShallowReefTeal else GlassHairlineBorder),
                modifier = Modifier
                    .testTag("boat_follow_button")
                    .heightIn(min = 48.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .clickable(onClick = onToggleFollowBoat)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.MyLocation,
                        contentDescription = stringResource(R.string.cd_follow_boat),
                        tint = if (followingBoat) AbyssalSlate else ShallowReefTeal,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = stringResource(R.string.action_follow_boat),
                        style = MaterialTheme.typography.labelMedium,
                        color = if (followingBoat) AbyssalSlate else IceWhite,
                        maxLines = 1
                    )
                }
            }

            Surface(
                color = if (switcherExpanded) OceanicCyan.copy(alpha = 0.24f) else GlassPanelSurface,
                shape = RoundedCornerShape(16.dp),
                border = BorderStroke(1.dp, if (switcherExpanded) OceanicCyan else GlassHairlineBorder),
                modifier = Modifier
                    .testTag("vessel_helm_switcher_button")
                    .heightIn(min = 48.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .clickable { switcherExpanded = !switcherExpanded }
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.DirectionsBoat,
                        contentDescription = stringResource(R.string.cd_switch_vessel),
                        tint = OceanicCyan,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = activeVessel.shortLabel,
                        style = MaterialTheme.typography.labelMedium,
                        color = IceWhite,
                        maxLines = 1
                    )
                    Icon(
                        imageVector = if (switcherExpanded) Icons.Filled.ExpandMore else Icons.Filled.ExpandLess,
                        contentDescription = null,
                        tint = SeaMist,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }

            VesselStatusPill(
                anchored = anchored,
                grounded = grounded,
                planing = planing,
                airborne = airborne,
                autopilot = autopilot,
                speedKnots = speedKnots
            )
        }

        // Virtual Helm Thumbstick
        BoatVirtualThumbstick(
            anchored = anchored,
            onBoatControl = onBoatControl
        )
    }
}

@Composable
private fun VesselStatusPill(
    anchored: Boolean,
    grounded: Boolean,
    planing: Boolean,
    airborne: Boolean,
    autopilot: Boolean,
    speedKnots: Float
) {
    val dotColor = when {
        anchored || grounded -> BuoySafetyAmber
        airborne -> ShallowReefTeal
        planing -> OceanicCyan
        autopilot || speedKnots >= 0.45f -> ShallowReefTeal
        else -> SeaMist
    }
    val borderColor = when {
        anchored || grounded -> BuoySafetyAmber.copy(alpha = 0.65f)
        airborne -> ShallowReefTeal.copy(alpha = 0.85f)
        planing -> OceanicCyan.copy(alpha = 0.82f)
        else -> GlassHairlineBorder
    }
    val textColor = when {
        anchored || grounded -> BuoySafetyAmber
        airborne -> ShallowReefTeal
        planing -> OceanicCyan
        else -> IceWhite
    }
    val statusText = when {
        anchored -> stringResource(R.string.status_anchored)
        grounded -> stringResource(R.string.status_beached)
        airborne -> "${stringResource(R.string.status_airborne)} · ${"%.1f".format(speedKnots)} kt"
        planing -> "${stringResource(R.string.status_planing)} · ${"%.1f".format(speedKnots)} kt"
        autopilot -> "${stringResource(R.string.status_autopilot)} · ${"%.1f".format(speedKnots)} kt"
        speedKnots >= 0.35f -> "${"%.1f".format(speedKnots)} kt"
        else -> stringResource(R.string.status_drifting)
    }

    Surface(
        color = GlassPanelSurface,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, borderColor),
        modifier = Modifier.testTag("boat_status_pill")
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(dotColor)
            )
            Text(
                text = statusText,
                style = MaterialTheme.typography.labelMedium,
                color = textColor
            )
        }
    }
}

@Composable
private fun BoatVirtualThumbstick(
    anchored: Boolean,
    onBoatControl: (throttle: Float, steer: Float) -> Unit
) {
    val padSize = 124.dp
    val knobRadiusDp = 22.dp
    val density = LocalDensity.current
    val padRadiusPx = with(density) { (padSize / 2).toPx() }
    val knobRadiusPx = with(density) { knobRadiusDp.toPx() }
    val maxTravelPx = (padRadiusPx - knobRadiusPx - with(density) { 6.dp.toPx() }).coerceAtLeast(1f)

    val isDraggingState = remember { mutableStateOf(false) }
    val stickAnim = remember { Animatable(Offset.Zero, Offset.VectorConverter) }
    val coroutineScope = rememberCoroutineScope()
    val latestOnControl by rememberUpdatedState(onBoatControl)
    val latestAnchored by rememberUpdatedState(anchored)

    // Ensure throttle/steer cleanly zero out if anchor drops or HUD disappears while dragging
    LaunchedEffect(anchored) {
        if (anchored) {
            isDraggingState.value = false
            stickAnim.snapTo(Offset.Zero)
            latestOnControl(0f, 0f)
        }
    }
    DisposableEffect(Unit) {
        onDispose {
            latestOnControl(0f, 0f)
        }
    }

    val cdThumbstick = stringResource(R.string.cd_boat_thumbstick)

    Box(
        modifier = Modifier
            .testTag("boat_helm_thumbstick")
            .size(padSize)
            .clip(CircleShape)
            .semantics { contentDescription = cdThumbstick }
            .pointerInput(maxTravelPx) {
                val center = Offset(size.width * 0.5f, size.height * 0.5f)
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    down.consume()

                    fun updateFromPosition(pos: Offset) {
                        val delta = pos - center
                        val dist = hypot(delta.x, delta.y)
                        val clamped = if (dist > maxTravelPx && dist > 1e-4f) {
                            Offset(delta.x * (maxTravelPx / dist), delta.y * (maxTravelPx / dist))
                        } else {
                            delta
                        }
                        coroutineScope.launch { stickAnim.snapTo(clamped) }
                        val normX = (clamped.x / maxTravelPx).coerceIn(-1f, 1f)
                        val normY = (-clamped.y / maxTravelPx).coerceIn(-1f, 1f)
                        val mag = hypot(normX, normY)
                        if (mag < 0.06f) {
                            latestOnControl(0f, 0f)
                        } else {
                            val rescaled = ((mag - 0.06f) / 0.94f).coerceIn(0f, 1f) / mag
                            latestOnControl(normY * rescaled, normX * rescaled)
                        }
                    }

                    if (!latestAnchored) {
                        isDraggingState.value = true
                        updateFromPosition(down.position)
                    }

                    try {
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!change.pressed) {
                                change.consume()
                                break
                            }
                            change.consume()
                            if (!latestAnchored) {
                                isDraggingState.value = true
                                updateFromPosition(change.position)
                            }
                        }
                    } finally {
                        isDraggingState.value = false
                        latestOnControl(0f, 0f)
                        coroutineScope.launch {
                            stickAnim.animateTo(
                                targetValue = Offset.Zero,
                                animationSpec = spring(
                                    dampingRatio = 0.68f,
                                    stiffness = Spring.StiffnessMedium
                                )
                            )
                        }
                    }
                }
            }
    ) {
        Canvas(modifier = Modifier.matchParentSize()) {
            val isDragging = isDraggingState.value
            val center = Offset(size.width * 0.5f, size.height * 0.5f)
            val outerR = size.minDimension * 0.5f - 1.5.dp.toPx()
            val offset = stickAnim.value
            val knobCenter = center + offset
            val isReverse = offset.y > 6.dp.toPx()
            val accentColor = when {
                anchored -> BuoySafetyAmber.copy(alpha = 0.7f)
                isReverse -> BuoySafetyAmber
                else -> OceanicCyan
            }

            // Frosted dark glass compass pad
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        DeepHullNavy.copy(alpha = if (anchored) 0.55f else 0.78f),
                        GlassPanelSurface.copy(alpha = if (anchored) 0.50f else 0.86f)
                    ),
                    center = center,
                    radius = outerR
                ),
                radius = outerR,
                center = center
            )

            // Outer instrument bezel ring
            drawCircle(
                color = if (isDragging && !anchored) accentColor.copy(alpha = 0.85f) else GlassHairlineBorder,
                radius = outerR,
                center = center,
                style = Stroke(width = if (isDragging) 1.6.dp.toPx() else 1.2.dp.toPx())
            )

            // Subtle inner deadzone & cruise reference ring
            drawCircle(
                color = GlassHairlineBorder.copy(alpha = 0.45f),
                radius = outerR * 0.56f,
                center = center,
                style = Stroke(width = 1.dp.toPx())
            )

            // Cardinal helm markers: forward chevron (top), reverse tick (bottom), port/starboard ticks
            val tickColor = if (anchored) SeaMist.copy(alpha = 0.28f) else SeaMist.copy(alpha = 0.65f)
            val tickInner = outerR - 11.dp.toPx()
            val tickOuter = outerR - 5.dp.toPx()

            // Top forward chevron
            val chevron = Path().apply {
                moveTo(center.x - 4.5.dp.toPx(), center.y - tickInner)
                lineTo(center.x, center.y - tickOuter)
                lineTo(center.x + 4.5.dp.toPx(), center.y - tickInner)
            }
            drawPath(
                path = chevron,
                color = if (isDragging && !isReverse && !anchored) OceanicCyan else tickColor,
                style = Stroke(width = 1.6.dp.toPx(), cap = StrokeCap.Round)
            )
            // Bottom reverse mark
            drawLine(
                color = if (isDragging && isReverse && !anchored) BuoySafetyAmber else tickColor,
                start = Offset(center.x - 4.dp.toPx(), center.y + (tickInner + tickOuter) * 0.5f),
                end = Offset(center.x + 4.dp.toPx(), center.y + (tickInner + tickOuter) * 0.5f),
                strokeWidth = 1.6.dp.toPx(),
                cap = StrokeCap.Round
            )
            // Port (left) & Starboard (right) ticks
            drawLine(
                color = tickColor,
                start = Offset(center.x - tickOuter, center.y),
                end = Offset(center.x - tickInner, center.y),
                strokeWidth = 1.5.dp.toPx(),
                cap = StrokeCap.Round
            )
            drawLine(
                color = tickColor,
                start = Offset(center.x + tickInner, center.y),
                end = Offset(center.x + tickOuter, center.y),
                strokeWidth = 1.5.dp.toPx(),
                cap = StrokeCap.Round
            )

            // Active thrust/steer vector line
            val offsetLen = hypot(offset.x, offset.y)
            if (offsetLen > 2f && !anchored) {
                drawLine(
                    color = accentColor.copy(alpha = 0.65f),
                    start = center,
                    end = knobCenter,
                    strokeWidth = 3.dp.toPx(),
                    cap = StrokeCap.Round
                )
            }

            // Floating tactile thumbstick knob
            val knobR = knobRadiusDp.toPx()
            drawCircle(
                color = AbyssalSlate.copy(alpha = 0.45f),
                radius = knobR + 2.dp.toPx(),
                center = knobCenter + Offset(0f, 2.dp.toPx())
            )
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        if (isDragging && !anchored) accentColor.copy(alpha = 0.38f) else DeepHullNavy,
                        AbyssalSlate.copy(alpha = 0.94f)
                    ),
                    center = knobCenter - Offset(knobR * 0.2f, knobR * 0.25f),
                    radius = knobR * 1.25f
                ),
                radius = knobR,
                center = knobCenter
            )
            drawCircle(
                color = if (anchored) SeaMist.copy(alpha = 0.45f) else accentColor,
                radius = knobR,
                center = knobCenter,
                style = Stroke(width = if (isDragging) 2.2.dp.toPx() else 1.5.dp.toPx())
            )
            // Center pip
            drawCircle(
                color = if (anchored) BuoySafetyAmber.copy(alpha = 0.7f) else IceWhite,
                radius = 3.5.dp.toPx(),
                center = knobCenter
            )
        }
    }
}
