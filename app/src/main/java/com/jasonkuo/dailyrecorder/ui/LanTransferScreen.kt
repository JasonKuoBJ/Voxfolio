@file:OptIn(ExperimentalMaterial3Api::class)

package com.jasonkuo.dailyrecorder.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.res.Configuration
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Devices
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.jasonkuo.dailyrecorder.R
import com.jasonkuo.dailyrecorder.data.DayGroup
import com.jasonkuo.dailyrecorder.data.LanPeer
import com.jasonkuo.dailyrecorder.data.LanTransferManager
import com.jasonkuo.dailyrecorder.data.ReceiverState
import com.jasonkuo.dailyrecorder.data.Recording

/**
 * 局域网互传：在同一 Wi-Fi 下将录音直接发送到另一台安装「声册 / Voxfolio」的设备，
 * 目标设备自动保存到 Recordings/每日录音/对应日期/ 并刷新列表。
 */
@Composable
fun LanTransferScreen(
    vm: AppViewModel,
    initialTab: Int = 0,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val days by vm.days.collectAsStateWithLifecycle()
    val rootRecordings by vm.rootRecordings.collectAsStateWithLifecycle()
    val peers by vm.lanPeers.collectAsStateWithLifecycle()
    val discovering by vm.lanDiscovering.collectAsStateWithLifecycle()
    val receiverState by vm.lanReceiverState.collectAsStateWithLifecycle()
    val sendProgress by vm.lanSendProgress.collectAsStateWithLifecycle()
    val lastLanTarget by vm.lastLanTarget.collectAsStateWithLifecycle()
    val snackbar = rememberMessageSnackbar(vm)

    var selectedTab by rememberSaveable { mutableIntStateOf(initialTab.coerceIn(0, 1)) }
    val selectedPaths = remember { mutableStateListOf<String>() }
    var chosenPeer by remember { mutableStateOf<LanPeer?>(null) }
    var manualAddress by rememberSaveable { mutableStateOf("") }
    var showManualInput by rememberSaveable { mutableStateOf(false) }
    var verifyingManual by remember { mutableStateOf(false) }
    var fileSearchQuery by rememberSaveable { mutableStateOf("") }

    LaunchedEffect(lastLanTarget) {
        if (manualAddress.isBlank() && lastLanTarget.isNotBlank()) {
            manualAddress = lastLanTarget
        }
    }

    val allByPath = remember(days, rootRecordings) {
        (days.flatMap { it.recordings } + rootRecordings).associateBy { it.path }
    }

    LaunchedEffect(Unit) {
        val preselected = vm.consumePendingLanSendPaths()
        if (preselected.isNotEmpty() && selectedPaths.isEmpty()) {
            preselected.filter { it in allByPath }.forEach { selectedPaths.add(it) }
            selectedTab = 0
        }
    }

    // 当只发现一台设备且尚未手动选择时，自动选中它
    LaunchedEffect(peers) {
        if (chosenPeer == null && peers.size == 1) {
            chosenPeer = peers.first()
        } else if (chosenPeer != null) {
            val updated = peers.firstOrNull { it.id == chosenPeer?.id }
            if (updated != null) chosenPeer = updated
        }
    }

    // 根据当前标签自动启停发现 / 接收服务，离开页面时全部清理
    DisposableEffect(selectedTab) {
        if (selectedTab == 0) {
            vm.stopLanReceiving()
            vm.startLanDiscovery()
        } else {
            vm.stopLanDiscovery()
            vm.startLanReceiving()
        }
        onDispose {
            vm.stopLanDiscovery()
            vm.stopLanReceiving()
        }
    }

    val selectedRecordings = remember(selectedPaths.toList(), allByPath) {
        selectedPaths.mapNotNull { allByPath[it] }
    }

    val isLandscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val topBarHeight = if (isLandscape) 44.dp else TopAppBarDefaults.TopAppBarExpandedHeight

    Scaffold(
        topBar = {
            Column {
                TopAppBar(
                    expandedHeight = topBarHeight,
                    title = {
                        Text(
                            stringResource(R.string.lan_title),
                            style = if (isLandscape) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleLarge,
                        )
                    },
                    navigationIcon = {
                        IconButton(onClick = onBack) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.common_back))
                        }
                    },
                )
                TabRow(selectedTabIndex = selectedTab) {
                    Tab(
                        selected = selectedTab == 0,
                        onClick = { selectedTab = 0 },
                        text = { Text(stringResource(R.string.lan_tab_send)) },
                        icon = if (!isLandscape) ({ Icon(Icons.AutoMirrored.Filled.Send, null, modifier = Modifier.size(18.dp)) }) else null,
                    )
                    Tab(
                        selected = selectedTab == 1,
                        onClick = { selectedTab = 1 },
                        text = { Text(stringResource(R.string.lan_tab_receive)) },
                        icon = if (!isLandscape) ({ Icon(Icons.Filled.Download, null, modifier = Modifier.size(18.dp)) }) else null,
                    )
                }
            }
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        if (selectedTab == 0) {
            SendTabContent(
                modifier = Modifier.fillMaxSize().padding(padding),
                days = days,
                rootRecordings = rootRecordings,
                peers = peers,
                discovering = discovering,
                chosenPeer = chosenPeer,
                manualAddress = manualAddress,
                showManualInput = showManualInput,
                verifyingManual = verifyingManual,
                searchQuery = fileSearchQuery,
                selectedPaths = selectedPaths,
                selectedRecordings = selectedRecordings,
                sending = sendProgress != null,
                onSelectPeer = { chosenPeer = it },
                onRefreshDiscovery = {
                    vm.stopLanDiscovery()
                    vm.startLanDiscovery()
                },
                onToggleManualInput = { showManualInput = !showManualInput },
                onManualAddressChange = { manualAddress = it },
                onSearchQueryChange = { fileSearchQuery = it },
                onConnectManual = {
                    val parsed = LanTransferManager.parseHostPort(manualAddress)
                    if (parsed == null) {
                        vm.toast(context.getString(R.string.lan_invalid_address))
                    } else {
                        verifyingManual = true
                        vm.verifyLanPeer(parsed.first, parsed.second) { peer ->
                            verifyingManual = false
                            if (peer != null) {
                                chosenPeer = peer
                                showManualInput = false
                                vm.setLastLanTarget("${peer.host}:${peer.port}")
                                vm.toast(context.getString(R.string.lan_connected_device, peer.name))
                            } else {
                                vm.toast(context.getString(R.string.lan_connect_failed))
                            }
                        }
                    }
                },
                onToggleFile = { path ->
                    if (path in selectedPaths) selectedPaths.remove(path) else selectedPaths.add(path)
                },
                onClearSelection = { selectedPaths.clear() },
                onSend = {
                    val peer = chosenPeer ?: return@SendTabContent
                    vm.setLastLanTarget("${peer.host}:${peer.port}")
                    vm.sendLanFiles(peer, selectedRecordings) {
                        selectedPaths.clear()
                    }
                },
            )
        } else {
            ReceiveTabContent(
                modifier = Modifier.fillMaxSize().padding(padding),
                state = receiverState,
                onCopyAddress = { addr ->
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("lan_address", addr))
                    vm.toast(context.getString(R.string.lan_address_copied))
                },
                onRestart = {
                    vm.stopLanReceiving()
                    vm.startLanReceiving()
                },
            )
        }
    }

    sendProgress?.let { p ->
        AlertDialog(
            onDismissRequest = {},
            title = { Text(stringResource(R.string.lan_sending_title, p.fileIndex, p.fileCount)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        p.fileName,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    LinearProgressIndicator(
                        progress = { p.fraction },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text(
                        "${formatSize(p.bytesSent)} / ${formatSize(p.totalBytes)} (${(p.fraction * 100).toInt()}%)",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = vm::cancelLanSend) {
                    Text(stringResource(R.string.common_cancel))
                }
            },
        )
    }
}

@Composable
private fun SendTabContent(
    modifier: Modifier,
    days: List<DayGroup>,
    rootRecordings: List<Recording>,
    peers: List<LanPeer>,
    discovering: Boolean,
    chosenPeer: LanPeer?,
    manualAddress: String,
    showManualInput: Boolean,
    verifyingManual: Boolean,
    searchQuery: String,
    selectedPaths: List<String>,
    selectedRecordings: List<Recording>,
    sending: Boolean,
    onSelectPeer: (LanPeer) -> Unit,
    onRefreshDiscovery: () -> Unit,
    onToggleManualInput: () -> Unit,
    onManualAddressChange: (String) -> Unit,
    onSearchQueryChange: (String) -> Unit,
    onConnectManual: () -> Unit,
    onToggleFile: (String) -> Unit,
    onClearSelection: () -> Unit,
    onSend: () -> Unit,
) {
    val totalSelectedBytes = selectedRecordings.sumOf { it.sizeBytes }
    val trimmedQuery = searchQuery.trim()
    val filteredRoot = remember(rootRecordings, trimmedQuery) {
        if (trimmedQuery.isEmpty()) rootRecordings
        else rootRecordings.filter { it.name.contains(trimmedQuery, ignoreCase = true) }
    }
    val filteredDays = remember(days, trimmedQuery) {
        if (trimmedQuery.isEmpty()) days
        else days.mapNotNull { g ->
            val matched = g.recordings.filter { it.name.contains(trimmedQuery, ignoreCase = true) }
            if (matched.isEmpty()) null else g.copy(recordings = matched)
        }
    }
    val fileListState = rememberLazyListState()
    val wideLeftScrollState = rememberScrollState()

    val devicePane: @Composable (Modifier) -> Unit = { mod ->
        Column(mod.padding(horizontal = 16.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            ElevatedCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Filled.Devices,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            stringResource(R.string.lan_target_device),
                            style = MaterialTheme.typography.titleSmall,
                            modifier = Modifier.weight(1f),
                        )
                        if (discovering) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(14.dp),
                                strokeWidth = 2.dp,
                            )
                            Spacer(Modifier.width(6.dp))
                        }
                        IconButton(onClick = onToggleManualInput, modifier = Modifier.size(30.dp)) {
                            Icon(
                                Icons.Filled.Keyboard,
                                contentDescription = stringResource(R.string.lan_manual_toggle),
                                tint = if (showManualInput) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                        IconButton(onClick = onRefreshDiscovery, modifier = Modifier.size(30.dp)) {
                            Icon(
                                Icons.Filled.Refresh,
                                contentDescription = stringResource(R.string.lan_rescan),
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }

                    if (peers.isEmpty() && chosenPeer == null) {
                        Text(
                            stringResource(R.string.lan_no_peers_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        val displayPeers = buildList {
                            addAll(peers)
                            if (chosenPeer != null && peers.none { it.id == chosenPeer.id }) {
                                add(0, chosenPeer)
                            }
                        }
                        displayPeers.forEach { peer ->
                            val selected = chosenPeer?.id == peer.id
                            Card(
                                colors = if (selected) {
                                    CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.85f))
                                } else {
                                    CardDefaults.cardColors()
                                },
                                border = if (selected) BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else null,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onSelectPeer(peer) },
                            ) {
                                Row(
                                    Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(Modifier.weight(1f)) {
                                        Text(peer.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text(
                                            "${peer.host}:${peer.port}",
                                            style = MaterialTheme.typography.labelSmall,
                                            fontFamily = FontFamily.Monospace,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    if (selected) {
                                        Icon(
                                            Icons.Filled.CheckCircle,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(20.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }

                    if (showManualInput) {
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            OutlinedTextField(
                                value = manualAddress,
                                onValueChange = onManualAddressChange,
                                placeholder = { Text(stringResource(R.string.lan_manual_hint)) },
                                singleLine = true,
                                textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                modifier = Modifier.weight(1f),
                            )
                            OutlinedButton(
                                onClick = onConnectManual,
                                enabled = manualAddress.isNotBlank() && !verifyingManual,
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                            ) {
                                Text(
                                    stringResource(
                                        if (verifyingManual) R.string.lan_connecting else R.string.lan_connect
                                    )
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    val filePickerPane: @Composable (Modifier) -> Unit = { mod ->
        Column(mod) {
            OutlinedTextField(
                value = searchQuery,
                onValueChange = onSearchQueryChange,
                singleLine = true,
                placeholder = { Text(stringResource(R.string.all_search_hint)) },
                leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                trailingIcon = {
                    if (searchQuery.isNotEmpty()) {
                        IconButton(onClick = { onSearchQueryChange("") }) {
                            Icon(Icons.Filled.Close, contentDescription = null)
                        }
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp),
            )
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    if (selectedRecordings.isEmpty()) stringResource(R.string.lan_pick_files_hint)
                    else stringResource(R.string.lan_selected_summary, selectedRecordings.size, formatSize(totalSelectedBytes)),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (selectedRecordings.isEmpty()) MaterialTheme.colorScheme.onSurfaceVariant
                    else MaterialTheme.colorScheme.primary,
                    modifier = Modifier.weight(1f),
                )
                if (selectedRecordings.isNotEmpty()) {
                    TextButton(
                        onClick = onClearSelection,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                    ) {
                        Text(stringResource(R.string.concat_clear_selected))
                    }
                }
            }
            LazyColumn(
                state = fileListState,
                modifier = Modifier
                    .weight(1f)
                    .verticalScrollbar(fileListState),
            ) {
                if (filteredRoot.isNotEmpty()) {
                    item(key = "lan_header_root") {
                        Text(
                            stringResource(R.string.concat_root_folder),
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(MaterialTheme.colorScheme.surface)
                                .padding(horizontal = 16.dp, vertical = 8.dp),
                        )
                    }
                    items(filteredRoot, key = { "lan_${it.path}" }) { rec ->
                        val checked = rec.path in selectedPaths
                        LanFilePickerRow(rec = rec, checked = checked, onClick = { onToggleFile(rec.path) })
                    }
                }
                filteredDays.forEach { group ->
                    item(key = "lan_header_${group.day}") {
                        Text(
                            formatDay(group.day),
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(MaterialTheme.colorScheme.surface)
                                .padding(horizontal = 16.dp, vertical = 8.dp),
                        )
                    }
                    items(group.recordings, key = { "lan_${it.path}" }) { rec ->
                        val checked = rec.path in selectedPaths
                        LanFilePickerRow(rec = rec, checked = checked, onClick = { onToggleFile(rec.path) })
                    }
                }
                if (filteredDays.isEmpty() && filteredRoot.isEmpty()) {
                    item {
                        Text(
                            stringResource(
                                if (days.isEmpty() && rootRecordings.isEmpty()) R.string.concat_no_recordings
                                else R.string.all_search_empty
                            ),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(16.dp),
                        )
                    }
                }
            }
        }
    }

    val sendButtonBar: @Composable () -> Unit = {
        Surface(tonalElevation = 4.dp) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
            ) {
                Button(
                    onClick = onSend,
                    enabled = chosenPeer != null && selectedRecordings.isNotEmpty() && !sending,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.AutoMirrored.Filled.Send, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    val label = if (chosenPeer != null && selectedRecordings.isNotEmpty()) {
                        stringResource(R.string.lan_send_btn_ready, chosenPeer.name, selectedRecordings.size)
                    } else {
                        stringResource(R.string.lan_send_btn_idle)
                    }
                    Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }

    BoxWithConstraints(modifier) {
        val isWide = maxWidth >= 600.dp
        if (isWide) {
            Row(Modifier.fillMaxSize()) {
                Column(Modifier.weight(0.45f).fillMaxHeight()) {
                    Column(
                        Modifier
                            .weight(1f)
                            .verticalScrollbar(wideLeftScrollState)
                            .verticalScroll(wideLeftScrollState),
                    ) {
                        devicePane(Modifier.fillMaxWidth())
                    }
                    sendButtonBar()
                }
                filePickerPane(Modifier.weight(0.55f).fillMaxHeight())
            }
        } else {
            Column(Modifier.fillMaxSize()) {
                devicePane(Modifier.fillMaxWidth())
                HorizontalDivider()
                filePickerPane(Modifier.weight(1f).fillMaxWidth())
                sendButtonBar()
            }
        }
    }
}

@Composable
private fun LanFilePickerRow(
    rec: Recording,
    checked: Boolean,
    onClick: () -> Unit,
) {
    ListItem(
        colors = if (checked) {
            ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f))
        } else {
            ListItemDefaults.colors()
        },
        headlineContent = {
            Text(
                rec.name,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                fontWeight = if (checked) FontWeight.SemiBold else FontWeight.Normal,
                color = if (checked) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
            )
        },
        supportingContent = {
            Text("${formatClock(rec.modifiedAt)} · ${formatDuration(rec.durationMs)} · ${formatSize(rec.sizeBytes)} · ${rec.formatLabel}")
        },
        leadingContent = {
            Checkbox(checked = checked, onCheckedChange = { onClick() })
        },
        modifier = Modifier.clickable(onClick = onClick),
    )
}

@Composable
private fun ReceiveTabContent(
    modifier: Modifier,
    state: ReceiverState,
    onCopyAddress: (String) -> Unit,
    onRestart: () -> Unit,
) {
    val addressText = if (state.localIp != null && state.port > 0) {
        "${state.localIp}:${state.port}"
    } else null
    val receiveListState = rememberLazyListState()

    LazyColumn(
        state = receiveListState,
        modifier = modifier.verticalScrollbar(receiveListState),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            ElevatedCard(Modifier.fillMaxWidth()) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .padding(18.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Box(
                        Modifier
                            .size(52.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primaryContainer),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            Icons.Filled.Wifi,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.size(28.dp),
                        )
                    }
                    Text(
                        if (state.running) stringResource(R.string.lan_receiving_ready, state.deviceName)
                        else stringResource(R.string.lan_receiving_stopped),
                        style = MaterialTheme.typography.titleMedium,
                    )
                    if (addressText != null) {
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            shape = RoundedCornerShape(10.dp),
                        ) {
                            Row(
                                Modifier.padding(start = 14.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    addressText,
                                    style = MaterialTheme.typography.titleMedium,
                                    fontFamily = FontFamily.Monospace,
                                )
                                Spacer(Modifier.width(6.dp))
                                IconButton(
                                    onClick = { onCopyAddress(addressText) },
                                    modifier = Modifier.size(32.dp),
                                ) {
                                    Icon(
                                        Icons.Filled.ContentCopy,
                                        contentDescription = stringResource(R.string.lan_copy_address),
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            }
                        }
                    } else if (state.running) {
                        Text(
                            stringResource(R.string.lan_no_wifi_ip),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    state.error?.let { err ->
                        Text(err, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                        OutlinedButton(onClick = onRestart) {
                            Text(stringResource(R.string.lan_retry))
                        }
                    }
                    Text(
                        stringResource(R.string.lan_receive_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        state.currentReceive?.let { p ->
            item {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            stringResource(R.string.lan_receiving_file, p.fileName),
                            style = MaterialTheme.typography.titleSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        LinearProgressIndicator(
                            progress = { p.fraction },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Text(
                            "${formatSize(p.bytesReceived)} / ${formatSize(p.totalBytes)} (${(p.fraction * 100).toInt()}%)",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }

        if (state.receivedFiles.isNotEmpty()) {
            item {
                Text(
                    stringResource(R.string.lan_received_list_title, state.receivedFiles.size),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            items(state.receivedFiles, key = { it.savedPath }) { item ->
                Card(Modifier.fillMaxWidth()) {
                    Row(
                        Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            Icons.Filled.CheckCircle,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp),
                        )
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(item.fileName, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                stringResource(R.string.lan_received_item_meta, item.day, formatSize(item.sizeBytes)),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }
}
