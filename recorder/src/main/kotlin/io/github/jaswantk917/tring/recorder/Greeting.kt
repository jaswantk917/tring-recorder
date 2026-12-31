package io.github.jaswantk917.tring.recorder

import android.content.Context
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.Locale
import java.util.UUID

/**
 * What the caller hears: either synthesized by the phone's voice or recorded in your own voice,
 * stored as 16 kHz mono PCM so it plays down the call line with zero delay.
 */
object Greeting {
    enum class Kind(val id: String) {
        Hello("hello"),
        Thanks("thanks"),
        Meeting("meeting"),
    }

    const val HELLO = "नमस्ते, अभी फ़ोन नहीं उठा पा रहे हैं। बीप के बाद बताइए कि आप कौन हैं और क्यों कॉल किया है।"
    const val THANKS = "धन्यवाद, आपका संदेश पहुँचा दिया जाएगा।"
    const val MEETING = "नमस्ते, मैं अभी मीटिंग में हूँ और आपकी बात पढ़कर यहीं से जवाब दूँगा। बोलिए।"
    private const val MAKE_MS = 30_000L
    private const val PREFS = "greeting"

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** the words said first (voicemail/screening), after a message, and on entering Meeting mode */
    fun helloText(context: Context): String = prefs(context).getString("hello", null) ?: HELLO
    fun thanksText(context: Context): String = prefs(context).getString("thanks", null) ?: THANKS
    fun meetingText(context: Context): String = prefs(context).getString("meeting", null) ?: MEETING

    fun text(context: Context, kind: Kind): String = when (kind) {
        Kind.Hello -> helloText(context)
        Kind.Thanks -> thanksText(context)
        Kind.Meeting -> meetingText(context)
    }

    fun defaultText(kind: Kind): String = when (kind) {
        Kind.Hello -> HELLO
        Kind.Thanks -> THANKS
        Kind.Meeting -> MEETING
    }

    fun changed(context: Context) =
        helloText(context) != HELLO || thanksText(context) != THANKS || meetingText(context) != MEETING

    // the original words keep the files they always had, so an update doesn't make them again
    private fun ttsFileFor(context: Context, kind: Kind, text: String): File {
        val original = defaultText(kind)
        return File(
            context.filesDir,
            if (text == original) "screen-${kind.id}-1.pcm" else "screen-${kind.id}-${Integer.toHexString(text.hashCode())}.pcm",
        )
    }

    fun recordedFile(context: Context, kind: Kind): File = File(context.filesDir, "voice-${kind.id}.pcm")

    fun isRecorded(context: Context, kind: Kind): Boolean =
        prefs(context).getBoolean("recorded:${kind.id}", false) && recordedFile(context, kind).length() > 0L

    fun recordedDurationMs(context: Context, kind: Kind): Long {
        if (!isRecorded(context, kind)) return 0L
        val rawMs = Pcm.durationMs(recordedFile(context, kind).length())
        // Hello appends 300ms silence + 350ms beep + 100ms silence
        return if (kind == Kind.Hello) (rawMs - 750L).coerceAtLeast(0L) else rawMs
    }

    fun file(context: Context, kind: Kind): File =
        if (isRecorded(context, kind)) recordedFile(context, kind) else ttsFileFor(context, kind, text(context, kind))

    fun hello(context: Context): File = file(context, Kind.Hello)
    fun thanks(context: Context): File = file(context, Kind.Thanks)
    fun meeting(context: Context): File = file(context, Kind.Meeting).takeIf { it.length() > 0L } ?: hello(context)

    fun ready(context: Context): Boolean = hello(context).length() > 0L && thanks(context).length() > 0L

    /** false when the phone has no voice to say it with (and the user hasn't recorded their own) */
    suspend fun prepare(context: Context): Boolean {
        val app = context.applicationContext
        val needHello = !isRecorded(app, Kind.Hello) && ttsFileFor(app, Kind.Hello, helloText(app)).length() <= 0L
        val needThanks = !isRecorded(app, Kind.Thanks) && ttsFileFor(app, Kind.Thanks, thanksText(app)).length() <= 0L
        val needMeeting = !isRecorded(app, Kind.Meeting) && ttsFileFor(app, Kind.Meeting, meetingText(app)).length() <= 0L
        if (!needHello && !needThanks && !needMeeting) return ready(app)
        return makeSelected(
            app = app,
            hello = if (needHello) helloText(app) else null,
            thanks = if (needThanks) thanksText(app) else null,
            meeting = if (needMeeting) meetingText(app) else null,
        ) || ready(app)
    }

    /**
     * New words: made in the phone's voice first, and only then kept. False (and the old words stay)
     * when the phone has no voice for them.
     */
    suspend fun change(
        context: Context,
        hello: String,
        thanks: String,
        meeting: String = meetingText(context),
    ): Boolean {
        val app = context.applicationContext
        val newHello = hello.trim().ifEmpty { HELLO }
        val newThanks = thanks.trim().ifEmpty { THANKS }
        val newMeeting = meeting.trim().ifEmpty { MEETING }
        val before = listOf(
            ttsFileFor(app, Kind.Hello, helloText(app)),
            ttsFileFor(app, Kind.Thanks, thanksText(app)),
            ttsFileFor(app, Kind.Meeting, meetingText(app)),
        )
        if (!makeSelected(app, hello = newHello, thanks = newThanks, meeting = newMeeting)) return false
        prefs(app).edit()
            .apply { if (newHello == HELLO) remove("hello") else putString("hello", newHello) }
            .apply { if (newThanks == THANKS) remove("thanks") else putString("thanks", newThanks) }
            .apply { if (newMeeting == MEETING) remove("meeting") else putString("meeting", newMeeting) }
            .apply()
        val now = setOf(
            ttsFileFor(app, Kind.Hello, newHello),
            ttsFileFor(app, Kind.Thanks, newThanks),
            ttsFileFor(app, Kind.Meeting, newMeeting),
        )
        before.filter { it !in now }.forEach { it.delete() }
        return true
    }

