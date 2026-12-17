package com.msahil432.multitool.ui.screens

import android.content.Context
import android.graphics.BitmapFactory
import android.view.WindowManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.material3.TimePicker
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.foundation.Image as ComposeImage
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.remember
import androidx.lifecycle.viewmodel.compose.viewModel
import com.msahil432.multitool.data.WallpaperItem
import com.msahil432.multitool.data.WallpaperMode
import com.msahil432.multitool.data.WallpaperSettings
import com.msahil432.multitool.data.WallpaperTarget
import com.msahil432.multitool.ui.components.ConfirmDialog
import com.msahil432.multitool.ui.components.EmptyState
import com.msahil432.multitool.ui.components.SectionHeader
import com.msahil432.multitool.ui.theme.MultiToolTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.min
import java.io.File

/**
 * Wallpaper rotation screen: enable switch, mode, shuffle, target, and the photo list (spec 27 §8.2).
 *
 * [onOpenCrop] receives the photo ids for the crop journey.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WallpaperScreen(
    onBack: () -> Unit,
    onOpenCrop: (List<Long>) -> Unit,
    viewModel: WallpaperViewModel = viewModel(factory = WallpaperViewModel.Factory(LocalContext.current))
) {
    val context = LocalContext.current
    val settings by viewModel.settingsState.collectAsState()
    val items by viewModel.items.collectAsState()
    val totalSize by viewModel.totalSizeBytes.collectAsState()
    val remaining by viewModel.remainingSlots.collectAsState(initial = 24)
    val snackbarHost = remember { SnackbarHostState() }
    var pendingRemove by remember { mutableStateOf<WallpaperItemUi?>(null) }
    var timeEditFor by remember { mutableStateOf<WallpaperItemUi?>(null) }

    // Measure the display once so the rotator can render at the right size (spec 27 §4.5).
    LaunchedEffect(Unit) {
        val bounds = context.getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds
        viewModel.onScreenSizeMeasured(min(bounds.width(), bounds.height()), max(bounds.width(), bounds.height()))
    }

    LaunchedEffect(viewModel) {
        viewModel.events.collect { event ->
            when (event) {
                is WallpaperUiEvent.Message -> snackbarHost.showSnackbar(event.text)
                is WallpaperUiEvent.OpenCrop -> onOpenCrop(event.ids)
            }
        }
    }

    val singlePicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) viewModel.onImagesPicked(listOf(uri))
    }
    val multiPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(maxItems = max(remaining, 2))
    ) { uris ->
        if (uris.isNotEmpty()) viewModel.onImagesPicked(uris)
    }
    val request = PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Wallpaper rotation") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.Default.KeyboardArrowDown, contentDescription = "Back")
                    }
                }
            )
        },
        snackbarHost = { SnackbarHost(snackbarHost) }
    ) { padding ->
        WallpaperContent(
            modifier = Modifier.padding(padding),
            settings = settings,
            photos = items,
            totalSizeBytes = totalSize,
            remaining = remaining,
            onEnabled = viewModel::setEnabled,
            onMode = viewModel::setMode,
            onTarget = viewModel::setTarget,
            onShuffle = viewModel::setShuffle,
            onAddPhotos = {
                if (remaining == 1) singlePicker.launch(request) else multiPicker.launch(request)
            },
            onMoveUp = viewModel::moveUp,
            onMoveDown = viewModel::moveDown,
            onCrop = viewModel::editCrop,
            onRemove = { pendingRemove = it },
            onEditTime = { timeEditFor = it },
            onResetTimes = viewModel::resetCustomToEqualSplit,
            onApplyNow = viewModel::applyNow
        )
    }

    pendingRemove?.let { ui ->
        ConfirmDialog(
            title = "Remove photo?",
            text = "Its copy will be deleted from the app. Your original in Gallery is not affected.",
            confirmLabel = "Remove",
            onConfirm = {
                viewModel.remove(ui)
                pendingRemove = null
            },
            onDismiss = { pendingRemove = null }
        )
    }

    timeEditFor?.let { ui ->
        TimeEditDialog(
            initialMinute = ui.item.customStartMinute ?: 0,
            onConfirm = { minute ->
                viewModel.setCustomStart(ui.item.id, minute)
                timeEditFor = null
            },
            onDismiss = { timeEditFor = null }
        )
    }
}

/**
 * Stateless body of the wallpaper screen, so previews can show any state without a ViewModel.
 */
