package com.jasonkuo.dailyrecorder.ui

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val dayFormatter = DateTimeFormatter.ofPattern("yyyy年M月d日 EEEE", Locale.CHINA)
private val shortDayFormatter = DateTimeFormatter.ofPattern("M月d日 EEEE", Locale.CHINA)
private val compactDayFormatter = DateTimeFormatter.ofPattern("yyyy年M月d日 EEE", Locale.CHINA)
private val compactShortDayFormatter = DateTimeFormatter.ofPattern("M月d日 EEE", Locale.CHINA)
private val timeFormatter = DateTimeFormatter.ofPattern("HH:mm")
private val fullDateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")

fun formatDay(day: LocalDate): String {
    val today = LocalDate.now()
    return when (day) {
        today -> "今天 · " + day.format(shortDayFormatter)
        today.minusDays(1) -> "昨天 · " + day.format(shortDayFormatter)
        else -> if (day.year == today.year) day.format(shortDayFormatter) else day.format(dayFormatter)
    }
}

fun formatDayCompact(day: LocalDate): String {
    val today = LocalDate.now()
    return when (day) {
        today -> "今天 · " + day.format(compactShortDayFormatter)
        today.minusDays(1) -> "昨天 · " + day.format(compactShortDayFormatter)
        else -> if (day.year == today.year) day.format(compactShortDayFormatter) else day.format(compactDayFormatter)
    }
}

fun formatDuration(ms: Long): String {
    val total = ms / 1000
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, s)
    else String.format(Locale.US, "%02d:%02d", m, s)
}

/** 带十分之一秒，用于剪裁界面。 */
fun formatPrecise(ms: Long): String {
    val m = ms / 60000
    val s = (ms % 60000) / 1000
    val t = (ms % 1000) / 100
    return String.format(Locale.US, "%02d:%02d.%d", m, s, t)
}

fun formatSize(bytes: Long): String = when {
    bytes >= 1024L * 1024 -> String.format(Locale.US, "%.1f MB", bytes / 1024.0 / 1024.0)
    bytes >= 1024 -> String.format(Locale.US, "%.0f KB", bytes / 1024.0)
    else -> "$bytes B"
}

fun formatClock(millis: Long): String =
    Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()).format(timeFormatter)

fun formatFullDateTime(millis: Long): String =
    Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()).format(fullDateTimeFormatter)
