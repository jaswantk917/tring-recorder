package io.github.jaswantk917.tring.recorder

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/**
 * Context-aware 1-tap quick replies for Tap & Talk, supporting user-added custom replies,
 * editing/resetting built-in defaults, and optional user-recorded voice clips for every reply
 * so callers hear your real voice with zero synthesis delay.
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

    /** UI-friendly bucket grouping for the quick-reply editor. */
    enum class ContextBucket(val label: String, val contexts: Set<CallContext>) {
        General("General", setOf(CallContext.General)),
        Delivery("Delivery", setOf(CallContext.Delivery)),
        Ride("Ride", setOf(CallContext.Ride)),
        All("All", setOf(CallContext.General, CallContext.Delivery, CallContext.Ride)),
        ;

        companion object {
            fun from(contexts: Set<CallContext>): ContextBucket = when {
                contexts.size >= CallContext.entries.size -> All
                contexts == setOf(CallContext.Delivery) -> Delivery
                contexts == setOf(CallContext.Ride) -> Ride
                contexts == setOf(CallContext.General) -> General
                else -> All
            }
        }
    }

    data class QuickReply(
        val id: String,
        val label: String,
        val spoken: String,
        val contexts: Set<CallContext>,
        val custom: Boolean = false,
    )

    internal data class StoredReplies(
        val overrides: Map<String, QuickReply> = emptyMap(),
        val custom: List<QuickReply> = emptyList(),
    )

    val defaults: List<QuickReply> = listOf(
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

    private val defaultsById: Map<String, QuickReply> = defaults.associateBy { it.id }

    /** Built-in default replies (for context-free callers). Use [all] with a [Context] for persisted custom & edited replies. */
    val all: List<QuickReply> = defaults

    fun byId(id: String): QuickReply? = defaultsById[id]

    /** Orders context-specific replies first, followed by universal fillers ("One moment", "Got it"). */
    fun forContext(callContext: CallContext): List<QuickReply> = forContext(defaults, callContext)

    /** Every reply — built-in or custom — can be recorded in the user's own voice. */
    fun isRecordable(@Suppress("UNUSED_PARAMETER") reply: QuickReply): Boolean = true

    fun all(context: Context): List<QuickReply> = resolve(loadStored(context))

    fun byId(context: Context, id: String): QuickReply? = all(context).firstOrNull { it.id == id }

    fun forContext(context: Context, callContext: CallContext): List<QuickReply> =
        forContext(all(context), callContext)

    fun isEditedBuiltIn(context: Context, id: String): Boolean = id in loadStored(context).overrides

    fun hasEditedBuiltIns(context: Context): Boolean = loadStored(context).overrides.isNotEmpty()

    fun addCustom(
        context: Context,
        label: String,
        spoken: String,
        contexts: Set<CallContext> = setOf(CallContext.General),
    ): QuickReply? {
        val current = loadStored(context)
        val (next, created) = withAddedCustom(current, label, spoken, contexts) ?: return null
        saveStored(context, next)
        return created
    }

    fun update(
        context: Context,
        id: String,
        label: String,
        spoken: String,
        contexts: Set<CallContext>,
    ): Boolean {
        val current = loadStored(context)
        val (next, changed) = withUpdated(current, id, label, spoken, contexts)
        if (!changed) return false
        saveStored(context, next)
        return true
    }

    fun deleteCustom(context: Context, id: String): Boolean {
        val current = loadStored(context)
        val (next, deleted) = withDeletedCustom(current, id)
        if (!deleted) return false
        saveStored(context, next)
        val app = context.applicationContext
        prefs(app).edit().remove("recorded:$id").apply()
        runCatching { recordedFile(app, id).delete() }
        return true
    }

    fun resetBuiltIn(context: Context, id: String): Boolean {
        val current = loadStored(context)
        val (next, reset) = withResetBuiltIn(current, id)
        if (!reset) return false
        saveStored(context, next)
        return true
    }

    fun resetAllBuiltIns(context: Context) {
        val current = loadStored(context)
        if (current.overrides.isEmpty()) return
        saveStored(context, withResetAllBuiltIns(current))
    }

    internal fun forContext(replies: List<QuickReply>, callContext: CallContext): List<QuickReply> {
        val specific = replies.filter { callContext in it.contexts && it.contexts.size == 1 }
        val shared = replies.filter { callContext in it.contexts && it.contexts.size > 1 }
        return specific + shared
    }

    internal fun resolve(stored: StoredReplies): List<QuickReply> {
        val mergedBuiltIns = defaults.map { base -> stored.overrides[base.id] ?: base }
        return mergedBuiltIns + stored.custom
    }

    internal fun withAddedCustom(
        stored: StoredReplies,
        label: String,
        spoken: String,
        contexts: Set<CallContext>,
        idGenerator: () -> String = ::newCustomId,
    ): Pair<StoredReplies, QuickReply>? {
        val cleanLabel = label.trim()
        val cleanSpoken = spoken.trim()
        if (cleanLabel.isEmpty() || cleanSpoken.isEmpty()) return null
        val normalizedContexts = contexts.ifEmpty { setOf(CallContext.General) }
        val existingIds = defaultsById.keys + stored.custom.map { it.id }
        var id = sanitizeId(idGenerator())
        while (id.isEmpty() || id in existingIds) {
            id = newCustomId()
        }
        val created = QuickReply(
            id = id,
            label = cleanLabel,
            spoken = cleanSpoken,
            contexts = normalizedContexts,
            custom = true,
        )
        return stored.copy(custom = stored.custom + created) to created
    }

    internal fun withUpdated(
        stored: StoredReplies,
        id: String,
        label: String,
        spoken: String,
        contexts: Set<CallContext>,
    ): Pair<StoredReplies, Boolean> {
        val cleanLabel = label.trim()
        val cleanSpoken = spoken.trim()
        if (cleanLabel.isEmpty() || cleanSpoken.isEmpty()) return stored to false
        val normalizedContexts = contexts.ifEmpty { setOf(CallContext.General) }

        val builtIn = defaultsById[id]
        if (builtIn != null) {
            val edited = builtIn.copy(
                label = cleanLabel,
                spoken = cleanSpoken,
                contexts = normalizedContexts,
                custom = false,
            )
            val nextOverrides = if (edited == builtIn) {
                stored.overrides - id
            } else {
                stored.overrides + (id to edited)
            }
            return stored.copy(overrides = nextOverrides) to true
        }

        val customIndex = stored.custom.indexOfFirst { it.id == id }
        if (customIndex < 0) return stored to false
        val updatedCustom = stored.custom.toMutableList()
        updatedCustom[customIndex] = updatedCustom[customIndex].copy(
            label = cleanLabel,
            spoken = cleanSpoken,
            contexts = normalizedContexts,
            custom = true,
        )
        return stored.copy(custom = updatedCustom) to true
    }

    internal fun withDeletedCustom(stored: StoredReplies, id: String): Pair<StoredReplies, Boolean> {
        if (id in defaultsById) return stored to false
        val next = stored.custom.filterNot { it.id == id }
        if (next.size == stored.custom.size) return stored to false
        return stored.copy(custom = next) to true
    }

    internal fun withResetBuiltIn(stored: StoredReplies, id: String): Pair<StoredReplies, Boolean> {
        if (id !in stored.overrides) return stored to false
        return stored.copy(overrides = stored.overrides - id) to true
    }

    internal fun withResetAllBuiltIns(stored: StoredReplies): StoredReplies = stored.copy(overrides = emptyMap())

    internal fun serializeStored(stored: StoredReplies): String {
        val root = JSONObject()
        val overridesArr = JSONArray()
        for (override in stored.overrides.values) {
            overridesArr.put(replyToJson(override))
        }
        val customArr = JSONArray()
        for (item in stored.custom) {
            customArr.put(replyToJson(item))
        }
        root.put("overrides", overridesArr)
        root.put("custom", customArr)
        return root.toString()
    }

    internal fun parseStored(raw: String?): StoredReplies {
        if (raw.isNullOrBlank()) return StoredReplies()
        return runCatching {
            val root = JSONObject(raw)
            val overrides = LinkedHashMap<String, QuickReply>()
            val overridesArr = root.optJSONArray("overrides")
            if (overridesArr != null) {
                for (i in 0 until overridesArr.length()) {
                    val obj = overridesArr.optJSONObject(i) ?: continue
                    val parsed = jsonToReply(obj, custom = false) ?: continue
                    val base = defaultsById[parsed.id] ?: continue
                    if (parsed != base) overrides[parsed.id] = parsed
                }
            }
            val custom = ArrayList<QuickReply>()
            val seenCustomIds = HashSet<String>()
            val customArr = root.optJSONArray("custom")
            if (customArr != null) {
                for (i in 0 until customArr.length()) {
                    val obj = customArr.optJSONObject(i) ?: continue
                    val parsed = jsonToReply(obj, custom = true) ?: continue
                    if (parsed.id in defaultsById || !seenCustomIds.add(parsed.id)) continue
                    custom += parsed
                }
            }
            StoredReplies(overrides = overrides, custom = custom)
        }.getOrElse { StoredReplies() }
    }

    private fun replyToJson(reply: QuickReply): JSONObject = JSONObject().apply {
        put("id", reply.id)
        put("label", reply.label)
        put("spoken", reply.spoken)
        put("contexts", JSONArray().apply { reply.contexts.forEach { put(it.wire) } })
    }

    private fun jsonToReply(obj: JSONObject, custom: Boolean): QuickReply? {
        val id = sanitizeId(obj.optString("id"))
        val label = obj.optString("label").trim()
        val spoken = obj.optString("spoken").trim()
        if (id.isEmpty() || label.isEmpty() || spoken.isEmpty()) return null
        val contextsArr = obj.optJSONArray("contexts")
        val contexts = LinkedHashSet<CallContext>()
        if (contextsArr != null) {
            for (i in 0 until contextsArr.length()) {
                val wire = contextsArr.optString(i)
                val ctx = CallContext.entries.firstOrNull { it.wire == wire }
                if (ctx != null) contexts += ctx
            }
        }
        if (contexts.isEmpty()) contexts += CallContext.General
        return QuickReply(id = id, label = label, spoken = spoken, contexts = contexts, custom = custom)
    }

    private fun sanitizeId(raw: String): String =
        raw.trim().filter { it.isLetterOrDigit() || it == '_' || it == '-' }

    private fun newCustomId(): String = "custom_${UUID.randomUUID().toString().replace("-", "").take(10)}"

    private fun prefs(context: Context) = (context.applicationContext ?: context).getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun loadStored(context: Context): StoredReplies =
        parseStored(prefs(context).getString(KEY_STORED, null))

    private fun saveStored(context: Context, stored: StoredReplies) {
        prefs(context).edit().putString(KEY_STORED, serializeStored(stored)).apply()
    }

    fun recordedFile(context: Context, id: String): File = File((context.applicationContext ?: context).filesDir, "voice-reply-${sanitizeId(id)}.pcm")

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

    private const val PREFS = "meeting_replies"
    private const val KEY_STORED = "stored_v1"
}