@Composable
fun WallpaperContent(
    modifier: Modifier = Modifier,
    settings: WallpaperSettings,
    photos: List<WallpaperItemUi>,
    totalSizeBytes: Long,
    remaining: Int,
    onEnabled: (Boolean) -> Unit,
    onMode: (WallpaperMode) -> Unit,
    onTarget: (WallpaperTarget) -> Unit,
    onShuffle: (Boolean) -> Unit,
    onAddPhotos: () -> Unit,
    onMoveUp: (Long) -> Unit,
    onMoveDown: (Long) -> Unit,
    onCrop: (Long) -> Unit,
    onRemove: (WallpaperItemUi) -> Unit,
    onEditTime: (WallpaperItemUi) -> Unit,
    onResetTimes: () -> Unit,
    onApplyNow: () -> Unit
) {
    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = 24.dp)
    ) {
        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(enabled = photos.isNotEmpty()) { onEnabled(!settings.enabled) }
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Rotate wallpaper", style = MaterialTheme.typography.titleMedium)
                    Text(
                        if (photos.isEmpty()) "Add at least one photo first" else "Change the wallpaper automatically",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = settings.enabled,
                    enabled = photos.isNotEmpty(),
                    onCheckedChange = onEnabled,
                    modifier = Modifier.semantics { contentDescription = "Rotate wallpaper" }
                )
            }
        }

        item { SectionHeader(title = "Mode") }
        items(WallpaperMode.entries) { mode ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onMode(mode) }
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                RadioButton(selected = settings.mode == mode, onClick = { onMode(mode) })
                Column(Modifier.padding(start = 8.dp)) {
                    Text(modeTitle(mode), style = MaterialTheme.typography.bodyLarge)
                    Text(
                        modeHelp(mode, photos.size),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        if (settings.mode != WallpaperMode.CUSTOM) {
            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onShuffle(!settings.shuffle) }
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Shuffle", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                    Switch(checked = settings.shuffle, onCheckedChange = onShuffle)
                }
            }
        }

        item { SectionHeader(title = "Apply to") }
        item {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                WallpaperTarget.entries.forEach { target ->
                    FilterChip(
                        selected = settings.target == target,
                        onClick = { onTarget(target) },
                        label = { Text(targetLabel(target)) }
                    )
                }
            }
        }

        item { SectionHeader(title = "Photos (${photos.size}/24 · ${formatMegabytes(totalSizeBytes)})") }
        item {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Button(onClick = onAddPhotos, enabled = remaining > 0) {
                    Icon(Icons.Default.Add, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text("Add photos")
                }
                Spacer(Modifier.weight(1f))
                if (settings.mode == WallpaperMode.CUSTOM) {
                    TextButton(onClick = onResetTimes, enabled = photos.isNotEmpty()) {
                        Icon(Icons.Default.Refresh, contentDescription = null)
                        Spacer(Modifier.width(4.dp))
                        Text("Reset times")
                    }
                }
            }
        }

        if (photos.isEmpty()) {
            item {
                EmptyState(
                    icon = Icons.Default.Image,
                    title = "No photos yet",
                    message = "Pick up to 24 photos. Each one is copied into the app and can be cropped."
                )
            }
        }

        itemsIndexed(photos, key = { _, ui -> ui.item.id }) { index, ui ->
            PhotoRow(
                index = index,
                count = photos.size,
                ui = ui,
                customMode = settings.mode == WallpaperMode.CUSTOM,
                onMoveUp = { onMoveUp(ui.item.id) },
                onMoveDown = { onMoveDown(ui.item.id) },
                onCrop = { onCrop(ui.item.id) },
                onRemove = { onRemove(ui) },
                onEditTime = { onEditTime(ui) }
            )
        }

        item {
            Spacer(Modifier.height(16.dp))
            Button(
                onClick = onApplyNow,
                enabled = photos.isNotEmpty(),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)
            ) { Text("Apply now") }
        }
    }
}

