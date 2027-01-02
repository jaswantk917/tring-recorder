package io.github.jaswantk917.tring.recorder

import android.content.AttributionSource
import android.content.Context
import android.content.ContextWrapper
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.Process
import android.util.Log
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Runs as the adb shell through Shizuku, in its own process: the only part allowed to answer a
 * call silently and use the call's audio. It also guards the call: if the app dies or never
 * finishes, it hands the call back to ring.
 */
class ShellService : IScreenShell.Stub() {
    private val timer = Executors.newSingleThreadScheduledExecutor()
    private var guard: Guard? = null
    private var line: CallLine? = null
    private var downlink: DownlinkTap? = null
    private var callRecord: CallRecordTap? = null

    override fun destroy() {
        System.exit(0)
    }

    /** whether the call's audio can be opened at all, checked before any call is taken; records nothing */
    override fun audioReady(): Boolean = runCatching {
        val record = openRecord()
        val speaker = openSpeaker()
        val works = record.state == AudioRecord.STATE_INITIALIZED && speaker.state == AudioTrack.STATE_INITIALIZED
        record.release()
        speaker.release()
        works
    }.onFailure { Log.w(TAG, "call audio won't open", it) }.getOrDefault(false)

    override fun allowBeside(packageName: String) = runCatching {
        Runtime.getRuntime().exec(arrayOf("appops", "set", packageName, "MANAGE_ONGOING_CALLS", "allow")).waitFor() == 0
    }.getOrDefault(false)

    @Synchronized
    override fun enter(adapter: IBinder, callId: String, app: IBinder): Boolean {
        guard?.release()
        return try {
            val telecom = telecom(adapter)
            telecom.javaClass.getMethod("enterBackgroundAudioProcessing", String::class.java, Int::class.javaPrimitiveType)
                .invoke(telecom, callId, USE_CASE_SCREENING)
            guard = Guard(adapter, callId, app)
            true
        } catch (e: Exception) {
            Log.w(TAG, "couldn't answer silently", e)
            false
        }
    }

    @Synchronized
    override fun settled() {
        guard?.release()
        guard = null
    }

    @Synchronized
    override fun renewGuard(durationMs: Long) {
        guard?.renew(durationMs)
    }

    @Synchronized
    override fun listen(greeting: ParcelFileDescriptor): ParcelFileDescriptor {
        line?.stop()
        val (read, write) = ParcelFileDescriptor.createPipe()
        line = CallLine(greeting, write)
        return read
    }

    @Synchronized
    override fun speak(pcm: ParcelFileDescriptor) {
        val bytes = ParcelFileDescriptor.AutoCloseInputStream(pcm).use { it.readBytes() }
        line?.say(bytes)
    }

    @Synchronized
    override fun stopAudio() {
        line?.stop()
        line = null
    }

    @Synchronized
    override fun tapDownlink(): ParcelFileDescriptor {
        downlink?.stop()
        val (read, write) = ParcelFileDescriptor.createPipe()
        downlink = DownlinkTap(write)
        return read
    }

    @Synchronized
    override fun stopDownlink() {
        downlink?.stop()
        downlink = null
    }

    @Synchronized
    override fun startCallRecord(): ParcelFileDescriptor {
        callRecord?.let {
            it.stop()
            it.join(500)
        }
        val (read, write) = ParcelFileDescriptor.createPipe()
        callRecord = CallRecordTap(write)
        return read
    }

    @Synchronized
    override fun stopCallRecord() {
        callRecord?.stop()
        callRecord = null
    }

    private fun telecom(adapter: IBinder): Any =
        Class.forName("com.android.internal.telecom.IInCallAdapter\$Stub").getMethod("asInterface", IBinder::class.java).invoke(null, adapter)!!

