package io.github.jaswantk917.tring.recorder

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.Binder
import android.os.Build
import android.os.Handler
import android.os.IInterface
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.os.SystemClock
import android.speech.SpeechRecognizer
import android.telecom.Call
import android.telecom.VideoProfile
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.lsposed.hiddenapibypass.HiddenApiBypass
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlin.math.abs

/**
 * One handled call in `AUDIO_PROCESSING`: automatic call screening, automatic or manual voicemail,
 * and interactive Tap & Talk (live read-only transcript + spoken replies into the call line).
 * Every failure leaves the call ringing safely.
 */
object Screening {
    enum class Stage { Greeting, Listening, Deciding, Ringing, Message, Meeting, Connected, Ended }

    data class Live(
        val who: String,
        val stage: Stage,
        val words: String = "",
        val reason: String? = null,
        val saved: Boolean = false,
        val entries: List<MeetingTranscript.Entry> = emptyList(),
        val callContext: MeetingReplies.CallContext = MeetingReplies.CallContext.General,
        val voiceLang: MeetingSpeaker.VoiceLang = MeetingSpeaker.VoiceLang.Auto,
        val canReply: Boolean = false,
        val meetingSession: Boolean = false,
        /** True when 1 reply is speaking/preparing and 1 more is already queued up next. */
        val replyQueueFull: Boolean = false,
        /** Unsent composer draft preserved across activity recreation while this call is active. */
        val draft: String = "",
        /** True while "Say goodbye & end" is speaking the farewell before disconnecting. */
        val ending: Boolean = false,
    )

    private data class QueuedReply(
        val entryId: Long,
        val text: String,
        val quickReplyId: String?,
        val lang: MeetingSpeaker.VoiceLang,
        val useGoodbyeFile: Boolean = false,
        val disconnectAfter: Boolean = false,
    )

    private class Active(
        val service: ScreenService,
        val call: Call,
        val who: String,
        val number: String,
        val saved: Boolean,
        val voicemail: Boolean = false,
        @Volatile var meeting: Boolean = false,
        val callContext: MeetingReplies.CallContext = MeetingReplies.CallContext.General,
        initialVoiceLang: MeetingSpeaker.VoiceLang = MeetingSpeaker.VoiceLang.Auto,
    ) {
        val startedAt = SystemClock.elapsedRealtime()
        val startedWallMs = System.currentTimeMillis()
        val transcript = MeetingTranscript()
        val replyGate = ReplyGate<QueuedReply>()
        var hearing: Hearing? = null
        var speaker: MeetingSpeaker? = null
        var job: Job? = null
        var prewarmJob: Job? = null
        var replyWorker: Job? = null
        var goodbyeWatchdog: Job? = null
        var wake: PowerManager.WakeLock? = null
        val heard = ByteArrayOutputStream()
        @Volatile var lastWordAt = 0L
        @Volatile var voiceLang = initialVoiceLang
        @Volatile var draft: String = ""
        @Volatile var endingGoodbye = false
        var pickedUp = false
    }

    /** what a screened caller said before you picked up, kept for the call's recording; [at]: when you did, wall clock */
    private class Lead(val pcm: ByteArray, val at: Long)

    private val _live = MutableStateFlow<Live?>(null)
    val live: StateFlow<Live?> = _live

    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val summarizer by lazy { Summarizer() }
    // the shell watches this binder: it dies with the app, and the shell then hands the call back
    private val alive = Binder()
    private var active: Active? = null
    @Volatile private var expected: Pair<String, Long>? = null
    // the last call Tring kept quiet, which automatic voicemail leaves alone
    @Volatile private var quiet: Pair<String, Long>? = null
    @Volatile private var lead: Lead? = null
    // calls ringing now, each waiting to be answered for a message if nobody picks up
    private val unanswered = HashMap<Call, Runnable>()

    private val callback = object : Call.Callback() {
        override fun onStateChanged(call: Call, state: Int) {
            val now = active?.takeIf { it.call == call } ?: return
            when (state) {
                AUDIO_PROCESSING -> started(now)
                SIMULATED_RINGING -> {
                    _live.update { it?.copy(stage = Stage.Ringing, canReply = false, replyQueueFull = false) }
                    refreshNotification(now)
                }
                Call.STATE_ACTIVE -> connected(now)
                Call.STATE_DISCONNECTED -> ended(now)
            }
        }
    }

    private val notEntered = Runnable {
        val now = active ?: return@Runnable
        @Suppress("DEPRECATION")
        if (now.call.state == Call.STATE_RINGING) {
            Log.w(TAG, "the call never went silent; leaving it to ring")
            runCatching { Shell.service?.settled() }
            now.call.unregisterCallback(callback)
            active = null
        }
    }

    fun attach(context: Context) {
        Shell.onLost = { main.post { active?.let { if (it.call.isAudioProcessing()) ringBack(it, "Lost the connection, so it's ringing") } } }
        Shell.start(context)
    }

