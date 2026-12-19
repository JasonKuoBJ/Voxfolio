@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)

package com.jasonkuo.dailyrecorder.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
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
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.CallMerge
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.BluetoothConnected
import androidx.compose.material.icons.filled.BluetoothDisabled
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.jasonkuo.dailyrecorder.audio.BtMicState
import com.jasonkuo.dailyrecorder.data.AudioQuality
import com.jasonkuo.dailyrecorder.data.DayGroup
import com.jasonkuo.dailyrecorder.data.MicSource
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
) {
    val context = LocalContext.current
    val days by vm.days.collectAsStateWithLifecycle()
    val rec by vm.recorderState.collectAsStateWithLifecycle()
    val bt by vm.btState.collectAsStateWithLifecycle()
    val saveFormat by vm.saveFormat.collectAsStateWithLifecycle()
    val micSource by vm.micSource.collectAsStateWithLifecycle()
    val audioQuality by vm.audioQuality.collectAsStateWithLifecycle()
    val hasPublicStorage by vm.hasPublicStorage.collectAsStateWithLifecycle()
    val lastMergedPath by vm.lastMergedPath.collectAsStateWithLifecycle()
    val snackbar = rememberMessageSnackbar(vm)
    val lifecycleOwner = LocalLifecycleOwner.current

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
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        vm.refreshBt()
        vm.refreshStorageAndList()
        val useBt = pendingUseBt
        pendingUseBt = null
        if (useBt != null) {
            if (hasPermission(context, Manifest.permission.RECORD_AUDIO)) vm.startRecording(useBt)
            else vm.toast("需要麦克风权限才能录音")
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

    Scaffold(
        topBar = {
            if (daySelectionMode) {
                TopAppBar(
                    title = { Text("已选 ${selectedGroups.size} 天") },
                    navigationIcon = {
                        IconButton(onClick = ::exitDaySelection) {
                            Icon(Icons.Filled.Close, contentDescription = "退出管理")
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
                            Text(if (allDaysSelected) "取消全选" else "全选")
                        }
                    },
                )
            } else {
                TopAppBar(
                    title = { Text("VoiceBind") },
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
        LazyColumn(contentPadding = padding) {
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
                        audioQuality = audioQuality,
                        onAudioQualityChange = vm::setAudioQuality,
                        saveFormat = saveFormat,
                        onFormatChange = vm::setSaveFormat,
                        onRecord = {
                            when (micSource) {
                                MicSource.PHONE -> requestStart(false)
                                MicSource.BLUETOOTH -> {
                                    if (bt.available) requestStart(true) else showNoBtDialog = true
                                }
                            }
                        },
                        onStop = vm::stopRecording,
                        onPause = vm::pauseRecording,
                        onResume = vm::resumeRecording,
                        onOpenBtSettings = openBtSettings,
                    )
                }
            }
            item {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(start = 20.dp, end = 12.dp, top = 8.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "按天浏览",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.weight(1f),
                    )
                    if (days.isNotEmpty() && !daySelectionMode) {
                        TextButton(
                            onClick = {
                                daySelectionMode = true
                                selectedDays.clear()
                            },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                        ) {
                            Text("管理")
                        }
                    }
                }
            }
            if (days.isEmpty()) {
                item {
                    Text(
                        "还没有录音，点击上方红色按钮开始录制",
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

    if (confirmDeleteDays) {
        val totalRecs = selectedGroups.sumOf { it.recordings.size }
        ConfirmDialog(
            title = "批量删除日期目录",
            message = "确定删除选中的 ${selectedGroups.size} 天（共 $totalRecs 条录音）吗？此操作无法撤销。",
            confirmText = "删除",
            onDismiss = { confirmDeleteDays = false },
            onConfirm = { vm.deleteDays(selectedGroups) { exitDaySelection() } },
        )
    }

    if (showNoBtDialog) {
        AlertDialog(
            onDismissRequest = { showNoBtDialog = false },
            icon = { Icon(Icons.Filled.BluetoothDisabled, null) },
            title = { Text("未检测到蓝牙麦克风") },
            text = {
                Text(
                    "请先在蓝牙麦克风设备上开启配对，并在手机「设置 › 蓝牙」中完成连接。\n\n" +
                        "也可以改用手机自带麦克风直接录音。"
                )
            },
            confirmButton = {
                TextButton(onClick = { showNoBtDialog = false; openBtSettings() }) { Text("打开蓝牙设置") }
            },
            dismissButton = {
                TextButton(onClick = { showNoBtDialog = false; requestStart(false) }) { Text("改用手机麦克风") }
            },
        )
    }
}

@Composable
private fun RecorderPanel(
    rec: RecordingService.RecorderState,
    bt: BtMicState,
    micSource: MicSource,
    onMicSourceChange: (MicSource) -> Unit,
    audioQuality: AudioQuality,
    onAudioQualityChange: (AudioQuality) -> Unit,
    saveFormat: SaveFormat,
    onFormatChange: (SaveFormat) -> Unit,
    onRecord: () -> Unit,
    onStop: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onOpenBtSettings: () -> Unit,
) {
    ElevatedCard(Modifier.fillMaxWidth().padding(16.dp)) {
        Column(
            Modifier.fillMaxWidth().padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // 麦克风状态
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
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
                Spacer(Modifier.width(8.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        when {
                            micSource == MicSource.PHONE && !rec.isActive -> "手机自带麦克风"
                            bt.available -> (bt.deviceName ?: "蓝牙麦克风")
                            else -> "未连接蓝牙麦克风"
                        },
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Text(
                        when {
                            micSource == MicSource.PHONE && !rec.isActive ->
                                if (bt.available) "已手动切换为手机麦克风（蓝牙设备已连接）" else "使用手机内置麦克风录音"
                            bt.available -> "已连接蓝牙音频输入设备"
                            else -> "请在系统蓝牙中连接任意蓝牙麦克风"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (micSource == MicSource.BLUETOOTH && !bt.available && !rec.isActive) {
                    TextButton(onClick = onOpenBtSettings) { Text("去连接") }
                }
            }

            Spacer(Modifier.height(20.dp))
            Text(
                formatDuration(rec.elapsedMs),
                style = MaterialTheme.typography.displayMedium,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Light,
            )
            Text(
                when (rec.status) {
                    Status.IDLE -> "就绪 · ${micSource.label} · ${audioQuality.label} · ${saveFormat.label}"
                    Status.PREPARING -> if (rec.usingBluetooth) "正在连接蓝牙麦克风…" else "正在准备…"
                    Status.RECORDING -> {
                        val ch = if (rec.channels >= 2) "立体声" else "单声道"
                        "录音中 · ${rec.deviceName ?: ""} · ${formatRate(rec.sampleRate)} · $ch"
                    }
                    Status.PAUSED -> "已暂停"
                    Status.SAVING -> "正在保存为 M4A…"
                },
                style = MaterialTheme.typography.bodyMedium,
                color = if (rec.status == Status.RECORDING) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            rec.warning?.let {
                Spacer(Modifier.height(4.dp))
                Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
            Spacer(Modifier.height(12.dp))
            LinearProgressIndicator(
                progress = { if (rec.status == Status.RECORDING) rec.level else 0f },
                modifier = Modifier.fillMaxWidth().height(6.dp).clip(CircleShape),
            )
            Spacer(Modifier.height(20.dp))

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
                            contentDescription = "暂停/继续",
                        )
                    }
                    Button(
                        onClick = onStop,
                        shape = CircleShape,
                        modifier = Modifier.size(80.dp),
                        contentPadding = PaddingValues(0.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFE53935)),
                    ) {
                        Icon(Icons.Filled.Stop, contentDescription = "停止", modifier = Modifier.size(36.dp), tint = Color.White)
                    }
                }
            }

            if (!rec.isActive) {
                Spacer(Modifier.height(12.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "录音音源：",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    MicSource.entries.forEach { src ->
                        FilterChip(
                            selected = micSource == src,
                            onClick = { onMicSourceChange(src) },
                            label = { Text(src.label) },
                        )
                    }
                }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "声道模式：",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    AudioQuality.entries.forEach { q ->
                        FilterChip(
                            selected = audioQuality == q,
                            onClick = { onAudioQualityChange(q) },
                            label = { Text(q.label) },
                        )
                    }
                }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "保存格式：",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    SaveFormat.entries.forEach { fmt ->
                        FilterChip(
                            selected = saveFormat == fmt,
                            onClick = { onFormatChange(fmt) },
                            label = { Text(fmt.label) },
                        )
                    }
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    audioQuality.summary,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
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
        Icon(Icons.Filled.Mic, contentDescription = "开始录音", modifier = Modifier.size(36.dp), tint = Color.White)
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
                Text("保存到系统 Recordings 目录", style = MaterialTheme.typography.titleSmall)
                Text(
                    "开启「所有文件访问」权限后，录音将保存到 Recordings/每日录音，方便文件管理器查看且卸载不丢失。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.width(8.dp))
            TextButton(onClick = onGrant) { Text("去开启") }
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
                Icon(Icons.Filled.Share, contentDescription = "分享", tint = shareColor, modifier = Modifier.size(22.dp))
                Text("分享", style = MaterialTheme.typography.labelMedium, color = shareColor)
            }
            Column(
                modifier = Modifier
                    .weight(1f)
                    .clickable(enabled = hasSelection, onClick = onDelete)
                    .padding(vertical = 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Icon(Icons.Filled.Delete, contentDescription = "删除", tint = deleteColor, modifier = Modifier.size(22.dp))
                Text("删除", style = MaterialTheme.typography.labelMedium, color = deleteColor)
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
                containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
            )
            hasLastMerged -> CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.28f)
            )
            else -> CardDefaults.cardColors()
        },
        border = if (hasLastMerged && !(selectionMode && selected)) {
            BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary)
        } else null,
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
                        "${group.recordings.size} 条录音 · 共 ${formatDuration(group.totalDurationMs)}",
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
                            "最新合并：$lastMergedName",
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
