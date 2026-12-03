package com.example.ui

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
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Flight
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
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
import kotlin.math.roundToInt

/**
 * Floating bottom-left Maritime Instrument Glass aerial controller for Sky Free-Flight mode:
 *  - Live altitude telemetry badge (`ALT XXm`) + Cruise / Fast speed toggle pill
 *  - Single intuitive 3D "fly where you look" thumbstick (push forward to fly along look direction,
 *    pull back to reverse, tilt left/right to strafe; drag anywhere on screen to steer 360°).
 */
@Composable
fun SkyFlightCluster(
    altitudeMeters: Float,
    onSkyFlightControl: (forward: Float, strafe: Float, vertical: Float, boost: Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    val stickAxes = remember { FloatArray(2) } // [forward, strafe] — non-state to avoid recomposing HUD on drag
    var boostEnabled by remember { mutableStateOf(false) }

    val latestCallback by rememberUpdatedState(onSkyFlightControl)

    fun pushFlightInput(
        fwd: Float = stickAxes[0],
        str: Float = stickAxes[1],
        boost: Boolean = boostEnabled
    ) {
        latestCallback(fwd, str, 0f, boost)
    }

    DisposableEffect(Unit) {
        onDispose {
            latestCallback(0f, 0f, 0f, false)
        }
    }

    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.Start,
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // Top status row: Live Altitude telemetry badge + Cruise/Fast speed toggle
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Surface(
                color = GlassPanelSurface,
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, OceanicCyan.copy(alpha = 0.72f)),
                modifier = Modifier.testTag("sky_fly_altitude_badge")
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.Flight,
                        contentDescription = null,
                        tint = OceanicCyan,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = stringResource(R.string.sky_fly_alt_fmt, altitudeMeters.roundToInt().coerceAtLeast(0)),
                        style = MaterialTheme.typography.labelMedium,
                        color = IceWhite
                    )
                }
            }

            Surface(
                color = if (boostEnabled) BuoySafetyAmber else GlassPanelSurface,
                shape = RoundedCornerShape(16.dp),
                border = BorderStroke(
                    1.dp,
                    if (boostEnabled) BuoySafetyAmber else GlassHairlineBorder
                ),
                modifier = Modifier
                    .testTag("sky_fly_boost_button")
                    .heightIn(min = 48.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .clickable {
                        boostEnabled = !boostEnabled
                        pushFlightInput(boost = boostEnabled)
                    }
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.Bolt,
                        contentDescription = stringResource(R.string.cd_sky_fly_boost),
                        tint = if (boostEnabled) AbyssalSlate else ShallowReefTeal,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = stringResource(
                            if (boostEnabled) R.string.sky_fly_fast else R.string.sky_fly_cruise
                        ),
                        style = MaterialTheme.typography.labelMedium,
                        color = if (boostEnabled) AbyssalSlate else IceWhite,
                        maxLines = 1
                    )
                }
            }
        }

        // Single tactile 3D "fly where you look" flight stick
        SkyVirtualFlightStick(
            boostEnabled = boostEnabled,
            onMoveInput = { fwd, str ->
                stickAxes[0] = fwd
                stickAxes[1] = str
                pushFlightInput(fwd = fwd, str = str)
            }
        )
    }
}

