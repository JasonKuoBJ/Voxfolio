@file:OptIn(ExperimentalMaterial3Api::class)

package com.jasonkuo.dailyrecorder.ui

import android.content.res.Configuration
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.CallMerge
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.jasonkuo.dailyrecorder.R
import com.jasonkuo.dailyrecorder.data.PlaybackOutput
import com.jasonkuo.dailyrecorder.data.Recording
import java.time.LocalDate

@Composable
fun DayScreen(
    vm: AppViewModel,
    day: LocalDate,
    onBack: () -> Unit,
    onTrim: (Recording) -> Unit,
    onConcat: () -> Unit,
    onSendToDevice: () -> Unit,
) {
    val days by vm.days.collectAsStateWithLifecycle()
    val recordings = days.firstOrNull { it.day == day }?.recordings.orEmpty()
    RecordingsListScreen(
        vm = vm,
        title = formatDayCompact(day),
        recordings = recordings,
        emptyText = stringResource(R.string.day_empty),
        showDateInRow = false,
        onBack = onBack,
        onTrim = onTrim,
        onConcat = onConcat,
        onSendToDevice = onSendToDevice,
    )
}

@Composable
fun AllRecordingsScreen(
    vm: AppViewModel,
    onBack: () -> Unit,
    onTrim: (Recording) -> Unit,
    onConcat: () -> Unit,
    onSendToDevice: () -> Unit,
) {
    val days by vm.days.collectAsStateWithLifecycle()
    val rootRecordings by vm.rootRecordings.collectAsStateWithLifecycle()
    val recordings = remember(days, rootRecordings) {
        (days.flatMap { it.recordings } + rootRecordings).sortedByDescending { it.modifiedAt }
    }
    RecordingsListScreen(
        vm = vm,
        title = stringResource(R.string.all_recordings_title),
        recordings = recordings,
        emptyText = stringResource(R.string.all_recordings_empty),
        showDateInRow = true,
        enableSearchAndFilter = true,
        onBack = onBack,
        onTrim = onTrim,
        onConcat = onConcat,
        onSendToDevice = onSendToDevice,
    )
}

private enum class FormatFilter(val labelRes: Int) {
    ALL(R.string.all_filter_all),
    M4A(R.string.all_filter_m4a),
    WAV(R.string.all_filter_wav),
}

