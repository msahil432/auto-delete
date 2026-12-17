package com.msahil432.multitool.ui.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowLeft
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import com.msahil432.multitool.wallpaper.CropMath
import com.msahil432.multitool.wallpaper.NormRect
import kotlin.math.roundToInt

/**
 * Crop journey screen: the user frames each photo with the same shape as their screen (spec 27 §8.3).
 *
 * [onDone] is called once the journey finishes or is closed.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WallpaperCropScreen(
    onDone: () -> Unit,
    viewModel: WallpaperCropViewModel
) {
    val state by viewModel.state.collectAsState()
    LaunchedEffect(state.finished) {
        if (state.finished) onDone()
    }
    WallpaperCropContent(
        state = state,
        onSave = viewModel::save,
        onSkip = viewModel::skip,
        onBack = viewModel::back,
        onClose = onDone
    )
}

/**
 * Stateless crop body: the frame shows exactly what will be set as wallpaper.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WallpaperCropContent(
    state: CropUiState,
    onSave: (NormRect) -> Unit,
    onSkip: () -> Unit,
    onBack: () -> Unit,
    onClose: () -> Unit
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Crop photo ${state.index + 1} of ${state.total}") },
                navigationIcon = {
                    IconButton(onClick = onClose) { Icon(Icons.Default.Close, contentDescription = "Close crop") }
                }
            )
        }
    ) { padding ->
        val preview = state.preview
        if (preview == null || state.screenW <= 0 || state.screenH <= 0) {
            Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                Text("Loading photo…", style = MaterialTheme.typography.bodyMedium)
            }
            return@Scaffold
        }

        // Transform state in frame pixels: the image is drawn at [scale] with its top-left at (offsetX, offsetY).
        var frame by remember { mutableStateOf(IntSize.Zero) }
        var scale by remember(preview) { mutableFloatStateOf(1f) }
        var offsetX by remember(preview) { mutableFloatStateOf(0f) }
        var offsetY by remember(preview) { mutableFloatStateOf(0f) }
        var ready by remember(preview) { mutableStateOf(false) }

        val stored = state.storedRect ?: NormRect(0f, 0f, 1f, 1f)
        val defaultRect = state.defaultRect ?: stored

        fun applyRect(rect: NormRect) {
            if (frame.width <= 0) return
            val (s, x, y) = CropMath.transformFromRect(
                rect, frame.width.toFloat(), frame.height.toFloat(), preview.width, preview.height
            )
            scale = s
            offsetX = CropMath.clampOffset(x, frame.width.toFloat(), s * preview.width)
            offsetY = CropMath.clampOffset(y, frame.height.toFloat(), s * preview.height)
            ready = true
        }

        LaunchedEffect(frame, preview) { applyRect(stored) }

        Column(
            modifier = Modifier.fillMaxSize().padding(padding).padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                "Pinch to zoom and drag to frame. This is exactly what will be set as the wallpaper.",
                style = MaterialTheme.typography.bodyMedium,
                textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Box(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentAlignment = Alignment.Center
            ) {
                Canvas(
                    modifier = Modifier
                        .fillMaxHeight()
                        .aspectRatio(state.screenW / state.screenH.toFloat())
                        .onSizeChanged { frame = it }
                        .pointerInput(preview) {
                            detectTransformGestures { centroid, pan, zoom, _ ->
                                val fw = frame.width.toFloat()
                                val fh = frame.height.toFloat()
                                val minScale = CropMath.minScale(fw, fh, preview.width, preview.height)
                                val newScale = (scale * zoom).coerceIn(minScale, minScale * 5f)
                                val factor = newScale / scale
                                val nx = centroid.x - (centroid.x - offsetX) * factor + pan.x
                                val ny = centroid.y - (centroid.y - offsetY) * factor + pan.y
                                scale = newScale
                                offsetX = CropMath.clampOffset(nx, fw, newScale * preview.width)
                                offsetY = CropMath.clampOffset(ny, fh, newScale * preview.height)
                            }
                        }
                        .semantics { contentDescription = "Crop frame" }
                ) {
                    if (ready) {
                        drawImage(
                            image = preview.asImageBitmap(),
                            dstOffset = IntOffset(offsetX.roundToInt(), offsetY.roundToInt()),
                            dstSize = IntSize(
                                (scale * preview.width).roundToInt(),
                                (scale * preview.height).roundToInt()
                            )
                        )
                    }
                    drawRect(
                        color = androidx.compose.ui.graphics.Color.White.copy(alpha = 0.8f),
                        style = Stroke(width = 2.dp.toPx())
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedButton(onClick = onBack, enabled = state.index > 0) {
                    Icon(Icons.Default.KeyboardArrowLeft, contentDescription = null)
                    Text("Back")
                }
                OutlinedButton(onClick = { applyRect(defaultRect) }) {
                    Icon(Icons.Default.Refresh, contentDescription = null)
                    Spacer(Modifier.width(4.dp))
                    Text("Reset")
                }
                Spacer(Modifier.weight(1f))
                OutlinedButton(onClick = onSkip) { Text("Skip") }
                Button(onClick = {
                    if (frame.width > 0) {
                        onSave(
                            CropMath.rectFromTransform(
                                scale, offsetX, offsetY,
                                frame.width.toFloat(), frame.height.toFloat(),
                                preview.width, preview.height
                            )
                        )
                    }
                }) {
                    Text(if (state.index + 1 >= state.total) "Done" else "Next")
                }
            }
        }
    }
}
