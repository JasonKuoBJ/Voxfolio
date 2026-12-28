@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)

package com.jasonkuo.dailyrecorder.ui

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.CallMerge
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.BluetoothConnected
import androidx.compose.material.icons.filled.BluetoothDisabled
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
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
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.jasonkuo.dailyrecorder.R
import com.jasonkuo.dailyrecorder.audio.BtMicDevice
import com.jasonkuo.dailyrecorder.audio.BtMicState
import com.jasonkuo.dailyrecorder.data.AppLanguage
import com.jasonkuo.dailyrecorder.data.AppOrientation
import com.jasonkuo.dailyrecorder.data.AppThemeMode
import com.jasonkuo.dailyrecorder.data.AudioQuality
import com.jasonkuo.dailyrecorder.data.BtGainLevel
import com.jasonkuo.dailyrecorder.data.DayGroup
import com.jasonkuo.dailyrecorder.data.MicSource
import com.jasonkuo.dailyrecorder.data.PlaybackOutput
import com.jasonkuo.dailyrecorder.data.Recording
import com.jasonkuo.dailyrecorder.data.ReleaseInfo
import com.jasonkuo.dailyrecorder.data.SaveFormat
import com.jasonkuo.dailyrecorder.service.RecordingService
import com.jasonkuo.dailyrecorder.service.RecordingService.Status
import java.time.LocalDate

private fun requiredPermissions(): Array<String> = buildList {
    add(Manifest.permission.RECORD_AUDIO)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) add(Manifest.permission.BLUETOOTH_CONNECT)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) add(Manifest.permission.POST_NOTIFICATIONS)
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
}.toTypedArray()

private fun hasPermission(context: Context, permission: String) =
    ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