    /** while a call is held silently: the app's death or the time limit puts it back to ringing */
    private inner class Guard(private val adapter: IBinder, private val callId: String, private val app: IBinder) : IBinder.DeathRecipient {
        private var limit: ScheduledFuture<*> = timer.schedule(Runnable { giveBack() }, LONGEST_MS, TimeUnit.MILLISECONDS)
        private var done = false

        init {
            runCatching { app.linkToDeath(this, 0) }.onFailure { giveBack() }
        }

        override fun binderDied() = giveBack()

        /** Extends the safety deadline while an interactive Meeting mode call is active. */
        fun renew(durationMs: Long) {
            synchronized(this@ShellService) {
                if (done) return
                limit.cancel(false)
                val clamped = durationMs.coerceIn(10_000L, MAX_GUARD_MS)
                limit = timer.schedule(Runnable { giveBack() }, clamped, TimeUnit.MILLISECONDS)
            }
        }

        private fun giveBack() {
            synchronized(this@ShellService) {
                if (done) return
                release()
                guard = null
                line?.stop()
                line = null
                runCatching {
                    val telecom = telecom(adapter)
                    telecom.javaClass.getMethod("exitBackgroundAudioProcessing", String::class.java, Boolean::class.javaPrimitiveType)
                        .invoke(telecom, callId, true)
                }.onFailure { Log.w(TAG, "couldn't hand the call back", it) }
            }
        }

        fun release() {
            done = true
            limit.cancel(false)
            runCatching { app.unlinkToDeath(this, 0) }
        }
    }

    /** plays the greeting and any live replies serially into the call, while sending what the caller says down [out] */
    private class CallLine(greeting: ParcelFileDescriptor, private val out: ParcelFileDescriptor) {
        @Volatile private var running = true
        private val txQueue = java.util.concurrent.LinkedBlockingQueue<ByteArray>()

        init {
            thread(name = "call-line") {
                val voice = ParcelFileDescriptor.AutoCloseInputStream(greeting).use { it.readBytes() }
                try {
                    run(voice)
                } catch (e: Exception) {
                    Log.w(TAG, "call audio failed", e)
                } finally {
                    runCatching { out.close() }
                }
            }
        }

        fun stop() {
            running = false
            txQueue.offer(ByteArray(0))
        }

        fun say(pcm: ByteArray) {
            if (!running || pcm.isEmpty()) return
            txQueue.offer(pcm)
        }

        private fun run(voice: ByteArray) {
            val deadline = System.currentTimeMillis() + WAIT_MS
            while (mode() != MODE_CALL_SCREENING) {
                if (!running || System.currentTimeMillis() > deadline) return
                Thread.sleep(40)
            }
            Thread.sleep(SETTLE_MS)
            val record = openRecord()
            val speaker = openSpeaker()
            var txThread: Thread? = null
            try {
                if (record.state != AudioRecord.STATE_INITIALIZED || speaker.state != AudioTrack.STATE_INITIALIZED) error("call audio didn't open")
                record.startRecording()
                speaker.play()
                val gap = ByteArray(Pcm.RATE * 2 * 100 / 1_000) // 100 ms breathing room between queued replies
                txThread = thread(name = "call-tx") {
                    runCatching {
                        if (voice.isNotEmpty() && running) {
                            speaker.write(voice, 0, voice.size)
                        }
                        while (running) {
                            val next = txQueue.take()
                            if (!running || next.isEmpty()) break
                            speaker.write(next, 0, next.size)
                            if (running) speaker.write(gap, 0, gap.size)
                        }
                    }
                }
                var skip = voice.size.toLong()
                val buffer = ByteArray(1_280)
                ParcelFileDescriptor.AutoCloseOutputStream(out).use { sink ->
                    var reads = 0
                    while (running && (reads++ % MODE_EVERY != 0 || mode() == MODE_CALL_SCREENING)) {
                        val n = record.read(buffer, 0, buffer.size)
                        if (n <= 0) break
                        if (skip >= n) {
                            skip -= n
                            continue
                        }
                        sink.write(buffer, skip.toInt(), n - skip.toInt())
                        sink.flush()
                        skip = 0
                    }
                }
            } finally {
                running = false
                txQueue.offer(ByteArray(0))
                runCatching { speaker.stop() }
                txThread?.join(500)
                runCatching { record.stop() }
                record.release()
                speaker.release()
            }
        }

        private fun mode(): Int = audioMode()
    }

