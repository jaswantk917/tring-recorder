package io.github.jaswantk917.tring.recorder

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import kotlin.concurrent.thread

/**
 * Active-call assistant in Tring++: powers both **IVR Menu Organizer** and **Hold for Me**.
 *
 * Uses Shizuku's remote-only VOICE_DOWNLINK tap -> Silero VAD (AudioSense) + on-device STT (Hearing)
 * + 4 KB HoldClassifier (works locked/background) + streaming IvrParser (+ optional foreground Nano polish
 * + local IvrCache). Publishes live snapshots to Tring over a targeted broadcast.
 */
object CallAssist {
    enum class Mode(val wire: String) { Off("off"), Ivr("ivr"), Hold("hold") }
    enum class HoldStage(val wire: String) { Listening("listening"), Music("music"), Prompt("prompt"), HumanReady("human") }

    internal data class PathStep(
        val path: String,
        val awaitingInput: Boolean,
        val movedLevel: Boolean,
        val clearCursor: Boolean,
    )

    internal fun stepPath(
        currentPath: String,
        digit: Char,
        action: IvrParser.Action?,
        awaitingInput: Boolean,
        rapidTyping: Boolean,
    ): PathStep = when {
        action == IvrParser.Action.Back -> PathStep(
            path = currentPath.dropLast(1),
            awaitingInput = false,
            movedLevel = true,
            clearCursor = true,
        )
        action == IvrParser.Action.Main -> PathStep(
            path = "",
            awaitingInput = false,
            movedLevel = true,
            clearCursor = true,
        )
        action == IvrParser.Action.Repeat -> PathStep(
            path = currentPath,
            awaitingInput = false,
            movedLevel = false,
            clearCursor = true,
        )
        action == IvrParser.Action.Agent -> PathStep(
            path = currentPath,
            awaitingInput = false,
            movedLevel = false,
            clearCursor = false,
        )
        action == null && (awaitingInput || rapidTyping) -> PathStep(
            path = currentPath,
            awaitingInput = true,
            movedLevel = false,
            clearCursor = false,
        )
        else -> PathStep(
            path = if (currentPath.length < MAX_PATH_DEPTH) currentPath + digit else currentPath,
            awaitingInput = false,
            movedLevel = true,
            clearCursor = true,
        )
    }

