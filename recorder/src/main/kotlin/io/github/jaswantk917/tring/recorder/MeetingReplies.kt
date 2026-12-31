package io.github.jaswantk917.tring.recorder

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Context-aware 1-tap quick replies for Meeting mode, plus optional user-recorded voice clips
 * per reply so callers hear your real voice with zero synthesis delay.
 */
object MeetingReplies {
    enum class CallContext(val wire: String) {
        General("general"),
        Delivery("delivery"),
        Ride("ride"),
        ;

        companion object {
            fun parse(wire: String?): CallContext = entries.firstOrNull { it.wire == wire } ?: General
        }
    }

    data class QuickReply(
        val id: String,
        val label: String,
        val spoken: String,
        val contexts: Set<CallContext>,
    )

    val all: List<QuickReply> = listOf(
        // Delivery (masked numbers drop SMS — speaking into the call is the only way!)
        QuickReply(
            id = "leave_guard",
            label = "Leave with guard",
            spoken = "Please leave the order with the security guard, thank you.",
            contexts = setOf(CallContext.Delivery),
        ),
        QuickReply(
            id = "leave_door",
            label = "Leave at door",
            spoken = "Please leave it at the door, thanks.",
            contexts = setOf(CallContext.Delivery),
        ),
        QuickReply(
            id = "coming_down",
            label = "Coming in 1 min",
            spoken = "I'm coming down in a minute, please wait.",
            contexts = setOf(CallContext.Delivery),
        ),
        QuickReply(
            id = "paid_online",
            label = "Paid online",
            spoken = "I've already paid online, please hand it to the guard.",
            contexts = setOf(CallContext.Delivery),
        ),
        // Ride
        QuickReply(
            id = "coming_2_min",
            label = "Coming in 2 min",
            spoken = "Coming in two minutes, please wait.",
            contexts = setOf(CallContext.Ride),
        ),
        QuickReply(
            id = "main_gate",
            label = "Main gate",
            spoken = "Please come to the main gate, I'll be right there.",
            contexts = setOf(CallContext.Ride),
        ),
        QuickReply(
            id = "on_my_way",
            label = "On my way down",
            spoken = "I'm on my way down right now.",
            contexts = setOf(CallContext.Ride),
        ),
        // General (always handy)
        QuickReply(
            id = "in_meeting",
            label = "In a meeting",
            spoken = "I'm in a meeting right now, can I call you back in a bit?",
            contexts = setOf(CallContext.General),
        ),
        QuickReply(
            id = "go_ahead",
            label = "Go ahead",
            spoken = "Yes, go ahead, I'm reading what you say.",
            contexts = setOf(CallContext.General),
        ),
        QuickReply(
            id = "one_moment",
            label = "One moment",
            spoken = "One moment please.",
            contexts = setOf(CallContext.General, CallContext.Delivery, CallContext.Ride),
        ),
        QuickReply(
            id = "text_me",
            label = "Text me",
            spoken = "Could you please text me the details? I'll get back to you soon.",
            contexts = setOf(CallContext.General),
        ),
        QuickReply(
            id = "got_it",
            label = "Got it, thanks",
            spoken = "Got it, thank you.",
            contexts = setOf(CallContext.General, CallContext.Delivery, CallContext.Ride),
        ),
    )

    /** Popular quick replies highlighted for optional custom voice recording in Settings. */
    val recordableIds: List<String> = listOf("in_meeting", "leave_guard", "coming_2_min", "one_moment", "got_it")

    fun byId(id: String): QuickReply? = all.firstOrNull { it.id == id }

    /** Orders context-specific replies first, followed by universal fillers ("One moment", "Got it"). */
    fun forContext(callContext: CallContext): List<QuickReply> {
        val specific = all.filter { callContext in it.contexts && it.contexts.size == 1 }
        val shared = all.filter { callContext in it.contexts && it.contexts.size > 1 }
        return specific + shared
    }

    private fun prefs(context: Context) = context.getSharedPreferences("meeting_replies", Context.MODE_PRIVATE)

    fun recordedFile(context: Context, id: String): File = File(context.filesDir, "voice-reply-$id.pcm")

    fun isRecorded(context: Context, id: String): Boolean =
        prefs(context).getBoolean("recorded:$id", false) && recordedFile(context, id).length() > 0L

    fun recordedDurationMs(context: Context, id: String): Long =
        if (isRecorded(context, id)) Pcm.durationMs(recordedFile(context, id).length()) else 0L

    suspend fun saveRecording(context: Context, id: String, rawSamples: ShortArray): Boolean {
        val app = context.applicationContext
        return withContext(Dispatchers.IO) {
            val cleaned = Pcm.trimAndNormalize(rawSamples)
            if (cleaned.isEmpty()) return@withContext false
            val target = recordedFile(app, id)
            val tmp = File(app.filesDir, "${target.name}.tmp")
            try {
                tmp.writeBytes(Pcm.bytes(cleaned))
                if (!tmp.renameTo(target)) {
                    target.writeBytes(tmp.readBytes())
                    tmp.delete()
                }
                prefs(app).edit().putBoolean("recorded:$id", true).apply()
                true
            } catch (e: Exception) {
                Log.w("MeetingReplies", "couldn't save quick reply clip $id", e)
                tmp.delete()
                false
            }
        }
    }

    suspend fun clearRecording(context: Context, id: String) {
        val app = context.applicationContext
        prefs(app).edit().putBoolean("recorded:$id", false).apply()
        withContext(Dispatchers.IO) { recordedFile(app, id).delete() }
    }
}