    private fun Call.isAudioProcessing(): Boolean {
        @Suppress("DEPRECATION")
        return state == AUDIO_PROCESSING
    }

    private fun prefs(context: Context) = context.getSharedPreferences("screening", Context.MODE_PRIVATE)

    fun isOn(context: Context) = prefs(context).getBoolean(ON, false)

    fun setOn(context: Context, on: Boolean) = prefs(context).edit().putBoolean(ON, on).apply()

    fun voicemailOn(context: Context) = prefs(context).getBoolean(VOICEMAIL, true)

    fun setVoicemail(context: Context, on: Boolean) = prefs(context).edit().putBoolean(VOICEMAIL, on).apply()

    /** User's preferred Tap & Talk speech synthesis language, persisted across calls. */
    fun voiceLang(context: Context): MeetingSpeaker.VoiceLang =
        MeetingSpeaker.VoiceLang.parse(prefs(context).getString(VOICE_LANG, null))

    fun setVoiceLang(context: Context, lang: MeetingSpeaker.VoiceLang) =
        prefs(context).edit().putString(VOICE_LANG, lang.name).apply()

    /** the next call is screened whoever it's from, so it can be tried from a number the phone knows */
    fun tryNext(context: Context) = prefs(context).edit().putLong(TRY_UNTIL, System.currentTimeMillis() + TRY_MS).apply()

    fun cancelTry(context: Context) = prefs(context).edit().remove(TRY_UNTIL).apply()

    fun tryUntil(context: Context) = prefs(context).getLong(TRY_UNTIL, 0).takeIf { it > System.currentTimeMillis() }

    fun supported(context: Context) = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && SpeechRecognizer.isOnDeviceRecognitionAvailable(context)

    fun canRun(context: Context) = supported(context) && Shell.service != null && Shell.audioWorks && Greeting.ready(context) &&
        context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    /** Tring asks before a call rings; [stranger]: not in contacts and never called before */
    fun expect(context: Context, number: String, stranger: Boolean): Boolean {
        val trying = tryUntil(context) != null
        if (!(trying || (stranger && isOn(context))) || !canRun(context) || active != null) return false
        if (trying) cancelTry(context)
        Processor.get(context).yieldToCall()
        expected = last10(number) to SystemClock.elapsedRealtime()
        return true
    }

    /**
     * Explicit user action from Ghanti's incoming call screen: immediately take the currently
     * ringing call for Voicemail (`meeting = false`) or interactive Meeting mode (`meeting = true`).
     */
    fun takeNow(
        context: Context,
        number: String,
        meeting: Boolean,
        callContext: MeetingReplies.CallContext = MeetingReplies.CallContext.General,
    ): Boolean {
        if (!canRun(context)) return false
        if (Looper.myLooper() == Looper.getMainLooper()) {
            return takeNowOnMain(number, meeting, callContext)
        }
        val result = AtomicBoolean(false)
        val latch = CountDownLatch(1)
        main.post {
            try {
                result.set(takeNowOnMain(number, meeting, callContext))
            } finally {
                latch.countDown()
            }
        }
        return runCatching { latch.await(1_500, TimeUnit.MILLISECONDS) }.getOrDefault(false) && result.get()
    }

    @Suppress("DEPRECATION")
    private fun takeNowOnMain(
        number: String,
        meeting: Boolean,
        callContext: MeetingReplies.CallContext,
    ): Boolean {
        val service = ScreenService.current ?: return false
        if (active != null || service.calls.size != 1 || !canRun(service)) return false
        val targetLast10 = last10(number)
        val ringing = service.calls.filter {
            it.state == Call.STATE_RINGING && it.details.callDirection == Call.Details.DIRECTION_INCOMING
        }
        val call = if (targetLast10.isNotEmpty()) {
            ringing.firstOrNull { last10(it.details.handle?.schemeSpecificPart.orEmpty()) == targetLast10 }
        } else {
            ringing.singleOrNull()
        } ?: return false

        unanswered.remove(call)?.let(main::removeCallbacks)
        Processor.get(service).yieldToCall()
        val from = call.details.handle?.schemeSpecificPart.orEmpty()
        val contact = call.details.contactDisplayName?.takeIf { it.isNotBlank() }
        val session = Active(
            service = service,
            call = call,
            who = Callers.live(service, from, contact),
            number = from,
            saved = contact != null,
            voicemail = !meeting,
            meeting = meeting,
            callContext = callContext,
            initialVoiceLang = voiceLang(service),
        )
        active = session
        call.registerCallback(callback)
        if (!enter(call)) {
            call.unregisterCallback(callback)
            active = null
            return false
        }
        main.postDelayed(notEntered, ENTER_MS)
        return true
    }

    /** Tring, before a call rings: this one won't make a sound */
    fun keptQuiet(number: String) {
        quiet = last10(number) to SystemClock.elapsedRealtime()
    }

