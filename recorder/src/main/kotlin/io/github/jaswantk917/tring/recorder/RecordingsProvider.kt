package io.github.jaswantk917.tring.recorder

import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor

/**
 * Lets Tring show its calls' recordings in Recents: the list (when, how long, the summary) and
 * each one's sound to play. It answers Tring and no one else; Tring needs no storage permission,
 * and never learns where the files are.
 */
class RecordingsProvider : ContentProvider() {
    override fun onCreate(): Boolean {
        Screening.attach(requireContext())
        return true
    }

    private fun checkCaller() {
        if (callingPackage !in TRING) throw SecurityException("only Tring may read recordings")
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, sort: String?): Cursor {
        checkCaller()
        val context = requireContext()
        val notes = Notes(context)
        return MatrixCursor(COLUMNS).apply {
            Recordings.list(context).forEach { recording ->
                val excerpt = notes.transcript(recording.id)?.let(Excerpt::of)
                // "" is a call too short to say what it was about: no summary to show
                addRow(arrayOf<Any?>(recording.id, recording.at, recording.durationMs, notes.summary(recording.id)?.ifEmpty { null }, excerpt?.text, if (excerpt?.more == true) 1 else 0))
            }
        }
    }

    /** Tring, before a call rings: will you take this one? Only then does it stay quiet for it. */
    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        checkCaller()
        val context = requireContext()
        when (method) {
            "silenced" -> if (arg != null) return Bundle().also { Screening.keptQuiet(arg) }
            "describe" -> if (arg != null) {
                return Bundle().also { Callers.describe(context, arg, extras?.getString("label").orEmpty(), extras?.getBoolean("confirmed") == true) }
            }
            "assist_status" -> return Bundle().apply { putBoolean("ready", CallAssist.ready(context)) }
            "assist_start" -> {
                val mode = extras?.getString("mode").orEmpty()
                val started = CallAssist.start(context, mode, arg.orEmpty())
                return Bundle().apply { putBoolean("started", started) }
            }
            "assist_stop" -> return Bundle().also { CallAssist.stop(context) }
            "assist_tone" -> {
                val digit = arg?.firstOrNull()
                if (digit != null) CallAssist.onDigitPressed(context, digit)
                return Bundle()
            }
            "assist_save" -> {
                val path = extras?.getString("path").orEmpty()
                val optionsJson = extras?.getString("options").orEmpty()
                if (arg != null && optionsJson.isNotBlank()) CallAssist.savePolished(context, arg, path, optionsJson)
                return Bundle()
            }
            "screen" -> if (arg != null) {
                val taking = Screening.expect(context, arg, extras?.getBoolean("stranger") == true)
                return Bundle().apply { putBoolean("taking", taking) }
            }
            "screen_status" -> return Bundle().apply { putBoolean("ready", Screening.canRun(context)) }
            "voicemail" -> {
                val taken = Screening.takeNow(context, arg.orEmpty(), meeting = false)
                return Bundle().apply { putBoolean("taken", taken) }
            }
            "meeting" -> {
                val kind = MeetingReplies.CallContext.parse(extras?.getString("kind"))
                val taken = Screening.takeNow(context, arg.orEmpty(), meeting = true, callContext = kind)
                return Bundle().apply { putBoolean("taken", taken) }
            }
            "screen_open" -> {
                val active = Screening.isActive()
                val opened = if (active) Screening.reopen(context) else false
                return Bundle().apply {
                    putBoolean("active", active)
                    putBoolean("opened", opened)
                    if (active) putParcelable("intent", ScreenNotification.openIntent(context))
                }
            }
        }
        return null
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? {
        checkCaller()
        if (mode != "r") throw SecurityException("recordings are read only")
        val id = ContentUris.parseId(uri)
        val recording = Recordings.get(requireContext(), id) ?: return null
        return requireContext().contentResolver.openFileDescriptor(recording.uri, "r")
    }

    override fun getType(uri: Uri) = "audio/mp4"
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?) = 0
    override fun delete(uri: Uri, selection: String?, args: Array<out String>?) = 0

    companion object {
        /** Tring's Recents reads again */
        fun changed(context: android.content.Context) =
            runCatching { context.contentResolver.notifyChange(Uri.parse("content://${context.packageName}.recordings/calls"), null) }

        /** Tring's Play build and its debug build */
        private val TRING = setOf("io.github.jaswantk917.chitthighanti", "io.github.jaswantk917.chitthighanti.debug")
        private val COLUMNS = arrayOf("_id", "at", "duration_ms", "summary", "excerpt", "excerpt_more")
    }
}