/** One photo in the list: thumbnail, position, schedule and actions. */
@Composable
private fun PhotoRow(
    index: Int,
    count: Int,
    ui: WallpaperItemUi,
    customMode: Boolean,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onCrop: () -> Unit,
    onRemove: () -> Unit,
    onEditTime: () -> Unit
) {
    val position = index + 1
    Card(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
        shape = RoundedCornerShape(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Thumbnail(file = ui.thumbFile, key = ui.item.thumbFileName, missing = ui.fileMissing)
            Column(Modifier.weight(1f).padding(horizontal = 8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Photo $position", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    if (ui.isShowingNow) {
                        Spacer(Modifier.width(8.dp))
                        Text(
                            "Now showing",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
                if (ui.fileMissing) {
                    Text(
                        "File missing, remove and re-add",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                } else if (customMode) {
                    TextButton(onClick = onEditTime, contentPadding = PaddingValues(0.dp)) {
                        Text(ui.scheduleLabel, style = MaterialTheme.typography.bodySmall)
                    }
                } else {
                    Text(
                        ui.scheduleLabel,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            if (!customMode) {
                IconButton(onClick = onMoveUp, enabled = index > 0) {
                    Icon(Icons.Default.KeyboardArrowUp, contentDescription = "Move photo $position up")
                }
                IconButton(onClick = onMoveDown, enabled = index < count - 1) {
                    Icon(Icons.Default.KeyboardArrowDown, contentDescription = "Move photo $position down")
                }
            }
            if (!ui.fileMissing) {
                IconButton(onClick = onCrop) {
                    Icon(Icons.Default.Edit, contentDescription = "Crop photo $position")
                }
            }
            IconButton(onClick = onRemove) {
                Icon(Icons.Default.Delete, contentDescription = "Remove photo $position")
            }
        }
    }
}

/** Shows a 56 dp rounded thumbnail, or a placeholder when the file is missing. */
@Composable
private fun Thumbnail(file: File, key: String, missing: Boolean) {
    val bitmap by produceState<ImageBitmap?>(initialValue = null, key1 = key, key2 = missing) {
        value = if (missing) null else withContext(Dispatchers.IO) {
            BitmapFactory.decodeFile(file.absolutePath)?.asImageBitmap()
        }
    }
    Box(
        modifier = Modifier
            .size(56.dp)
            .padding(0.dp),
        contentAlignment = Alignment.Center
    ) {
        val loaded = bitmap
        if (loaded != null) {
            ComposeImage(
                bitmap = loaded,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        } else {
            Icon(
                Icons.Default.Image,
                contentDescription = if (missing) "Image file missing" else null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/** Dialog with the Material 3 time picker for editing a CUSTOM slot time. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TimeEditDialog(initialMinute: Int, onConfirm: (Int) -> Unit, onDismiss: () -> Unit) {
    val state = rememberTimePickerState(
        initialHour = initialMinute / 60,
        initialMinute = initialMinute % 60,
        is24Hour = android.text.format.DateFormat.is24HourFormat(LocalContext.current)
    )
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Start time") },
        text = { TimePicker(state = state) },
        confirmButton = {
            TextButton(onClick = { onConfirm(state.hour * 60 + state.minute) }) { Text("Set") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

/** Human-readable mode name. */
private fun modeTitle(mode: WallpaperMode): String = when (mode) {
    WallpaperMode.UNLOCK -> "On unlock"
    WallpaperMode.HOURLY -> "Every hour"
    WallpaperMode.EQUAL_SPLIT -> "Equal parts of the day"
    WallpaperMode.CUSTOM -> "Custom times"
}

/** One-line explanation for each mode, using the photo count where it helps. */
private fun modeHelp(mode: WallpaperMode, count: Int): String = when (mode) {
    WallpaperMode.UNLOCK -> "Next photo on each unlock, at most every 15 minutes"
    WallpaperMode.HOURLY -> "Next photo at the top of every hour"
    WallpaperMode.EQUAL_SPLIT -> if (count > 0) "Every ${24 / count} h with $count photos" else "Day split evenly across your photos"
    WallpaperMode.CUSTOM -> "Set a start time for each photo"
}

/** Short label for a target chip. */
private fun targetLabel(target: WallpaperTarget): String = when (target) {
    WallpaperTarget.HOME -> "Home"
    WallpaperTarget.LOCK -> "Lock"
    WallpaperTarget.BOTH -> "Both"
}

/** Formats bytes as whole megabytes, e.g. "312 MB". */
private fun formatMegabytes(bytes: Long): String = "${bytes / (1024 * 1024)} MB"

@Preview(showBackground = true, name = "Wallpaper Empty Light")
@Composable
private fun WallpaperContentEmptyPreviewLight() {
    MultiToolTheme {
        WallpaperContent(
            settings = WallpaperSettings(),
            photos = emptyList(),
            totalSizeBytes = 0,
            remaining = 24,
            onEnabled = {}, onMode = {}, onTarget = {}, onShuffle = {}, onAddPhotos = {},
            onMoveUp = {}, onMoveDown = {}, onCrop = {}, onRemove = {}, onEditTime = {},
            onResetTimes = {}, onApplyNow = {}
        )
    }
}

@Preview(showBackground = true, name = "Wallpaper Custom Dark", uiMode = android.content.res.Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun WallpaperContentCustomPreviewDark() {
    MultiToolTheme {
        WallpaperContent(
            settings = WallpaperSettings(enabled = true, mode = WallpaperMode.CUSTOM),
            photos = listOf(
                previewRow(1, "08:00 – 20:00", showing = true),
                previewRow(2, "20:00 – 08:00", showing = false, missing = true)
            ),
            totalSizeBytes = 120L * 1024 * 1024,
            remaining = 22,
            onEnabled = {}, onMode = {}, onTarget = {}, onShuffle = {}, onAddPhotos = {},
            onMoveUp = {}, onMoveDown = {}, onCrop = {}, onRemove = {}, onEditTime = {},
            onResetTimes = {}, onApplyNow = {}
        )
    }
}

/** Builds a fake list row for previews. */
private fun previewRow(id: Long, label: String, showing: Boolean, missing: Boolean = false) = WallpaperItemUi(
    item = WallpaperItem(
        id = id, fileName = "p$id.jpg", thumbFileName = "t$id.jpg", position = (id - 1).toInt(),
        customStartMinute = 480, rawWidthPx = 1, rawHeightPx = 1, exifOrientation = 1,
        cropLeft = 0f, cropTop = 0f, cropRight = 1f, cropBottom = 1f, sizeBytes = 1, addedAt = 0
    ),
    thumbFile = File("missing-$id.jpg"),
    fileMissing = missing,
    isShowingNow = showing,
    scheduleLabel = label
)
