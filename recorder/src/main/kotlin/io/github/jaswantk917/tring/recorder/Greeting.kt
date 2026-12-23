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

/**
 * What the caller hears, said once by the phone's own voice and kept, so it plays instantly. The words
 * can be changed in Tring++ (user 2026-12-04): Hindi is read by the Hindi voice, anything else by the
 * Indian English one. New words are made beside the old ones, which keep answering calls until the
 * new sound is ready.
 */
object Greeting {
    const val HELLO = "नमस्ते, अभी फ़ोन नहीं उठा पा रहे हैं। बीप के बाद बताइए कि आप कौन हैं और क्यों कॉल किया है।"
    const val THANKS = "धन्यवाद, आपका संदेश पहुँचा दिया जाएगा।"
    private const val MAKE_MS = 30_000L
    private const val PREFS = "greeting"

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** the words said first, and after a message */
    fun helloText(context: Context): String = prefs(context).getString("hello", null) ?: HELLO
    fun thanksText(context: Context): String = prefs(context).getString("thanks", null) ?: THANKS
    fun changed(context: Context) = helloText(context) != HELLO || thanksText(context) != THANKS

    // the original words keep the files they always had, so an update doesn't make them again
    private fun fileFor(context: Context, kind: String, text: String, original: String) =
        File(context.filesDir, if (text == original) "screen-$kind-1.pcm" else "screen-$kind-${Integer.toHexString(text.hashCode())}.pcm")

    fun hello(context: Context) = fileFor(context, "hello", helloText(context), HELLO)
    fun thanks(context: Context) = fileFor(context, "thanks", thanksText(context), THANKS)
    fun ready(context: Context) = hello(context).length() > 0 && thanks(context).length() > 0

    /** false when the phone has no voice to say it with */
    suspend fun prepare(context: Context): Boolean {
        if (ready(context)) return true
        return make(context.applicationContext, helloText(context), thanksText(context))
    }

    /**
     * New words: made in the phone's voice first, and only then kept. False (and the old words stay)
     * when the phone has no voice for them.
     */
    suspend fun change(context: Context, hello: String, thanks: String): Boolean {
        val app = context.applicationContext
        val newHello = hello.trim().ifEmpty { HELLO }
        val newThanks = thanks.trim().ifEmpty { THANKS }
        val before = listOf(hello(app), thanks(app))
        if (!make(app, newHello, newThanks)) return false
        prefs(app).edit()
            .apply { if (newHello == HELLO) remove("hello") else putString("hello", newHello) }
            .apply { if (newThanks == THANKS) remove("thanks") else putString("thanks", newThanks) }
            .apply()
        val now = setOf(hello(app), thanks(app))
        before.filter { it !in now }.forEach { it.delete() }
        return true
    }

    /** Hindi words get the Hindi voice; anything else, the Indian English one */
    fun languageOf(text: String): Locale = if (text.any { it in '\u0900'..'\u097F' }) Locale("hi", "IN") else Locale("en", "IN")

    private suspend fun make(app: Context, helloText: String, thanksText: String): Boolean {
        val opened = CompletableDeferred<Int>()
        val tts = TextToSpeech(app) { opened.complete(it) }
        try {
            if (withTimeoutOrNull(MAKE_MS) { opened.await() } != TextToSpeech.SUCCESS) return false
            val hello = speak(tts, app, helloText) ?: return false
            val thanks = speak(tts, app, thanksText) ?: return false
            return withContext(Dispatchers.IO) {
                fileFor(app, "hello", helloText, HELLO).writeBytes(Pcm.bytes(hello + Pcm.silence(300) + Pcm.beep() + Pcm.silence(100)))
                fileFor(app, "thanks", thanksText, THANKS).writeBytes(Pcm.bytes(thanks))
                true
            }
        } finally {
            tts.shutdown()
        }
    }

    private suspend fun speak(tts: TextToSpeech, context: Context, text: String): ShortArray? {
        val language = tts.setLanguage(languageOf(text))
        if (language == TextToSpeech.LANG_MISSING_DATA || language == TextToSpeech.LANG_NOT_SUPPORTED) return null
        return say(tts, context, text)
    }

    private suspend fun say(tts: TextToSpeech, context: Context, text: String): ShortArray? {
        val file = File(context.cacheDir, "greeting.wav")
        val done = CompletableDeferred<Boolean>()
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) = Unit
            override fun onDone(id: String?) { done.complete(true) }
            @Deprecated("Deprecated in Java")
            override fun onError(id: String?) { done.complete(false) }
        })
        return try {
            if (tts.synthesizeToFile(text, Bundle(), file, "greeting") != TextToSpeech.SUCCESS) return null
            if (withTimeoutOrNull(MAKE_MS) { done.await() } != true) return null
            withContext(Dispatchers.IO) { Pcm.readWav(file.readBytes()) }?.let { Pcm.resample(it.samples, it.rate) }
        } catch (e: Exception) {
            Log.w("Greeting", "couldn't make the greeting", e)
            null
        } finally {
            file.delete()
        }
    }
}
