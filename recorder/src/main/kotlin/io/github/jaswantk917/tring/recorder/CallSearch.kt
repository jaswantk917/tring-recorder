package io.github.jaswantk917.tring.recorder

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class CallFilter(val label: String) {
    All("All"),
    TapTalk("Tap & Talk"),
    Messages("Messages"),
    Screened("Screened"),
    Long("Long"),
}

/** Cached per-call notes loaded off the main thread for fast rows and instant search. */
data class CallMeta(
    val isMessage: Boolean = false,
    val isTapTalk: Boolean = false,
    val unplayed: Boolean = false,
    val summary: String? = null,
    val gist: String? = null,
    val transcriptText: String? = null,
)

/** Pure helpers for filtering, searching, labelling, and sharing calls. */
object CallSearch {
    const val LONG_CALL_MS = 3 * 60_000L

    val SPEEDS = listOf(1f, 1.25f, 1.5f, 2f)

    fun nextSpeed(current: Float): Float {
        val index = SPEEDS.indexOfFirst { kotlin.math.abs(it - current) < 0.01f }
        return SPEEDS[(index + 1) % SPEEDS.size]
    }

    fun speedLabel(speed: Float): String = when {
        kotlin.math.abs(speed - 1f) < 0.01f -> "1x"
        kotlin.math.abs(speed - 1.25f) < 0.01f -> "1.25x"
        kotlin.math.abs(speed - 1.5f) < 0.01f -> "1.5x"
        kotlin.math.abs(speed - 2f) < 0.01f -> "2x"
        else -> "${speed}x"
    }

    fun filter(
        recordings: List<Recording>,
        query: String,
        filter: CallFilter,
        metaById: Map<Long, CallMeta>,
    ): List<Recording> {
        val terms = parseTerms(query)
        return recordings.filter { rec ->
            matches(rec.who, rec.durationMs, rec.how, metaById[rec.id], terms, filter)
        }
    }

    internal fun parseTerms(query: String): List<String> =
        query.trim().lowercase(Locale.getDefault()).split(Regex("\\s+")).filter { it.isNotEmpty() }

    internal fun matches(
        who: String,
        durationMs: Long,
        how: String?,
        meta: CallMeta?,
        terms: List<String>,
        filter: CallFilter,
    ): Boolean {
        val matchesFilter = when (filter) {
            CallFilter.All -> true
            CallFilter.TapTalk -> meta?.isTapTalk == true
            CallFilter.Messages -> meta?.isMessage == true
            CallFilter.Screened -> how?.startsWith("Screened", ignoreCase = true) == true
            CallFilter.Long -> durationMs >= LONG_CALL_MS
        }
        if (!matchesFilter) return false
        if (terms.isEmpty()) return true
        val haystack = buildString {
            append(who)
            if (!meta?.summary.isNullOrBlank()) {
                append('\n')
                append(meta.summary)
            }
            if (!meta?.transcriptText.isNullOrBlank()) {
                append('\n')
                append(meta.transcriptText)
            }
        }.lowercase(Locale.getDefault())
        return terms.all { it in haystack }
    }

    /** Short call-kind prefix shown beside duration on each call row. */
    fun callKindLabel(how: String?, isMessage: Boolean, isTapTalk: Boolean = false): String? = when {
        isTapTalk -> "Tap & Talk"
        isMessage -> "Message"
        how == null -> null
        how.equals("You called", ignoreCase = true) -> "You called"
        how.equals("You picked up", ignoreCase = true) -> "Picked up"
        how.startsWith("Screened", ignoreCase = true) -> "Screened"
        else -> how
    }

    /** Readable plain-text bundle for sharing a call's summary and transcript. */
    fun formatShareText(
        who: String,
        at: Long,
        durationMs: Long,
        summary: String?,
        lines: List<Line>?,
        dateFormatter: (Long) -> String = { SimpleDateFormat("EEE, d MMM · h:mm a", Locale.getDefault()).format(Date(it)) },
    ): String = buildString {
        append(who)
        append(" · ")
        append(dateFormatter(at))
        val seconds = durationMs / 1_000
        val length = when {
            seconds < 60 -> "$seconds sec"
            seconds < 3_600 -> "${(seconds + 30) / 60} min"
            else -> "${seconds / 3_600} hr ${seconds / 60 % 60} min"
        }
        append(" (")
        append(length)
        append(')')
        val cleanSummary = summary?.trim().orEmpty()
        if (cleanSummary.isNotEmpty()) {
            append("\n\nIn short\n")
            append(cleanSummary)
        }
        val cleanLines = lines.orEmpty()
        if (cleanLines.isNotEmpty()) {
            append("\n\nWhat was said\n")
            append(Minute.plain(cleanLines))
        }
    }

    fun formatStorageBytes(bytes: Long): String = when {
        bytes <= 0L -> "0 MB"
        bytes < 1_000_000L -> "${(bytes / 1_000L).coerceAtLeast(1)} KB"
        bytes < 1_000_000_000L -> String.format(Locale.US, "%.1f MB", bytes / 1_000_000.0)
        else -> String.format(Locale.US, "%.2f GB", bytes / 1_000_000_000.0)
    }
}
