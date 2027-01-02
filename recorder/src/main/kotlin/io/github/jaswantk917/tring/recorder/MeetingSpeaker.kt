package io.github.jaswantk917.tring.recorder

import android.content.Context
import android.speech.tts.TextToSpeech
import android.util.Log
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Warm on-device speech synthesizer for Meeting mode:
 * - Plays user-recorded quick-reply clips instantly (0 ms synthesis latency)
 * - Pre-synthesizes active quick replies into memory while the opener plays
 * - Keeps a single warm [TextToSpeech] engine open for fast custom typed replies
 */
class MeetingSpeaker(context: Context) {
    enum class VoiceLang(val label: String) {
        Auto("Auto"),
        English("EN"),
        Hindi("हिं"),
        ;

        fun next(): VoiceLang = when (this) {
            Auto -> English
            English -> Hindi
            Hindi -> Auto
        }

        fun localeOrNull(): Locale? = when (this) {
            Auto -> null
            English -> Locale.forLanguageTag("en-IN")
            Hindi -> Locale.forLanguageTag("hi-IN")
        }

        companion object {
            fun parse(value: String?): VoiceLang =
                entries.firstOrNull { it.name.equals(value, ignoreCase = true) } ?: Auto
        }
    }

    data class SpeechClip(val pcm: ByteArray, val recordedVoice: Boolean)

    private val app = context.applicationContext
    private val ready = CompletableDeferred<Boolean>()
    private val synthMutex = Mutex()
    private val cache = ConcurrentHashMap<String, ByteArray>()
    @Volatile private var closed = false

    private val tts: TextToSpeech = TextToSpeech(app) { status ->
        ready.complete(status == TextToSpeech.SUCCESS)
    }

    /** Pre-synthesizes unrecorded quick replies for [callContext] in [lang] so 1-tap replies play immediately. */
    suspend fun prewarm(
        callContext: MeetingReplies.CallContext,
        lang: VoiceLang = VoiceLang.Auto,
    ) {
        if (closed) return
        val ok = withTimeoutOrNull(INIT_MS) { ready.await() } == true
        if (!ok || closed) return
        for (reply in MeetingReplies.forContext(app, callContext)) {
            if (closed) return
            if (MeetingReplies.isRecorded(app, reply.id)) continue
            val key = cacheKey(reply.spoken, lang)
            if (cache.containsKey(key)) continue
            synthesizeLocked(reply.spoken, lang)?.let { cache[key] = it }
        }
    }

    /** Returns 16 kHz mono PCM for [text], preferring a user-recorded clip or warm cache hit. */
    suspend fun prepare(text: String, quickReplyId: String?, lang: VoiceLang): SpeechClip? {
        if (closed) return null
        if (quickReplyId != null && MeetingReplies.isRecorded(app, quickReplyId)) {
            val bytes = withContext(Dispatchers.IO) {
                runCatching { MeetingReplies.recordedFile(app, quickReplyId).readBytes() }.getOrNull()
            }
            if (bytes != null && bytes.isNotEmpty()) {
                return SpeechClip(pcm = bytes, recordedVoice = true)
            }
        }

        val clean = text.trim()
        if (clean.isEmpty()) return null
        val key = cacheKey(clean, lang)
        cache[key]?.let { return SpeechClip(pcm = it, recordedVoice = false) }

        val ok = withTimeoutOrNull(INIT_MS) { ready.await() } == true
        if (!ok || closed) return null
        val pcm = synthesizeLocked(clean, lang) ?: return null
        if (quickReplyId != null) cache[key] = pcm
        return SpeechClip(pcm = pcm, recordedVoice = false)
    }

    private suspend fun synthesizeLocked(text: String, lang: VoiceLang): ByteArray? = synthMutex.withLock {
        if (closed) return@withLock null
        val samples = Greeting.speak(tts, app, text, locale = lang.localeOrNull()) ?: return@withLock null
        Pcm.bytes(samples)
    }

    fun close() {
        if (closed) return
        closed = true
        ready.complete(false)
        cache.clear()
        runCatching { tts.shutdown() }.onFailure { Log.w(TAG, "couldn't shut down TTS", it) }
    }

    private fun cacheKey(text: String, lang: VoiceLang) = "${lang.name}:$text"

    private companion object {
        const val TAG = "MeetingSpeaker"
        const val INIT_MS = 8_000L
    }
}