@Composable
private fun RecordingsListScreen(
    vm: AppViewModel,
    title: String,
    recordings: List<Recording>,
    emptyText: String,
    showDateInRow: Boolean,
    enableSearchAndFilter: Boolean = false,
    onBack: () -> Unit,
    onTrim: (Recording) -> Unit,
    onConcat: () -> Unit,
    onSendToDevice: () -> Unit,
) {
    val context = LocalContext.current
    val playerState by vm.player.state.collectAsStateWithLifecycle()
    val playbackOutput by vm.playbackOutput.collectAsStateWithLifecycle()
    val lastMergedPath by vm.lastMergedPath.collectAsStateWithLifecycle()
    val snackbar = rememberMessageSnackbar(vm)
    var outputMenuOpen by remember { mutableStateOf(false) }

    var detailTarget by remember { mutableStateOf<Recording?>(null) }
    var renameTarget by remember { mutableStateOf<Recording?>(null) }
    var deleteTarget by remember { mutableStateOf<Recording?>(null) }

    var searchQuery by remember { mutableStateOf("") }
    var formatFilter by remember { mutableStateOf(FormatFilter.ALL) }
    val hasAnyWav = remember(recordings) { recordings.any { !it.isM4a } }

    val displayedRecordings = remember(recordings, searchQuery, formatFilter, enableSearchAndFilter, hasAnyWav) {
        if (!enableSearchAndFilter) {
            recordings
        } else {
            val q = searchQuery.trim()
            val effectiveFilter = if (hasAnyWav) formatFilter else FormatFilter.ALL
            recordings.filter { rec ->
                val matchesFormat = when (effectiveFilter) {
                    FormatFilter.ALL -> true
                    FormatFilter.M4A -> rec.isM4a
                    FormatFilter.WAV -> !rec.isM4a
                }
                val matchesQuery = q.isEmpty() || rec.name.contains(q, ignoreCase = true)
                matchesFormat && matchesQuery
            }
        }
    }

    var selectionMode by remember { mutableStateOf(false) }
    val selectedPaths = remember { mutableStateListOf<String>() }
    var confirmBatchDelete by remember { mutableStateOf(false) }

    val byPath = remember(displayedRecordings) { displayedRecordings.associateBy { it.path } }
    val selectedRecs = selectedPaths.mapNotNull { byPath[it] }
    val allSelected = displayedRecordings.isNotEmpty() && selectedRecs.size == displayedRecordings.size
    val hasWavSelected = selectedRecs.any { !it.isM4a }

    fun exitSelection() {
        selectionMode = false
        selectedPaths.clear()
    }

    fun toggleSelect(path: String) {
        if (path in selectedPaths) selectedPaths.remove(path) else selectedPaths.add(path)
    }

    BackHandler(enabled = selectionMode) {
        exitSelection()
    }

    DisposableEffect(Unit) {
        onDispose { vm.player.stop() }
    }

    val isLandscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val topBarHeight = if (isLandscape) 46.dp else TopAppBarDefaults.TopAppBarExpandedHeight

    Scaffold(
        topBar = {
            if (selectionMode) {
                TopAppBar(
                    expandedHeight = topBarHeight,
                    title = {
                        Text(
                            stringResource(R.string.day_selected_count, selectedRecs.size),
                            style = if (isLandscape) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleLarge,
                        )
                    },
                    navigationIcon = {
                        IconButton(onClick = ::exitSelection) {
                            Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.home_exit_manage))
                        }
                    },
                    actions = {
                        TextButton(
                            onClick = {
                                if (allSelected) {
                                    selectedPaths.clear()
                                } else {
                                    selectedPaths.clear()
                                    selectedPaths.addAll(displayedRecordings.map { it.path })
                                }
                            },
                            enabled = displayedRecordings.isNotEmpty(),
                        ) {
                            Text(stringResource(if (allSelected) R.string.common_deselect_all else R.string.common_select_all))
                        }
                    },
                )
            } else {
                TopAppBar(
                    expandedHeight = topBarHeight,
                    title = {
                        val summary = stringResource(R.string.home_day_summary, recordings.size, formatDuration(recordings.sumOf { it.durationMs }))
                        if (isLandscape) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    title,
                                    style = MaterialTheme.typography.titleMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    "·  $summary",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        } else {
                            Column {
                                Text(
                                    title,
                                    style = MaterialTheme.typography.titleMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    summary,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    },
                    navigationIcon = {
                        IconButton(onClick = onBack) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.common_back))
                        }
                    },
                    actions = {
                        Box {
                            IconButton(onClick = { outputMenuOpen = true }) {
                                Icon(
                                    imageVector = if (playbackOutput == PlaybackOutput.BLUETOOTH) {
                                        Icons.Filled.Bluetooth
                                    } else {
                                        Icons.AutoMirrored.Filled.VolumeUp
                                    },
                                    contentDescription = stringResource(R.string.settings_playback_output),
                                    tint = if (playbackOutput == PlaybackOutput.BLUETOOTH) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.onSurface
                                    },
                                )
                            }
                            DropdownMenu(
                                expanded = outputMenuOpen,
                                onDismissRequest = { outputMenuOpen = false },
                            ) {
                                PlaybackOutput.entries.forEach { out ->
                                    DropdownMenuItem(
                                        text = { Text(stringResource(out.labelRes)) },
                                        leadingIcon = {
                                            if (playbackOutput == out) {
                                                Icon(
                                                    Icons.Filled.Check,
                                                    contentDescription = null,
                                                    tint = MaterialTheme.colorScheme.primary,
                                                )
                                            }
                                        },
                                        onClick = {
                                            outputMenuOpen = false
                                            vm.setPlaybackOutput(out)
                                        },
                                    )
                                }
                            }
                        }
                        if (recordings.isNotEmpty()) {
                            TextButton(
                                onClick = {
                                    vm.player.stop()
                                    selectionMode = true
                                    selectedPaths.clear()
                                },
                                contentPadding = PaddingValues(horizontal = 8.dp),
                            ) {
                                Text(stringResource(R.string.common_manage))
                            }
                        }
                        FilledTonalButton(
                            onClick = onConcat,
                            enabled = recordings.isNotEmpty(),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                            modifier = Modifier.padding(end = 12.dp),
                        ) {
                            Icon(
                                Icons.AutoMirrored.Filled.CallMerge,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(stringResource(R.string.day_merge_btn))
                        }
                    },
                )
            }
        },
        bottomBar = {
            if (selectionMode) {
                BatchActionBar(
                    hasSelection = selectedRecs.isNotEmpty(),
                    hasWavSelected = hasWavSelected,
                    onMerge = {
                        vm.setPendingConcatPaths(selectedRecs.map { it.path })
                        exitSelection()
                        onConcat()
                    },
                    onConvertM4a = {
                        vm.convertBatchToM4a(selectedRecs) { exitSelection() }
                    },
                    onShare = {
                        vm.shareBatch(context, selectedRecs)
                    },
                    onDelete = {
                        confirmBatchDelete = true
                    },
                )
            }
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        BoxWithConstraints(Modifier.fillMaxSize().padding(padding)) {
            val isWide = maxWidth >= 600.dp
            val useTwoColumns = maxWidth >= 700.dp
            Column(Modifier.fillMaxSize()) {
                if (enableSearchAndFilter && recordings.isNotEmpty()) {
                    if (isWide) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 6.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            OutlinedTextField(
                                value = searchQuery,
                                onValueChange = { searchQuery = it },
                                singleLine = true,
                                placeholder = { Text(stringResource(R.string.all_search_hint)) },
                                leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                                trailingIcon = {
                                    if (searchQuery.isNotEmpty()) {
                                        IconButton(onClick = { searchQuery = "" }) {
                                            Icon(Icons.Filled.Close, contentDescription = null)
                                        }
                                    }
                                },
                                modifier = Modifier.weight(1f),
                            )
                            if (hasAnyWav) {
                                FormatFilter.entries.forEach { f ->
                                    FilterChip(
                                        selected = formatFilter == f,
                                        onClick = { formatFilter = f },
                                        label = { Text(stringResource(f.labelRes)) },
                                        colors = strongFilterChipColors(),
                                    )
                                }
                            }
                        }
                    } else {
                        OutlinedTextField(
                            value = searchQuery,
                            onValueChange = { searchQuery = it },
                            singleLine = true,
                            placeholder = { Text(stringResource(R.string.all_search_hint)) },
                            leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                            trailingIcon = {
                                if (searchQuery.isNotEmpty()) {
                                    IconButton(onClick = { searchQuery = "" }) {
                                        Icon(Icons.Filled.Close, contentDescription = null)
                                    }
                                }
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 6.dp),
                        )
                        if (hasAnyWav) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 2.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                FormatFilter.entries.forEach { f ->
                                    FilterChip(
                                        selected = formatFilter == f,
                                        onClick = { formatFilter = f },
                                        label = { Text(stringResource(f.labelRes)) },
                                        colors = strongFilterChipColors(),
                                    )
                                }
                            }
                        }
                    }
                }
                if (displayedRecordings.isEmpty()) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text(
                            if (recordings.isEmpty()) emptyText else stringResource(R.string.all_search_empty),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                } else if (useTwoColumns) {
                    val gridState = rememberLazyGridState()
                    Box(Modifier.fillMaxSize()) {
                        LazyVerticalGrid(
                            state = gridState,
                            columns = GridCells.Fixed(2),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                            modifier = Modifier
                                .fillMaxSize()
                                .then(if (!enableSearchAndFilter) Modifier.verticalScrollbar(gridState) else Modifier),
                        ) {
                            gridItems(displayedRecordings, key = { it.path }) { rec ->
                                RecordingRow(
                                    rec = rec,
                                    player = playerState,
                                    showDate = showDateInRow,
                                    isLastMerged = rec.path == lastMergedPath,
                                    selectionMode = selectionMode,
                                    selected = rec.path in selectedPaths,
                                    horizontalPadding = 8.dp,
                                    onToggleSelect = { toggleSelect(rec.path) },
                                    onLongClick = {
                                        vm.player.stop()
                                        selectionMode = true
                                        selectedPaths.clear()
                                        selectedPaths.add(rec.path)
                                    },
                                    onToggle = { vm.player.toggle(rec.file) },
                                    onSeek = { vm.player.seekTo(it) },
                                    onSeekBy = { vm.player.seekBy(it) },
                                    onCycleSpeed = {
                                        val next = when {
                                            playerState.speed < 1.25f -> 1.5f
                                            playerState.speed < 1.75f -> 2.0f
                                            else -> 1.0f
                                        }
                                        vm.player.setSpeed(next)
                                    },
                                    playbackOutput = playbackOutput,
                                    onTogglePlaybackOutput = vm::togglePlaybackOutput,
                                    onTrim = { vm.player.stop(); onTrim(rec) },
                                    onDetails = { detailTarget = rec },
                                    onRename = { renameTarget = rec },
                                    onConvertToM4a = if (!rec.isM4a) ({ vm.convertToM4a(rec) }) else null,
                                    onSendToDevice = {
                                        vm.player.stop()
                                        vm.setPendingLanSendPaths(listOf(rec.path))
                                        onSendToDevice()
                                    },
                                    onShare = { vm.share(context, rec) },
                                    onDelete = { deleteTarget = rec },
                                )
                            }
                            item(span = { GridItemSpan(2) }) { Spacer(Modifier.height(24.dp)) }
                        }
                        if (enableSearchAndFilter) {
                            FastScrollbarOverlay(
                                gridState = gridState,
                                itemCount = displayedRecordings.size,
                                labelForIndex = { idx ->
                                    displayedRecordings.getOrNull(idx)?.day?.toString().orEmpty()
                                },
                            )
                        }
                    }
                } else {
                    val listState = rememberLazyListState()
                    Box(Modifier.fillMaxSize()) {
                        LazyColumn(
                            state = listState,
                            modifier = Modifier
                                .fillMaxSize()
                                .then(if (!enableSearchAndFilter) Modifier.verticalScrollbar(listState) else Modifier),
                        ) {
                            items(displayedRecordings, key = { it.path }) { rec ->
                                RecordingRow(
                                    rec = rec,
                                    player = playerState,
                                    showDate = showDateInRow,
                                    isLastMerged = rec.path == lastMergedPath,
                                    selectionMode = selectionMode,
                                    selected = rec.path in selectedPaths,
                                    onToggleSelect = { toggleSelect(rec.path) },
                                    onLongClick = {
                                        vm.player.stop()
                                        selectionMode = true
                                        selectedPaths.clear()
                                        selectedPaths.add(rec.path)
                                    },
                                    onToggle = { vm.player.toggle(rec.file) },
                                    onSeek = { vm.player.seekTo(it) },
                                    onSeekBy = { vm.player.seekBy(it) },
                                    onCycleSpeed = {
                                        val next = when {
                                            playerState.speed < 1.25f -> 1.5f
                                            playerState.speed < 1.75f -> 2.0f
                                            else -> 1.0f
                                        }
                                        vm.player.setSpeed(next)
                                    },
                                    playbackOutput = playbackOutput,
                                    onTogglePlaybackOutput = vm::togglePlaybackOutput,
                                    onTrim = { vm.player.stop(); onTrim(rec) },
                                    onDetails = { detailTarget = rec },
                                    onRename = { renameTarget = rec },
                                    onConvertToM4a = if (!rec.isM4a) ({ vm.convertToM4a(rec) }) else null,
                                    onSendToDevice = {
                                        vm.player.stop()
                                        vm.setPendingLanSendPaths(listOf(rec.path))
                                        onSendToDevice()
                                    },
                                    onShare = { vm.share(context, rec) },
                                    onDelete = { deleteTarget = rec },
                                )
                            }
                            item { Spacer(Modifier.height(24.dp)) }
                        }
                        if (enableSearchAndFilter) {
                            FastScrollbarOverlay(
                                listState = listState,
                                itemCount = displayedRecordings.size,
                                labelForIndex = { idx ->
                                    displayedRecordings.getOrNull(idx)?.day?.toString().orEmpty()
                                },
                            )
                        }
                    }
                }
            }
        }
    }

    val copiedMsg = stringResource(R.string.toast_path_copied)
    detailTarget?.let { rec ->
        RecordingDetailDialog(
            rec = rec,
            onDismiss = { detailTarget = null },
            onCopied = { vm.toast(copiedMsg) },
        )
    }
    renameTarget?.let { rec ->
        RenameDialog(
            initial = rec.name,
            onDismiss = { renameTarget = null },
            onConfirm = { vm.rename(rec, it); renameTarget = null },
        )
    }
    deleteTarget?.let { rec ->
        ConfirmDialog(
            title = stringResource(R.string.day_delete_one_title),
            message = stringResource(R.string.day_delete_one_message, rec.name),
            confirmText = stringResource(R.string.common_delete),
            onDismiss = { deleteTarget = null },
            onConfirm = { vm.delete(rec) },
        )
    }
    if (confirmBatchDelete) {
        ConfirmDialog(
            title = stringResource(R.string.day_delete_batch_title),
            message = stringResource(R.string.day_delete_batch_message, selectedRecs.size),
            confirmText = stringResource(R.string.common_delete),
            onDismiss = { confirmBatchDelete = false },
            onConfirm = { vm.deleteBatch(selectedRecs) { exitSelection() } },
        )
    }
}

