package io.github.jaswantk917.tring.recorder

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Log
import androidx.annotation.RequiresApi
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * Process-wide call recording engine hosted by [RecordService] (or [RecordReceiver]'s `goAsync`
 * fallback when foreground-service start is blocked).
 *
 * Owns Shizuku [LineCapture] recording, strict deduplication across broadcasts, audio-mode
 * tracking, MediaStore publishing, notifications, and startup recovery.
 */
object RecordingEngine {
    enum class Phase { Idle, Starting, Recording }

    data class Request(
        val who: String,
        val number: String,
        val saved: Boolean,
        val outgoing: Boolean? = null,
        val screened: Boolean = false,
    )

    internal interface Host {
        fun onRecordingSaving(who: String)
        fun onRecordingIdle()
    }

    internal sealed interface BeginResult {
        /** Caller owns startup for [sessionId]; must finish with [SessionGuard.completeStart] or [SessionGuard.abortStart]. */
        data class Proceed(val sessionId: Long) : BeginResult
        /** Another start is already in flight; do not open a second capture. */
        data object AlreadyStarting : BeginResult
        /** A recording is already active; reply [STATE_RECORDING] idempotently. */
        data object AlreadyRecording : BeginResult
    }

    /**
     * Thread-safe state machine guaranteeing at most one active recording across duplicate
     * [RecordReceiver] broadcasts, clean cancellation if [stop] arrives mid-start, and mixdown
     * tracking so [RecordService] stays alive until background mixdown completes.
     */
    internal class SessionGuard<T : Any> {
        data class StopResult<T>(
            val take: T?,
            val cancelledStarting: Boolean,
            val becameIdle: Boolean,
        )

        private val lock = Any()
        private var phase: Phase = Phase.Idle
        private var currentSessionId: Long = 0L
        private var activeTake: T? = null
        private var activeMixdowns: Int = 0
        private var commandSeq: Long = 0L
        private var lastStopSeq: Long = 0L

        fun nextCommandSeq(): Long = synchronized(lock) { ++commandSeq }

        fun isStartSuperseded(seq: Long): Boolean = synchronized(lock) { seq <= lastStopSeq }

        fun currentPhase(): Phase = synchronized(lock) { phase }

        fun isBusy(): Boolean = synchronized(lock) { phase != Phase.Idle || activeMixdowns > 0 }

        fun isStarting(sessionId: Long): Boolean = synchronized(lock) {
            phase == Phase.Starting && currentSessionId == sessionId
        }

        fun tryBegin(): BeginResult = synchronized(lock) {
            when (phase) {
                Phase.Idle -> {
                    phase = Phase.Starting
                    BeginResult.Proceed(++currentSessionId)
                }
                Phase.Starting -> BeginResult.AlreadyStarting
                Phase.Recording -> BeginResult.AlreadyRecording
            }
        }

        fun completeStart(sessionId: Long, take: T): Boolean = synchronized(lock) {
            if (phase != Phase.Starting || currentSessionId != sessionId) return false
            phase = Phase.Recording
            activeTake = take
            true
        }

        fun abortStart(sessionId: Long): Boolean = synchronized(lock) {
            if (phase == Phase.Starting && currentSessionId == sessionId) {
                phase = Phase.Idle
            }
            phase == Phase.Idle && activeMixdowns == 0
        }

        fun stop(recordCommandSeq: Boolean = true): StopResult<T> = synchronized(lock) {
            if (recordCommandSeq) {
                lastStopSeq = ++commandSeq
            }
            when (phase) {
                Phase.Idle -> StopResult(
                    take = null,
                    cancelledStarting = false,
                    becameIdle = activeMixdowns == 0,
                )
                Phase.Starting -> {
                    phase = Phase.Idle
                    currentSessionId++
                    StopResult(
                        take = null,
                        cancelledStarting = true,
                        becameIdle = activeMixdowns == 0,
                    )
                }
                Phase.Recording -> {
                    val take = activeTake
                    activeTake = null
                    phase = Phase.Idle
                    if (take != null) activeMixdowns++
                    StopResult(
                        take = take,
                        cancelledStarting = false,
                        becameIdle = take == null && activeMixdowns == 0,
                    )
                }
            }
        }

        fun finishMixdown(): Boolean = synchronized(lock) {
            activeMixdowns = (activeMixdowns - 1).coerceAtLeast(0)
            phase == Phase.Idle && activeMixdowns == 0
        }
    }