    /** streams clean remote-only VOICE_DOWNLINK PCM during an active call (MODE_IN_CALL) for Hold for Me and IVR */
    private class DownlinkTap(private val out: ParcelFileDescriptor) {
        @Volatile private var running = true

        init {
            thread(name = "call-downlink") {
                try {
                    run()
                } catch (e: Exception) {
                    Log.w(TAG, "downlink tap failed", e)
                } finally {
                    runCatching { out.close() }
                }
            }
        }

        fun stop() {
            running = false
        }

        private fun run() {
            val deadline = System.currentTimeMillis() + WAIT_MS
            while (audioMode() != MODE_IN_CALL) {
                if (!running || System.currentTimeMillis() > deadline) return
                Thread.sleep(60)
            }
            val record = openDownlink() ?: return
            try {
                record.startRecording()
                val buffer = ByteArray(1_280)
                ParcelFileDescriptor.AutoCloseOutputStream(out).use { sink ->
                    var reads = 0
                    while (running && (reads++ % MODE_EVERY != 0 || audioMode() == MODE_IN_CALL)) {
                        val n = record.read(buffer, 0, buffer.size)
                        if (n <= 0) break
                        sink.write(buffer, 0, n)
                        sink.flush()
                    }
                }
            } finally {
                runCatching { record.stop() }
                record.release()
            }
        }
    }

    /**
     * Streams privileged call audio through a 4-step fallback ladder to [out], prefixed by a
     * 16-byte little-endian `"TRCR"` header ([LineCapture.encodeHeader]).
     */
    private class CallRecordTap(private val out: ParcelFileDescriptor) {
        private sealed class Opened(val strategy: Int, val channels: Int) {
            class Dual(val you: AudioRecord, val them: AudioRecord, strategy: Int) : Opened(strategy, 2)
            class Single(val record: AudioRecord, strategy: Int, channels: Int) : Opened(strategy, channels)
        }

        @Volatile private var running = true
        private val recordLock = Any()
        private var released = false
        private var activeRecords: List<AudioRecord> = emptyList()
        private val worker: Thread = thread(name = "call-record") {
            try {
                run()
            } catch (e: Exception) {
                if (running) Log.w(TAG, "call record tap failed", e)
            } finally {
                runCatching { out.close() }
            }
        }

        fun stop() {
            running = false
            synchronized(recordLock) {
                if (!released) {
                    activeRecords.forEach { runCatching { it.stop() } }
                }
            }
            worker.interrupt()
        }

        fun join(timeoutMs: Long) {
            runCatching { worker.join(timeoutMs) }
        }

        private fun run() {
            val deadline = System.currentTimeMillis() + WAIT_MS
            var currentMode = safeAudioMode()
            while (currentMode != MODE_IN_CALL && currentMode != MODE_IN_COMMUNICATION) {
                if (!running || System.currentTimeMillis() > deadline) return
                try {
                    Thread.sleep(60)
                } catch (_: InterruptedException) {
                    if (!running) return
                }
                currentMode = safeAudioMode()
            }

            val opened = openCandidate(currentMode) ?: return
            val records = when (opened) {
                is Opened.Dual -> listOf(opened.you, opened.them)
                is Opened.Single -> listOf(opened.record)
            }
            synchronized(recordLock) {
                if (!running) {
                    released = true
                    records.forEach {
                        runCatching { it.stop() }
                        it.release()
                    }
                    return
                }
                activeRecords = records
            }

            try {
                Log.i(
                    TAG,
                    "call record started: strategy=${opened.strategy} (${LineCapture.strategyLabel(opened.strategy)}), ch=${opened.channels}, mode=$currentMode",
                )
                ParcelFileDescriptor.AutoCloseOutputStream(out).use { sink ->
                    sink.write(LineCapture.encodeHeader(opened.strategy, opened.channels))
                    sink.flush()
                    when (opened) {
                        is Opened.Dual -> streamDual(opened.you, opened.them, sink)
                        is Opened.Single -> streamSingle(opened.record, opened.channels, sink)
                    }
                }
            } finally {
                synchronized(recordLock) {
                    released = true
                    activeRecords = emptyList()
                }
                records.forEach {
                    runCatching { it.stop() }
                    it.release()
                }
            }
        }