    /** Saves a microphone recording as the active audio for [kind]; returns false if no clear speech was heard. */
    suspend fun saveRecording(context: Context, kind: Kind, rawSamples: ShortArray): Boolean {
        val app = context.applicationContext
        return withContext(Dispatchers.IO) {
            val cleaned = Pcm.trimAndNormalize(rawSamples)
            if (cleaned.isEmpty()) return@withContext false
            val finalSamples = if (kind == Kind.Hello) {
                cleaned + Pcm.silence(300) + Pcm.beep() + Pcm.silence(100)
            } else {
                cleaned
            }
            val target = recordedFile(app, kind)
            val tmp = File(app.filesDir, "${target.name}.tmp")
            try {
                tmp.writeBytes(Pcm.bytes(finalSamples))
                if (!tmp.renameTo(target)) {
                    target.writeBytes(tmp.readBytes())
                    tmp.delete()
                }
                prefs(app).edit().putBoolean("recorded:${kind.id}", true).apply()
                true
            } catch (e: Exception) {
                Log.w("Greeting", "couldn't save recorded ${kind.id}", e)
                tmp.delete()
                false
            }
        }
    }

    /** Switches [kind] back from recorded voice to the phone's TTS voice, generating TTS if needed. */
    suspend fun usePhoneVoice(context: Context, kind: Kind): Boolean {
        val app = context.applicationContext
        val ttsFile = ttsFileFor(app, kind, text(app, kind))
        if (ttsFile.length() <= 0L) {
            val ok = when (kind) {
                Kind.Hello -> makeSelected(app, hello = helloText(app))
                Kind.Thanks -> makeSelected(app, thanks = thanksText(app))
                Kind.Meeting -> makeSelected(app, meeting = meetingText(app))
            }
            if (!ok) return false
        }
        prefs(app).edit().putBoolean("recorded:${kind.id}", false).apply()
        withContext(Dispatchers.IO) { recordedFile(app, kind).delete() }
        return true
    }

    /** Hindi words get the Hindi voice; anything else, the Indian English one */
    fun languageOf(text: String): Locale = if (text.any { it in '\u0900'..'\u097F' }) Locale("hi", "IN") else Locale("en", "IN")

    private suspend fun makeSelected(
        app: Context,
        hello: String? = null,
        thanks: String? = null,
        meeting: String? = null,
    ): Boolean {
        val opened = CompletableDeferred<Int>()
        val tts = TextToSpeech(app) { opened.complete(it) }
        try {
            if (withTimeoutOrNull(MAKE_MS) { opened.await() } != TextToSpeech.SUCCESS) return false
            val helloSamples = hello?.let { speak(tts, app, it) ?: return false }
            val thanksSamples = thanks?.let { speak(tts, app, it) ?: return false }
            val meetingSamples = meeting?.let { speak(tts, app, it) ?: return false }
            return withContext(Dispatchers.IO) {
                if (hello != null && helloSamples != null) {
                    ttsFileFor(app, Kind.Hello, hello).writeBytes(Pcm.bytes(helloSamples + Pcm.silence(300) + Pcm.beep() + Pcm.silence(100)))
                }
                if (thanks != null && thanksSamples != null) {
                    ttsFileFor(app, Kind.Thanks, thanks).writeBytes(Pcm.bytes(thanksSamples))
                }
                if (meeting != null && meetingSamples != null) {
                    ttsFileFor(app, Kind.Meeting, meeting).writeBytes(Pcm.bytes(meetingSamples))
                }
                true
            }
        } finally {
            tts.shutdown()
        }
    }

    internal suspend fun speak(tts: TextToSpeech, context: Context, text: String, locale: Locale? = null): ShortArray? {
        val targetLocale = locale ?: languageOf(text)
        val status = tts.setLanguage(targetLocale)
        if (status == TextToSpeech.LANG_MISSING_DATA || status == TextToSpeech.LANG_NOT_SUPPORTED) {
            // Fallback to English-IN or default if the requested locale isn't installed
            if (locale != null) {
                val fallback = tts.setLanguage(languageOf(text))
                if (fallback == TextToSpeech.LANG_MISSING_DATA || fallback == TextToSpeech.LANG_NOT_SUPPORTED) return null
            } else {
                return null
            }
        }
        return say(tts, context, text)
    }

    private suspend fun say(tts: TextToSpeech, context: Context, text: String): ShortArray? {
        val id = "say-${UUID.randomUUID()}"
        val file = File(context.cacheDir, "$id.wav")
        val done = CompletableDeferred<Boolean>()
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) = Unit
            override fun onDone(utteranceId: String?) {
                if (utteranceId == id) done.complete(true)
            }
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                if (utteranceId == id) done.complete(false)
            }
            override fun onError(utteranceId: String?, errorCode: Int) {
                if (utteranceId == id) done.complete(false)
            }
        })
        return try {
            if (tts.synthesizeToFile(text, Bundle(), file, id) != TextToSpeech.SUCCESS) return null
            if (withTimeoutOrNull(MAKE_MS) { done.await() } != true) return null
            withContext(Dispatchers.IO) { Pcm.readWav(file.readBytes()) }?.let { Pcm.resample(it.samples, it.rate) }
        } catch (e: Exception) {
            Log.w("Greeting", "couldn't synthesize speech", e)
            null
        } finally {
            file.delete()
        }
    }
}