    /** for a recording started as a screened call connected: what the caller said first, else null */
    fun takeLead(recordingStartedAt: Long): ShortArray? {
        val mine = lead?.takeIf { abs(it.at - recordingStartedAt) <= LEAD_MATCH_MS } ?: return null
        lead = null
        return ShortArray(mine.pcm.size / 2).also { ByteBuffer.wrap(mine.pcm).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(it) }
    }

    fun added(service: ScreenService, call: Call) {
        val from = call.details.handle?.schemeSpecificPart.orEmpty()
        val offered = expected?.takeIf { (num, at) -> last10(from) == num && SystemClock.elapsedRealtime() - at <= EXPECT_MS }
        @Suppress("DEPRECATION")
        val fallbackTry = offered == null &&
            call.state == Call.STATE_RINGING &&
            call.details.callDirection == Call.Details.DIRECTION_INCOMING &&
            tryUntil(service) != null &&
            canRun(service) &&
            active == null
        if (offered == null && !fallbackTry) return waitForAnswer(service, call)
        if (offered != null) {
            expected = null
        } else {
            cancelTry(service)
            Processor.get(service).yieldToCall()
        }
        @Suppress("DEPRECATION")
        if (call.state != Call.STATE_RINGING || active != null) return
        val contact = call.details.contactDisplayName?.takeIf { it.isNotBlank() }
        val screening = Active(
            service = service,
            call = call,
            who = Callers.live(service, from, contact),
            number = from,
            saved = contact != null,
            initialVoiceLang = voiceLang(service),
        )
        active = screening
        call.registerCallback(callback)
        if (!enter(call)) {
            call.unregisterCallback(callback)
            active = null
            return
        }
        main.postDelayed(notEntered, ENTER_MS)
    }

    fun removed(call: Call) {
        unanswered.remove(call)?.let(main::removeCallbacks)
        active?.takeIf { it.call == call }?.let(::ended)
    }

    @Suppress("DEPRECATION")
    private fun waitForAnswer(service: ScreenService, call: Call) {
        if (call.state != Call.STATE_RINGING || call.details.callDirection != Call.Details.DIRECTION_INCOMING) return
        if (!Messages.mayAnswer(last10(call.details.handle?.schemeSpecificPart.orEmpty()), quiet, SystemClock.elapsedRealtime())) return
        val check = Runnable {
            unanswered.remove(call)
            answerForMessage(service, call)
        }
        unanswered[call] = check
        main.postDelayed(check, UNANSWERED_MS)
    }

    /** still ringing, nobody picked up: answer quietly and take a message, or leave it to ring out */
    private fun answerForMessage(service: ScreenService, call: Call) {
        @Suppress("DEPRECATION")
        if (call.state != Call.STATE_RINGING || active != null || service.calls.size > 1) return
        if (!voicemailOn(service) || !canRun(service)) return
        Processor.get(service).yieldToCall()
        val from = call.details.handle?.schemeSpecificPart.orEmpty()
        val contact = call.details.contactDisplayName?.takeIf { it.isNotBlank() }
        val message = Active(
            service = service,
            call = call,
            who = Callers.live(service, from, contact),
            number = from,
            saved = contact != null,
            voicemail = true,
            initialVoiceLang = voiceLang(service),
        )
        active = message
        call.registerCallback(callback)
        if (!enter(call)) {
            call.unregisterCallback(callback)
            active = null
            return
        }
        main.postDelayed(notEntered, ENTER_MS)
    }

    private fun enter(call: Call): Boolean = try {
        HiddenApiBypass.addHiddenApiExemptions("Landroid/telecom/", "Lcom/android/internal/telecom/")
        val adapter = Call::class.java.getDeclaredField("mInCallAdapter").apply { isAccessible = true }.get(call)!!
        val telecom = adapter.javaClass.getDeclaredField("mAdapter").apply { isAccessible = true }.get(adapter) as IInterface
        val id = Call::class.java.getDeclaredMethod("internalGetCallId").apply { isAccessible = true }.invoke(call) as String
        Shell.service?.enter(telecom.asBinder(), id, alive) == true
    } catch (e: Exception) {
        Log.w(TAG, "couldn't take the call", e)
        false
    }

    fun isActive(): Boolean {
        val stage = _live.value?.stage ?: return false
        return stage != Stage.Ended && stage != Stage.Connected
    }

