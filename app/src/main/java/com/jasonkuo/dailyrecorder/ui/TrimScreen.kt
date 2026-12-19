@file:OptIn(ExperimentalMaterial3Api::class)

package com.jasonkuo.dailyrecorder.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.jasonkuo.dailyrecorder.R
import com.jasonkuo.dailyrecorder.audio.AacCodec
import com.jasonkuo.dailyrecorder.audio.WavFile
import com.jasonkuo.dailyrecorder.audio.WavInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.max

@Composable
fun TrimScreen(vm: AppViewModel, file: File, onBack: () -> Unit) {
    val context = LocalContext.current
    val snackbar = rememberMessageSnackbar(vm)
    val playerState by vm.player.state.collectAsStateWithLifecycle()

    var loading by remember { mutableStateOf(true) }
    var info by remember { mutableStateOf<WavInfo?>(null) }
    var peaks by remember { mutableStateOf(FloatArray(0)) }
    var range by remember { mutableStateOf(0f..1f) }
    var confirmOverwrite by remember { mutableStateOf(false) }

    LaunchedEffect(file) {
        val (i, p) = withContext(Dispatchers.IO) {
            if (file.extension.equals("wav", ignoreCase = true)) {
                WavFile.readInfo(file) to WavFile.peaks(file, 400)
            } else {
                val tmp = File.createTempFile("preview_", ".wav", context.cacheDir)
                try {
                    AacCodec.decodeToWav(file, tmp)
                    WavFile.readInfo(tmp) to WavFile.peaks(tmp, 400)
                } catch (_: Exception) {
                    null to FloatArray(0)
                } finally {
                    tmp.delete()
                }
            }
        }
        info = i
        peaks = p
        loading = false
    }
    DisposableEffect(Unit) { onDispose { vm.player.stop() } }

    val duration = info?.durationMs ?: 0L
    val startMs = (range.start * duration).toLong()
    val endMs = (range.endInclusive * duration).toLong()
    val previewing = playerState.file == file && playerState.isPlaying

    fun nudgeStart(deltaMs: Long) {
        if (duration <= 0) return
        val s = (range.start + deltaMs.toFloat() / duration).coerceIn(0f, range.endInclusive)
        range = s..range.endInclusive
    }
    fun nudgeEnd(deltaMs: Long) {
        if (duration <= 0) return
        val e = (range.endInclusive + deltaMs.toFloat() / duration).coerceIn(range.start, 1f)
        range = range.start..e
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.trim_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.common_back))
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        if (loading) {
            Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
            return@Scaffold
        }
        if (info?.isPcm16 != true) {
            Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                Text(stringResource(R.string.trim_unreadable))
            }
            return@Scaffold
        }

        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(file.nameWithoutExtension, style = MaterialTheme.typography.titleLarge)
            Text(
                stringResource(R.string.trim_total_duration, formatPrecise(duration), file.extension.uppercase()),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Waveform(
                peaks = peaks,
                range = range,
                playhead = if (playerState.file == file && duration > 0) playerState.positionMs.toFloat() / duration else null,
                modifier = Modifier.fillMaxWidth().height(160.dp),
            )
            RangeSlider(
                value = range,
                onValueChange = { range = it },
                valueRange = 0f..1f,
            )

            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.trim_start), style = MaterialTheme.typography.labelMedium)
                    Text(formatPrecise(startMs), style = MaterialTheme.typography.titleMedium)
                    Row {
                        TextButton(onClick = { nudgeStart(-100) }) { Text("-0.1s") }
                        TextButton(onClick = { nudgeStart(100) }) { Text("+0.1s") }
                    }
                }
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.End) {
                    Text(stringResource(R.string.trim_end), style = MaterialTheme.typography.labelMedium)
                    Text(formatPrecise(endMs), style = MaterialTheme.typography.titleMedium)
                    Row {
                        TextButton(onClick = { nudgeEnd(-100) }) { Text("-0.1s") }
                        TextButton(onClick = { nudgeEnd(100) }) { Text("+0.1s") }
                    }
                }
            }
            Text(
                stringResource(R.string.trim_keep_segment, formatPrecise(endMs - startMs)),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.primary,
            )

            FilledTonalButton(
                onClick = { if (previewing) vm.player.stop() else vm.player.play(file, startMs, endMs) },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(if (previewing) Icons.Filled.Stop else Icons.Filled.PlayArrow, null)
                Spacer(Modifier.width(8.dp))
                Text(stringResource(if (previewing) R.string.trim_preview_stop else R.string.trim_preview_start))
            }

            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(onClick = { confirmOverwrite = true }, modifier = Modifier.weight(1f)) {
                    Text(stringResource(R.string.trim_overwrite))
                }
                Button(
                    onClick = { vm.trim(file, startMs, endMs, overwrite = false, onDone = onBack) },
                    modifier = Modifier.weight(1f),
                ) {
                    Text(stringResource(R.string.trim_save_copy))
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
            onConfirm = { vm.trim(file, startMs, endMs, overwrite = true, onDone = onBack) },
        )
    }
}

@Composable
private fun Waveform(
    peaks: FloatArray,
    range: ClosedFloatingPointRange<Float>,
    playhead: Float?,
    modifier: Modifier = Modifier,
) {
    val selected = MaterialTheme.colorScheme.primary
    val unselected = MaterialTheme.colorScheme.outline.copy(alpha = 0.45f)
    val playheadColor = MaterialTheme.colorScheme.tertiary
    val background = MaterialTheme.colorScheme.surfaceVariant

    Canvas(modifier.clip(RoundedCornerShape(12.dp)).background(background)) {
        val w = size.width
        val h = size.height
        val mid = h / 2
        val n = peaks.size
        if (n > 0) {
            val barW = w / n
            for (i in 0 until n) {
                val x = i * barW + barW / 2
                val frac = (i + 0.5f) / n
                val amp = max(1f, peaks[i] * mid * 0.92f)
                drawLine(
                    color = if (frac >= range.start && frac <= range.endInclusive) selected else unselected,
                    start = Offset(x, mid - amp),
                    end = Offset(x, mid + amp),
                    strokeWidth = max(1f, barW * 0.7f),
                )
            }
        }
        // 未选中区域加暗
        val shade = Color.Black.copy(alpha = 0.12f)
        drawRect(shade, topLeft = Offset.Zero, size = Size(range.start * w, h))
        drawRect(shade, topLeft = Offset(range.endInclusive * w, 0f), size = Size((1 - range.endInclusive) * w, h))
        // 选区边界
        val edge = 2.dp.toPx()
        drawLine(selected, Offset(range.start * w, 0f), Offset(range.start * w, h), strokeWidth = edge)
        drawLine(selected, Offset(range.endInclusive * w, 0f), Offset(range.endInclusive * w, h), strokeWidth = edge)
        // 播放头
        playhead?.let {
            val x = it.coerceIn(0f, 1f) * w
            drawLine(playheadColor, Offset(x, 0f), Offset(x, h), strokeWidth = edge)
        }
    }
}