    private class Session(
        val context: Context,
        val mode: Mode,
        val number: String,
    ) {
        @Volatile var running = true
        var hearing: Hearing? = null
        var wake: PowerManager.WakeLock? = null
        var polishJob: Job? = null

        var path: String = ""
        var awaitingInput: Boolean = false
        var lastDigitMs: Long = 0L
        var brandHint: String = ""
        var wordCursor: Int = 0
        var lastFullText: String = ""
        var currentTranscript: String = ""
        var currentCaption: String = ""
        var options: List<IvrParser.Option> = emptyList()
        var lastSavedKey: String = ""
        var holdStage: HoldStage = HoldStage.Listening
        var holdReason: String = ""
        val priorPrompts = ArrayList<String>()
        var lastCheckedChunk: String = ""
        var lastSpeechStartMs: Long = 0L
        var humanAlerted: Boolean = false
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    @Volatile private var classifier: HoldClassifier? = null
    @Volatile private var session: Session? = null

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun isOn(context: Context): Boolean = prefs(context).getBoolean(KEY_ON, true)

    fun setOn(context: Context, on: Boolean) = prefs(context).edit().putBoolean(KEY_ON, on).apply()

    fun modelsReady(context: Context): Boolean = runCatching {
        context.assets.open(AudioSense.ASSET_PATH).use {}
        context.assets.open(HoldClassifier.ASSET_PATH).use {}
        true
    }.getOrDefault(false)

    internal fun isReady(enabled: Boolean, speechSupported: Boolean, shellConnected: Boolean, audioWorks: Boolean): Boolean =
        enabled && speechSupported && shellConnected && audioWorks

    fun ready(context: Context): Boolean =
        isReady(isOn(context), Screening.supported(context), Shell.service != null, Shell.audioWorks)

    @Synchronized
    fun start(context: Context, modeWire: String, number: String): Boolean {
        val mode = Mode.entries.firstOrNull { it.wire == modeWire }?.takeIf { it != Mode.Off } ?: return false
        val app = context.applicationContext
        stop(app)
        if (!ready(app)) {
            Log.w(TAG, "assist not ready (on=${isOn(app)}, shell=${Shell.service != null}, audio=${Shell.audioWorks})")
            val why = if (!isOn(app)) "Turn on Call assist in Tring++ first" else "Turn on Shizuku in Tring++ first"
            broadcastState(app, Mode.Off, HoldStage.Listening, "", emptyList(), "", why)
            return false
        }
        val pipe = runCatching { Shell.service?.tapDownlink() }.getOrNull()
        if (pipe == null) {
            broadcastState(app, Mode.Off, HoldStage.Listening, "", emptyList(), "", "Couldn't tap call audio")
            return false
        }

        val active = Session(app, mode, number)
        session = active

        if (mode == Mode.Hold) {
            if (classifier == null) {
                classifier = runCatching { HoldClassifier.load(app) }.onFailure { Log.w(TAG, "classifier load failed", it) }.getOrNull()
            }
            active.wake = app.getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "tring:hold-for-me").apply {
                    setReferenceCounted(false)
                    acquire(MAX_HOLD_MS)
                }
        } else if (mode == Mode.Ivr) {
            // Immediately offer cached menu options from previous calls to this number
            val cache = IvrCache(app)
            active.options = cache.lookup(number, "")
            active.brandHint = cache.brandOf(number).orEmpty()
        }

        val hearing = Hearing(app, keepAlive = true) { allWords -> onWords(active, allWords) }
        active.hearing = hearing
        hearing.start()

        Log.i(TAG, "started mode=${mode.wire} cached=${active.options.size}")
        broadcast(active)

        thread(name = "assist-audio") {
            // Keep Silero VAD strictly owned by this thread (only needed in Hold mode) so stop() can never
            // close the native OrtSession concurrently with OrtSession.run()
            val sense = if (mode == Mode.Hold) AudioSense.open(app) else null
            try {
                ParcelFileDescriptor.AutoCloseInputStream(pipe).use { input ->
                    val buffer = ByteArray(1_280)
                    var lastKind = AudioSense.Kind.Silence
                    var reads = 0
                    var peak = 0
                    while (active.running) {
                        val n = runCatching { input.read(buffer) }.getOrDefault(-1)
                        if (n <= 0) break
                        if (reads < 25) {
                            var i = 0
                            while (i + 1 < n) {
                                val s = kotlin.math.abs(((buffer[i + 1].toInt() shl 8) or (buffer[i].toInt() and 0xff)).toShort().toInt())
                                if (s > peak) peak = s
                                i += 2
                            }
                            if (++reads == 25) Log.i(TAG, "downlink 1s peak=$peak")
                        }
                        hearing.feed(buffer, n)
                        if (sense != null) {
                            val kind = sense.feedPcm16(buffer, n)
                            if (kind != lastKind) {
                                lastKind = kind
                                onAudioKind(active, kind)
                            }
                        }
                    }
                }
            } finally {
                sense?.close()
            }
            if (session === active) stop(app)
        }
        return true
    }

    @Synchronized
    fun onDigitPressed(context: Context, digit: Char, actionOverride: IvrParser.Action? = null) {
        val active = session ?: return
        if (active.mode != Mode.Ivr) return
        val app = context.applicationContext
        val now = SystemClock.elapsedRealtime()
        val rapidTyping = active.lastDigitMs > 0L && (now - active.lastDigitMs) <= RAPID_DIGIT_MS
        active.lastDigitMs = now

        val chosen = active.options.firstOrNull { it.digit == digit }
        val resolvedAction = actionOverride ?: chosen?.action
        val step = stepPath(
            currentPath = active.path,
            digit = digit,
            action = resolvedAction,
            awaitingInput = active.awaitingInput,
            rapidTyping = rapidTyping,
        )

        if (step.movedLevel && active.options.any { !it.cached }) {
            IvrCache(app).save(active.number, active.path, active.options, brand = active.brandHint)
        }
        active.awaitingInput = step.awaitingInput
        if (step.clearCursor) {
            active.polishJob?.cancel()
            active.wordCursor = active.lastFullText.length
            active.currentTranscript = ""
            active.currentCaption = ""
            active.lastSavedKey = ""
        }
        if (step.movedLevel) {
            active.path = step.path
            active.options = IvrCache(app).lookup(active.number, active.path)
        }
        broadcast(active)
    }