    /** Brings the live Tap & Talk / screening screen back to the foreground after Back or Home. */
    fun reopen(context: Context): Boolean {
        if (!isActive()) return false
        val intent = Intent(context, ScreenActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
        val launcher = ScreenService.current ?: context
        return runCatching {
            launcher.startActivity(intent)
            true
        }.onFailure { Log.w(TAG, "couldn't reopen ScreenActivity", it) }.getOrDefault(false)
    }

    private fun refreshNotification(a: Active) {
        val current = _live.value ?: return
        if (current.stage == Stage.Connected || current.stage == Stage.Ended) {
            ScreenNotification.clear(a.service)
        } else {
            ScreenNotification.show(a.service, current, a.startedWallMs)
        }
    }

    private fun started(a: Active) {
        main.removeCallbacks(notEntered)
        val wakeMs = if (a.meeting) MEETING_WAKE_MS else WAKE_MS
        a.wake = a.service.getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "tring:screening").apply {
            setReferenceCounted(false)
            acquire(wakeMs)
        }
        if (a.meeting) {
            runCatching { Shell.service?.renewGuard(MEETING_GUARD_MS) }
            ensureMeetingSpeaker(a)
        }
        _live.value = when {
            a.meeting -> Live(
                who = a.who,
                stage = Stage.Meeting,
                reason = "Reading silently — tap or type a reply",
                callContext = a.callContext,
                voiceLang = a.voiceLang,
                canReply = true,
                meetingSession = true,
                draft = a.draft,
            )
            a.voicemail -> Live(
                who = a.who,
                stage = Stage.Message,
                reason = UNANSWERED,
                callContext = a.callContext,
                voiceLang = a.voiceLang,
                canReply = true,
                draft = a.draft,
            )
            else -> Live(
                who = a.who,
                stage = Stage.Greeting,
                callContext = a.callContext,
                voiceLang = a.voiceLang,
                canReply = true,
                draft = a.draft,
            )
        }
        refreshNotification(a)
        reopen(a.service)
        val hearing = Hearing(a.service, keepAlive = a.meeting) { words ->
            a.lastWordAt = SystemClock.elapsedRealtime()
            val elapsed = (a.lastWordAt - a.startedAt).toInt().coerceAtLeast(0)
            val entries = a.transcript.onCallerWords(words, elapsed)
            _live.update { it?.copy(words = words, entries = entries) }
            if (a.meeting) runCatching { Shell.service?.renewGuard(MEETING_GUARD_MS) }
        }
        a.hearing = hearing
        val opener = if (a.meeting) Greeting.meeting(a.service) else Greeting.hello(a.service)
        val pipe = runCatching { Shell.service?.listen(ParcelFileDescriptor.open(opener, ParcelFileDescriptor.MODE_READ_ONLY)) }.getOrNull()
        if (pipe == null) return ringBack(a, "Couldn't hear the call, so it's ringing")
        val maxAudioBytes = if (a.meeting) MEETING_MESSAGE_BYTES else MESSAGE_BYTES
        thread(name = "screen-audio") {
            ParcelFileDescriptor.AutoCloseInputStream(pipe).use { input ->
                val buffer = ByteArray(1_280)
                while (true) {
                    val n = runCatching { input.read(buffer) }.getOrDefault(-1)
                    if (n <= 0) break
                    hearing.feed(buffer, n)
                    synchronized(a.heard) {
                        val cap = if (a.meeting) MEETING_MESSAGE_BYTES else maxAudioBytes
                        if (a.heard.size() < cap) a.heard.write(buffer, 0, n)
                    }
                }
            }
            // the line closed while the call is still held: the caller can't be heard or spoken to
            main.post { if (active === a && !a.pickedUp && a.call.isAudioProcessing()) ringBack(a, "Couldn't reach the call, so it's ringing") }
        }
        val greetingMs = opener.length() / BYTES_PER_MS
        a.job = scope.launch {
            when {
                a.meeting -> runMeeting(a, greetingMs)
                a.voicemail -> leaveMessage(a, greetingMs)
                else -> listenThenDecide(a, greetingMs)
            }
        }
    }

    private suspend fun runMeeting(a: Active, openerMs: Long) {
        delay(openerMs + LINE_SETTLE_MS)
        if (active !== a) return
        a.hearing?.start()
        _live.update { it?.copy(stage = Stage.Meeting, reason = null, canReply = true, meetingSession = true) }
        refreshNotification(a)
    }

    private suspend fun listenThenDecide(a: Active, greetingMs: Long) {
        delay(greetingMs + LINE_SETTLE_MS)
        if (active !== a || a.meeting) return
        _live.update { it?.copy(stage = Stage.Listening, canReply = true) }
        refreshNotification(a)
        a.hearing?.start()
        val began = SystemClock.elapsedRealtime()
        a.lastWordAt = began
        while (active === a && !a.meeting) {
            delay(POLL_MS)
            val now = SystemClock.elapsedRealtime()
            val saidSomething = !_live.value?.words.isNullOrBlank()
            if (now - began >= LISTEN_MS || (saidSomething && now - a.lastWordAt >= PAUSE_MS) || (!saidSomething && now - began >= NO_WORDS_MS)) break
        }
        if (active !== a || a.meeting) return
        _live.update { it?.copy(stage = Stage.Deciding) }
        refreshNotification(a)
        val verdict = Importance.decide(_live.value?.words.orEmpty(), situation(a.service), summarizer)
        if (active !== a || a.pickedUp || a.meeting) return
        if (verdict.ring) ringBack(a, verdict.reason) else takeMessage(a, verdict.reason)
    }

