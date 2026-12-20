@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)

package com.jasonkuo.dailyrecorder.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.ContentCut
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.jasonkuo.dailyrecorder.R
import com.jasonkuo.dailyrecorder.audio.AudioChapter
import com.jasonkuo.dailyrecorder.audio.AudioPlayer
import com.jasonkuo.dailyrecorder.audio.Mp4Chapters
import com.jasonkuo.dailyrecorder.data.Recording
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun rememberMessageSnackbar(vm: AppViewModel): SnackbarHostState {
    val host = remember { SnackbarHostState() }
    LaunchedEffect(vm) {
        vm.messages.collect { host.showSnackbar(it) }
    }
    return host
}

@Composable
fun RecordingRow(
    rec: Recording,
    player: AudioPlayer.State,
    showDate: Boolean = false,
    isLastMerged: Boolean = false,
    selectionMode: Boolean = false,
    selected: Boolean = false,
    horizontalPadding: Dp = 16.dp,
    onToggleSelect: () -> Unit = {},
    onLongClick: () -> Unit = {},
    onToggle: () -> Unit,
    onSeek: (Long) -> Unit,
    onSeekBy: (Long) -> Unit = {},
    onCycleSpeed: () -> Unit = {},
    onTrim: () -> Unit,
    onDetails: () -> Unit,
    onRename: () -> Unit,
    onConvertToM4a: (() -> Unit)? = null,
    onShare: () -> Unit,
    onDelete: () -> Unit,
) {
    val isCurrent = !selectionMode && player.file == rec.file
    var menuOpen by remember { mutableStateOf(false) }
    var dragValue by remember { mutableStateOf<Float?>(null) }
    var chapters by remember(rec.path) { mutableStateOf<List<AudioChapter>>(emptyList()) }
    var chaptersExpanded by remember(rec.path) { mutableStateOf(false) }

    LaunchedEffect(rec.path, isCurrent) {
        if (isCurrent && rec.isM4a && chapters.isEmpty()) {
            chapters = withContext(Dispatchers.IO) { Mp4Chapters.readChapters(rec.file) }
        }
    }

    Card(
        colors = when {
            selectionMode && selected -> CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
            )
            isLastMerged -> CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.30f)
            )
            else -> CardDefaults.cardColors()
        },
        border = if (isLastMerged && !(selectionMode && selected)) {
            BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary)
        } else null,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = horizontalPadding, vertical = 6.dp)
            .combinedClickable(
                onClick = { if (selectionMode) onToggleSelect() },
                onLongClick = { if (!selectionMode) onLongClick() },
            ),
    ) {
        Column(Modifier.padding(start = 12.dp, end = 4.dp, top = 12.dp, bottom = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (selectionMode) {
                    Checkbox(
                        checked = selected,
                        onCheckedChange = { onToggleSelect() },
                    )
                } else {
                    FilledTonalIconButton(onClick = onToggle) {
                        Icon(
                            if (isCurrent && player.isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                            contentDescription = stringResource(R.string.row_cd_play_pause),
                        )
                    }
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            rec.name,
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        if (isLastMerged) {
                            Surface(
                                color = MaterialTheme.colorScheme.primary,
                                shape = RoundedCornerShape(4.dp),
                            ) {
                                Text(
                                    stringResource(R.string.row_latest_merged_badge),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onPrimary,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                )
                            }
                        }
                    }
                    val timeLabel = if (showDate) "${rec.day} ${formatClock(rec.modifiedAt)}" else formatClock(rec.modifiedAt)
                    Text(
                        "$timeLabel · ${formatDuration(rec.durationMs)} · ${formatSize(rec.sizeBytes)} · ${rec.formatLabel}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (!selectionMode) {
                    IconButton(onClick = onTrim) { Icon(Icons.Filled.ContentCut, contentDescription = stringResource(R.string.row_cd_trim)) }
                    Box {
                        IconButton(onClick = { menuOpen = true }) {
                            Icon(Icons.Filled.MoreVert, contentDescription = stringResource(R.string.common_more))
                        }
                        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.common_rename)) },
                                leadingIcon = { Icon(Icons.Filled.Edit, null) },
                                onClick = { menuOpen = false; onRename() },
                            )
                            if (onConvertToM4a != null && !rec.isM4a) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.menu_convert_to_m4a)) },
                                    leadingIcon = { Icon(Icons.Filled.AudioFile, null) },
                                    onClick = { menuOpen = false; onConvertToM4a() },
                                )
                            }
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.common_share)) },
                                leadingIcon = { Icon(Icons.Filled.Share, null) },
                                onClick = { menuOpen = false; onShare() },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.menu_file_details)) },
                                leadingIcon = { Icon(Icons.Filled.Info, null) },
                                onClick = { menuOpen = false; onDetails() },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.common_delete)) },
                                leadingIcon = { Icon(Icons.Filled.Delete, null) },
                                onClick = { menuOpen = false; onDelete() },
                            )
                        }
                    }
                } else {
                    Spacer(Modifier.width(8.dp))
                }
            }
            if (isCurrent && player.durationMs > 0) {
                val progress = dragValue ?: (player.positionMs.toFloat() / player.durationMs).coerceIn(0f, 1f)
                Slider(
                    value = progress,
                    onValueChange = { dragValue = it },
                    onValueChangeFinished = {
                        dragValue?.let { onSeek((it * player.durationMs).toLong()) }
                        dragValue = null
                    },
                    modifier = Modifier.padding(end = 8.dp),
                )
                Row(Modifier.fillMaxWidth().padding(end = 8.dp)) {
                    Text(formatDuration((progress * player.durationMs).toLong()), style = MaterialTheme.typography.labelSmall)
                    Spacer(Modifier.weight(1f))
                    Text(formatDuration(player.durationMs), style = MaterialTheme.typography.labelSmall)
                }
                Spacer(Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth().padding(end = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    PlayerMiniChip(label = "-15s", onClick = { onSeekBy(-15_000L) })
                    PlayerMiniChip(label = "+15s", onClick = { onSeekBy(15_000L) })
                    val speedLabel = if (player.speed == 1.0f || player.speed == 2.0f) {
                        "${player.speed.toInt()}.0×"
                    } else {
                        String.format(java.util.Locale.US, "%.1f×", player.speed)
                    }
                    PlayerMiniChip(
                        label = speedLabel,
                        highlighted = player.speed != 1.0f,
                        onClick = onCycleSpeed,
                    )
                    if (chapters.isNotEmpty()) {
                        Spacer(Modifier.weight(1f))
                        Surface(
                            onClick = { chaptersExpanded = !chaptersExpanded },
                            shape = RoundedCornerShape(8.dp),
                            color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.7f),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    stringResource(R.string.row_chapters_btn, chapters.size),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                                )
                                Icon(
                                    if (chaptersExpanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                                )
                            }
                        }
                    }
                }
                if (chaptersExpanded && chapters.isNotEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                        modifier = Modifier.fillMaxWidth().padding(end = 8.dp),
                    ) {
                        Column(Modifier.padding(vertical = 4.dp)) {
                            chapters.forEachIndexed { idx, ch ->
                                val nextStart = chapters.getOrNull(idx + 1)?.startMs ?: Long.MAX_VALUE
                                val isActiveChapter = player.positionMs in ch.startMs until nextStart
                                if (idx > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { onSeek(ch.startMs) }
                                        .padding(horizontal = 10.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Text(
                                        formatDuration(ch.startMs),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (isActiveChapter) MaterialTheme.colorScheme.primary
                                        else MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    Text(
                                        ch.title,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = if (isActiveChapter) MaterialTheme.colorScheme.primary
                                        else MaterialTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PlayerMiniChip(
    label: String,
    highlighted: Boolean = false,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(8.dp),
        color = if (highlighted) MaterialTheme.colorScheme.primaryContainer
        else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f),
    ) {
        Text(
            label,
            style = MaterialTheme.typography.labelSmall,
            color = if (highlighted) MaterialTheme.colorScheme.onPrimaryContainer
            else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
        )
    }
}

@Composable
fun RenameDialog(initial: String, onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    var value by remember { mutableStateOf(TextFieldValue(initial, TextRange(0, initial.length))) }
    val focusRequester = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        focusRequester.requestFocus()
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clickable(
                    indication = null,
                    interactionSource = remember { MutableInteractionSource() },
                    onClick = onDismiss,
                )
                .imePadding()
                .padding(horizontal = 24.dp, vertical = 16.dp),
            contentAlignment = Alignment.Center,
        ) {
            Surface(
                shape = MaterialTheme.shapes.extraLarge,
                tonalElevation = 6.dp,
                shadowElevation = 8.dp,
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 420.dp)
                    .clickable(
                        indication = null,
                        interactionSource = remember { MutableInteractionSource() },
                        onClick = {},
                    ),
            ) {
                Column(Modifier.padding(24.dp)) {
                    Text(stringResource(R.string.common_rename), style = MaterialTheme.typography.headlineSmall)
                    Spacer(Modifier.height(16.dp))
                    OutlinedTextField(
                        value = value,
                        onValueChange = { value = it },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .focusRequester(focusRequester),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(
                            onDone = {
                                val trimmed = value.text.trim()
                                if (trimmed.isNotBlank()) onConfirm(trimmed)
                            }
                        ),
                    )
                    Spacer(Modifier.height(20.dp))
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                    ) {
                        TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) }
                        Spacer(Modifier.width(8.dp))
                        TextButton(
                            onClick = { onConfirm(value.text.trim()) },
                            enabled = value.text.isNotBlank(),
                        ) { Text(stringResource(R.string.common_confirm)) }
                    }
                }
            }
        }
    }
}