    /**
     * One call's recording: its file in the media library, open for writing, and its active Shizuku
     * capture. Kept per call while mixing down so a long mixdown can outlast the next call's start safely.
     */
    private class Take(
        val uri: Uri,
        val output: ParcelFileDescriptor,
        val capture: LineCapture,
        val shell: IScreenShell,
        val who: String,
        val startedAt: Long,
        val unregisterMode: () -> Unit,
    ) {
        var endedAt = startedAt
    }

    private val guard = SessionGuard<Take>()
    private val recovered = AtomicBoolean(false)
    @Volatile private var host: Host? = null

    internal fun isCallAudioMode(mode: Int): Boolean =
        mode == AudioManager.MODE_IN_CALL || mode == AudioManager.MODE_IN_COMMUNICATION

    fun parseRequest(intent: Intent): Request = Request(
        who = intent.getStringExtra(EXTRA_WHO).orEmpty(),
        number = intent.getStringExtra(EXTRA_NUMBER).orEmpty(),
        saved = intent.getBooleanExtra(EXTRA_SAVED, true),
        // older Tring doesn't say which way the call went
        outgoing = if (intent.hasExtra(EXTRA_OUTGOING)) intent.getBooleanExtra(EXTRA_OUTGOING, false) else null,
        screened = intent.getBooleanExtra(EXTRA_SCREENED, false),
    )

    internal fun nextCommandSeq(): Long = guard.nextCommandSeq()

    internal fun isStartSuperseded(seq: Long): Boolean = guard.isStartSuperseded(seq)

    fun currentPhase(): Phase = guard.currentPhase()

    fun isBusy(): Boolean = guard.isBusy()

    internal fun registerHost(h: Host) {
        host = h
    }

    internal fun unregisterHost(h: Host) {
        if (host === h) host = null
    }

    fun reportRecording(context: Context) {
        report(context.applicationContext, STATE_RECORDING)
    }

    /** Runs once per process: schedules background maintenance and cleans up crashed recordings. */
    fun ensureRecovered(context: Context) {
        if (!recovered.compareAndSet(false, true)) return
        val app = context.applicationContext
        runCatching { Updates.schedule(app) }.onFailure { Log.w(TAG, "couldn't schedule updates", it) }
        runCatching { Cleanup.schedule(app) }.onFailure { Log.w(TAG, "couldn't schedule cleanup", it) }
        val now = System.currentTimeMillis()
        // Margin prevents racing with a recording starting in the exact same second
        val before = now - RECOVERY_MARGIN_MS
        thread(name = "recover") {
            runCatching { Recordings.recoverPending(app, before = before) }.onFailure { Log.w(TAG, "couldn't recover recordings", it) }
            runCatching { Cleanup.runAuto(app, now = now) }.onFailure { Log.w(TAG, "couldn't run auto-cleanup", it) }
            (app.getExternalFilesDir(null) ?: app.cacheDir)
                .listFiles { file -> file.name.startsWith("call-") && file.lastModified() < before }
                ?.forEach { it.delete() }
        }
    }

    /**
     * Starts recording off the main thread so [Shell.awaitService] and capture startup never block UI.
     * Deduplication happens synchronously before spawning the worker thread.
     */
    fun startAsync(context: Context, request: Request) {
        val app = context.applicationContext
        when (val begin = guard.tryBegin()) {
            BeginResult.AlreadyRecording -> {
                report(app, STATE_RECORDING)
                return
            }
            BeginResult.AlreadyStarting -> return
            is BeginResult.Proceed -> {
                thread(name = "record-start") {
                    runStart(app, begin.sessionId, request)
                }
            }
        }
    }

    /**
     * Synchronous entry point for callers already off the main thread (such as [RecordReceiver]'s
     * goAsync fallback when startForegroundService is blocked).
     */
    fun start(context: Context, request: Request) {
        val app = context.applicationContext
        when (val begin = guard.tryBegin()) {
            BeginResult.AlreadyRecording -> {
                report(app, STATE_RECORDING)
                return
            }
            BeginResult.AlreadyStarting -> return
            is BeginResult.Proceed -> runStart(app, begin.sessionId, request)
        }
    }

    fun stop(context: Context) = stopInternal(context.applicationContext)

    private fun runStart(app: Context, sessionId: Long, request: Request) {
        try {
            runStartImpl(app, sessionId, request)
        } catch (e: Exception) {
            Log.w(TAG, "unexpected failure starting recording", e)
            val becameIdle = guard.abortStart(sessionId)
            report(app, STATE_OFF)
            if (becameIdle) notifyIdleIfNeeded()
        }
    }

