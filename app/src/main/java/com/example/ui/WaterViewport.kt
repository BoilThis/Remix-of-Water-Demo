package com.example.ui

import android.opengl.GLSurfaceView
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.engine.gl.WaterEngineRenderer
import com.example.engine.model.CameraViewMode
import com.example.engine.model.TouchMode
import kotlin.math.abs

/**
 * Full-screen OpenGL ES 3.0 viewport hosted in Jetpack Compose with proper lifecycle
 * management and dual-mode multi-touch gestures (Orbit/Pinch/Double-Tap, Sky Free-Look, OR Water Stir).
 */
@Composable
fun WaterViewport(
    renderer: WaterEngineRenderer,
    touchMode: TouchMode,
    cameraViewMode: CameraViewMode = CameraViewMode.ORBIT,
    onOrbit: (Float, Float) -> Unit,
    onZoom: (Float) -> Unit,
    onStir: (Float, Float, Float, Float) -> Unit,
    onResetCamera: () -> Unit,
    modifier: Modifier = Modifier
) {
    val lifecycleOwner = LocalLifecycleOwner.current
    var glSurfaceView: GLSurfaceView? = remember { null }
    var viewportSize by remember { androidx.compose.runtime.mutableStateOf(IntSize(1, 1)) }
    var lastTapTimeMs by remember { mutableLongStateOf(0L) }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> glSurfaceView?.onResume()
                Lifecycle.Event.ON_PAUSE -> glSurfaceView?.onPause()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            glSurfaceView?.onPause()
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .testTag("water_3d_viewport")
            .onSizeChanged { size ->
                if (size.width > 0 && size.height > 0) viewportSize = size
            }
            .pointerInput(touchMode, cameraViewMode) {
                val isSkyFly = cameraViewMode == CameraViewMode.SKY_FLY
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val w = viewportSize.width.coerceAtLeast(1).toFloat()
                    val h = viewportSize.height.coerceAtLeast(1).toFloat()
                    val downTime = System.currentTimeMillis()
                    var totalMove = 0f

                    if (!isSkyFly && touchMode == TouchMode.STIR_WATER) {
                        onStir(down.position.x / w, down.position.y / h, 0f, 0f)
                    }

                    var lastStirTime = downTime
                    while (true) {
                        val event = awaitPointerEvent()
                        val pressedCount = event.changes.count { it.pressed }
                        if (pressedCount == 0) break

                        val zoom = event.calculateZoom()
                        val pan = event.calculatePan()
                        totalMove += abs(pan.x) + abs(pan.y)

                        if (pressedCount >= 2) {
                            if (abs(zoom - 1f) > 0.004f) {
                                onZoom(zoom)
                            }
                            if (abs(pan.x) > 0.5f || abs(pan.y) > 0.5f) {
                                onOrbit(pan.x / w, pan.y / h)
                            }
                        } else {
                            val change = event.changes.first()
                            val delta = change.position - change.previousPosition
                            if (isSkyFly || touchMode == TouchMode.ORBIT_CAMERA) {
                                if (abs(delta.x) > 0.2f || abs(delta.y) > 0.2f) {
                                    onOrbit(delta.x / w, delta.y / h)
                                }
                            } else {
                                val now = System.currentTimeMillis()
                                if (now - lastStirTime >= 55L && (abs(delta.x) > 1.5f || abs(delta.y) > 1.5f)) {
                                    lastStirTime = now
                                    onStir(
                                        change.position.x / w,
                                        change.position.y / h,
                                        delta.x / w,
                                        delta.y / h
                                    )
                                }
                            }
                        }
                        event.changes.forEach { it.consume() }
                    }

                    // Double-tap resets camera cleanly in Orbit mode (disabled in Sky Free-Flight)
                    if (!isSkyFly && touchMode == TouchMode.ORBIT_CAMERA && totalMove < 18f) {
                        val upTime = System.currentTimeMillis()
                        if (upTime - lastTapTimeMs < 320L) {
                            onResetCamera()
                            lastTapTimeMs = 0L
                        } else {
                            lastTapTimeMs = upTime
                        }
                    }
                }
            }
    ) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { context ->
                GLSurfaceView(context).apply {
                    setEGLContextClientVersion(3)
                    setEGLConfigChooser(8, 8, 8, 8, 24, 0)
                    preserveEGLContextOnPause = true
                    setRenderer(renderer)
                    renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY
                    glSurfaceView = this
                }
            }
        )
    }
}
