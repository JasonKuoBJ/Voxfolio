@file:OptIn(ExperimentalMaterial3Api::class)

package com.jasonkuo.dailyrecorder.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.jasonkuo.dailyrecorder.data.DayGroup
import com.jasonkuo.dailyrecorder.data.Recording
import com.jasonkuo.dailyrecorder.data.SaveFormat
import java.time.LocalDate
import java.time.format.DateTimeFormatter

private enum class PickerTarget { INTRO, OUTRO }

/**
 * 合并录音：可配置固定的开头和结尾录音，再按点击顺序选择中间录音（可跨天），
 * 最后在下方调整顺序并合成一个新文件。
 */
@Composable
fun ConcatScreen(vm: AppViewModel, initialDay: LocalDate?, onBack: () -> Unit) {
    val days by vm.days.collectAsStateWithLifecycle()
    val saveFormat by vm.saveFormat.collectAsStateWithLifecycle()
    val fixedIntroPath by vm.fixedIntroPath.collectAsStateWithLifecycle()
    val fixedOutroPath by vm.fixedOutroPath.collectAsStateWithLifecycle()
    val useFixedIntro by vm.useFixedIntro.collectAsStateWithLifecycle()
    val useFixedOutro by vm.useFixedOutro.collectAsStateWithLifecycle()
    val lastChapter by vm.lastChapter.collectAsStateWithLifecycle()
    val snackbar = rememberMessageSnackbar(vm)

    var showAll by rememberSaveable { mutableStateOf(initialDay == null) }
    var showMergeDialog by remember { mutableStateOf(false) }
    var pickerTarget by remember { mutableStateOf<PickerTarget?>(null) }
    val selected = remember { mutableStateListOf<Recording>() }

    val allByPath = remember(days) {
        days.flatMap { it.recordings }.associateBy { it.path }
    }
    LaunchedEffect(Unit) {
        val preselected = vm.consumePendingConcatPaths()
        if (preselected.isNotEmpty() && selected.isEmpty()) {
            preselected.mapNotNull { allByPath[it] }.forEach { selected.add(it) }
        }
    }
    val introRec = fixedIntroPath?.let { allByPath[it] }
    val outroRec = fixedOutroPath?.let { allByPath[it] }
    val activeIntro = if (useFixedIntro) introRec else null
    val activeOutro = if (useFixedOutro) outroRec else null

    val visibleDays = if (showAll || initialDay == null) days else days.filter { it.day == initialDay }

    val finalList = remember(activeIntro, activeOutro, selected.toList()) {
        buildList {
            if (activeIntro != null) add(activeIntro)
            addAll(selected)
            if (activeOutro != null) add(activeOutro)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("合并录音") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    if (selected.isNotEmpty()) TextButton(onClick = { selected.clear() }) { Text("清空已选") }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            FixedBookendsCard(
                intro = introRec,
                outro = outroRec,
                useIntro = useFixedIntro && introRec != null,
                useOutro = useFixedOutro && outroRec != null,
                onToggleIntro = vm::setUseFixedIntro,
                onToggleOutro = vm::setUseFixedOutro,
                onPickIntro = { pickerTarget = PickerTarget.INTRO },
                onPickOutro = { pickerTarget = PickerTarget.OUTRO },
            )

            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "依次点击要合并的录音，序号即合并顺序",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                if (initialDay != null) {
                    FilterChip(
                        selected = showAll,
                        onClick = { showAll = !showAll },
                        label = { Text("所有日期") },
                    )
                }
            }

            LazyColumn(Modifier.weight(1f)) {
                visibleDays.forEach { group ->
                    item(key = "header_${group.day}") {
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
                    items(group.recordings, key = { it.path }) { rec ->
                        val index = selected.indexOfFirst { it.path == rec.path }
                        ListItem(
                            headlineContent = { Text(rec.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            supportingContent = {
                                Text("${formatClock(rec.modifiedAt)} · ${formatDuration(rec.durationMs)} · ${rec.formatLabel}")
                            },
                            leadingContent = { OrderBadge(if (index >= 0) index + 1 else null) },
                            modifier = Modifier.clickable {
                                if (index >= 0) selected.removeAt(index) else selected.add(rec)
                            },
                        )
                    }
                }
                if (visibleDays.isEmpty()) {
                    item {
                        Text(
                            "没有可用的录音",
                            modifier = Modifier.padding(16.dp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            SelectedPanel(
                intro = activeIntro,
                outro = activeOutro,
                selected = selected,
                finalList = finalList,
                saveFormatLabel = saveFormat.label,
                onMerge = { showMergeDialog = true },
            )
        }
    }

    if (showMergeDialog) {
        val defaultDate = remember {
            LocalDate.now().format(DateTimeFormatter.ofPattern("yyyyMMdd"))
        }
        val chapterNote = if (saveFormat == SaveFormat.M4A) " · 自动写入文件名作为章节" else ""
        MergeNameDialog(
            initialDate = defaultDate,
            initialChapter = lastChapter,
            summary = "共 ${finalList.size} 段 · 合计 ${formatDuration(finalList.sumOf { it.durationMs })} · ${saveFormat.label}$chapterNote",
            onDismiss = { showMergeDialog = false },
            onConfirm = { fullName, chapter ->
                showMergeDialog = false
                if (chapter.isNotBlank()) vm.setLastChapter(chapter)
                vm.concat(finalList.map { it.file }, fullName, onDone = onBack)
            },
        )
    }

    pickerTarget?.let { target ->
        val currentPath = if (target == PickerTarget.INTRO) fixedIntroPath else fixedOutroPath
        RecordingPickerDialog(
            title = if (target == PickerTarget.INTRO) "选择固定开头录音" else "选择固定结尾录音",
            days = days,
            currentPath = currentPath,
            onDismiss = { pickerTarget = null },
            onSelect = { path ->
                if (target == PickerTarget.INTRO) vm.setFixedIntro(path) else vm.setFixedOutro(path)
                pickerTarget = null
            },
        )
    }
}

@Composable
private fun FixedBookendsCard(
    intro: Recording?,
    outro: Recording?,
    useIntro: Boolean,
    useOutro: Boolean,
    onToggleIntro: (Boolean) -> Unit,
    onToggleOutro: (Boolean) -> Unit,
    onPickIntro: () -> Unit,
    onPickOutro: () -> Unit,
) {
    ElevatedCard(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
    ) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            Text(
                "固定开头 / 结尾（可选）",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(start = 4.dp, bottom = 2.dp),
            )
            BookendRow(
                label = "开头",
                recording = intro,
                checked = useIntro,
                onCheckedChange = onToggleIntro,
                onPick = onPickIntro,
            )
            HorizontalDivider(Modifier.padding(horizontal = 4.dp))
            BookendRow(
                label = "结尾",
                recording = outro,
                checked = useOutro,
                onCheckedChange = onToggleOutro,
                onPick = onPickOutro,
            )
        }
    }
}

@Composable
private fun BookendRow(
    label: String,
    recording: Recording?,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    onPick: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(
            checked = checked,
            onCheckedChange = onCheckedChange,
            enabled = recording != null,
        )
        Text(
            label,
            style = MaterialTheme.typography.labelLarge,
            modifier = Modifier.width(36.dp),
        )
        Column(Modifier.weight(1f)) {
            Text(
                recording?.name ?: "未设置",
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodyMedium,
                color = if (recording != null) MaterialTheme.colorScheme.onSurface
                else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (recording != null) {
                Text(
                    "${recording.day} · ${formatDuration(recording.durationMs)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        TextButton(
            onClick = onPick,
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
        ) {
            Text(if (recording != null) "更换" else "选择")
        }
    }
}

@Composable
private fun RecordingPickerDialog(
    title: String,
    days: List<DayGroup>,
    currentPath: String?,
    onDismiss: () -> Unit,
    onSelect: (String?) -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            if (days.isEmpty()) {
                Text("暂无可选录音", color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                LazyColumn(Modifier.heightIn(max = 360.dp)) {
                    days.forEach { group ->
                        item(key = "pick_day_${group.day}") {
                            Text(
                                formatDay(group.day),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(top = 8.dp, bottom = 4.dp),
                            )
                        }
                        items(group.recordings, key = { "pick_${it.path}" }) { rec ->
                            val isSelected = rec.path == currentPath
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(
                                        if (isSelected) MaterialTheme.colorScheme.primaryContainer
                                        else MaterialTheme.colorScheme.surface
                                    )
                                    .clickable { onSelect(rec.path) }
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        rec.name,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        style = MaterialTheme.typography.bodyMedium,
                                    )
                                    Text(
                                        "${formatClock(rec.modifiedAt)} · ${formatDuration(rec.durationMs)} · ${rec.formatLabel}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                if (isSelected) {
                                    Spacer(Modifier.width(8.dp))
                                    Text(
                                        "当前",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
        dismissButton = {
            if (currentPath != null) {
                TextButton(onClick = { onSelect(null) }) { Text("清除设置") }
            }
        },
    )
}

@Composable
private fun OrderBadge(order: Int?) {
    val color = MaterialTheme.colorScheme.primary
    Box(
        Modifier
            .size(32.dp)
            .then(
                if (order != null) Modifier.background(color, CircleShape)
                else Modifier.border(2.dp, MaterialTheme.colorScheme.outline, CircleShape)
            ),
        contentAlignment = Alignment.Center,
    ) {
        if (order != null) {
            Text(order.toString(), color = MaterialTheme.colorScheme.onPrimary, style = MaterialTheme.typography.labelLarge)
        }
    }
}

@Composable
private fun SelectedPanel(
    intro: Recording?,
    outro: Recording?,
    selected: MutableList<Recording>,
    finalList: List<Recording>,
    saveFormatLabel: String,
    onMerge: () -> Unit,
) {
    Surface(tonalElevation = 3.dp, shadowElevation = 8.dp) {
        Column(Modifier.fillMaxWidth().padding(16.dp)) {
            Text(
                if (finalList.isEmpty()) "尚未选择录音"
                else "合并顺序：共 ${finalList.size} 段 · 合计 ${formatDuration(finalList.sumOf { it.durationMs })}",
                style = MaterialTheme.typography.titleSmall,
            )
            val rates = finalList.map { it.sampleRate to it.channels }.distinct()
            if (rates.size > 1) {
                Text(
                    "所选录音格式不同，将统一转换为第 1 段的格式（${finalList.first().sampleRate} Hz）",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.tertiary,
                )
            }
            if (finalList.isNotEmpty()) {
                LazyColumn(Modifier.heightIn(max = 180.dp)) {
                    if (intro != null) {
                        item(key = "sel_intro") {
                            FixedItemRow(tag = "开头", rec = intro)
                            HorizontalDivider()
                        }
                    }
                    itemsIndexed(selected, key = { _, r -> "sel_${r.path}" }) { i, rec ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("${i + 1}.", modifier = Modifier.width(36.dp), style = MaterialTheme.typography.labelLarge)
                            Column(Modifier.weight(1f)) {
                                Text(rec.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(
                                    "${rec.day} · ${formatDuration(rec.durationMs)}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            IconButton(onClick = { selected.add(i - 1, selected.removeAt(i)) }, enabled = i > 0) {
                                Icon(Icons.Filled.KeyboardArrowUp, contentDescription = "上移")
                            }
                            IconButton(
                                onClick = { selected.add(i + 1, selected.removeAt(i)) },
                                enabled = i < selected.size - 1,
                            ) {
                                Icon(Icons.Filled.KeyboardArrowDown, contentDescription = "下移")
                            }
                            IconButton(onClick = { selected.removeAt(i) }) {
                                Icon(Icons.Filled.Close, contentDescription = "移除")
                            }
                        }
                        HorizontalDivider()
                    }
                    if (outro != null) {
                        item(key = "sel_outro") {
                            FixedItemRow(tag = "结尾", rec = outro)
                            HorizontalDivider()
                        }
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            Button(
                onClick = onMerge,
                enabled = finalList.size >= 2,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("开始合并（保存为 $saveFormatLabel 到今天）")
            }
        }
    }
}

private fun buildFormattedMergeName(date: String, chapter: String, title: String, seq: String): String {
    val d = date.trim()
    val ch = chapter.trim()
    val t = title.trim()
    val s = seq.trim()
    return buildString {
        append(d)
        if (ch.isNotEmpty()) append("第").append(ch).append("章")
        append(t)
        if (s.isNotEmpty()) append("（").append(s).append("）")
    }
}

@Composable
private fun MergeNameDialog(
    initialDate: String,
    initialChapter: String,
    summary: String,
    onDismiss: () -> Unit,
    onConfirm: (fullName: String, chapter: String) -> Unit,
) {
    var date by remember { mutableStateOf(initialDate) }
    var chapter by remember { mutableStateOf(initialChapter) }
    var title by remember { mutableStateOf("") }
    var seq by remember { mutableStateOf("1") }
    var fullName by remember { mutableStateOf(buildFormattedMergeName(initialDate, initialChapter, "", "1")) }
    val titleFocusRequester = remember { FocusRequester() }

    fun syncFullName(d: String = date, ch: String = chapter, t: String = title, s: String = seq) {
        fullName = buildFormattedMergeName(d, ch, t, s)
    }

    LaunchedEffect(Unit) {
        titleFocusRequester.requestFocus()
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
                .padding(horizontal = 20.dp, vertical = 16.dp),
            contentAlignment = Alignment.Center,
        ) {
            Surface(
                shape = MaterialTheme.shapes.extraLarge,
                tonalElevation = 6.dp,
                shadowElevation = 8.dp,
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 440.dp)
                    .clickable(
                        indication = null,
                        interactionSource = remember { MutableInteractionSource() },
                        onClick = {},
                    ),
            ) {
                Column(
                    Modifier
                        .verticalScroll(rememberScrollState())
                        .padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text("保存合并录音", style = MaterialTheme.typography.headlineSmall)
                    Text(
                        summary,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )

                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedTextField(
                            value = date,
                            onValueChange = { date = it; syncFullName(d = it) },
                            label = { Text("日期") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.weight(1.4f),
                        )
                        OutlinedTextField(
                            value = chapter,
                            onValueChange = { chapter = it; syncFullName(ch = it) },
                            label = { Text("第几章") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.weight(0.9f),
                        )
                        OutlinedTextField(
                            value = seq,
                            onValueChange = { seq = it; syncFullName(s = it) },
                            label = { Text("序号") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.weight(0.8f),
                        )
                    }

                    OutlinedTextField(
                        value = title,
                        onValueChange = { title = it; syncFullName(t = it) },
                        label = { Text("名称") },
                        placeholder = { Text("输入本段名称") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .focusRequester(titleFocusRequester),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(
                            onDone = {
                                val trimmed = fullName.trim()
                                if (trimmed.isNotBlank()) onConfirm(trimmed, chapter)
                            }
                        ),
                    )

                    OutlinedTextField(
                        value = fullName,
                        onValueChange = { fullName = it },
                        label = { Text("完整文件名（可直接修改）") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(
                            onDone = {
                                val trimmed = fullName.trim()
                                if (trimmed.isNotBlank()) onConfirm(trimmed, chapter)
                            }
                        ),
                    )

                    Spacer(Modifier.height(4.dp))
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                    ) {
                        TextButton(onClick = onDismiss) { Text("取消") }
                        Spacer(Modifier.width(8.dp))
                        Button(
                            onClick = { onConfirm(fullName.trim(), chapter) },
                            enabled = fullName.isNotBlank(),
                        ) {
                            Text("开始合并")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FixedItemRow(tag: String, rec: Recording) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            tag,
            modifier = Modifier.width(36.dp),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary,
        )
        Column(Modifier.weight(1f)) {
            Text(rec.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                "${rec.day} · ${formatDuration(rec.durationMs)}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
