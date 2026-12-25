package io.github.jaswantk917.tring.recorder

import android.content.Context

/** Whether a saved call is written out, summed up, or announced by itself. */
object Auto {
    private fun prefs(context: Context) = context.getSharedPreferences("auto", Context.MODE_PRIVATE)
    fun transcribe(context: Context) = prefs(context).getBoolean("transcribe", true)
    fun summarize(context: Context) = prefs(context).getBoolean("summarize", true)
    fun notifySaved(context: Context) = prefs(context).getBoolean("notify_saved", true)
    fun setTranscribe(context: Context, on: Boolean) = prefs(context).edit().putBoolean("transcribe", on).apply()
    fun setSummarize(context: Context, on: Boolean) = prefs(context).edit().putBoolean("summarize", on).apply()
    fun setNotifySaved(context: Context, on: Boolean) = prefs(context).edit().putBoolean("notify_saved", on).apply()
}
