package io.github.jaswantk917.tring.recorder

/**
 * Pure state machine that turns a continuous downlink speech-recognition stream plus interleaved
 * user replies into a clean chat timeline for Tap & Talk (and for live replies during screening
 * or voicemail).
 */
class MeetingTranscript {
    enum class ReplyState { Queued, Preparing, Speaking, Spoken, Failed }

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
    fun addReply(
        text: String,
        elapsedMs: Int,
        recordedVoice: Boolean = false,
        initialState: ReplyState = ReplyState.Preparing,
    ): Pair<Long, List<Entry>> {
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
            state = initialState,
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
    fun removeEntry(id: Long): List<Entry> {
        entries.removeAll { it.id == id }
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

/**
 * Bounded 1-active + 1-pending reply gate: at most one reply is currently preparing/speaking
 * and at most one additional reply may wait in the queue behind it.
 */
internal class ReplyGate<T> {
    enum class Result { StartNow, QueuedNext, Full }

    data class TerminalSubmission<T>(
        val result: Result,
        val item: T,
        val replacedPending: T? = null,
    )

    private var active: T? = null
    private var pending: T? = null

    @get:Synchronized
    val isFull: Boolean
        get() = active != null && pending != null

    @get:Synchronized
    val hasActive: Boolean
        get() = active != null

    @get:Synchronized
    val hasPending: Boolean
        get() = pending != null

    /**
     * Atomically checks capacity and registers [item] (constructed via [create]) so the caller
     * knows whether it starts immediately ([Result.StartNow]) or sits queued ([Result.QueuedNext]).
     */
    @Synchronized
    fun submit(create: (queued: Boolean) -> T): Pair<Result, T?> = when {
        active == null -> {
            val item = create(false)
            active = item
            Result.StartNow to item
        }
        pending == null -> {
            val item = create(true)
            pending = item
            Result.QueuedNext to item
        }
        else -> Result.Full to null
    }

    /**
     * Registers a terminal action (such as "Say goodbye & end") that must never be dropped by a
     * full queue: starts immediately if idle, or replaces any not-yet-started pending reply.
     */
    @Synchronized
    fun submitTerminal(create: (queued: Boolean) -> T): TerminalSubmission<T> = if (active == null) {
        val item = create(false)
        active = item
        TerminalSubmission(Result.StartNow, item, replacedPending = null)
    } else {
        val replaced = pending
        val item = create(true)
        pending = item
        TerminalSubmission(Result.QueuedNext, item, replacedPending = replaced)
    }

    /** Marks the active item finished and promotes any single pending item to active. */
    @Synchronized
    fun completeActive(): T? {
        val next = pending
        active = next
        pending = null
        return next
    }

    @Synchronized
    fun clear() {
        active = null
        pending = null
    }
}
