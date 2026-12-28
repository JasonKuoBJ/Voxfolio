@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package com.jasonkuo.dailyrecorder.ui

import android.content.res.Configuration
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.ZoomIn
import androidx.compose.material.icons.filled.ZoomOut
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.jasonkuo.dailyrecorder.R
import com.jasonkuo.dailyrecorder.audio.AacCodec
import com.jasonkuo.dailyrecorder.audio.WavFile
import com.jasonkuo.dailyrecorder.data.PlaybackOutput
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

private enum class TrimHandle { START, END }

@Composable
fun TrimScreen(vm: AppViewModel, file: File, onBack: () -> Unit) {
    val context = LocalContext.current
    val snackbar = rememberMessageSnackbar(vm)
    val playerState by vm.player.state.collectAsStateWithLifecycle()
    val playbackOutput by vm.playbackOutput.collectAsStateWithLifecycle()

    var loadingMeta by remember { mutableStateOf(true) }
    var duration by remember { mutableStateOf(0L) }
    var loadingPeaks by remember { mutableStateOf(true) }
    var peaks by remember { mutableStateOf(FloatArray(0)) }
    var range by remember { mutableStateOf(0f..1f) }
    var activeHandle by remember { mutableStateOf<TrimHandle?>(null) }
    var zoom by remember { mutableFloatStateOf(1f) }
    var viewStart by remember { mutableFloatStateOf(0f) }
    var gainDb by remember { mutableIntStateOf(0) }
    var confirmOverwrite by remember { mutableStateOf(false) }

    LaunchedEffect(file) {
        val isWav = file.extension.equals("wav", ignoreCase = true)
        // 第一步：毫秒级读取时长，立刻展示剪裁界面
        val dur = withContext(Dispatchers.IO) {
            if (isWav) WavFile.readInfo(file)?.takeIf { it.isPcm16 }?.durationMs ?: 0L
            else AacCodec.readDurationMs(file)
        }
        duration = dur
        loadingMeta = false
        if (dur <= 0L) {
            loadingPeaks = false
            return@LaunchedEffect
        }
        // 第二步：零磁盘写入高速提取波形峰值
        val buckets = (dur / 50L).coerceIn(400L, 2400L).toInt()
        val p = withContext(Dispatchers.IO) {
            if (isWav) WavFile.peaks(file, buckets)
            else AacCodec.extractPeaks(file, buckets)
        }
        peaks = p
        loadingPeaks = false
    }
    DisposableEffect(Unit) { onDispose { vm.player.stop() } }

    val startMs = (range.start * duration).toLong()
    val endMs = (range.endInclusive * duration).toLong()
    val previewing = playerState.file == file && playerState.isPlaying

    val visibleSpan = 1f / zoom
    val maxViewStart = (1f - visibleSpan).coerceAtLeast(0f)
    if (viewStart > maxViewStart) viewStart = maxViewStart

    fun applyZoom(newZoom: Float, focusFrac: Float) {
        val clamped = newZoom.coerceIn(1f, 20f)
        val newSpan = 1f / clamped
        val newStart = (focusFrac - newSpan / 2f).coerceIn(0f, (1f - newSpan).coerceAtLeast(0f))
        zoom = clamped
        viewStart = newStart
    }

    fun focusOnHandle(handle: TrimHandle) {
        activeHandle = handle
        val pos = if (handle == TrimHandle.START) range.start else range.endInclusive
        if (zoom > 1f) {
            val span = 1f / zoom
            viewStart = (pos - span / 2f).coerceIn(0f, (1f - span).coerceAtLeast(0f))
        }
    }

    fun nudgeStart(deltaMs: Long) {
        if (duration <= 0) return
        activeHandle = TrimHandle.START
        val s = (range.start + deltaMs.toFloat() / duration).coerceIn(0f, range.endInclusive)
        range = s..range.endInclusive
        if (zoom > 1f) {
            val span = 1f / zoom
            if (s < viewStart || s > viewStart + span) {
                viewStart = (s - span / 2f).coerceIn(0f, (1f - span).coerceAtLeast(0f))
            }
        }
    }

    fun nudgeEnd(deltaMs: Long) {
        if (duration <= 0) return
        activeHandle = TrimHandle.END
        val e = (range.endInclusive + deltaMs.toFloat() / duration).coerceIn(range.start, 1f)
        range = range.start..e
        if (zoom > 1f) {
            val span = 1f / zoom
            if (e < viewStart || e > viewStart + span) {
                viewStart = (e - span / 2f).coerceIn(0f, (1f - span).coerceAtLeast(0f))
            }
        }
    }

    val isLandscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val topBarHeight = if (isLandscape) 44.dp else TopAppBarDefaults.TopAppBarExpandedHeight

    Scaffold(
        topBar = {
            TopAppBar(
                expandedHeight = topBarHeight,
                title = {
                    if (isLandscape && duration > 0L) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                file.nameWithoutExtension,
                                style = MaterialTheme.typography.titleMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                            Text(
                                "${formatPrecise(duration)} · ${file.extension.uppercase()}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                            )
                        }
                    } else {
                        Text(stringResource(R.string.trim_title))
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.common_back))
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        if (loadingMeta) {
            Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
            return@Scaffold
        }
        if (duration <= 0L) {
            Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                Text(stringResource(R.string.trim_unreadable))
            }
            return@Scaffold
        }

        val waveformSection: @Composable (Dp) -> Unit = { waveHeight ->
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(
                    onClick = {
                        val anchor = when (activeHandle) {
                            TrimHandle.START -> range.start
                            TrimHandle.END -> range.endInclusive
                            null -> viewStart + visibleSpan / 2f
                        }
                        applyZoom(zoom / 1.6f, anchor)
                    },
                    enabled = zoom > 1.01f,
                    modifier = Modifier.size(36.dp),
                ) {
                    Icon(Icons.Filled.ZoomOut, contentDescription = stringResource(R.string.trim_zoom_out))
                }
                TextButton(
                    onClick = { zoom = 1f; viewStart = 0f },
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                ) {
                    Text(String.format(Locale.US, "%.1f×", zoom))
                }
                IconButton(
                    onClick = {
                        val anchor = when (activeHandle) {
                            TrimHandle.START -> range.start
                            TrimHandle.END -> range.endInclusive
                            null -> (range.start + range.endInclusive) / 2f
                        }
                        applyZoom(zoom * 1.6f, anchor)
                    },
                    enabled = zoom < 19.9f,
                    modifier = Modifier.size(36.dp),
                ) {
                    Icon(Icons.Filled.ZoomIn, contentDescription = stringResource(R.string.trim_zoom_in))
                }
                Spacer(Modifier.weight(1f))
                val winStartMs = (viewStart * duration).toLong()
                val winEndMs = ((viewStart + visibleSpan).coerceAtMost(1f) * duration).toLong()
                Text(
                    "${formatPrecise(winStartMs)} – ${formatPrecise(winEndMs)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Box(Modifier.fillMaxWidth()) {
                InteractiveWaveform(
                    peaks = peaks,
                    range = range,
                    viewStart = viewStart,
                    zoom = zoom,
                    activeHandle = activeHandle,
                    playhead = if (playerState.file == file && duration > 0) playerState.positionMs.toFloat() / duration else null,
                    onRangeChange = { range = it },
                    onActiveHandleChange = { activeHandle = it },
                    onViewportChange = { newZoom, newStart ->
                        zoom = newZoom
                        viewStart = newStart
                    },
                    modifier = Modifier.fillMaxWidth().height(waveHeight),
                )
                if (loadingPeaks) {
                    CircularProgressIndicator(
                        modifier = Modifier.align(Alignment.Center).size(28.dp),
                        strokeWidth = 2.5.dp,
                    )
                }
                activeHandle?.let { handle ->
                    val label = if (handle == TrimHandle.START) {
                        "${stringResource(R.string.trim_start)} ${formatPrecise(startMs)}"
                    } else {
                        "${stringResource(R.string.trim_end)} ${formatPrecise(endMs)}"
                    }
                    Surface(
                        color = MaterialTheme.colorScheme.tertiary,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .align(if (handle == TrimHandle.START) Alignment.TopStart else Alignment.TopEnd)
                            .padding(8.dp),
                    ) {
                        Text(
                            label,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onTertiary,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                        )
                    }
                }
            }

            if (zoom > 1.01f) {
                OverviewBar(
                    range = range,
                    viewStart = viewStart,
                    visibleSpan = visibleSpan,
                    modifier = Modifier.fillMaxWidth().height(12.dp),
                )
            }

            Text(
                stringResource(R.string.trim_zoom_hint),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            RangeSlider(
                value = range,
                onValueChange = { next ->
                    val dStart = abs(next.start - range.start)
                    val dEnd = abs(next.endInclusive - range.endInclusive)
                    if (dStart > dEnd) activeHandle = TrimHandle.START
                    else if (dEnd > dStart) activeHandle = TrimHandle.END
                    range = next
                },
                valueRange = 0f..1f,
                startThumb = { RangeThumb(active = activeHandle == TrimHandle.START) },
                endThumb = { RangeThumb(active = activeHandle == TrimHandle.END) },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
            )
        }

        val controlsSection: @Composable () -> Unit = {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                HandleCard(
                    title = stringResource(R.string.trim_start),
                    timeText = formatPrecise(startMs),
                    active = activeHandle == TrimHandle.START,
                    onSelect = { focusOnHandle(TrimHandle.START) },
                    onNudgeMinus1s = { nudgeStart(-1000) },
                    onNudgeMinusSmall = { nudgeStart(-300) },
                    onNudgePlusSmall = { nudgeStart(300) },
                    onNudgePlus1s = { nudgeStart(1000) },
                    modifier = Modifier.weight(1f),
                )
                HandleCard(
                    title = stringResource(R.string.trim_end),
                    timeText = formatPrecise(endMs),
                    active = activeHandle == TrimHandle.END,
                    onSelect = { focusOnHandle(TrimHandle.END) },
                    onNudgeMinus1s = { nudgeEnd(-1000) },
                    onNudgeMinusSmall = { nudgeEnd(-300) },
                    onNudgePlusSmall = { nudgeEnd(300) },
                    onNudgePlus1s = { nudgeEnd(1000) },
                    modifier = Modifier.weight(1f),
                )
            }

            Text(
                stringResource(R.string.trim_keep_segment, formatPrecise(endMs - startMs)),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.primary,
            )

            // 剪裁音量增益（支持实时试听与导出软限幅放大）
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    stringResource(R.string.trim_gain_label),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                val chipColors = strongFilterChipColors()
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(0.dp),
                ) {
                    listOf(0, 6, 12, 16, 20, 24).forEach { db ->
                        FilterChip(
                            selected = gainDb == db,
                            onClick = {
                                gainDb = db
                                if (previewing) vm.player.setPreviewGainDb(db.toFloat())
                            },
                            label = {
                                Text(
                                    if (db == 0) stringResource(R.string.trim_gain_original) else "+$db dB",
                                    maxLines = 1,
                                )
                            },
                            colors = chipColors,
                        )
                    }
                }
            }

            if (previewing && endMs > startMs) {
                var previewDrag by remember { mutableStateOf<Float?>(null) }
                val segLen = (endMs - startMs).coerceAtLeast(1L)
                val liveFraction = ((playerState.positionMs - startMs).toFloat() / segLen.toFloat()).coerceIn(0f, 1f)
                val sliderFraction = previewDrag ?: liveFraction
                val shownMs = startMs + (sliderFraction * segLen).toLong()
                Column(Modifier.fillMaxWidth()) {
                    Slider(
                        value = sliderFraction,
                        onValueChange = { previewDrag = it },
                        onValueChangeFinished = {
                            previewDrag?.let { f ->
                                val target = (startMs + (f * segLen).toLong()).coerceIn(startMs, endMs)
                                vm.player.seekTo(target)
                            }
                            previewDrag = null
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(
                            formatPrecise(shownMs),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Text(
                            formatPrecise(endMs),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                FilledTonalButton(
                    onClick = {
                        if (previewing) vm.player.stop()
                        else vm.player.play(file, startMs, endMs, gainDb = gainDb.toFloat())
                    },
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(if (previewing) Icons.Filled.Stop else Icons.Filled.PlayArrow, null)
                    Spacer(Modifier.width(6.dp))
                    Text(
                        stringResource(if (previewing) R.string.trim_preview_stop else R.string.trim_preview_start),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                val outputIcon = if (playbackOutput == PlaybackOutput.BLUETOOTH) {
                    Icons.Filled.Bluetooth
                } else {
                    Icons.AutoMirrored.Filled.VolumeUp
                }
                if (playbackOutput == PlaybackOutput.BLUETOOTH) {
                    FilledTonalButton(
                        onClick = vm::togglePlaybackOutput,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                    ) {
                        Icon(outputIcon, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(stringResource(playbackOutput.chipLabelRes), maxLines = 1)
                    }
                } else {
                    OutlinedButton(
                        onClick = vm::togglePlaybackOutput,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                    ) {
                        Icon(outputIcon, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(stringResource(playbackOutput.chipLabelRes), maxLines = 1)
                    }
                }
                val speedLabel = if (playerState.speed == 1.0f || playerState.speed == 2.0f) {
                    "${playerState.speed.toInt()}.0×"
                } else {
                    String.format(Locale.US, "%.1f×", playerState.speed)
                }
                val cycleSpeed: () -> Unit = {
                    val next = when {
                        playerState.speed < 1.25f -> 1.5f
                        playerState.speed < 1.75f -> 2.0f
                        else -> 1.0f
                    }
                    vm.player.setSpeed(next)
                }
                if (playerState.speed != 1.0f) {
                    FilledTonalButton(
                        onClick = cycleSpeed,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                    ) {
                        Text(speedLabel)
                    }
                } else {
                    OutlinedButton(
                        onClick = cycleSpeed,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                    ) {
                        Text(speedLabel)
                    }
                }
            }

            Spacer(Modifier.height(4.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(onClick = { confirmOverwrite = true }, modifier = Modifier.weight(1f)) {
                    Text(stringResource(R.string.trim_overwrite))
                }
                Button(
                    onClick = { vm.trim(file, startMs, endMs, overwrite = false, gainDb = gainDb.toFloat(), onDone = onBack) },
                    modifier = Modifier.weight(1f),
                ) {
                    Text(stringResource(R.string.trim_save_copy))
                }
            }
        }

        BoxWithConstraints(Modifier.fillMaxSize().padding(padding)) {
            val isWide = maxWidth >= 600.dp
            if (isWide) {
                val waveHeight = if (maxHeight < 460.dp) 136.dp else 210.dp
                val leftScroll = rememberScrollState()
                val rightScroll = rememberScrollState()
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    Column(
                        modifier = Modifier
                            .weight(1.25f)
                            .fillMaxHeight()
                            .verticalScrollbar(leftScroll)
                            .verticalScroll(leftScroll),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (!isLandscape) {
                            Text(
                                file.nameWithoutExtension,
                                style = MaterialTheme.typography.titleMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                stringResource(R.string.trim_total_duration, formatPrecise(duration), file.extension.uppercase()),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        waveformSection(waveHeight)
                    }
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .verticalScrollbar(rightScroll)
                            .verticalScroll(rightScroll),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        controlsSection()
                    }
                }
            } else {
                val portraitScroll = rememberScrollState()
                Column(
                    Modifier
                        .fillMaxSize()
                        .verticalScrollbar(portraitScroll)
                        .verticalScroll(portraitScroll)
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(file.nameWithoutExtension, style = MaterialTheme.typography.titleLarge)
                    Text(
                        stringResource(R.string.trim_total_duration, formatPrecise(duration), file.extension.uppercase()),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    waveformSection(176.dp)
                    controlsSection()
                }
            }
        }
    }

    if (confirmOverwrite) {
        ConfirmDialog(
            title = stringResource(R.string.trim_overwrite_title),
            message = stringResource(R.string.trim_overwrite_message, formatPrecise(startMs), formatPrecise(endMs)),
            confirmText = stringResource(R.string.trim_overwrite_confirm),
            onDismiss = { confirmOverwrite = false },
            onConfirm = { vm.trim(file, startMs, endMs, overwrite = true, gainDb = gainDb.toFloat(), onDone = onBack) },
        )
    }
}

@Composable
private fun RangeThumb(active: Boolean) {
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = if (active) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.primary,
        shadowElevation = 3.dp,
        border = BorderStroke(1.5.dp, MaterialTheme.colorScheme.surface),
        modifier = Modifier
            .width(if (active) 14.dp else 12.dp)
            .height(if (active) 40.dp else 36.dp),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Box(
                modifier = Modifier
                    .width(2.dp)
                    .height(if (active) 16.dp else 14.dp)
                    .clip(RoundedCornerShape(1.dp))
                    .background(Color.White.copy(alpha = 0.85f)),
            )
        }
    }
}

@Composable
private fun HandleCard(
    title: String,
    timeText: String,
    active: Boolean,
    onSelect: () -> Unit,
    onNudgeMinus1s: () -> Unit,
    onNudgeMinusSmall: () -> Unit,
    onNudgePlusSmall: () -> Unit,
    onNudgePlus1s: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = if (active) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
        else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
        border = if (active) BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary) else null,
        modifier = modifier.clickable(onClick = onSelect),
    ) {
        Column(
            Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    title,
                    style = MaterialTheme.typography.labelMedium,
                    color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (active) {
                    Surface(
                        color = MaterialTheme.colorScheme.primary,
                        shape = RoundedCornerShape(4.dp),
                    ) {
                        Text(
                            stringResource(R.string.trim_handle_active),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onPrimary,
                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp),
                        )
                    }
                }
            }
            Text(timeText, style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(4.dp))
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                NudgeChip("-0.3s", onClick = onNudgeMinusSmall, modifier = Modifier.weight(1f))
                NudgeChip("+0.3s", onClick = onNudgePlusSmall, modifier = Modifier.weight(1f))
            }
            Spacer(Modifier.height(4.dp))
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                NudgeChip("-1s", onClick = onNudgeMinus1s, modifier = Modifier.weight(1f))
                NudgeChip("+1s", onClick = onNudgePlus1s, modifier = Modifier.weight(1f))
            }
        }
    }
}

/** 支持点按单次触发，以及长按 1 秒后每 0.5 秒连续触发的微调按钮。 */
@Composable
private fun NudgeChip(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    val currentOnClick by rememberUpdatedState(onClick)
    var pressed by remember { mutableStateOf(false) }

    Surface(
        shape = RoundedCornerShape(8.dp),
        color = if (pressed) MaterialTheme.colorScheme.primaryContainer
        else MaterialTheme.colorScheme.surface.copy(alpha = 0.85f),
        border = BorderStroke(
            1.dp,
            if (pressed) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
        ),
        modifier = modifier.pointerInput(Unit) {
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false)
                pressed = true
                currentOnClick()
                val repeatJob = scope.launch {
                    delay(1000L)
                    while (isActive) {
                        currentOnClick()
                        delay(500L)
                    }
                }
                try {
                    waitForUpOrCancellation()
                } finally {
                    repeatJob.cancel()
                    pressed = false
                }
            }
        },
    ) {
        Box(
            Modifier.padding(vertical = 6.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun OverviewBar(
    range: ClosedFloatingPointRange<Float>,
    viewStart: Float,
    visibleSpan: Float,
    modifier: Modifier = Modifier,
) {
    val trackColor = MaterialTheme.colorScheme.surfaceVariant
    val selColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)
    val viewColor = MaterialTheme.colorScheme.primary
    Canvas(modifier.clip(RoundedCornerShape(6.dp)).background(trackColor)) {
        val w = size.width
        val h = size.height
        drawRect(
            color = selColor,
            topLeft = Offset(range.start * w, 0f),
            size = Size((range.endInclusive - range.start) * w, h),
        )
        drawRoundRect(
            color = viewColor,
            topLeft = Offset(viewStart * w, 0f),
            size = Size(max(8.dp.toPx(), visibleSpan * w), h),
            cornerRadius = CornerRadius(4.dp.toPx(), 4.dp.toPx()),
        )
    }
}

@Composable
private fun InteractiveWaveform(
    peaks: FloatArray,
    range: ClosedFloatingPointRange<Float>,
    viewStart: Float,
    zoom: Float,
    activeHandle: TrimHandle?,
    playhead: Float?,
    onRangeChange: (ClosedFloatingPointRange<Float>) -> Unit,
    onActiveHandleChange: (TrimHandle?) -> Unit,
    onViewportChange: (newZoom: Float, newViewStart: Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    val selectedColor = MaterialTheme.colorScheme.primary
    val activeColor = MaterialTheme.colorScheme.tertiary
    val unselectedColor = MaterialTheme.colorScheme.outline.copy(alpha = 0.45f)
    val playheadColor = MaterialTheme.colorScheme.secondary
    val background = MaterialTheme.colorScheme.surfaceVariant

    val curRange by rememberUpdatedState(range)
    val curZoom by rememberUpdatedState(zoom)
    val curViewStart by rememberUpdatedState(viewStart)

    Canvas(
        modifier
            .clip(RoundedCornerShape(12.dp))
            .background(background)
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val w = size.width.toFloat().coerceAtLeast(1f)
                    val inset = 22.dp.toPx()
                    val contentW = (w - inset * 2f).coerceAtLeast(1f)
                    val span = 1f / curZoom
                    val startX = inset + ((curRange.start - curViewStart) / span) * contentW
                    val endX = inset + ((curRange.endInclusive - curViewStart) / span) * contentW
                    val hitSlop = 38.dp.toPx()

                    val distStart = abs(down.position.x - startX)
                    val distEnd = abs(down.position.x - endX)
                    var draggingHandle: TrimHandle? = when {
                        distStart <= hitSlop && distStart <= distEnd -> TrimHandle.START
                        distEnd <= hitSlop -> TrimHandle.END
                        else -> null
                    }
                    if (draggingHandle != null) {
                        onActiveHandleChange(draggingHandle)
                    }

                    do {
                        val event = awaitPointerEvent()
                        val pressed = event.changes.filter { it.pressed }
                        if (pressed.size >= 2) {
                            // 双指捏合缩放 + 平移
                            draggingHandle = null
                            val zChange = event.calculateZoom()
                            val pan = event.calculatePan()
                            val centroid = event.calculateCentroid()
                            if (zChange != 1f || pan.x != 0f) {
                                val oldZoom = curZoom
                                val newZoom = (oldZoom * zChange).coerceIn(1f, 20f)
                                val oldSpan = 1f / oldZoom
                                val newSpan = 1f / newZoom
                                val cFrac = ((centroid.x - inset) / contentW).coerceIn(0f, 1f)
                                val focusAudio = curViewStart + cFrac * oldSpan
                                val panned = focusAudio - cFrac * newSpan - (pan.x / contentW) * newSpan
                                onViewportChange(newZoom, panned.coerceIn(0f, (1f - newSpan).coerceAtLeast(0f)))
                                event.changes.forEach { if (it.positionChanged()) it.consume() }
                            }
                        } else if (pressed.size == 1) {
                            val change = pressed.first()
                            val dx = change.position.x - change.previousPosition.x
                            if (dx != 0f) {
                                val curSpan = 1f / curZoom
                                when (draggingHandle) {
                                    TrimHandle.START -> {
                                        val nextStart = (curViewStart + ((change.position.x - inset) / contentW) * curSpan)
                                            .coerceIn(0f, curRange.endInclusive)
                                        onRangeChange(nextStart..curRange.endInclusive)
                                        change.consume()
                                    }
                                    TrimHandle.END -> {
                                        val nextEnd = (curViewStart + ((change.position.x - inset) / contentW) * curSpan)
                                            .coerceIn(curRange.start, 1f)
                                        onRangeChange(curRange.start..nextEnd)
                                        change.consume()
                                    }
                                    null -> if (curZoom > 1.01f) {
                                        val nextViewStart = (curViewStart - (dx / contentW) * curSpan)
                                            .coerceIn(0f, (1f - curSpan).coerceAtLeast(0f))
                                        onViewportChange(curZoom, nextViewStart)
                                        change.consume()
                                    }
                                }
                            }
                        }
                    } while (event.changes.any { it.pressed })
                }
            }
    ) {
        val w = size.width
        val h = size.height
        val inset = 22.dp.toPx()
        val contentW = (w - inset * 2f).coerceAtLeast(1f)
        val mid = h / 2f
        val n = peaks.size
        val span = 1f / zoom
        val viewEnd = (viewStart + span).coerceAtMost(1f)

        if (n > 0) {
            val firstIdx = (viewStart * n).toInt().coerceIn(0, n - 1)
            val lastIdx = (viewEnd * n).toInt().coerceIn(firstIdx, n - 1)
            val visibleCount = (lastIdx - firstIdx + 1).coerceAtLeast(1)
            // 当缩放到很宽时采样合并成最多 ~240 根柱子，保持绘制流畅且清晰
            val maxBars = 240
            val step = max(1, visibleCount / maxBars)
            val barCount = (visibleCount + step - 1) / step
            val barW = contentW / barCount

            var bar = 0
            var idx = firstIdx
            while (idx <= lastIdx && bar < barCount) {
                var peak = 0f
                val groupEnd = min(lastIdx + 1, idx + step)
                for (j in idx until groupEnd) {
                    if (peaks[j] > peak) peak = peaks[j]
                }
                val frac = (idx + step / 2f) / n
                val x = inset + bar * barW + barW / 2f
                val amp = max(1.5f, peak * mid * 0.86f)
                drawLine(
                    color = if (frac >= range.start && frac <= range.endInclusive) selectedColor else unselectedColor,
                    start = Offset(x, mid - amp),
                    end = Offset(x, mid + amp),
                    strokeWidth = max(1.2f, barW * 0.68f),
                )
                idx += step
                bar++
            }
        }

        fun fracToX(f: Float): Float = inset + ((f - viewStart) / span) * contentW

        val startX = fracToX(range.start)
        val endX = fracToX(range.endInclusive)
        val shade = Color.Black.copy(alpha = 0.16f)

        // 未选中区域加暗
        if (startX > inset) {
            drawRect(shade, topLeft = Offset(inset, 0f), size = Size(min(contentW, startX - inset), h))
        }
        if (endX < inset + contentW) {
            val left = max(inset, endX)
            drawRect(shade, topLeft = Offset(left, 0f), size = Size(inset + contentW - left, h))
        }

        // 播放头
        playhead?.let { p ->
            if (p in viewStart..viewEnd) {
                val x = fracToX(p)
                drawLine(playheadColor, Offset(x, 0f), Offset(x, h), strokeWidth = 2.dp.toPx())
            }
        }

        // 起点与终点移动轴（选中时加粗并高亮圆点手柄，两侧留安全内边距避免贴边难按）
        fun drawHandle(x: Float, isActive: Boolean) {
            if (x < inset - 12.dp.toPx() || x > inset + contentW + 12.dp.toPx()) return
            val clampedX = x.coerceIn(inset, inset + contentW)
            val color = if (isActive) activeColor else selectedColor
            val lineW = if (isActive) 3.5.dp.toPx() else 2.2.dp.toPx()
            val knobR = if (isActive) 11.dp.toPx() else 8.5.dp.toPx()
            drawLine(color, Offset(clampedX, 0f), Offset(clampedX, h), strokeWidth = lineW)
            drawCircle(color = color, radius = knobR, center = Offset(clampedX, h - knobR - 6.dp.toPx()))
            if (isActive) {
                drawCircle(color = Color.White, radius = 3.5.dp.toPx(), center = Offset(clampedX, h - knobR - 6.dp.toPx()))
            }
        }

        drawHandle(startX, activeHandle == TrimHandle.START)
        drawHandle(endX, activeHandle == TrimHandle.END)
    }
}