    /** called by foreground Tring once Gemini Nano polishes IVR options, so they're cached for next time */
    @Synchronized
    fun savePolished(context: Context, number: String, path: String, optionsJson: String) {
        val parsed = runCatching {
            val arr = JSONArray(optionsJson)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val d = o.optString("d").firstOrNull() ?: continue
                    val l = o.optString("l").takeIf { it.isNotBlank() } ?: continue
                    val action = if (o.has("a")) IvrParser.Action.fromWire(o.optString("a")) else IvrParser.classifyAction(l)
                    add(IvrParser.Option(d, l, cached = false, action = action))
                }
            }
        }.getOrDefault(emptyList())
        if (parsed.isEmpty()) return
        IvrCache(context.applicationContext).save(number, path, parsed, brand = session?.brandHint)
    }

    @Synchronized
    fun stop(context: Context) {
        val app = context.applicationContext
        val old = session ?: return
        session = null
        old.running = false
        old.polishJob?.cancel()
        if (old.mode == Mode.Ivr && old.options.any { !it.cached }) {
            IvrCache(app).save(old.number, old.path, old.options, brand = old.brandHint)
        }
        runCatching { Shell.service?.stopDownlink() }
        old.hearing?.stop()
        old.wake?.takeIf { it.isHeld }?.release()
        cancelAlert(app)
        broadcastState(app, Mode.Off, HoldStage.Listening, "", emptyList(), "", "")
    }

    private fun onAudioKind(active: Session, kind: AudioSense.Kind) {
        if (!active.running || active.mode != Mode.Hold || active.humanAlerted) return
        when (kind) {
            AudioSense.Kind.HoldMusic -> {
                active.lastSpeechStartMs = 0L
                if (active.holdStage != HoldStage.Music) {
                    active.holdStage = HoldStage.Music
                    active.holdReason = "Hold music playing"
                    broadcast(active)
                }
            }
            AudioSense.Kind.Speech -> {
                if (active.lastSpeechStartMs == 0L) active.lastSpeechStartMs = SystemClock.elapsedRealtime()
            }
            AudioSense.Kind.Silence -> {
                active.lastSpeechStartMs = 0L
            }
        }
    }

    private fun onWords(active: Session, allWords: String) {
        if (!active.running) return
        if (allWords.length < active.wordCursor) active.wordCursor = 0
        active.lastFullText = allWords
        val slice = if (active.wordCursor < allWords.length) allWords.substring(active.wordCursor).trim() else ""
        if (slice.isBlank()) return
        active.currentTranscript = slice.takeLast(1_100)
        active.currentCaption = slice.takeLast(160)

        when (active.mode) {
            Mode.Ivr -> handleIvrWords(active, slice)
            Mode.Hold -> handleHoldWords(active, slice)
            Mode.Off -> Unit
        }
    }

    private fun handleIvrWords(active: Session, slice: String) {
        if (active.brandHint.isBlank() && active.path.isEmpty()) {
            IvrParser.extractBrandHint(slice)?.let { active.brandHint = it }
        }
        val parsed = IvrParser.parse(slice)
        val inputPrompt = IvrParser.isNumericInputPrompt(slice)
        if (parsed.isNotEmpty()) {
            active.awaitingInput = inputPrompt
            // Once live options appear, replace cached hints with the live menu
            val liveBase = active.options.filter { !it.cached }
            val merged = IvrParser.merge(liveBase, parsed)
            active.options = merged
            val key = merged.joinToString { "${it.digit}:${it.label}:${it.action.wire}" }
            if (key != active.lastSavedKey) {
                active.lastSavedKey = key
                IvrCache(active.context).save(active.number, active.path, merged, brand = active.brandHint)
                Log.i(TAG, "ivr options=$key")
            }
        } else if (inputPrompt) {
            active.awaitingInput = true
        }
        // Gemini Nano runs in foreground Tring (:app) on active.currentTranscript so AICore doesn't return Error 30
        broadcast(active)
    }

    private fun handleHoldWords(active: Session, slice: String) {
        if (active.humanAlerted) {
            broadcast(active)
            return
        }
        // Inspect the newest spoken stretch since the last settled hold prompt
        val chunk = slice.takeLast(220).trim()
        if (chunk.length < 3 || chunk == active.lastCheckedChunk) return
        active.lastCheckedChunk = chunk

        val decision = classifier?.classify(chunk, active.priorPrompts)
            ?: HoldClassifier.Decision(HoldClassifier.Kind.Uncertain, 0.5f, "Listening")

        when (decision.kind) {
            HoldClassifier.Kind.HoldLoop, HoldClassifier.Kind.RepeatedLoop -> {
                if (active.priorPrompts.size < 30) active.priorPrompts += chunk
                active.holdStage = HoldStage.Prompt
                active.holdReason = decision.reason
                // Advance cursor once a clear recorded loop is seen so the next spoken burst is evaluated fresh
                if (chunk.length >= 24) active.wordCursor = active.lastFullText.length
                broadcast(active)
            }
            HoldClassifier.Kind.Human -> triggerHumanReady(active, decision.reason)
            HoldClassifier.Kind.Uncertain -> {
                // Fail-safe: if sustained conversational speech continues without matching a hold loop, alert the user
                val speakingMs = if (active.lastSpeechStartMs > 0L) SystemClock.elapsedRealtime() - active.lastSpeechStartMs else 0L
                if (speakingMs >= UNCERTAIN_ALERT_MS && chunk.split(' ').size >= 4) {
                    triggerHumanReady(active, "Someone may be speaking")
                } else {
                    broadcast(active)
                }
            }
        }
    }

    private fun triggerHumanReady(active: Session, reason: String) {
        if (active.humanAlerted) return
        active.humanAlerted = true
        active.holdStage = HoldStage.HumanReady
        active.holdReason = reason
        broadcast(active)
        alertUser(active.context, active.currentCaption)
    }

    private fun alertUser(context: Context, caption: String) {
        // Strong haptic alert so you notice even with phone on desk
        runCatching {
            val vib = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                context.getSystemService(VibratorManager::class.java)?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                context.getSystemService(Vibrator::class.java)
            }
            vib?.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 220, 120, 260, 120, 300), -1))
        }
        runCatching {
            val nm = context.getSystemService(NotificationManager::class.java)
            if (nm.getNotificationChannel(ALERT_CHANNEL) == null) {
                val sound = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
                val channel = NotificationChannel(ALERT_CHANNEL, "Hold for Me alerts", NotificationManager.IMPORTANCE_HIGH).apply {
                    description = "Alerts you when a real person picks up while waiting on hold"
                    enableVibration(true)
                    setSound(sound, AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build())
                }
                nm.createNotificationChannel(channel)
            }
            // Tap returns straight to Tring's active call screen
            val openTring = context.packageManager.getLaunchIntentForPackage(TRING_PLAY)
                ?: context.packageManager.getLaunchIntentForPackage(TRING_DEBUG)
            val pi = openTring?.let {
                PendingIntent.getActivity(context, 1, it, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            }
            val body = caption.ifBlank { "Tap to return to your call" }
            val notif = Notification.Builder(context, ALERT_CHANNEL)
                .setSmallIcon(android.R.drawable.stat_sys_phone_call)
                .setContentTitle("Someone's on the line")
                .setContentText(body)
                .setCategory(Notification.CATEGORY_CALL)
                .setAutoCancel(true)
                .apply { if (pi != null) setContentIntent(pi) }
                .build()
            nm.notify(ALERT_ID, notif)
        }.onFailure { Log.w(TAG, "couldn't post Hold for Me alert", it) }
    }

    private fun cancelAlert(context: Context) {
        runCatching { context.getSystemService(NotificationManager::class.java).cancel(ALERT_ID) }
    }

    private fun broadcast(active: Session) {
        broadcastState(
            active.context,
            active.mode,
            active.holdStage,
            active.currentCaption,
            active.options,
            active.path,
            active.holdReason,
            active.currentTranscript,
            active.brandHint,
            active.awaitingInput,
        )
    }

    private fun broadcastState(
        context: Context,
        mode: Mode,
        holdStage: HoldStage,
        caption: String,
        options: List<IvrParser.Option>,
        path: String,
        reason: String,
        transcript: String = "",
        brand: String = "",
        awaitingInput: Boolean = false,
    ) {
        val optsJson = JSONArray().apply {
            options.forEach { o ->
                put(
                    JSONObject()
                        .put("d", o.digit.toString())
                        .put("l", o.label)
                        .put("c", o.cached)
                        .put("a", o.action.wire),
                )
            }
        }.toString()
        for (pkg in listOf(TRING_PLAY, TRING_DEBUG)) {
            context.sendBroadcast(
                Intent(ACTION_STATE)
                    .setPackage(pkg)
                    .putExtra("mode", mode.wire)
                    .putExtra("hold_stage", holdStage.wire)
                    .putExtra("caption", caption)
                    .putExtra("transcript", transcript)
                    .putExtra("options", optsJson)
                    .putExtra("path", path)
                    .putExtra("reason", reason)
                    .putExtra("brand", brand)
                    .putExtra("awaiting_input", awaitingInput),
            )
        }
    }

    private const val TAG = "CallAssist"
    private const val PREFS = "assist"
    private const val KEY_ON = "on"
    private const val ACTION_STATE = "io.github.jaswantk917.tring.ASSIST_STATE"
    private const val TRING_PLAY = "io.github.jaswantk917.chitthighanti"
    private const val TRING_DEBUG = "io.github.jaswantk917.chitthighanti.debug"
    private const val ALERT_CHANNEL = "hold_for_me"
    private const val ALERT_ID = 4201
    private const val MAX_HOLD_MS = 45 * 60_000L
    private const val NANO_DEBOUNCE_MS = 1_600L
    private const val NANO_TIMEOUT_MS = 1_800L
    private const val UNCERTAIN_ALERT_MS = 2_400L
    private const val MAX_PATH_DEPTH = 8
    private const val RAPID_DIGIT_MS = 900L
}
