package io.github.jaswantk917.tring.recorder

/**
 * Pure state machine that turns a continuous downlink speech-recognition stream plus interleaved
 * user replies into a clean chat timeline for Meeting mode (and for live replies during screening
 * or voicemail).
 */
class MeetingTranscript {
    enum class ReplyState { Preparing, Speaking, Spoken, Failed }

    sealed class Entry {
        abstract val id: Long
        abstract val atMs: Int
        abstract val text: String

        data class Caller(
            override val id: Long,
            override val atMs: Int,
            override val text: String,
            val live: Boolean = true,
        ) : Entry()

        data class You(
            override val id: Long,
            override val atMs: Int,
            override val text: String,
            val state: ReplyState,
            val recordedVoice: Boolean = false,
        ) : Entry()
    }

    private val entries = mutableListOf<Entry>()
    private var nextId = 1L
    private var lastFullWords = ""
    private var cursor = 0

    @Synchronized
    fun snapshot(): List<Entry> = entries.toList()

    /** Updates the current live caller bubble (or opens a new one after a user reply). */
    @Synchronized
    fun onCallerWords(allWords: String, elapsedMs: Int): List<Entry> {
        if (allWords.length < cursor) cursor = 0
        lastFullWords = allWords
        val turn = if (cursor < allWords.length) allWords.substring(cursor).trim() else ""
        if (turn.isBlank()) return entries.toList()

        val last = entries.lastOrNull()
        if (last is Entry.Caller && last.live) {
            entries[entries.lastIndex] = last.copy(text = turn)
        } else {
            entries += Entry.Caller(id = nextId++, atMs = elapsedMs.coerceAtLeast(0), text = turn, live = true)
        }
        return entries.toList()
    }

    /** Finalizes any in-progress caller turn and appends a new outgoing spoken reply. */
    @Synchronized
    fun addReply(text: String, elapsedMs: Int, recordedVoice: Boolean = false): Pair<Long, List<Entry>> {
        val clean = text.trim()
        val last = entries.lastOrNull()
        if (last is Entry.Caller && last.live) {
            entries[entries.lastIndex] = last.copy(live = false)
        }
        cursor = lastFullWords.length
        val id = nextId++
        entries += Entry.You(
            id = id,
            atMs = elapsedMs.coerceAtLeast(0),
            text = clean,
            state = ReplyState.Preparing,
            recordedVoice = recordedVoice,
        )
        return id to entries.toList()
    }

    @Synchronized
    fun updateReply(id: Long, state: ReplyState, recordedVoice: Boolean? = null): List<Entry> {
        val idx = entries.indexOfFirst { it.id == id }
        if (idx >= 0) {
            val current = entries[idx] as? Entry.You
            if (current != null) {
                entries[idx] = current.copy(
                    state = state,
                    recordedVoice = recordedVoice ?: current.recordedVoice,
                )
            }
        }
        return entries.toList()
    }

    @Synchronized
    fun hasUserReplies(): Boolean = entries.any { it is Entry.You }

    /**
     * Converts the conversation into [Line] rows for [Notes.saveTranscript]. User replies carry a
     * clear "You:" prefix so they remain distinguishable when read back by [Line.read].
     */
    @Synchronized
    fun toSavedLines(): List<Line> = entries.mapNotNull { entry ->
        val clean = entry.text.trim()
        if (clean.isEmpty()) return@mapNotNull null
        when (entry) {
            is Entry.Caller -> Line(them = true, atMs = entry.atMs, text = clean)
            is Entry.You -> Line(them = false, atMs = entry.atMs, text = "You: $clean")
        }
    }
}