        private fun openCandidate(mode: Int): Opened? {
            if (mode == MODE_IN_CALL) {
                // 1) Dual-track UPLINK + DOWNLINK
                tryOpenDual(PRESET_VOICE_UPLINK, LineCapture.STRATEGY_DUAL_UPLINK_DOWNLINK)?.let { return it }
                // 2) Dual-track VOICE_RECOGNITION + DOWNLINK
                tryOpenDual(PRESET_VOICE_RECOGNITION, LineCapture.STRATEGY_DUAL_MIC_DOWNLINK)?.let { return it }
            }
            // 3) VOICE_CALL stereo or mono
            tryOpenSingle(PRESET_VOICE_CALL, AudioFormat.CHANNEL_IN_STEREO) { ch ->
                if (ch >= 2) LineCapture.STRATEGY_VOICE_CALL_STEREO else LineCapture.STRATEGY_VOICE_CALL_MONO
            }?.let { return it }
            tryOpenSingle(PRESET_VOICE_CALL, AudioFormat.CHANNEL_IN_MONO) {
                LineCapture.STRATEGY_VOICE_CALL_MONO
            }?.let { return it }
            // 4) VOICE_RECOGNITION stereo or mono
            tryOpenSingle(PRESET_VOICE_RECOGNITION, AudioFormat.CHANNEL_IN_STEREO) {
                LineCapture.STRATEGY_MIC
            }?.let { return it }
            tryOpenSingle(PRESET_VOICE_RECOGNITION, AudioFormat.CHANNEL_IN_MONO) {
                LineCapture.STRATEGY_MIC
            }?.let { return it }
            Log.w(TAG, "no call record audio source opened (mode=$mode)")
            return null
        }

        private fun tryOpenDual(youPreset: Int, strategy: Int): Opened.Dual? {
            if (!running) return null
            val you = openCapture(youPreset, AudioFormat.CHANNEL_IN_MONO)
            if (you == null || you.state != AudioRecord.STATE_INITIALIZED) {
                you?.release()
                return null
            }
            val them = openDownlinkCapture()
            if (them == null || them.state != AudioRecord.STATE_INITIALIZED) {
                you.release()
                them?.release()
                return null
            }
            val ok = runCatching {
                you.startRecording()
                them.startRecording()
                probeDual(you, them)
            }.onFailure {
                Log.w(TAG, "dual strategy $strategy failed to start", it)
            }.getOrDefault(false)
            if (ok) return Opened.Dual(you, them, strategy)
            runCatching { you.stop() }
            runCatching { them.stop() }
            you.release()
            them.release()
            return null
        }

        private fun tryOpenSingle(preset: Int, channelMask: Int, strategyFor: (Int) -> Int): Opened.Single? {
            if (!running) return null
            val rec = openCapture(preset, channelMask)
            if (rec == null || rec.state != AudioRecord.STATE_INITIALIZED) {
                rec?.release()
                return null
            }
            val ch = rec.channelCount
            if (ch !in 1..2) {
                rec.release()
                return null
            }
            val ok = runCatching {
                rec.startRecording()
                probeSingle(rec)
            }.onFailure {
                Log.w(TAG, "single preset $preset mask $channelMask failed to start", it)
            }.getOrDefault(false)
            if (ok) return Opened.Single(rec, strategyFor(ch), ch)
            runCatching { rec.stop() }
            rec.release()
            return null
        }