@Composable
private fun BatchActionBar(
    hasSelection: Boolean,
    hasWavSelected: Boolean,
    onMerge: () -> Unit,
    onConvertM4a: () -> Unit,
    onShare: () -> Unit,
    onDelete: () -> Unit,
) {
    Surface(tonalElevation = 4.dp, shadowElevation = 8.dp) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 8.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BatchActionItem(
                icon = Icons.AutoMirrored.Filled.CallMerge,
                label = stringResource(R.string.day_merge_btn),
                enabled = hasSelection,
                onClick = onMerge,
                modifier = Modifier.weight(1f),
            )
            BatchActionItem(
                icon = Icons.Filled.AudioFile,
                label = stringResource(R.string.day_convert_m4a),
                enabled = hasWavSelected,
                onClick = onConvertM4a,
                modifier = Modifier.weight(1f),
            )
            BatchActionItem(
                icon = Icons.Filled.Share,
                label = stringResource(R.string.common_share),
                enabled = hasSelection,
                onClick = onShare,
                modifier = Modifier.weight(1f),
            )
            BatchActionItem(
                icon = Icons.Filled.Delete,
                label = stringResource(R.string.common_delete),
                enabled = hasSelection,
                tint = MaterialTheme.colorScheme.error,
                onClick = onDelete,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun BatchActionItem(
    icon: ImageVector,
    label: String,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tint: Color = MaterialTheme.colorScheme.onSurface,
) {
    val contentColor = if (enabled) tint else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.35f)
    Column(
        modifier = modifier
            .clickable(enabled = enabled, onClick = onClick)
            .padding(vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Icon(icon, contentDescription = label, tint = contentColor, modifier = Modifier.size(22.dp))
        Text(label, style = MaterialTheme.typography.labelMedium, color = contentColor)
    }
}