@Composable
private fun SkyVirtualFlightStick(
    boostEnabled: Boolean,
    onMoveInput: (forward: Float, strafe: Float) -> Unit
) {
    val padSize = 124.dp
    val knobRadiusDp = 22.dp
    val density = LocalDensity.current
    val padRadiusPx = with(density) { (padSize / 2).toPx() }
    val knobRadiusPx = with(density) { knobRadiusDp.toPx() }
    val maxTravelPx = (padRadiusPx - knobRadiusPx - with(density) { 6.dp.toPx() }).coerceAtLeast(1f)

    val isDraggingState = remember { mutableStateOf(false) }
    val rawOffsetState = remember { mutableStateOf(Offset.Zero) }
    val latestOnMove by rememberUpdatedState(onMoveInput)

    val cdStick = stringResource(R.string.cd_sky_flight_stick)

    Box(
        modifier = Modifier
            .testTag("sky_flight_stick")
            .size(padSize)
            .clip(CircleShape)
            .semantics { contentDescription = cdStick }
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
                        rawOffsetState.value = clamped
                        val normX = (clamped.x / maxTravelPx).coerceIn(-1f, 1f)
                        val normY = (-clamped.y / maxTravelPx).coerceIn(-1f, 1f)
                        val mag = hypot(normX, normY)
                        if (mag < 0.06f) {
                            latestOnMove(0f, 0f)
                        } else {
                            val rescaled = ((mag - 0.06f) / 0.94f).coerceIn(0f, 1f) / mag
                            latestOnMove(normY * rescaled, normX * rescaled)
                        }
                    }

                    isDraggingState.value = true
                    updateFromPosition(down.position)

                    try {
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!change.pressed) {
                                change.consume()
                                break
                            }
                            change.consume()
                            updateFromPosition(change.position)
                        }
                    } finally {
                        isDraggingState.value = false
                        rawOffsetState.value = Offset.Zero
                        latestOnMove(0f, 0f)
                    }
                }
            }
    ) {
        Canvas(modifier = Modifier.matchParentSize()) {
            val isDragging = isDraggingState.value
            val center = Offset(size.width * 0.5f, size.height * 0.5f)
            val outerR = size.minDimension * 0.5f - 1.5.dp.toPx()
            val offset = if (isDragging) rawOffsetState.value else Offset.Zero
            val knobCenter = center + offset
            val accentColor = if (boostEnabled) BuoySafetyAmber else OceanicCyan

            // Frosted dark glass flight instrument pad
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        DeepHullNavy.copy(alpha = 0.80f),
                        GlassPanelSurface.copy(alpha = 0.88f)
                    ),
                    center = center,
                    radius = outerR
                ),
                radius = outerR,
                center = center
            )

            // Outer bezel ring
            drawCircle(
                color = if (isDragging) accentColor.copy(alpha = 0.90f) else GlassHairlineBorder,
                radius = outerR,
                center = center,
                style = Stroke(width = if (isDragging) 1.8.dp.toPx() else 1.2.dp.toPx())
            )

            // Inner reticle ring
            drawCircle(
                color = GlassHairlineBorder.copy(alpha = 0.48f),
                radius = outerR * 0.55f,
                center = center,
                style = Stroke(width = 1.dp.toPx())
            )

            // Four directional chevrons (forward, backward, left strafe, right strafe)
            val tickColor = SeaMist.copy(alpha = 0.65f)
            val tickInner = outerR - 11.dp.toPx()
            val tickOuter = outerR - 5.dp.toPx()
            val chevHalf = 4.2.dp.toPx()

            val fwdChev = Path().apply {
                moveTo(center.x - chevHalf, center.y - tickInner)
                lineTo(center.x, center.y - tickOuter)
                lineTo(center.x + chevHalf, center.y - tickInner)
            }
            drawPath(
                path = fwdChev,
                color = if (isDragging && offset.y < -6f) accentColor else tickColor,
                style = Stroke(width = 1.6.dp.toPx(), cap = StrokeCap.Round)
            )

            val backChev = Path().apply {
                moveTo(center.x - chevHalf, center.y + tickInner)
                lineTo(center.x, center.y + tickOuter)
                lineTo(center.x + chevHalf, center.y + tickInner)
            }
            drawPath(
                path = backChev,
                color = if (isDragging && offset.y > 6f) accentColor else tickColor,
                style = Stroke(width = 1.6.dp.toPx(), cap = StrokeCap.Round)
            )

            val leftChev = Path().apply {
                moveTo(center.x - tickInner, center.y - chevHalf)
                lineTo(center.x - tickOuter, center.y)
                lineTo(center.x - tickInner, center.y + chevHalf)
            }
            drawPath(
                path = leftChev,
                color = if (isDragging && offset.x < -6f) accentColor else tickColor,
                style = Stroke(width = 1.6.dp.toPx(), cap = StrokeCap.Round)
            )

            val rightChev = Path().apply {
                moveTo(center.x + tickInner, center.y - chevHalf)
                lineTo(center.x + tickOuter, center.y)
                lineTo(center.x + tickInner, center.y + chevHalf)
            }
            drawPath(
                path = rightChev,
                color = if (isDragging && offset.x > 6f) accentColor else tickColor,
                style = Stroke(width = 1.6.dp.toPx(), cap = StrokeCap.Round)
            )

            val offsetLen = hypot(offset.x, offset.y)
            if (offsetLen > 2f) {
                drawLine(
                    color = accentColor.copy(alpha = 0.68f),
                    start = center,
                    end = knobCenter,
                    strokeWidth = 3.dp.toPx(),
                    cap = StrokeCap.Round
                )
            }

            // Floating flight stick knob
            val knobR = knobRadiusDp.toPx()
            drawCircle(
                color = AbyssalSlate.copy(alpha = 0.45f),
                radius = knobR + 2.dp.toPx(),
                center = knobCenter + Offset(0f, 2.dp.toPx())
            )
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        if (isDragging) accentColor.copy(alpha = 0.40f) else DeepHullNavy,
                        AbyssalSlate.copy(alpha = 0.94f)
                    ),
                    center = knobCenter - Offset(knobR * 0.2f, knobR * 0.25f),
                    radius = knobR * 1.25f
                ),
                radius = knobR,
                center = knobCenter
            )
            drawCircle(
                color = accentColor,
                radius = knobR,
                center = knobCenter,
                style = Stroke(width = if (isDragging) 2.2.dp.toPx() else 1.5.dp.toPx())
            )
            drawCircle(
                color = IceWhite,
                radius = 3.5.dp.toPx(),
                center = knobCenter
            )
        }
    }
}