        private fun probeDual(you: AudioRecord, them: AudioRecord): Boolean {
            if (you.recordingState != AudioRecord.RECORDSTATE_RECORDING ||
                them.recordingState != AudioRecord.RECORDSTATE_RECORDING
            ) return false
            val probeYou = ShortArray(FRAME_SAMPLES)
            val probeThem = ShortArray(FRAME_SAMPLES)
            var gotYou = false
            var gotThem = false
            val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(PROBE_TIMEOUT_MS)
            while (running && (!gotYou || !gotThem)) {
                if (!gotYou) {
                    val n = you.read(probeYou, 0, probeYou.size, AudioRecord.READ_NON_BLOCKING)
                    if (n < 0) return false
                    if (n > 0) gotYou = true
                }
                if (!gotThem) {
                    val n = them.read(probeThem, 0, probeThem.size, AudioRecord.READ_NON_BLOCKING)
                    if (n < 0) return false
                    if (n > 0) gotThem = true
                }
                if (gotYou && gotThem) return true
                if (System.nanoTime() >= deadline) return false
                try {
                    Thread.sleep(15)
                } catch (_: InterruptedException) {
                    if (!running) return false
                }
            }
            return gotYou && gotThem
        }

        private fun probeSingle(record: AudioRecord): Boolean {
            if (record.recordingState != AudioRecord.RECORDSTATE_RECORDING) return false
            val probe = ShortArray(FRAME_SAMPLES * record.channelCount.coerceAtLeast(1))
            val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(PROBE_TIMEOUT_MS)
            while (running) {
                val n = record.read(probe, 0, probe.size, AudioRecord.READ_NON_BLOCKING)
                if (n < 0) return false
                if (n > 0) return true
                if (System.nanoTime() >= deadline) return false
                try {
                    Thread.sleep(15)
                } catch (_: InterruptedException) {
                    if (!running) return false
                }
            }
            return false
        }

        private fun streamDual(you: AudioRecord, them: AudioRecord, sink: OutputStream) {
            val cap = FRAME_SAMPLES * 8
            val youBuf = ShortArray(cap)
            val themBuf = ShortArray(cap)
            var youLen = 0
            var themLen = 0
            var youAlive = true
            var themAlive = true
            val outBytes = ByteBuffer.allocate(FRAME_SAMPLES * 2 * 2).order(ByteOrder.LITTLE_ENDIAN)
            var emittedFrames = 0
            var lastModeCheckNs = System.nanoTime()

            fun emitFrame(youCount: Int, themCount: Int) {
                outBytes.clear()
                for (i in 0 until FRAME_SAMPLES) {
                    outBytes.putShort(if (i < youCount) youBuf[i] else 0)
                    outBytes.putShort(if (i < themCount) themBuf[i] else 0)
                }
                sink.write(outBytes.array(), 0, outBytes.position())
                sink.flush()
                if (youCount > 0) {
                    val rem = youLen - youCount
                    if (rem > 0) System.arraycopy(youBuf, youCount, youBuf, 0, rem)
                    youLen = rem
                }
                if (themCount > 0) {
                    val rem = themLen - themCount
                    if (rem > 0) System.arraycopy(themBuf, themCount, themBuf, 0, rem)
                    themLen = rem
                }
                emittedFrames++
            }

            while (running) {
                val now = System.nanoTime()
                if (now - lastModeCheckNs >= MODE_CHECK_FALLBACK_NS) {
                    lastModeCheckNs = now
                    if (safeAudioMode() == MODE_NORMAL) break
                }
                if (youAlive && youLen < cap) {
                    val n = you.read(youBuf, youLen, cap - youLen, AudioRecord.READ_NON_BLOCKING)
                    if (n > 0) youLen += n
                    else if (n < 0) youAlive = false
                }
                if (themAlive && themLen < cap) {
                    val n = them.read(themBuf, themLen, cap - themLen, AudioRecord.READ_NON_BLOCKING)
                    if (n > 0) themLen += n
                    else if (n < 0) themAlive = false
                }
                if (!youAlive && !themAlive) break

                var emittedAny = false
                while (running && youLen >= FRAME_SAMPLES && themLen >= FRAME_SAMPLES) {
                    emitFrame(FRAME_SAMPLES, FRAME_SAMPLES)
                    emittedAny = true
                    if (emittedFrames % MODE_EVERY == 0) {
                        lastModeCheckNs = System.nanoTime()
                        if (safeAudioMode() == MODE_NORMAL) return
                    }
                }
                if (!running) break
                if (youLen >= FRAME_SAMPLES * STALL_FRAMES || (!themAlive && youLen >= FRAME_SAMPLES)) {
                    emitFrame(FRAME_SAMPLES, minOf(themLen, FRAME_SAMPLES))
                    emittedAny = true
                    if (emittedFrames % MODE_EVERY == 0) {
                        lastModeCheckNs = System.nanoTime()
                        if (safeAudioMode() == MODE_NORMAL) return
                    }
                } else if (themLen >= FRAME_SAMPLES * STALL_FRAMES || (!youAlive && themLen >= FRAME_SAMPLES)) {
                    emitFrame(minOf(youLen, FRAME_SAMPLES), FRAME_SAMPLES)
                    emittedAny = true
                    if (emittedFrames % MODE_EVERY == 0) {
                        lastModeCheckNs = System.nanoTime()
                        if (safeAudioMode() == MODE_NORMAL) return
                    }
                }
                if (!emittedAny) {
                    try {
                        Thread.sleep(10)
                    } catch (_: InterruptedException) {
                        if (!running) break
                    }
                }
            }
        }