    /** voicemail: the same greeting, then straight to their message */
    private suspend fun leaveMessage(a: Active, greetingMs: Long) {
        delay(greetingMs + LINE_SETTLE_MS)
        if (active !== a || a.meeting) return
        a.hearing?.start()
        takeMessage(a, UNANSWERED, voicemail = true)
    }

    private suspend fun takeMessage(a: Active, reason: String, voicemail: Boolean = false) {
        _live.update { it?.copy(stage = Stage.Message, reason = reason, canReply = true) }
        refreshNotification(a)
        val began = SystemClock.elapsedRealtime()
        a.lastWordAt = began
        while (active === a && !a.meeting) {
            delay(POLL_MS)
            val now = SystemClock.elapsedRealtime()
            if (Messages.over(now - began, now - a.lastWordAt, !_live.value?.words.isNullOrBlank(), voicemail)) break
        }
        if (active !== a || a.meeting) return
        val thanks = Greeting.thanks(a.service)
        runCatching { Shell.service?.speak(ParcelFileDescriptor.open(thanks, ParcelFileDescriptor.MODE_READ_ONLY)) }
        delay(thanks.length() / BYTES_PER_MS + LINE_SETTLE_MS)
        if (active === a && !a.meeting) a.call.disconnect()
    }

    /**
     * Speaks a typed or 1-tap reply directly into the active call line. Works in Tap & Talk,
     * and also lets you interject during live Call Screening or Voicemail (promoting the call
     * cleanly into interactive Tap & Talk so voicemail won't auto-hangup).
     * Allows at most 1 reply currently speaking plus 1 pending reply queued up next.
     * Returns true if accepted, or false if the pending slot is already occupied or the call ended.
     */
    fun reply(text: String, quickReplyId: String? = null): Boolean {
        val clean = text.trim()
        if (clean.isEmpty()) return false
        val a = active ?: return false
        if (a.pickedUp || a.endingGoodbye || !a.call.isAudioProcessing()) return false

        val elapsed = (SystemClock.elapsedRealtime() - a.startedAt).toInt().coerceAtLeast(0)
        val recordedNow = quickReplyId != null && MeetingReplies.isRecorded(a.service, quickReplyId)

        var addedEntries: List<MeetingTranscript.Entry>? = null
        val (gateResult, submitted) = a.replyGate.submit { queued ->
            val initialState = if (queued) MeetingTranscript.ReplyState.Queued else MeetingTranscript.ReplyState.Preparing
            val (entryId, entries) = a.transcript.addReply(
                text = clean,
                elapsedMs = elapsed,
                recordedVoice = recordedNow,
                initialState = initialState,
            )
            addedEntries = entries
            QueuedReply(entryId = entryId, text = clean, quickReplyId = quickReplyId, lang = a.voiceLang)
        }
        if (gateResult == ReplyGate.Result.Full || submitted == null) return false

        if (quickReplyId == null) a.draft = ""
        val promoted = !a.meeting
        if (promoted) promoteToMeeting(a)
        runCatching { Shell.service?.renewGuard(MEETING_GUARD_MS) }
        ensureMeetingSpeaker(a)

        val entries = addedEntries ?: a.transcript.snapshot()
        _live.update {
            it?.copy(
                stage = Stage.Meeting,
                entries = entries,
                reason = null,
                canReply = true,
                meetingSession = true,
                replyQueueFull = a.replyGate.isFull,
                draft = a.draft,
            )
        }
        if (promoted) refreshNotification(a)
        if (gateResult == ReplyGate.Result.StartNow) {
            startReplyWorker(a, submitted)
        }
        return true
    }

    /** Preserves the unsent composer text for the active call across config changes and activity recreation. */
    fun updateDraft(text: String) {
        val a = active ?: return
        if (a.draft == text) return
        a.draft = text
        _live.update { it?.copy(draft = text) }
    }

