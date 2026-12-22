package com.amaan.player.ui

import com.amaan.player.core.AutoPlaylistRule
import com.amaan.player.core.DURATION_BUCKETS
import com.amaan.player.core.UNKNOWN_LANGUAGE
import com.amaan.player.core.languageDisplayName
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Formats a duration/position in ms as m:ss or h:mm:ss. */
fun formatTime(ms: Long): String {
    val safe = ms.coerceAtLeast(0L)
    val totalSeconds = safe / 1000L
    val hours = totalSeconds / 3600L
    val minutes = (totalSeconds % 3600L) / 60L
    val seconds = totalSeconds % 60L
    return if (hours > 0L) String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
    else String.format(Locale.US, "%d:%02d", minutes, seconds)
}

/** Track duration label; shows --:-- for unknown/invalid durations. */
fun formatDuration(ms: Long?): String {
    if (ms == null || ms <= 0L) return "--:--"
    return formatTime(ms)
}

/** Relative timestamp for history rows. */
fun formatTimestamp(timestamp: Long, now: Long = System.currentTimeMillis()): String {
    val diff = (now - timestamp).coerceAtLeast(0L)
    return when {
        diff < 60_000L -> "Just now"
        diff < 3_600_000L -> "${diff / 60_000L} min ago"
        diff < 86_400_000L -> "Today, " + SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(timestamp))
        diff < 2 * 86_400_000L -> "Yesterday, " + SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(timestamp))
        else -> SimpleDateFormat("MMM d, HH:mm", Locale.getDefault()).format(Date(timestamp))
    }
}

fun languageLabel(language: String?): String =
    if (language.isNullOrBlank()) "Unknown language" else languageDisplayName(language)

fun bucketIdForRule(rule: AutoPlaylistRule): String? {
    if (rule.durationBucketId != null) return rule.durationBucketId
    if (rule.dimension == "duration") {
        val suffix = rule.id.removePrefix("duration-")
        if (DURATION_BUCKETS.any { it.id == suffix }) return suffix
    }
    if (rule.dimension == "combined") {
        return DURATION_BUCKETS.firstOrNull { rule.id.startsWith("combined-${it.id}-") }?.id
    }
    return null
}

fun durationRangeLabel(bucketId: String?): String = when (bucketId) {
    "short" -> "Under 10 min"
    "medium" -> "10 – 30 min"
    "long" -> "30 – 60 min"
    "extended" -> "60 – 120 min"
    "marathon" -> "2 hr or more"
    else -> "Duration"
}

fun dimensionLabel(dimension: String): String = when (dimension) {
    "duration" -> "Duration"
    "language" -> "Language"
    "combined" -> "Combined"
    else -> dimension.replaceFirstChar { it.uppercase() }
}

/** Human-readable summary of a rule, e.g. "10 – 30 min", "Language is Japanese", "Medium · Japanese". */
fun describeRule(rule: AutoPlaylistRule): String {
    val bucket = bucketIdForRule(rule)
    val languageName = rule.language
        ?.takeUnless { it == UNKNOWN_LANGUAGE }
        ?.let { languageDisplayName(it) }
    return when (rule.dimension) {
        "duration" -> durationRangeLabel(bucket)
        "language" -> if (rule.language == UNKNOWN_LANGUAGE) {
            "No language detected (Unknown Language)"
        } else {
            "Language is ${languageName ?: "Unknown"}"
        }
        "combined" -> listOfNotNull(
            bucket?.let { durationRangeLabel(it) },
            languageName?.let { "Language is $it" },
        ).joinToString(" · ").ifEmpty { "Duration + language" }
        else -> dimensionLabel(rule.dimension)
    }
}

fun formatBytes(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    val kb = bytes / 1024.0
    if (kb < 1024) return String.format(Locale.US, "%.0f KB", kb)
    val mb = kb / 1024.0
    if (mb < 1024) return String.format(Locale.US, "%.1f MB", mb)
    return String.format(Locale.US, "%.2f GB", mb / 1024.0)
}
