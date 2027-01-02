package io.github.jaswantk917.tring.recorder

import android.content.Context
import java.io.File

/**
 * One line of a transcript: when it starts (ms), the words, and how sure the model was of them
 * (0..1). For regular recorded calls [them] stays null (telling voices apart acoustically was
 * often wrong); for interactive Tap & Talk transcripts (`#Sided`), [them] is exact (`true` for
 * the caller, `false` for replies you spoke).
 */
data class Line(val them: Boolean?, val atMs: Int, val text: String, val confidence: Float = 1f) {
    /** heard too poorly to trust: on real calls these are mostly guesses */
    val unsure get() = confidence < UNSURE

    /** Display text for a 2-sided chat bubble (strips redundant "You: " prefix on your own bubble). */
    val bubbleText: String
        get() = if (them == false) text.removePrefix("You: ").removePrefix("You:").trim() else text.trim()

    companion object {
        const val UNSURE = 0.5f

        /**
         * Reads a saved transcript row. By default ([keepSide] = false) speaker tags are ignored
         * for backward compatibility with regular calls; pass [keepSide] = true for `#Sided`
         * Tap & Talk transcripts where speaker side is known exactly. Returns null for legacy rows
         * written before confidences were kept.
         */
        fun read(row: String, keepSide: Boolean = false): Line? {
            val parts = row.split('\t', limit = 4)
            if (parts.size != 4) return null
            val side = if (keepSide) {
                when (parts[0]) {
                    "T" -> true
                    "Y" -> false
                    else -> null
                }
            } else {
                null
            }
            return Line(side, parts[1].toIntOrNull() ?: 0, parts[3], parts[2].toFloatOrNull() ?: 0f)
        }
    }
}

/** One minute of the call, shown as a single paragraph. */
data class Minute(val index: Int, val lines: List<Line>) {
    val atMs get() = index * MS

    companion object {
        private const val MS = 60_000

        fun of(lines: List<Line>) = lines.groupBy { it.atMs / MS }.map { (index, heard) -> Minute(index, heard) }

        /** the transcript to paste somewhere: turn-by-turn for 2-sided Tap & Talk chats, else one paragraph per minute */
        fun plain(lines: List<Line>): String {
            if (lines.any { it.them != null }) {
                return lines.mapNotNull { line ->
                    val clean = line.text.trim()
                    if (clean.isEmpty()) null else clean
                }.joinToString("\n")
            }
            return of(lines).joinToString("\n\n") { minute -> minute.lines.joinToString(" ") { it.text.trim() } }
        }
    }
}

/**
 * What the recorder knows about each recording besides the sound: who talked when (written at the
 * end of the call), the transcript, and the summary. In the app's private files, keyed by the
 * recording's MediaStore id, so they go when the app does.
 */
class Notes(private val context: Context?, root: File? = null) {
    private val dir = File(root ?: context?.filesDir ?: File(System.getProperty("java.io.tmpdir") ?: "/tmp", "tring-preview"), "notes").apply { mkdirs() }

    fun turnsFile(id: Long) = File(dir, "$id.turns")
    fun turns(id: Long) = Turns.read(turnsFile(id))

    fun transcript(id: Long): List<Line>? {
        val file = File(dir, "$id.transcript")
        if (!file.exists()) return null
        val raw = file.readLines()
        val keepSide = raw.any { it == SIDED } || isTapTalk(id)
        // "#" lines hold metadata (such as #Indic or #Sided); an old 3-column row makes the transcript due again
        return raw.filter { it.isNotEmpty() && !it.startsWith("#") }.map { Line.read(it, keepSide = keepSide) ?: return null }
    }

    /**
     * [clearer]: written by IndicConformer, which the call screen then doesn't offer again.
     * [keepSides]: preserves exact caller/you speaker sides (`#Sided`) for 2-sided Tap & Talk transcripts.
     */
    fun saveTranscript(id: Long, lines: List<Line>, clearer: Boolean = false, keepSides: Boolean = false) {
        val headers = buildString {
            if (clearer) append("$CLEARER\n")
            if (keepSides) append("$SIDED\n")
        }
        File(dir, "$id.transcript").writeText(headers + lines.joinToString("\n") { line ->
            "${when (line.them) { true -> "T"; false -> "Y"; null -> "-" }}\t${line.atMs}\t${line.confidence}\t${line.text.replace('\n', ' ').replace('\t', ' ')}"
        })
    }

    fun clearer(id: Long) = File(dir, "$id.transcript").takeIf { it.exists() }?.useLines { seq ->
        seq.takeWhile { it.startsWith("#") }.any { it == CLEARER }
    } == true

    /** made again from a transcript written anew */
    fun forgetSummary(id: Long) {
        File(dir, "$id.summary").delete()
    }

    /**
     * A call's summary; empty when the call was too short to have one; null when it hasn't been
     * made yet, or was made by an older prompt and is due to be made again.
     */
    fun summary(id: Long): String? = File(dir, "$id.summary").takeIf { it.exists() }?.readText()
        ?.takeIf { it.startsWith(VERSION) }?.removePrefix(VERSION)?.let(Summarizer::clean)

    fun saveSummary(id: Long, text: String) {
        File(dir, "$id.summary").writeText(VERSION + text)
        context?.let(RecordingsProvider::changed)
    }

    /** what you've been talking about lately, and the newest call it took in */
    fun lately(): Pair<String, Long>? {
        val text = File(dir, "lately").takeIf { it.exists() }?.readText()?.takeIf { it.startsWith(VERSION) }?.removePrefix(VERSION) ?: return null
        return Summarizer.clean(text.substringAfter('\n')) to (text.substringBefore('\n').toLongOrNull() ?: 0L)
    }

    fun saveLately(text: String, newest: Long) = File(dir, "lately").writeText("$VERSION$newest\n$text")

    /** a one-way voicemail or screened message a caller left, rather than a call you were on */
    fun isMessage(id: Long) = File(dir, "$id.message").exists()

    fun markMessage(id: Long) = File(dir, "$id.message").writeText("")

    /** an interactive Tap & Talk call where you read live captions and spoke replies */
    fun isTapTalk(id: Long) = File(dir, "$id.taptalk").exists()

    fun markTapTalk(id: Long) = File(dir, "$id.taptalk").writeText("")

    fun forget(id: Long) {
        listOf("turns", "transcript", "summary", "message", "taptalk").forEach { File(dir, "$id.$it").delete() }
    }

    private companion object {
        /** bumped whenever the summary prompts change, so older summaries are made again */
        const val VERSION = "v2\n"
        // "#" lines, which older readers skip cleanly
        const val CLEARER = "#Indic"
        const val SIDED = "#Sided"
    }
}