    /**
     * Speaks [Greeting.thanks] (using the user's recorded goodbye if available, else TTS) through
     * the reply pipeline and cleanly disconnects the call once finished, guarded by a timeout
     * fallback so the call never hangs.
     */
    fun sayGoodbyeAndEnd(): Boolean {
        val a = active ?: return false
        if (a.pickedUp || a.endingGoodbye || !a.call.isAudioProcessing()) return false
        a.endingGoodbye = true
        a.draft = ""

        val goodbyeText = Greeting.thanksText(a.service)
        val recordedNow = Greeting.isRecorded(a.service, Greeting.Kind.Thanks)
        val elapsed = (SystemClock.elapsedRealtime() - a.startedAt).toInt().coerceAtLeast(0)

        var addedEntries: List<MeetingTranscript.Entry>? = null
        val submission = a.replyGate.submitTerminal { queued ->
            val initialState = if (queued) MeetingTranscript.ReplyState.Queued else MeetingTranscript.ReplyState.Preparing
            val (entryId, entries) = a.transcript.addReply(
                text = goodbyeText,
                elapsedMs = elapsed,
                recordedVoice = recordedNow,
                initialState = initialState,
            )
            addedEntries = entries
            QueuedReply(
                entryId = entryId,
                text = goodbyeText,
                quickReplyId = null,
                lang = a.voiceLang,
                useGoodbyeFile = true,
                disconnectAfter = true,
            )
        }
        val entries = submission.replacedPending?.let { displaced ->
            a.transcript.removeEntry(displaced.entryId)
        } ?: addedEntries ?: a.transcript.snapshot()

        val promoted = !a.meeting
        if (promoted) promoteToMeeting(a)
        runCatching { Shell.service?.renewGuard(MEETING_GUARD_MS) }
        ensureMeetingSpeaker(a)

        _live.update {
            it?.copy(
                stage = Stage.Meeting,
                entries = entries,
                reason = "Saying goodbye…",
                canReply = false,
                meetingSession = true,
                replyQueueFull = true,
                draft = "",
                ending = true,
            )
        }
        if (promoted) refreshNotification(a)

        a.goodbyeWatchdog?.cancel()
        a.goodbyeWatchdog = scope.launch {
            delay(GOODBYE_TIMEOUT_MS)
            if (active === a && !a.pickedUp && a.call.isAudioProcessing()) {
                Log.w(TAG, "goodbye timed out; disconnecting")
                settle()
                a.call.disconnect()
            }
        }

        if (submission.result == ReplyGate.Result.StartNow) {
            startReplyWorker(a, submission.item)
        }
        return true
    }

    fun cycleVoiceLang() {
        val a = active ?: return
        if (a.endingGoodbye) return
        val next = a.voiceLang.next()
        a.voiceLang = next
        setVoiceLang(a.service, next)
        _live.update { it?.copy(voiceLang = next) }
        val speaker = a.speaker
        if (speaker != null) {
            a.prewarmJob?.cancel()
            a.prewarmJob = scope.launch(Dispatchers.IO) { speaker.prewarm(a.callContext, next) }
        }
    }

    private fun promoteToMeeting(a: Active) {
        a.meeting = true
        a.job?.cancel()
        a.job = null
        a.hearing?.let { hearing ->
            hearing.keepAlive = true
            hearing.start()
        }
        a.wake?.let { wake ->
            if (wake.isHeld) wake.release()
            wake.acquire(MEETING_WAKE_MS)
        }
        runCatching { Shell.service?.renewGuard(MEETING_GUARD_MS) }
    }

    private fun ensureMeetingSpeaker(a: Active) {
        if (a.speaker == null) {
            val speaker = MeetingSpeaker(a.service)
            a.speaker = speaker
            val lang = a.voiceLang
            a.prewarmJob = scope.launch(Dispatchers.IO) { speaker.prewarm(a.callContext, lang) }
        }
    }

    private suspend fun prepareGoodbyeClip(a: Active, task: QueuedReply): MeetingSpeaker.SpeechClip? {
        val thanksFile = Greeting.thanks(a.service)
        val recorded = Greeting.isRecorded(a.service, Greeting.Kind.Thanks)
        val bytes = withContext(Dispatchers.IO) {
            if (thanksFile.length() > 0L) runCatching { thanksFile.readBytes() }.getOrNull() else null
        }
        if (bytes != null && bytes.isNotEmpty()) {
            return MeetingSpeaker.SpeechClip(pcm = bytes, recordedVoice = recorded)
        }
        return a.speaker?.prepare(task.text, quickReplyId = null, lang = task.lang)
    }