    private fun runStartImpl(app: Context, sessionId: Long, request: Request) {
        ensureRecovered(app)

        if (!guard.isStarting(sessionId)) {
            notifyIdleIfNeeded()
            return
        }

        val shell = runCatching { Shell.awaitService(app) }
            .onFailure { Log.w(TAG, "couldn't reach Shizuku shell", it) }
            .getOrNull()

        if (!guard.isStarting(sessionId)) {
            notifyIdleIfNeeded()
            return
        }

        if (shell == null) {
            val becameIdle = guard.abortStart(sessionId)
            report(app, STATE_NEEDS_SETUP)
            if (becameIdle) notifyIdleIfNeeded()
            return
        }

        val audio = app.getSystemService(AudioManager::class.java)
        if (audio == null || !awaitCallAudio(audio, sessionId)) {
            val becameIdle = guard.abortStart(sessionId)
            report(app, STATE_OFF)
            if (becameIdle) notifyIdleIfNeeded()
            return
        }

        Processor.get(app).yieldToCall()
        // each call gets its own scratch file, since the last one can still be mixing down
        val own = app.getExternalFilesDir(null)
        val scratch = File(own ?: app.cacheDir, "call-${System.currentTimeMillis()}-$sessionId.pcm")
        val keep = own?.let { File(it, "last-call.pcm") }
        val stats = own?.let { File(it, "calls.log") }

        val line = LineCapture(scratch, keep = keep, stats = stats)
        val started = runCatching { line.start(shell) }
            .onFailure { Log.w(TAG, "Shizuku LineCapture failed to start", it) }
            .getOrDefault(false)
        if (!started) {
            runCatching { scratch.delete() }
            val becameIdle = guard.abortStart(sessionId)
            report(app, STATE_OFF)
            if (becameIdle) notifyIdleIfNeeded()
            return
        }
        Log.i(TAG, "recording via Shizuku (${LineCapture.strategyLabel(line.strategy)})")

        if (!guard.isStarting(sessionId)) {
            abortCapture(line, shell, scratch)
            notifyIdleIfNeeded()
            return
        }

        val stamp = SimpleDateFormat("d MMM, h.mm a", Locale.getDefault()).format(Date())
        val values = ContentValues().apply {
            put(MediaStore.Audio.Media.DISPLAY_NAME, "${request.who.ifBlank { "Call" }} · $stamp.m4a")
            put(MediaStore.Audio.Media.MIME_TYPE, "audio/mp4")
            put(MediaStore.Audio.Media.RELATIVE_PATH, folder())
            put(MediaStore.Audio.Media.IS_PENDING, 1)
        }
        var uri: Uri? = null
        var output: ParcelFileDescriptor? = null
        try {
            uri = app.contentResolver.insert(MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values)
                ?: error("MediaStore insert returned null")
            Callers.remember(app, ContentUris.parseId(uri), request.number, request.saved, request.outgoing, request.screened)
            output = app.contentResolver.openFileDescriptor(uri, "w") ?: error("no file for $uri")
        } catch (e: Exception) {
            Log.w(TAG, "couldn't open recording file", e)
            runCatching { output?.close() }
            uri?.let { runCatching { app.contentResolver.delete(it, null, null) } }
            abortCapture(line, shell, scratch)
            val becameIdle = guard.abortStart(sessionId)
            report(app, STATE_OFF)
            if (becameIdle) notifyIdleIfNeeded()
            return
        }

        val startedAt = System.currentTimeMillis()
        val unregisterMode = registerModeListener(app, audio)
        val take = Take(
            uri = uri,
            output = output,
            capture = line,
            shell = shell,
            who = request.who,
            startedAt = startedAt,
            unregisterMode = unregisterMode,
        )

        if (!guard.completeStart(sessionId, take)) {
            unregisterMode()
            runCatching { output.close() }
            runCatching { app.contentResolver.delete(uri, null, null) }
            abortCapture(line, shell, scratch)
            notifyIdleIfNeeded()
            return
        }

        report(app, STATE_RECORDING)

        // Guard against MODE_NORMAL arriving between awaitCallAudio() and registerModeListener()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && audio.mode == AudioManager.MODE_NORMAL) {
            val hasActiveCall = runCatching { ScreenService.current?.calls?.isNotEmpty() == true }.getOrDefault(false)
            if (!hasActiveCall) {
                stop(app)
            }
        }
    }

    private fun awaitCallAudio(audio: AudioManager, sessionId: Long): Boolean {
        if (isCallAudioMode(audio.mode)) return true
        val hasActiveCall = runCatching { ScreenService.current?.calls?.isNotEmpty() == true }.getOrDefault(false)
        if (!hasActiveCall && audio.mode != AudioManager.MODE_RINGTONE) return false
        val deadline = SystemClock.elapsedRealtime() + CALL_AUDIO_GRACE_MS
        while (SystemClock.elapsedRealtime() < deadline) {
            if (!guard.isStarting(sessionId)) return false
            if (isCallAudioMode(audio.mode)) return true
            try {
                Thread.sleep(CALL_AUDIO_POLL_MS)
            } catch (_: InterruptedException) {
                return false
            }
        }
        return isCallAudioMode(audio.mode)
    }

    private fun abortCapture(capture: LineCapture, shell: IScreenShell, scratch: File) {
        runCatching { capture.cancel(shell) }
        runCatching { scratch.delete() }
    }

    private fun stopInternal(app: Context) {
        val result = guard.stop(recordCommandSeq = true)
        val call = result.take
        if (call == null) {
            if (result.cancelledStarting) {
                report(app, STATE_OFF)
            }
            if (result.becameIdle) notifyIdleIfNeeded()
            return
        }
        call.endedAt = System.currentTimeMillis()
        call.unregisterMode()
        report(app, STATE_OFF)
        host?.onRecordingSaving(call.who)
        notifySaving(app, call, null)
        val lead = Screening.takeLead(call.startedAt)
        // the mixdown reads the whole call back, a minute or more for a long call, so it runs off the main thread
        thread(name = "mixdown") {
            try {
                // a call ended before any sound came through leaves nothing worth keeping
                val kept = call.capture.finish(
                    call.output.fileDescriptor,
                    call.shell,
                    Notes(app).turnsFile(ContentUris.parseId(call.uri)),
                    lead,
                ) { step -> notifySaving(app, call, step) }
                release(app, call, keep = kept)
            } catch (e: Exception) {
                Log.w(TAG, "mixdown failed", e)
                release(app, call, keep = false)
            } finally {
                if (guard.finishMixdown()) notifyIdleIfNeeded()
            }
        }
    }

    private fun release(app: Context, call: Take, keep: Boolean) {
        runCatching { call.output.close() }
        val uri = call.uri
        if (keep) {
            app.contentResolver.update(uri, ContentValues().apply { put(MediaStore.Audio.Media.IS_PENDING, 0) }, null, null)
            RecordingsProvider.changed(app)
            notifySaved(app, uri)
            // the processor's queue lives on the main thread; this runs on the mixdown thread
            Recordings.get(app, ContentUris.parseId(uri))?.let { recording ->
                app.mainExecutor.execute { afterCall(app, uri, recording) }
            }
        } else {
            app.getSystemService(NotificationManager::class.java)?.cancel(uri.hashCode())
            runCatching { app.contentResolver.delete(uri, null, null) }
        }
    }

    private fun canNotify(app: Context): Boolean {
        if (!Auto.notifySaved(app)) return false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            app.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return false
        }
        return true
    }

    /**
     * While a call mixes down, a minute or more after a long one, so its recording isn't simply
     * missing. Silent; "Call recorded" takes its place, and it times out if the app is killed first.
     */
    private fun notifySaving(app: Context, call: Take, step: Capture.Step?) {
        if (!canNotify(app)) return
        val manager = app.getSystemService(NotificationManager::class.java) ?: return
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Saved recordings", NotificationManager.IMPORTANCE_LOW))
        val minutes = ((call.endedAt - call.startedAt) / 60_000).coerceAtLeast(1)
        val steps = Capture.Step.entries.size
        manager.notify(
            call.uri.hashCode(),
            Notification.Builder(app, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setContentTitle(if (call.who.isBlank()) "Saving the call" else "Saving the call with ${call.who}")
                .setContentText("$minutes min · " + (step?.let { "${it.label}…" } ?: "ready in a moment"))
                .setProgress(steps, step?.let { it.ordinal + 1 } ?: 0, step == null)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setTimeoutAfter(SAVING_TIMEOUT_MS)
                .build(),
        )
    }

    private fun notifySaved(app: Context, uri: Uri) {
        if (!canNotify(app)) return
        val manager = app.getSystemService(NotificationManager::class.java) ?: return
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Saved recordings", NotificationManager.IMPORTANCE_LOW))
        manager.notify(
            uri.hashCode(),
            Notification.Builder(app, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setContentTitle("Call recorded")
                .setContentText("Tap to play it and read what was said")
                .setContentIntent(openCall(app, uri))
                .setAutoCancel(true)
                .setOnlyAlertOnce(true)
                .build(),
        )
    }

    private fun afterCall(app: Context, uri: Uri, recording: Recording) {
        // writing calls out by themselves is off: done by hand on the call's page
        if (!Auto.transcribe(app)) return
        val processor = Processor.get(app)
        processor.afterCall(recording) { summary ->
            if (!summary.isNullOrEmpty()) {
                notifySummary(app, uri, recording, summary)
                processor.lately(Recordings.list(app))
            }
        }
    }

    /** the "Call recorded" note becomes what the call was about, in its own channel so these can be turned down on their own */
    private fun notifySummary(app: Context, uri: Uri, recording: Recording, summary: String) {
        if (!canNotify(app)) return
        val manager = app.getSystemService(NotificationManager::class.java) ?: return
        manager.createNotificationChannel(NotificationChannel(SUMMARIES, "Call summaries", NotificationManager.IMPORTANCE_LOW))
        // switched off: the plain "Call recorded" note stays
        if (manager.getNotificationChannel(SUMMARIES)?.importance == NotificationManager.IMPORTANCE_NONE) return
        manager.notify(
            uri.hashCode(),
            Notification.Builder(app, SUMMARIES)
                .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setContentTitle(recording.who)
                .setContentText(summary.lineSequence().first().removePrefix("• "))
                .setStyle(Notification.BigTextStyle().bigText(summary))
                .setContentIntent(openCall(app, uri))
                .setAutoCancel(true)
                .build(),
        )
    }

    private fun openCall(app: Context, uri: Uri) = PendingIntent.getActivity(
        app,
        uri.hashCode(),
        Intent(app, RecordingsActivity::class.java)
            .putExtra(RecordingsActivity.EXTRA_OPEN, ContentUris.parseId(uri))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE,
    )

    private fun report(app: Context, state: String) {
        TRING.forEach { app.sendBroadcast(Intent(ACTION_STATE).setPackage(it).putExtra(EXTRA_STATE, state)) }
    }

    private fun notifyIdleIfNeeded() {
        if (!guard.isBusy()) {
            host?.onRecordingIdle()
        }
    }

    private fun folder() = Recordings.folder()

    private fun registerModeListener(app: Context, audio: AudioManager): () -> Unit =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) Api31ModeWatch.register(app, audio) else ({})

    @RequiresApi(Build.VERSION_CODES.S)
    private object Api31ModeWatch {
        fun register(app: Context, audio: AudioManager): () -> Unit {
            val listener = AudioManager.OnModeChangedListener { mode ->
                if (mode == AudioManager.MODE_NORMAL) stop(app)
            }
            runCatching { audio.addOnModeChangedListener(app.mainExecutor, listener) }
            return { runCatching { audio.removeOnModeChangedListener(listener) } }
        }
    }

    private const val TAG = "RecordingEngine"
    private const val CHANNEL = "saved"
    private const val SAVING_TIMEOUT_MS = 15 * 60_000L
    private const val SUMMARIES = "summaries"
    private const val RECOVERY_MARGIN_MS = 5_000L
    private const val CALL_AUDIO_GRACE_MS = 2_000L
    private const val CALL_AUDIO_POLL_MS = 100L

    // the contract with Tring's Ghanti; Recorder.kt there holds the same strings
    const val ACTION_RECORD = "io.github.jaswantk917.tring.recorder.RECORD"
    const val ACTION_STATE = "io.github.jaswantk917.tring.RECORDING"
    const val EXTRA_ON = "on"
    const val EXTRA_WHO = "who"
    const val EXTRA_NUMBER = "number"
    const val EXTRA_SAVED = "saved"
    const val EXTRA_OUTGOING = "outgoing"
    const val EXTRA_SCREENED = "screened"
    const val EXTRA_STATE = "state"
    const val STATE_RECORDING = "recording"
    const val STATE_OFF = "off"
    const val STATE_NEEDS_SETUP = "needs_setup"
    private val TRING = listOf("io.github.jaswantk917.chitthighanti", "io.github.jaswantk917.chitthighanti.debug")
}