        private fun streamSingle(record: AudioRecord, channels: Int, sink: OutputStream) {
            val buffer = ByteArray(FRAME_SAMPLES * channels * 2)
            var reads = 0
            while (running && (reads++ % MODE_EVERY != 0 || safeAudioMode() != MODE_NORMAL)) {
                val n = record.read(buffer, 0, buffer.size)
                if (n <= 0) break
                sink.write(buffer, 0, n)
                sink.flush()
            }
        }
    }

    private companion object {
        const val TAG = "ShellService"
        const val USE_CASE_SCREENING = 2
        const val MODE_NORMAL = 0
        const val MODE_IN_CALL = 2
        const val MODE_IN_COMMUNICATION = 3
        const val MODE_CALL_SCREENING = 4
        const val USAGE_CALL_ASSISTANT = 17
        const val PRESET_VOICE_UPLINK = 2
        const val PRESET_VOICE_DOWNLINK = 3
        const val PRESET_VOICE_CALL = 4
        const val PRESET_VOICE_RECOGNITION = 6
        const val REDIRECT_PSTN = 1
        const val LONGEST_MS = 90_000L
        const val MAX_GUARD_MS = 30 * 60_000L
        const val WAIT_MS = 6_000L
        const val PROBE_TIMEOUT_MS = 250L
        const val SETTLE_MS = 300L
        const val MODE_EVERY = 12
        const val FRAME_SAMPLES = Pcm.RATE / 50
        const val STALL_FRAMES = 6
        const val MODE_CHECK_FALLBACK_NS = 250_000_000L
        const val SHELL_PACKAGE = "com.android.shell"

        fun audioMode(): Int {
            val binder = Class.forName("android.os.ServiceManager").getMethod("getService", String::class.java).invoke(null, "audio")
            val audio = Class.forName("android.media.IAudioService\$Stub").getMethod("asInterface", IBinder::class.java).invoke(null, binder)
            return Class.forName("android.media.IAudioService").getMethod("getMode").invoke(audio) as Int
        }

        fun safeAudioMode(): Int = runCatching { audioMode() }.getOrDefault(MODE_NORMAL)

        // Shizuku starts this process as "android" under the shell's uid, and audioserver refuses that pair
        val shellIdentity: Context by lazy {
            val thread = Class.forName("android.app.ActivityThread").getMethod("currentActivityThread").invoke(null)!!
            val system = thread.javaClass.getMethod("getSystemContext").invoke(thread) as Context
            val shell = AttributionSource.Builder(Process.myUid()).setPid(Process.myPid()).setPackageName(SHELL_PACKAGE).build()
            object : ContextWrapper(system) {
                override fun getAttributionSource() = shell
            }
        }

        fun openSpeaker(): AudioTrack {
            val attributes = AudioAttributes.Builder()
            AudioAttributes.Builder::class.java.getMethod("setSystemUsage", Int::class.javaPrimitiveType).invoke(attributes, USAGE_CALL_ASSISTANT)
            attributes.setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            val builder = AudioTrack.Builder().setContext(shellIdentity).setAudioAttributes(attributes.build())
                .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(Pcm.RATE).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setTransferMode(AudioTrack.MODE_STREAM)
            AudioTrack.Builder::class.java.getMethod("setCallRedirectionMode", Int::class.javaPrimitiveType).invoke(builder, REDIRECT_PSTN)
            return builder.build()
        }

        fun openRecord(): AudioRecord {
            val attributes = AudioAttributes.Builder()
            AudioAttributes.Builder::class.java.getMethod("setInternalCapturePreset", Int::class.javaPrimitiveType).invoke(attributes, PRESET_VOICE_DOWNLINK)
            val builder = AudioRecord.Builder().setContext(shellIdentity)
                .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(Pcm.RATE).setChannelMask(AudioFormat.CHANNEL_IN_MONO).build())
            AudioRecord.Builder::class.java.getMethod("setAudioAttributes", AudioAttributes::class.java).invoke(builder, attributes.build())
            AudioRecord.Builder::class.java.getMethod("setCallRedirectionMode", Int::class.javaPrimitiveType).invoke(builder, REDIRECT_PSTN)
            return builder.build()
        }