    private fun startReplyWorker(a: Active, first: QueuedReply) {
        a.replyWorker?.cancel()
        a.replyWorker = scope.launch {
            var current: QueuedReply? = first
            try {
                while (current != null && active === a && !a.pickedUp && a.call.isAudioProcessing()) {
                    val task = current
                    val preparing = a.transcript.updateReply(task.entryId, MeetingTranscript.ReplyState.Preparing)
                    _live.update { it?.copy(entries = preparing, replyQueueFull = a.endingGoodbye || a.replyGate.isFull) }

                    val clip = if (task.useGoodbyeFile) {
                        prepareGoodbyeClip(a, task)
                    } else {
                        a.speaker?.prepare(task.text, task.quickReplyId, task.lang)
                    }
                    if (active !== a || a.pickedUp || !a.call.isAudioProcessing()) break
                    if (clip == null || clip.pcm.isEmpty()) {
                        val failed = a.transcript.updateReply(task.entryId, MeetingTranscript.ReplyState.Failed)
                        val next = a.replyGate.completeActive()
                        _live.update { it?.copy(entries = failed, replyQueueFull = a.endingGoodbye || a.replyGate.isFull) }
                        if (task.disconnectAfter) {
                            a.goodbyeWatchdog?.cancel()
                            settle()
                            a.call.disconnect()
                            current = null
                            break
                        }
                        current = next
                        continue
                    }

                    val speaking = a.transcript.updateReply(
                        task.entryId,
                        MeetingTranscript.ReplyState.Speaking,
                        recordedVoice = clip.recordedVoice,
                    )
                    _live.update { it?.copy(entries = speaking, replyQueueFull = a.endingGoodbye || a.replyGate.isFull) }

                    val sent = sendPcmToCall(a.service, task.entryId, clip.pcm)
                    if (active !== a || a.pickedUp || !a.call.isAudioProcessing()) break
                    if (!sent) {
                        val failed = a.transcript.updateReply(task.entryId, MeetingTranscript.ReplyState.Failed)
                        val next = a.replyGate.completeActive()
                        _live.update { it?.copy(entries = failed, replyQueueFull = a.endingGoodbye || a.replyGate.isFull) }
                        if (task.disconnectAfter) {
                            a.goodbyeWatchdog?.cancel()
                            settle()
                            a.call.disconnect()
                            current = null
                            break
                        }
                        current = next
                        continue
                    }

                    val playMs = (clip.pcm.size / BYTES_PER_MS).coerceAtLeast(200L)
                    delay(playMs + if (task.disconnectAfter) LINE_SETTLE_MS else 0L)
                    if (active !== a || a.pickedUp || !a.call.isAudioProcessing()) break
                    val spoken = a.transcript.updateReply(task.entryId, MeetingTranscript.ReplyState.Spoken)
                    val next = a.replyGate.completeActive()
                    _live.update { it?.copy(entries = spoken, replyQueueFull = a.endingGoodbye || a.replyGate.isFull) }
                    if (task.disconnectAfter) {
                        a.goodbyeWatchdog?.cancel()
                        settle()
                        a.call.disconnect()
                        current = null
                        break
                    }
                    current = next
                }
            } finally {
                if (current != null) a.replyGate.clear()
                if (active === a) _live.update { it?.copy(replyQueueFull = a.endingGoodbye || a.replyGate.isFull) }
            }
        }
    }