@Composable
fun HomeScreen(
    vm: AppViewModel,
    onOpenDay: (LocalDate) -> Unit,
    onOpenAll: () -> Unit,
    onOpenTransfer: () -> Unit,
) {
    val context = LocalContext.current
    val days by vm.days.collectAsStateWithLifecycle()
    val rootRecordings by vm.rootRecordings.collectAsStateWithLifecycle()
    val rec by vm.recorderState.collectAsStateWithLifecycle()
    val bt by vm.btState.collectAsStateWithLifecycle()
    val saveFormat by vm.saveFormat.collectAsStateWithLifecycle()
    val micSource by vm.micSource.collectAsStateWithLifecycle()
    val playbackOutput by vm.playbackOutput.collectAsStateWithLifecycle()
    val audioQuality by vm.audioQuality.collectAsStateWithLifecycle()
    val btGain by vm.btGain.collectAsStateWithLifecycle()
    val phoneGain by vm.phoneGain.collectAsStateWithLifecycle()
    val voiceEnhance by vm.voiceEnhance.collectAsStateWithLifecycle()
    val appLanguage by vm.appLanguage.collectAsStateWithLifecycle()
    val themeMode by vm.themeMode.collectAsStateWithLifecycle()
    val orientation by vm.orientation.collectAsStateWithLifecycle()
    val interruptAlertSound by vm.interruptAlertSound.collectAsStateWithLifecycle()
    val interruptAlertFlash by vm.interruptAlertFlash.collectAsStateWithLifecycle()
    val hasPublicStorage by vm.hasPublicStorage.collectAsStateWithLifecycle()
    val lastMergedPath by vm.lastMergedPath.collectAsStateWithLifecycle()
    val availableUpdate by vm.availableUpdate.collectAsStateWithLifecycle()
    val checkingUpdate by vm.checkingUpdate.collectAsStateWithLifecycle()
    val updateCheckMessage by vm.updateCheckMessage.collectAsStateWithLifecycle()
    val updateDownload by vm.updateDownload.collectAsStateWithLifecycle()
    val snackbar = rememberMessageSnackbar(vm)
    val lifecycleOwner = LocalLifecycleOwner.current

    var showSettings by remember { mutableStateOf(false) }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                vm.refreshBt()
                vm.refreshStorageAndList()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    var showNoBtDialog by remember { mutableStateOf(false) }
    var pendingUseBt by remember { mutableStateOf<Boolean?>(null) }

    var daySelectionMode by remember { mutableStateOf(false) }
    val selectedDays = remember { mutableStateListOf<LocalDate>() }
    var confirmDeleteDays by remember { mutableStateOf(false) }

    val selectedGroups = days.filter { it.day in selectedDays }
    val allDaysSelected = days.isNotEmpty() && selectedGroups.size == days.size

    fun exitDaySelection() {
        daySelectionMode = false
        selectedDays.clear()
    }

    fun toggleDay(day: LocalDate) {
        if (day in selectedDays) selectedDays.remove(day) else selectedDays.add(day)
    }

    BackHandler(enabled = daySelectionMode) {
        exitDaySelection()
    }

    val permissions = remember { requiredPermissions() }
    val micPermRequiredMsg = stringResource(R.string.home_permission_mic_required)
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        vm.refreshBt()
        vm.refreshStorageAndList()
        val useBt = pendingUseBt
        pendingUseBt = null
        if (useBt != null) {
            if (hasPermission(context, Manifest.permission.RECORD_AUDIO)) vm.startRecording(useBt)
            else vm.toast(micPermRequiredMsg)
        }
    }
    LaunchedEffect(Unit) {
        if (permissions.any { !hasPermission(context, it) }) launcher.launch(permissions)
    }

    val requestStart: (Boolean) -> Unit = { useBt ->
        if (hasPermission(context, Manifest.permission.RECORD_AUDIO)) {
            vm.startRecording(useBt)
        } else {
            pendingUseBt = useBt
            launcher.launch(permissions)
        }
    }
    val openBtSettings = {
        context.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
    val openStorageSettings: () -> Unit = {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val intent = Intent(
                Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                Uri.parse("package:${context.packageName}"),
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { context.startActivity(intent) }.onFailure {
                context.startActivity(
                    Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
        } else {
            launcher.launch(arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE))
        }
    }

    val isLandscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val topBarHeight = if (isLandscape) 44.dp else TopAppBarDefaults.TopAppBarExpandedHeight

    Scaffold(
        topBar = {
            if (daySelectionMode) {
                TopAppBar(
                    expandedHeight = topBarHeight,
                    title = {
                        Text(
                            stringResource(R.string.home_selected_days, selectedGroups.size),
                            style = if (isLandscape) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleLarge,
                        )
                    },
                    navigationIcon = {
                        IconButton(onClick = ::exitDaySelection) {
                            Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.home_exit_manage))
                        }
                    },
                    actions = {
                        TextButton(
                            onClick = {
                                if (allDaysSelected) {
                                    selectedDays.clear()
                                } else {
                                    selectedDays.clear()
                                    selectedDays.addAll(days.map { it.day })
                                }
                            },
                            enabled = days.isNotEmpty(),
                        ) {
                            Text(stringResource(if (allDaysSelected) R.string.common_deselect_all else R.string.common_select_all))
                        }
                    },
                )
            } else {
                TopAppBar(
                    expandedHeight = topBarHeight,
                    title = {
                        Text(
                            stringResource(R.string.app_name),
                            style = if (isLandscape) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleLarge,
                        )
                    },
                    actions = {
                        IconButton(onClick = onOpenTransfer) {
                            Icon(
                                Icons.Filled.SwapHoriz,
                                contentDescription = stringResource(R.string.lan_title),
                            )
                        }
                        IconButton(onClick = { showSettings = true }) {
                            Box {
                                Icon(
                                    Icons.Filled.Settings,
                                    contentDescription = stringResource(R.string.settings_title),
                                )
                                if (availableUpdate != null) {
                                    Box(
                                        Modifier
                                            .size(8.dp)
                                            .align(Alignment.TopEnd)
                                            .clip(CircleShape)
                                            .background(MaterialTheme.colorScheme.error)
                                    )
                                }
                            }
                        }
                    },
                )
            }
        },
        bottomBar = {
            if (daySelectionMode) {
                DayBatchActionBar(
                    hasSelection = selectedGroups.isNotEmpty(),
                    onShare = {
                        vm.shareBatch(context, selectedGroups.flatMap { it.recordings })
                    },
                    onDelete = { confirmDeleteDays = true },
                )
            }
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        val onRecordAction: () -> Unit = {
            when (micSource) {
                MicSource.PHONE -> requestStart(false)
                MicSource.BLUETOOTH -> {
                    if (bt.available || bt.probing) requestStart(true) else showNoBtDialog = true
                }
            }
        }
        BoxWithConstraints(Modifier.fillMaxSize().padding(padding)) {
            val isWide = maxWidth >= 600.dp
            val isShort = maxHeight < 520.dp

            if (isWide && !daySelectionMode) {
                val leftScrollState = rememberScrollState()
                val rightListState = rememberLazyListState()
                Row(Modifier.fillMaxSize()) {
                    Column(
                        Modifier
                            .weight(0.46f)
                            .fillMaxHeight()
                            .verticalScrollbar(leftScrollState)
                            .verticalScroll(leftScrollState)
                            .padding(bottom = 16.dp),
                    ) {
                        if (!hasPublicStorage) {
                            StoragePermissionBanner(onGrant = openStorageSettings)
                        }
                        RecorderPanel(
                            rec = rec,
                            bt = bt,
                            micSource = micSource,
                            onMicSourceChange = vm::setMicSource,
                            playbackOutput = playbackOutput,
                            onPlaybackOutputChange = vm::setPlaybackOutput,
                            audioQuality = audioQuality,
                            onAudioQualityChange = vm::setAudioQuality,
                            btGain = if (micSource == MicSource.BLUETOOTH) btGain else phoneGain,
                            onBtGainChange = { level ->
                                if (micSource == MicSource.BLUETOOTH) vm.setBtGain(level) else vm.setPhoneGain(level)
                            },
                            saveFormat = saveFormat,
                            onFormatChange = vm::setSaveFormat,
                            onRecord = onRecordAction,
                            onStop = vm::stopRecording,
                            onPause = vm::pauseRecording,
                            onResume = vm::resumeRecording,
                            onOpenBtSettings = openBtSettings,
                            onSelectBtDevice = vm::selectBtDevice,
                            compact = isShort,
                        )
                    }
                    LazyColumn(
                        state = rightListState,
                        modifier = Modifier
                            .weight(0.54f)
                            .fillMaxHeight()
                            .verticalScrollbar(rightListState),
                        contentPadding = PaddingValues(top = 12.dp, bottom = 24.dp),
                    ) {
                        if (days.isNotEmpty() || rootRecordings.isNotEmpty()) {
                            item {
                                AllRecordingsEntryCard(
                                    days = days,
                                    rootRecordings = rootRecordings,
                                    onClick = onOpenAll,
                                )
                            }
                        }
                        item {
                            ByDayHeader(
                                hasDays = days.isNotEmpty(),
                                selectionMode = false,
                                onStartManage = {
                                    daySelectionMode = true
                                    selectedDays.clear()
                                },
                            )
                        }
                        if (days.isEmpty()) {
                            item {
                                Text(
                                    stringResource(R.string.home_empty_hint),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(20.dp),
                                )
                            }
                        }
                        items(days, key = { it.day.toString() }) { group ->
                            val lastMergedInDay = lastMergedPath?.let { path ->
                                group.recordings.firstOrNull { it.path == path }
                            }
                            DayCard(
                                group = group,
                                lastMergedName = lastMergedInDay?.name,
                                selectionMode = false,
                                selected = false,
                                onClick = { onOpenDay(group.day) },
                                onLongClick = {
                                    daySelectionMode = true
                                    selectedDays.clear()
                                    selectedDays.add(group.day)
                                },
                            )
                        }
                    }
                }
            } else {
                val homeListState = rememberLazyListState()
                LazyColumn(
                    state = homeListState,
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScrollbar(homeListState),
                ) {
                    if (!hasPublicStorage && !daySelectionMode) {
                        item {
                            StoragePermissionBanner(onGrant = openStorageSettings)
                        }
                    }
                    if (!daySelectionMode) {
                        item {
                            RecorderPanel(
                                rec = rec,
                                bt = bt,
                                micSource = micSource,
                                onMicSourceChange = vm::setMicSource,
                                playbackOutput = playbackOutput,
                                onPlaybackOutputChange = vm::setPlaybackOutput,
                                audioQuality = audioQuality,
                                onAudioQualityChange = vm::setAudioQuality,
                                btGain = if (micSource == MicSource.BLUETOOTH) btGain else phoneGain,
                                onBtGainChange = { level ->
                                    if (micSource == MicSource.BLUETOOTH) vm.setBtGain(level) else vm.setPhoneGain(level)
                                },
                                saveFormat = saveFormat,
                                onFormatChange = vm::setSaveFormat,
                                onRecord = onRecordAction,
                                onStop = vm::stopRecording,
                                onPause = vm::pauseRecording,
                                onResume = vm::resumeRecording,
                                onOpenBtSettings = openBtSettings,
                                onSelectBtDevice = vm::selectBtDevice,
                            )
                        }
                    }
                    if ((days.isNotEmpty() || rootRecordings.isNotEmpty()) && !daySelectionMode) {
                        item {
                            AllRecordingsEntryCard(
                                days = days,
                                rootRecordings = rootRecordings,
                                onClick = onOpenAll,
                            )
                        }
                    }
                    item {
                        ByDayHeader(
                            hasDays = days.isNotEmpty(),
                            selectionMode = daySelectionMode,
                            onStartManage = {
                                daySelectionMode = true
                                selectedDays.clear()
                            },
                        )
                    }
                    if (days.isEmpty()) {
                        item {
                            Text(
                                stringResource(R.string.home_empty_hint),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(20.dp),
                            )
                        }
                    }
                    items(days, key = { it.day.toString() }) { group ->
                        val lastMergedInDay = lastMergedPath?.let { path ->
                            group.recordings.firstOrNull { it.path == path }
                        }
                        DayCard(
                            group = group,
                            lastMergedName = lastMergedInDay?.name,
                            selectionMode = daySelectionMode,
                            selected = group.day in selectedDays,
                            onClick = {
                                if (daySelectionMode) toggleDay(group.day) else onOpenDay(group.day)
                            },
                            onLongClick = {
                                if (!daySelectionMode) {
                                    daySelectionMode = true
                                    selectedDays.clear()
                                    selectedDays.add(group.day)
                                }
                            },
                        )
                    }
                    item { Spacer(Modifier.height(24.dp)) }
                }
            }
        }
    }

    if (confirmDeleteDays) {
        val totalRecs = selectedGroups.sumOf { it.recordings.size }
        ConfirmDialog(
            title = stringResource(R.string.home_delete_days_title),
            message = stringResource(R.string.home_delete_days_message, selectedGroups.size, totalRecs),
            confirmText = stringResource(R.string.common_delete),
            onDismiss = { confirmDeleteDays = false },
            onConfirm = { vm.deleteDays(selectedGroups) { exitDaySelection() } },
        )
    }

    if (showSettings) {
        SettingsDialog(
            currentLanguage = appLanguage,
            currentThemeMode = themeMode,
            currentOrientation = orientation,
            playbackOutput = playbackOutput,
            voiceEnhance = voiceEnhance,
            interruptAlertSound = interruptAlertSound,
            interruptAlertFlash = interruptAlertFlash,
            currentVersion = vm.currentVersion,
            checkingUpdate = checkingUpdate,
            onSelectLanguage = { lang ->
                if (lang != appLanguage) {
                    vm.setAppLanguage(lang)
                    showSettings = false
                    (context as? Activity)?.recreate()
                }
            },
            onSelectThemeMode = vm::setThemeMode,
            onSelectOrientation = vm::setOrientation,
            onSelectPlaybackOutput = vm::setPlaybackOutput,
            onToggleVoiceEnhance = vm::setVoiceEnhance,
            onToggleInterruptSound = vm::setInterruptAlertSound,
            onToggleInterruptFlash = vm::setInterruptAlertFlash,
            onCheckUpdate = { vm.checkForUpdates(silent = false) },
            onDismiss = { showSettings = false },
        )
    }

    val activeDownload = updateDownload
    if (activeDownload != null) {
        UpdateDownloadDialog(
            state = activeDownload,
            onOpenBrowser = {
                vm.cancelUpdateDownload(silent = true)
                val targetUrl = activeDownload.release.apkUrl ?: activeDownload.release.htmlUrl
                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(targetUrl)))
            },
            onCancel = { vm.cancelUpdateDownload() },
        )
    } else {
        availableUpdate?.let { release ->
            UpdateAvailableDialog(
                release = release,
                onDownload = { vm.downloadAndInstallUpdate(context, release) },
                onOpenGithub = {
                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(release.htmlUrl)))
                },
                onDismiss = vm::dismissUpdate,
            )
        }
    }

    updateCheckMessage?.let { msg ->
        AlertDialog(
            onDismissRequest = vm::dismissUpdateCheckMessage,
            title = { Text(stringResource(R.string.settings_check_update)) },
            text = { Text(msg) },
            confirmButton = {
                TextButton(onClick = vm::dismissUpdateCheckMessage) {
                    Text(stringResource(R.string.common_confirm))
                }
            },
        )
    }

    if (showNoBtDialog) {
        AlertDialog(
            onDismissRequest = { showNoBtDialog = false },
            icon = { Icon(Icons.Filled.BluetoothDisabled, null) },
            title = { Text(stringResource(R.string.home_no_bt_title)) },
            text = { Text(stringResource(R.string.home_no_bt_message)) },
            confirmButton = {
                TextButton(onClick = { showNoBtDialog = false; openBtSettings() }) {
                    Text(stringResource(R.string.home_no_bt_open_settings))
                }
            },
            dismissButton = {
                TextButton(onClick = { showNoBtDialog = false; requestStart(false) }) {
                    Text(stringResource(R.string.home_no_bt_use_phone))
                }
            },
        )
    }

    rec.interruptedNotice?.let { notice ->
        AlertDialog(
            onDismissRequest = { RecordingService.consumeInterruptedNotice() },
            title = { Text(stringResource(R.string.interrupted_dialog_title)) },
            text = { Text(notice) },
            confirmButton = {
                TextButton(onClick = { RecordingService.consumeInterruptedNotice() }) {
                    Text(stringResource(R.string.interrupted_dialog_ok))
                }
            },
        )
    }
}

