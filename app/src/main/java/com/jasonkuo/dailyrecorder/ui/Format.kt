package com.jasonkuo.dailyrecorder.ui

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val zhDayFormatter = DateTimeFormatter.ofPattern("yyyy年M月d日 EEEE", Locale.CHINA)
private val zhShortDayFormatter = DateTimeFormatter.ofPattern("M月d日 EEEE", Locale.CHINA)
private val zhCompactDayFormatter = DateTimeFormatter.ofPattern("yyyy年M月d日 EEE", Locale.CHINA)
private val zhCompactShortDayFormatter = DateTimeFormatter.ofPattern("M月d日 EEE", Locale.CHINA)

private val enDayFormatter = DateTimeFormatter.ofPattern("MMM d, yyyy · EEEE", Locale.ENGLISH)
private val enShortDayFormatter = DateTimeFormatter.ofPattern("MMM d · EEEE", Locale.ENGLISH)
private val enCompactDayFormatter = DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.ENGLISH)
private val enCompactShortDayFormatter = DateTimeFormatter.ofPattern("MMM d · EEE", Locale.ENGLISH)

private val timeFormatter = DateTimeFormatter.ofPattern("HH:mm")
private val fullDateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")

fun isChineseLocale(): Boolean = Locale.getDefault().language == "zh"

fun formatDay(day: LocalDate): String {
    val today = LocalDate.now()
    val zh = isChineseLocale()
    val todayWord = if (zh) "今天" else "Today"
    val yesterdayWord = if (zh) "昨天" else "Yesterday"
    val shortFmt = if (zh) zhShortDayFormatter else enShortDayFormatter
    val fullFmt = if (zh) zhDayFormatter else enDayFormatter
    return when (day) {
        today -> "$todayWord · " + day.format(shortFmt)
        today.minusDays(1) -> "$yesterdayWord · " + day.format(shortFmt)
        else -> if (day.year == today.year) day.format(shortFmt) else day.format(fullFmt)
    }
}

fun formatDayCompact(day: LocalDate): String {
    val today = LocalDate.now()
    val zh = isChineseLocale()
    val todayWord = if (zh) "今天" else "Today"
    val yesterdayWord = if (zh) "昨天" else "Yesterday"
    val shortFmt = if (zh) zhCompactShortDayFormatter else enCompactShortDayFormatter
    val fullFmt = if (zh) zhCompactDayFormatter else enCompactDayFormatter
    return when (day) {
        today -> "$todayWord · " + day.format(shortFmt)
        today.minusDays(1) -> "$yesterdayWord · " + day.format(shortFmt)
        else -> if (day.year == today.year) day.format(shortFmt) else day.format(fullFmt)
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