    private suspend fun sendPcmToCall(context: Context, id: Long, pcm: ByteArray): Boolean = withContext(Dispatchers.IO) {
        val file = File(context.cacheDir, "reply-$id.pcm")
        try {
            file.writeBytes(pcm)
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                val shell = Shell.service ?: return@withContext false
                shell.speak(pfd)
                true
            }
        } catch (e: Exception) {
            Log.w(TAG, "couldn't speak reply into call", e)
            false
        } finally {
            file.delete()
        }
    }

    private fun ringBack(a: Active, reason: String) {
        a.job?.cancel()
        settle()
        _live.update { it?.copy(stage = Stage.Ringing, reason = reason, canReply = false, replyQueueFull = false) }
        refreshNotification(a)
        leaveAudioProcessing(a.call, ring = true)
    }

    fun pickUp() {
        val a = active ?: return
        a.pickedUp = true
        a.endingGoodbye = false
        a.draft = ""
        a.job?.cancel()
        a.goodbyeWatchdog?.cancel()
        a.replyWorker?.cancel()
        a.replyGate.clear()
        settle()
        ScreenNotification.clear(a.service)
        if (a.call.isAudioProcessing()) leaveAudioProcessing(a.call, ring = false) else a.call.answer(VideoProfile.STATE_AUDIO_ONLY)
    }

    fun hangUp() {
        val a = active ?: return
        a.endingGoodbye = false
        a.draft = ""
        a.job?.cancel()
        a.goodbyeWatchdog?.cancel()
        a.replyWorker?.cancel()
        a.replyGate.clear()
        settle()
        ScreenNotification.clear(a.service)
        a.call.disconnect()
    }

    private fun settle() {
        runCatching { Shell.service?.settled() }
    }

    private fun leaveAudioProcessing(call: Call, ring: Boolean) {
        try {
            Call::class.java.getMethod("exitBackgroundAudioProcessing", Boolean::class.javaPrimitiveType).invoke(call, ring)
        } catch (e: Exception) {
            Log.w(TAG, "couldn't hand the call back", e)
            call.disconnect()
        }
    }

    private fun connected(a: Active) {
        a.pickedUp = true
        a.endingGoodbye = false
        a.draft = ""
        a.job?.cancel()
        a.goodbyeWatchdog?.cancel()
        a.replyWorker?.cancel()
        a.replyGate.clear()
        settle()
        ScreenNotification.clear(a.service)
        val spoke = a.hearing?.spoke == true || !_live.value?.words.isNullOrBlank()
        stopListening(a)
        if (spoke) lead = Lead(synchronized(a.heard) { a.heard.toByteArray() }, System.currentTimeMillis())
        _live.update { it?.copy(stage = Stage.Connected, canReply = false, replyQueueFull = false, draft = "", ending = false) }
    }

    private fun stopListening(a: Active) {
        runCatching { Shell.service?.stopAudio() }
        a.prewarmJob?.cancel()
        a.prewarmJob = null
        a.goodbyeWatchdog?.cancel()
        a.goodbyeWatchdog = null
        a.replyWorker?.cancel()
        a.replyWorker = null
        a.replyGate.clear()
        a.speaker?.close()
        a.speaker = null
        a.hearing?.stop()
        a.hearing = null
        a.wake?.takeIf { it.isHeld }?.release()
    }

    private fun ended(a: Active) {
        if (active !== a) return
        active = null
        a.draft = ""
        main.removeCallbacks(notEntered)
        a.job?.cancel()
        settle()
        ScreenNotification.clear(a.service)
        val spoke = a.hearing?.spoke == true
        stopListening(a)
        a.call.unregisterCallback(callback)
        val words = _live.value?.words.orEmpty()
        val savedLines = a.transcript.toSavedLines()
        val keep = if (a.meeting) {
            !a.pickedUp && (savedLines.isNotEmpty() || words.isNotBlank() || spoke)
        } else {
            Messages.keep(a.pickedUp, words, a.voicemail, spoke)
        }
        if (a.pickedUp) {
            _live.value = null
            // the recording takes it as the call ends; a call nobody recorded doesn't keep it
            val mine = lead
            main.postDelayed({ if (lead === mine) lead = null }, LEAD_KEEP_MS)
            return
        }
        _live.update { it?.copy(stage = Stage.Ended, saved = keep, canReply = false, replyQueueFull = false, draft = "", ending = false) }
        if (keep) {
            val sound = synchronized(a.heard) { a.heard.toByteArray() }
            val context = a.service.applicationContext
            val useStructured = a.meeting || a.transcript.hasUserReplies()
            thread(name = "screen-message") {
                runCatching {
                    Voicemail.save(
                        context = context,
                        who = if (a.saved) a.who else a.number.ifBlank { "Private number" },
                        number = a.number,
                        saved = a.saved,
                        pcm = sound,
                        words = words,
                        lines = savedLines.takeIf { useStructured },
                        meeting = a.meeting,
                    )
                }.onFailure { Log.w(TAG, "couldn't save the message", it) }
            }
        }
        main.postDelayed({ if (active == null) _live.value = null }, ENDED_SHOWN_MS)
    }

    /** what a person would weigh besides the words: the hour, and whether they asked for quiet */
    private fun situation(context: Context): String {
        val time = SimpleDateFormat("EEEE, h:mm a", Locale.ENGLISH).format(Date())
        val quiet = context.getSystemService(NotificationManager::class.java).currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALL
        val silent = context.getSystemService(AudioManager::class.java).ringerMode != AudioManager.RINGER_MODE_NORMAL
        return "It is $time." + (if (quiet) " Do Not Disturb is on." else "") + (if (silent) " The phone is on silent." else "")
    }

    fun last10(number: String) = number.filter { it.isDigit() }.takeLast(10)

    private const val TAG = "Screening"
    private const val ON = "on"
    private const val VOICEMAIL = "voicemail"
    private const val VOICE_LANG = "voice_lang"
    private const val UNANSWERED = "You didn't pick up"
    // the network gives up on an unanswered call at 30 seconds in India (TRAI); this leaves room to answer first
    private const val UNANSWERED_MS = 27_000L
    private const val TRY_UNTIL = "try_until"
    private const val TRY_MS = 5 * 60_000L
    private const val AUDIO_PROCESSING = 12
    private const val SIMULATED_RINGING = 13
    private const val EXPECT_MS = 8_000L
    // a recording started this near the moment you picked up is that call's
    private const val LEAD_MATCH_MS = 15_000L
    private const val LEAD_KEEP_MS = 30_000L
    private const val ENTER_MS = 2_500L
    private const val WAKE_MS = 2 * 60_000L
    private const val MEETING_WAKE_MS = 15 * 60_000L
    private const val MEETING_GUARD_MS = 10 * 60_000L
    private const val BYTES_PER_MS = Pcm.RATE * 2 / 1_000L
    private const val LINE_SETTLE_MS = 350L
    private const val GOODBYE_TIMEOUT_MS = 12_000L
    private const val POLL_MS = 120L
    private const val LISTEN_MS = 12_000L
    // a caller stopping to think mid-sentence is not done; this only shortens LISTEN_MS for one who is
    private const val PAUSE_MS = 3_000L
    private const val NO_WORDS_MS = 7_000L
    private const val MESSAGE_BYTES = 60 * Pcm.RATE * 2
    private const val MEETING_MESSAGE_BYTES = 5 * 60 * Pcm.RATE * 2
    private const val ENDED_SHOWN_MS = 2_600L
}