        fun openCapture(preset: Int, channelMask: Int, callRedirection: Boolean = false): AudioRecord? = runCatching {
            val attributes = AudioAttributes.Builder()
            AudioAttributes.Builder::class.java.getMethod("setInternalCapturePreset", Int::class.javaPrimitiveType)
                .invoke(attributes, preset)
            val format = AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(Pcm.RATE)
                .setChannelMask(channelMask)
                .build()
            val minBuf = AudioRecord.getMinBufferSize(Pcm.RATE, channelMask, AudioFormat.ENCODING_PCM_16BIT)
                .coerceAtLeast(4_096) * 4
            val builder = AudioRecord.Builder()
                .setContext(shellIdentity)
                .setAudioFormat(format)
                .setBufferSizeInBytes(minBuf)
            AudioRecord.Builder::class.java.getMethod("setAudioAttributes", AudioAttributes::class.java)
                .invoke(builder, attributes.build())
            if (callRedirection) {
                AudioRecord.Builder::class.java.getMethod("setCallRedirectionMode", Int::class.javaPrimitiveType)
                    .invoke(builder, REDIRECT_PSTN)
            }
            builder.build()
        }.onFailure {
            Log.w(TAG, "openCapture(preset=$preset, mask=$channelMask, redir=$callRedirection) failed: ${it.message}")
        }.getOrNull()

        fun openDownlinkCapture(): AudioRecord? {
            val direct = openCapture(PRESET_VOICE_DOWNLINK, AudioFormat.CHANNEL_IN_MONO, callRedirection = false)
            if (direct?.state == AudioRecord.STATE_INITIALIZED) return direct
            direct?.release()
            val fallback = openCapture(PRESET_VOICE_DOWNLINK, AudioFormat.CHANNEL_IN_MONO, callRedirection = true)
            if (fallback?.state == AudioRecord.STATE_INITIALIZED) return fallback
            fallback?.release()
            return null
        }

        /** VOICE_DOWNLINK in MODE_IN_CALL: tries direct capture first, then call-redirection fallback */
        fun openDownlink(): AudioRecord? {
            val direct = runCatching {
                val attributes = AudioAttributes.Builder()
                AudioAttributes.Builder::class.java.getMethod("setInternalCapturePreset", Int::class.javaPrimitiveType).invoke(attributes, PRESET_VOICE_DOWNLINK)
                val builder = AudioRecord.Builder().setContext(shellIdentity)
                    .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(Pcm.RATE).setChannelMask(AudioFormat.CHANNEL_IN_MONO).build())
                AudioRecord.Builder::class.java.getMethod("setAudioAttributes", AudioAttributes::class.java).invoke(builder, attributes.build())
                builder.build()
            }.getOrNull()
            if (direct?.state == AudioRecord.STATE_INITIALIZED) return direct
            direct?.release()
            val fallback = runCatching { openRecord() }.getOrNull()
            if (fallback?.state == AudioRecord.STATE_INITIALIZED) return fallback
            fallback?.release()
            return null
        }
    }
}