@Composable
fun ConfirmDialog(
    title: String,
    message: String,
    confirmText: String,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(message) },
        confirmButton = { TextButton(onClick = { onDismiss(); onConfirm() }) { Text(confirmText) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) } },
    )
}

@Composable
fun RecordingDetailDialog(
    rec: Recording,
    onDismiss: () -> Unit,
    onCopied: () -> Unit,
) {
    val clipboard = LocalClipboardManager.current
    val channelLabel = when (rec.channels) {
        1 -> stringResource(R.string.common_mono)
        2 -> stringResource(R.string.common_stereo)
        0 -> stringResource(R.string.common_unknown)
        else -> stringResource(R.string.common_channels_fmt, rec.channels)
    }
    val rateLabel = if (rec.sampleRate > 0) "${rec.sampleRate} Hz" else stringResource(R.string.common_unknown)

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.detail_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                DetailItem(stringResource(R.string.detail_filename), rec.file.name)
                DetailItem(stringResource(R.string.detail_path), rec.path, selectable = true)
                DetailItem(stringResource(R.string.detail_format), rec.formatLabel)
                DetailItem(stringResource(R.string.detail_duration), formatDuration(rec.durationMs))
                DetailItem(stringResource(R.string.detail_size), formatSize(rec.sizeBytes))
                DetailItem(stringResource(R.string.detail_audio_params), "$rateLabel · $channelLabel")
                DetailItem(stringResource(R.string.detail_modified), formatFullDateTime(rec.modifiedAt))
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_close)) }
        },
        dismissButton = {
            TextButton(onClick = {
                clipboard.setText(AnnotatedString(rec.path))
                onCopied()
            }) { Text(stringResource(R.string.detail_copy_path)) }
        },
    )
}

@Composable
private fun DetailItem(label: String, value: String, selectable: Boolean = false) {
    Column {
        Text(
            label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary,
        )
        if (selectable) {
            SelectionContainer {
                Text(value, style = MaterialTheme.typography.bodySmall)
            }
        } else {
            Text(value, style = MaterialTheme.typography.bodyMedium)
        }
    }
}