@Composable
private fun AllRecordingsEntryCard(
    days: List<DayGroup>,
    rootRecordings: List<Recording>,
    onClick: () -> Unit,
) {
    val totalCount = days.sumOf { it.recordings.size } + rootRecordings.size
    val totalDur = days.sumOf { it.totalDurationMs } + rootRecordings.sumOf { it.durationMs }
    Card(
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp),
    ) {
        Row(
            Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.secondaryContainer),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Filled.LibraryMusic,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.size(20.dp),
                )
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    stringResource(R.string.all_recordings_title),
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(
                    stringResource(R.string.home_day_summary, totalCount, formatDuration(totalDur)),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null)
        }
    }
}

@Composable
private fun ByDayHeader(
    hasDays: Boolean,
    selectionMode: Boolean,
    onStartManage: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(start = 20.dp, end = 12.dp, top = 8.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            stringResource(R.string.home_browse_by_day),
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.weight(1f),
        )
        if (hasDays && !selectionMode) {
            TextButton(
                onClick = onStartManage,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
            ) {
                Text(stringResource(R.string.common_manage))
            }
        }
    }
}

@Composable
private fun RecorderPanel(
    rec: RecordingService.RecorderState,
    bt: BtMicState,
    micSource: MicSource,
    onMicSourceChange: (MicSource) -> Unit,
    playbackOutput: PlaybackOutput,
    onPlaybackOutputChange: (PlaybackOutput) -> Unit,
    audioQuality: AudioQuality,
    onAudioQualityChange: (AudioQuality) -> Unit,
    btGain: BtGainLevel,
    onBtGainChange: (BtGainLevel) -> Unit,
    saveFormat: SaveFormat,
    onFormatChange: (SaveFormat) -> Unit,
    onRecord: () -> Unit,
    onStop: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onOpenBtSettings: () -> Unit,
    onSelectBtDevice: (BtMicDevice) -> Unit,
    compact: Boolean = false,
) {
    val cardPad = if (compact) 12.dp else 16.dp
    val innerPad = if (compact) 12.dp else 16.dp
    val sectionGap = if (compact) 8.dp else 12.dp
    var btMenuOpen by remember { mutableStateOf(false) }
    val canSwitchBt = micSource == MicSource.BLUETOOTH && bt.devices.size > 1 && !rec.isActive
    ElevatedCard(Modifier.fillMaxWidth().padding(start = cardPad, end = cardPad, top = 4.dp, bottom = 12.dp)) {
        Column(
            Modifier.fillMaxWidth().padding(innerPad),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // 麦克风状态
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(enabled = canSwitchBt) { btMenuOpen = true },
            ) {
                val isProbingBt = micSource == MicSource.BLUETOOTH && !rec.isActive && bt.probing && !bt.available
                if (isProbingBt) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(20.dp),
                        strokeWidth = 2.dp,
                    )
                } else {
                    Icon(
                        when {
                            rec.isActive && rec.usingBluetooth -> Icons.Filled.BluetoothConnected
                            micSource == MicSource.PHONE && !rec.isActive -> Icons.Filled.Mic
                            bt.available -> Icons.Filled.Bluetooth
                            else -> Icons.Filled.BluetoothDisabled
                        },
                        contentDescription = null,
                        tint = if (micSource == MicSource.PHONE || bt.available) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.outline,
                    )
                }
                Spacer(Modifier.width(8.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        when {
                            micSource == MicSource.PHONE && !rec.isActive -> stringResource(R.string.home_mic_phone_title)
                            isProbingBt -> stringResource(R.string.home_mic_bt_probing)
                            bt.available -> (bt.deviceName ?: stringResource(R.string.home_mic_bt_default))
                            else -> stringResource(R.string.home_mic_bt_disconnected)
                        },
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        when {
                            micSource == MicSource.PHONE && !rec.isActive ->
                                stringResource(
                                    if (bt.available) R.string.home_mic_phone_desc_bt_connected
                                    else R.string.home_mic_phone_desc
                                )
                            isProbingBt -> stringResource(R.string.home_mic_bt_probing_desc)
                            canSwitchBt -> stringResource(R.string.home_mic_bt_multi_desc, bt.devices.size)
                            bt.available -> stringResource(R.string.home_mic_bt_connected_desc)
                            else -> stringResource(R.string.home_mic_bt_disconnected_desc)
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (micSource == MicSource.BLUETOOTH && !bt.available && !isProbingBt && !rec.isActive) {
                    TextButton(onClick = onOpenBtSettings) { Text(stringResource(R.string.home_connect_btn)) }
                } else if (canSwitchBt) {
                    Box {
                        TextButton(onClick = { btMenuOpen = true }) {
                            Text(stringResource(R.string.home_switch_bt_btn))
                        }
                        DropdownMenu(expanded = btMenuOpen, onDismissRequest = { btMenuOpen = false }) {
                            bt.devices.forEach { dev ->
                                val isSelected = dev.id == bt.selectedDevice?.id
                                DropdownMenuItem(
                                    text = { Text(dev.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                    leadingIcon = {
                                        if (isSelected) {
                                            Icon(
                                                Icons.Filled.Check,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.primary,
                                            )
                                        }
                                    },
                                    onClick = {
                                        btMenuOpen = false
                                        onSelectBtDevice(dev)
                                    },
                                )
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(sectionGap))
            Text(
                formatDuration(rec.elapsedMs),
                style = if (compact) MaterialTheme.typography.headlineLarge else MaterialTheme.typography.displayMedium,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Light,
            )
            Text(
                when (rec.status) {
                    Status.IDLE -> stringResource(
                        R.string.home_status_ready,
                        stringResource(micSource.labelRes),
                        stringResource(audioQuality.labelRes),
                        stringResource(saveFormat.labelRes),
                    )
                    Status.PREPARING -> stringResource(
                        if (rec.usingBluetooth) R.string.home_status_preparing_bt else R.string.home_status_preparing
                    )
                    Status.RECORDING -> {
                        val ch = stringResource(if (rec.channels >= 2) R.string.common_stereo else R.string.common_mono)
                        stringResource(R.string.home_status_recording, rec.deviceName ?: "", formatRate(rec.sampleRate), ch)
                    }
                    Status.PAUSED -> stringResource(R.string.home_status_paused)
                    Status.SAVING -> stringResource(R.string.home_status_saving_m4a)
                },
                style = MaterialTheme.typography.bodyMedium,
                color = if (rec.status == Status.RECORDING) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            rec.warning?.let {
                Spacer(Modifier.height(4.dp))
                Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
            Spacer(Modifier.height(10.dp))
            LinearProgressIndicator(
                progress = { if (rec.status == Status.RECORDING) rec.level else 0f },
                modifier = Modifier.fillMaxWidth().height(6.dp).clip(CircleShape),
            )
            Spacer(Modifier.height(14.dp))

            when (rec.status) {
                Status.IDLE -> RecordButton(onClick = onRecord)
                Status.PREPARING, Status.SAVING -> Box(Modifier.size(80.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
                Status.RECORDING, Status.PAUSED -> Row(
                    horizontalArrangement = Arrangement.spacedBy(24.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    FilledTonalButton(
                        onClick = if (rec.status == Status.RECORDING) onPause else onResume,
                        shape = CircleShape,
                        modifier = Modifier.size(64.dp),
                        contentPadding = PaddingValues(0.dp),
                    ) {
                        Icon(
                            if (rec.status == Status.RECORDING) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                            contentDescription = stringResource(R.string.home_cd_pause_resume),
                        )
                    }
                    Button(
                        onClick = onStop,
                        shape = CircleShape,
                        modifier = Modifier.size(80.dp),
                        contentPadding = PaddingValues(0.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFE53935)),
                    ) {
                        Icon(Icons.Filled.Stop, contentDescription = stringResource(R.string.home_cd_stop), modifier = Modifier.size(36.dp), tint = Color.White)
                    }
                }
            }

            if (!rec.isActive) {
                Spacer(Modifier.height(14.dp))
                Column(
                    Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    OptionRow(label = stringResource(R.string.home_label_mic_source)) {
                        MicSource.entries.forEach { src ->
                            FilterChip(
                                selected = micSource == src,
                                onClick = { onMicSourceChange(src) },
                                label = { Text(stringResource(src.chipLabelRes), maxLines = 1) },
                                colors = strongFilterChipColors(),
                            )
                        }
                    }
                    OptionRow(label = stringResource(R.string.home_label_playback_output)) {
                        PlaybackOutput.entries.forEach { out ->
                            FilterChip(
                                selected = playbackOutput == out,
                                onClick = { onPlaybackOutputChange(out) },
                                label = { Text(stringResource(out.chipLabelRes), maxLines = 1) },
                                colors = strongFilterChipColors(),
                            )
                        }
                    }
                    OptionRow(label = stringResource(R.string.home_label_channel_mode)) {
                        AudioQuality.entries.forEach { q ->
                            FilterChip(
                                selected = audioQuality == q,
                                onClick = { onAudioQualityChange(q) },
                                label = { Text(stringResource(q.labelRes), maxLines = 1) },
                                colors = strongFilterChipColors(),
                            )
                        }
                    }
                    OptionRow(label = stringResource(R.string.home_label_bt_gain)) {
                        BtGainLevel.entries.forEach { level ->
                            FilterChip(
                                selected = btGain == level,
                                onClick = { onBtGainChange(level) },
                                label = { Text(stringResource(level.labelRes), maxLines = 1) },
                                colors = strongFilterChipColors(),
                            )
                        }
                    }
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    stringResource(audioQuality.summaryResFor(SaveFormat.M4A)),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

@Composable
private fun OptionRow(
    label: String,
    content: @Composable () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            modifier = Modifier
                .widthIn(min = 56.dp)
                .padding(end = 10.dp),
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(0.dp),
            modifier = Modifier.weight(1f),
        ) {
            content()
        }
    }
}

@Composable
private fun SettingsDialog(
    currentLanguage: AppLanguage,
    currentThemeMode: AppThemeMode,
    currentOrientation: AppOrientation,
    playbackOutput: PlaybackOutput,
    voiceEnhance: Boolean,
    interruptAlertSound: Boolean,
    interruptAlertFlash: Boolean,
    currentVersion: String,
    checkingUpdate: Boolean,
    onSelectLanguage: (AppLanguage) -> Unit,
    onSelectThemeMode: (AppThemeMode) -> Unit,
    onSelectOrientation: (AppOrientation) -> Unit,
    onSelectPlaybackOutput: (PlaybackOutput) -> Unit,
    onToggleVoiceEnhance: (Boolean) -> Unit,
    onToggleInterruptSound: (Boolean) -> Unit,
    onToggleInterruptFlash: (Boolean) -> Unit,
    onCheckUpdate: () -> Unit,
    onDismiss: () -> Unit,
) {
    val settingsScroll = rememberScrollState()
    val chipColors = strongFilterChipColors()
    AlertDialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
        modifier = Modifier
            .fillMaxWidth(0.92f)
            .widthIn(max = 520.dp),
        title = { Text(stringResource(R.string.settings_title)) },
        text = {
            Column(
                Modifier
                    .fillMaxWidth()
                    .heightIn(max = 520.dp)
                    .verticalScrollbar(settingsScroll)
                    .verticalScroll(settingsScroll)
                    .padding(end = 10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                SettingsSectionCard(title = stringResource(R.string.settings_language)) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        AppLanguage.entries.forEach { lang ->
                            FilterChip(
                                selected = currentLanguage == lang,
                                onClick = { onSelectLanguage(lang) },
                                label = { Text(stringResource(lang.labelRes), maxLines = 1) },
                                colors = chipColors,
                            )
                        }
                    }
                }
                SettingsSectionCard(title = stringResource(R.string.settings_appearance)) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        AppThemeMode.entries.forEach { mode ->
                            FilterChip(
                                selected = currentThemeMode == mode,
                                onClick = { onSelectThemeMode(mode) },
                                label = { Text(stringResource(mode.labelRes), maxLines = 1) },
                                colors = chipColors,
                            )
                        }
                    }
                }
                SettingsSectionCard(title = stringResource(R.string.settings_orientation)) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        AppOrientation.entries.forEach { ori ->
                            FilterChip(
                                selected = currentOrientation == ori,
                                onClick = { onSelectOrientation(ori) },
                                label = { Text(stringResource(ori.labelRes), maxLines = 1) },
                                colors = chipColors,
                            )
                        }
                    }
                }
                SettingsSectionCard(title = stringResource(R.string.settings_playback_output)) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        PlaybackOutput.entries.forEach { out ->
                            FilterChip(
                                selected = playbackOutput == out,
                                onClick = { onSelectPlaybackOutput(out) },
                                label = { Text(stringResource(out.labelRes), maxLines = 1) },
                                colors = chipColors,
                            )
                        }
                    }
                    Text(
                        stringResource(R.string.settings_playback_output_desc),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                SettingsSectionCard(title = stringResource(R.string.settings_recording_audio)) {
                    FilterChip(
                        selected = voiceEnhance,
                        onClick = { onToggleVoiceEnhance(!voiceEnhance) },
                        label = { Text(stringResource(R.string.settings_voice_enhance), maxLines = 1) },
                        colors = chipColors,
                    )
                    Text(
                        stringResource(R.string.settings_voice_enhance_desc),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                SettingsSectionCard(title = stringResource(R.string.settings_interrupt_alerts)) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        FilterChip(
                            selected = interruptAlertSound,
                            onClick = { onToggleInterruptSound(!interruptAlertSound) },
                            label = { Text(stringResource(R.string.settings_interrupt_sound), maxLines = 1) },
                            colors = chipColors,
                        )
                        FilterChip(
                            selected = interruptAlertFlash,
                            onClick = { onToggleInterruptFlash(!interruptAlertFlash) },
                            label = { Text(stringResource(R.string.settings_interrupt_flash), maxLines = 1) },
                            colors = chipColors,
                        )
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(
                        stringResource(R.string.settings_interrupt_alerts_desc),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                SettingsSectionCard(title = stringResource(R.string.settings_version)) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            stringResource(R.string.settings_current_version, currentVersion),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        FilledTonalButton(
                            onClick = onCheckUpdate,
                            enabled = !checkingUpdate,
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                        ) {
                            Text(
                                stringResource(
                                    if (checkingUpdate) R.string.settings_checking
                                    else R.string.settings_check_update
                                )
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_close)) }
        },
    )
}

@Composable
private fun SettingsSectionCard(
    title: String,
    content: @Composable () -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.42f),
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                title,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
            )
            content()
        }
    }
}

@Composable
private fun UpdateAvailableDialog(
    release: ReleaseInfo,
    onDownload: () -> Unit,
    onOpenGithub: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.update_title, release.tagName)) },
        text = {
            val notesScroll = rememberScrollState()
            Column(
                Modifier
                    .heightIn(max = 300.dp)
                    .verticalScrollbar(notesScroll)
                    .verticalScroll(notesScroll)
                    .padding(end = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (release.apkSize > 0) {
                    Text(
                        stringResource(R.string.update_size_fmt, formatSize(release.apkSize)),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                if (release.notes.isNotBlank()) {
                    Text(release.notes, style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = {
            if (release.apkUrl != null) {
                Button(onClick = onDownload) {
                    Text(stringResource(R.string.update_download_install))
                }
            } else {
                Button(onClick = onOpenGithub) {
                    Text(stringResource(R.string.update_open_github))
                }
            }
        },
        dismissButton = {
            Row {
                if (release.apkUrl != null) {
                    TextButton(onClick = onOpenGithub) { Text(stringResource(R.string.update_open_github)) }
                }
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.update_later)) }
            }
        },
    )
}

@Composable
private fun UpdateDownloadDialog(
    state: AppViewModel.UpdateDownloadState,
    onOpenBrowser: () -> Unit,
    onCancel: () -> Unit,
) {
    val p = state.progress
    val routeLabel = stringResource(
        if (p.isMirror) R.string.update_route_mirror else R.string.update_route_direct,
        p.routeIndex,
        p.routeCount,
    )
    AlertDialog(
        onDismissRequest = {},
        title = { Text(stringResource(R.string.update_downloading_title, state.release.tagName)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    routeLabel,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
                if (p.downloadedBytes > 0L && p.fraction >= 0f) {
                    LinearProgressIndicator(
                        progress = { p.fraction },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text(
                        "${formatSize(p.downloadedBytes)} / ${formatSize(p.totalBytes)} (${(p.fraction * 100).toInt()}%)",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    Text(
                        if (p.downloadedBytes > 0L) formatSize(p.downloadedBytes)
                        else stringResource(R.string.update_connecting),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onOpenBrowser) {
                Text(stringResource(R.string.update_open_browser))
            }
        },
        dismissButton = {
            TextButton(onClick = onCancel) {
                Text(stringResource(R.string.common_cancel))
            }
        },
    )
}

private fun formatRate(rate: Int): String =
    if (rate % 1000 == 0) "${rate / 1000} kHz" else String.format(java.util.Locale.US, "%.1f kHz", rate / 1000.0)

@Composable
private fun RecordButton(onClick: () -> Unit) {
    Button(
        onClick = onClick,
        shape = CircleShape,
        modifier = Modifier.size(80.dp),
        contentPadding = PaddingValues(0.dp),
        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFE53935)),
    ) {
        Icon(Icons.Filled.Mic, contentDescription = stringResource(R.string.home_cd_start_record), modifier = Modifier.size(36.dp), tint = Color.White)
    }
}

@Composable
private fun StoragePermissionBanner(onGrant: () -> Unit) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, top = 8.dp),
    ) {
        Row(
            Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Filled.Folder, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.home_storage_banner_title), style = MaterialTheme.typography.titleSmall)
                Text(
                    stringResource(R.string.home_storage_banner_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.width(8.dp))
            TextButton(onClick = onGrant) { Text(stringResource(R.string.home_storage_banner_btn)) }
        }
    }
}

@Composable
private fun DayBatchActionBar(
    hasSelection: Boolean,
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
            val shareColor = if (hasSelection) MaterialTheme.colorScheme.onSurface
            else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.35f)
            val deleteColor = if (hasSelection) MaterialTheme.colorScheme.error
            else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.35f)

            Column(
                modifier = Modifier
                    .weight(1f)
                    .clickable(enabled = hasSelection, onClick = onShare)
                    .padding(vertical = 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Icon(Icons.Filled.Share, contentDescription = stringResource(R.string.common_share), tint = shareColor, modifier = Modifier.size(22.dp))
                Text(stringResource(R.string.common_share), style = MaterialTheme.typography.labelMedium, color = shareColor)
            }
            Column(
                modifier = Modifier
                    .weight(1f)
                    .clickable(enabled = hasSelection, onClick = onDelete)
                    .padding(vertical = 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Icon(Icons.Filled.Delete, contentDescription = stringResource(R.string.common_delete), tint = deleteColor, modifier = Modifier.size(22.dp))
                Text(stringResource(R.string.common_delete), style = MaterialTheme.typography.labelMedium, color = deleteColor)
            }
        }
    }
}

@Composable
private fun DayCard(
    group: DayGroup,
    lastMergedName: String?,
    selectionMode: Boolean,
    selected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val hasLastMerged = lastMergedName != null
    Card(
        colors = when {
            selectionMode && selected -> CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.85f)
            )
            hasLastMerged -> CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.28f)
            )
            else -> CardDefaults.cardColors()
        },
        border = when {
            selectionMode && selected -> BorderStroke(2.dp, MaterialTheme.colorScheme.primary)
            hasLastMerged -> BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary)
            else -> null
        },
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick,
            ),
    ) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (selectionMode) {
                    Checkbox(
                        checked = selected,
                        onCheckedChange = { onClick() },
                    )
                    Spacer(Modifier.width(8.dp))
                }
                Box(
                    Modifier.size(48.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primaryContainer),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        group.day.dayOfMonth.toString(),
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                }
                Spacer(Modifier.width(16.dp))
                Column(Modifier.weight(1f)) {
                    Text(formatDay(group.day), style = MaterialTheme.typography.titleMedium)
                    Text(
                        stringResource(R.string.home_day_summary, group.recordings.size, formatDuration(group.totalDurationMs)),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (!selectionMode) {
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null)
                }
            }
            if (lastMergedName != null) {
                Spacer(Modifier.height(10.dp))
                Surface(
                    color = MaterialTheme.colorScheme.primary.copy(alpha = 0.12f),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            Icons.AutoMirrored.Filled.CallMerge,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            stringResource(R.string.home_latest_merged, lastMergedName),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}
