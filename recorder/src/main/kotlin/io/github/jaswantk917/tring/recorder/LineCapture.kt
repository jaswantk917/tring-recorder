package io.github.jaswantk917.tring.recorder

import android.os.ParcelFileDescriptor
import android.util.Log
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.File
import java.io.FileDescriptor
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sqrt

/**
 * Records two-sided call audio piped from [ShellService] (running as `com.android.shell` through
 * Shizuku) without needing an AccessibilityService or `RECORD_AUDIO`.
 *
 * The pipe starts with a 16-byte little-endian `"TRCR"` header declaring which capture strategy and
 * channel layout [ShellService] opened:
 * - Strategies 1 (`UPLINK + DOWNLINK`) and 4 (`VOICE_RECOGNITION + DOWNLINK`) deliver interleaved
 *   2-channel 16 kHz PCM where channel 0 is You and channel 1 is Them. Each channel is high-passed,
 *   speech-detected, and levelled independently with exact speaker attribution and soft-clipping
 *   protection before encoding to `.m4a`.
 * - Strategies 2 (`VOICE_CALL` mono), 3 (`VOICE_CALL` stereo), and 5 (`VOICE_RECOGNITION` fallback)
 *   run through high-pass, [Denoiser], [Voices], [Leveler], and [Capture.Encoder].
 */
class LineCapture(
    private val scratch: File,
    private val keep: File? = null,
    private val stats: File? = null,
) {
    data class Header(val version: Int, val strategy: Int, val channels: Int)

    internal data class DualAnalysis(
        val youTalking: BooleanArray,
        val themTalking: BooleanArray,
        val talking: BooleanArray,
        val caller: FloatArray,
        val youNoise: Float,
        val themNoise: Float,
    )

    internal data class DualMixResult(
        val pcm: ShortArray,
        val analysis: DualAnalysis,
        val turns: List<Turn>,
    )

    @Volatile private var running = false
    @Volatile private var header: Header? = null
    @Volatile private var pipe: ParcelFileDescriptor? = null
    private var worker: Thread? = null

    /** Active capture strategy (1..5), or 0 before the pipe header is received. */
    val strategy: Int
        get() = header?.strategy ?: 0

    /**
     * Starts call recording through [shell] and waits briefly for the `"TRCR"` stream header.
     * Returns false cleanly if [ShellService] could not open any audio source or timed out.
     */
    fun start(shell: IScreenShell): Boolean {
        if (running || worker != null) return false
        val pfd = runCatching { shell.startCallRecord() }
            .onFailure { Log.w(TAG, "startCallRecord failed", it) }
            .getOrNull() ?: return false
        pipe = pfd
        running = true
        val ready = CountDownLatch(1)
        val thread = thread(name = "line-capture") { readPipe(pfd, ready) }
        worker = thread

        val ok = try {
            ready.await(READY_TIMEOUT_MS, TimeUnit.MILLISECONDS) && header != null
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        }
        if (!ok) {
            running = false
            runCatching { shell.stopCallRecord() }
            runCatching { pfd.close() }
            thread.join(500)
            worker = null
            pipe = null
            header = null
            scratch.delete()
            return false
        }
        return true
    }

    /**
     * Stops the shell audio tap, drains the pipe to [scratch], mixes and encodes to AAC `.m4a` on
     * [output], and writes speaker [turns]. Returns false when nothing worth keeping was recorded.
     */
    fun finish(
        output: FileDescriptor,
        shell: IScreenShell?,
        turns: File? = null,
        lead: ShortArray? = null,
        onStep: (Capture.Step) -> Unit = {},
    ): Boolean {
        running = false
        val stoppedShell = shell != null && runCatching { shell.stopCallRecord() }
            .onFailure { Log.w(TAG, "stopCallRecord failed", it) }
            .isSuccess
        val currentWorker = worker
        if (currentWorker != null) {
            if (stoppedShell) {
                currentWorker.join(DRAIN_TIMEOUT_MS)
            }
            if (currentWorker.isAlive) {
                runCatching { pipe?.close() }
                currentWorker.join(FORCE_JOIN_TIMEOUT_MS)
            }
        }
        runCatching { pipe?.close() }
        pipe = null
        worker = null

        val hdr = header
        val channels = hdr?.channels ?: 1
        return try {
            if (hdr == null || scratch.length() < Mixdown.FRAME * channels * 2) {
                false
            } else if (isDualTrack(hdr.strategy)) {
                mixDualAndEncode(hdr, output, turns, lead, onStep)
            } else {
                mixSingleAndEncode(hdr, output, turns, lead, onStep)
            }
        } catch (e: Exception) {
            Log.w(TAG, "line mixdown failed", e)
            false
        } finally {
            if (hdr == null || keep == null || !scratch.renameTo(keep)) {
                scratch.delete()
            } else if (keep.length() > KEEP_BYTES * channels) {
                RandomAccessFile(keep, "rw").use { it.setLength(KEEP_BYTES * channels) }
            }
        }
    }

    /**
     * Aborts an active or partially started capture cleanly without mixing, writing `calls.log`,
     * or overwriting [keep]. Stops the shell audio tap, closes the pipe, joins the reader thread,
     * clears internal state, and deletes [scratch].
     */
    fun cancel(shell: IScreenShell?) {
        running = false
        runCatching { shell?.stopCallRecord() }.onFailure { Log.w(TAG, "stopCallRecord on cancel failed", it) }
        runCatching { pipe?.close() }
        val currentWorker = worker
        if (currentWorker != null) {
            currentWorker.join(FORCE_JOIN_TIMEOUT_MS)
        }
        pipe = null
        worker = null
        header = null
        scratch.delete()
    }

    private fun readPipe(pfd: ParcelFileDescriptor, ready: CountDownLatch) {
        try {
            ParcelFileDescriptor.AutoCloseInputStream(pfd).use { input ->
                val hdrBytes = ByteArray(HEADER_BYTES)
                if (!readExact(input, hdrBytes)) {
                    Log.w(TAG, "line pipe closed before header")
                    return
                }
                val parsed = decodeHeader(hdrBytes)
                if (parsed == null) {
                    Log.w(TAG, "invalid line header")
                    return
                }
                header = parsed
                ready.countDown()
                Log.i(TAG, "line capture ready: strategy=${parsed.strategy} (${strategyLabel(parsed.strategy)}), ch=${parsed.channels}")
                BufferedOutputStream(scratch.outputStream(), 1 shl 16).use { out ->
                    val buf = ByteArray(4_096)
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        out.write(buf, 0, n)
                    }
                    out.flush()
                }
            }
        } catch (e: Exception) {
            if (running) Log.w(TAG, "line capture read failed", e)
        } finally {
            ready.countDown()
            runCatching { pfd.close() }
        }
    }

    private fun mixDualAndEncode(
        hdr: Header,
        output: FileDescriptor,
        turns: File?,
        lead: ShortArray?,
        onStep: (Capture.Step) -> Unit,
    ): Boolean {
        onStep(Capture.Step.Following)
        val youEnergy = ArrayList<Float>()
        val themEnergy = ArrayList<Float>()
        stereoFrames(scratch) { you, them ->
            youEnergy += frameEnergy(you)
            themEnergy += frameEnergy(them)
        }
        val frameCount = minOf(youEnergy.size, themEnergy.size)
        if (frameCount == 0) return false

        onStep(Capture.Step.Voices)
        val youEnergyArr = youEnergy.toFloatArray()
        val themEnergyArr = themEnergy.toFloatArray()
        val analysis = analyzeDualChannels(youEnergyArr, themEnergyArr)
        val frameMs = Mixdown.FRAME * 1_000L / Mixdown.RATE
        if (lead == null && !Keep.worth(frameCount * frameMs, analysis.talking.count { it } * frameMs)) return false

        reportDual(hdr, youEnergyArr, themEnergyArr, analysis)
        val leadFrames = lead?.let { (it.size + Mixdown.FRAME - 1) / Mixdown.FRAME } ?: 0
        turns?.let {
            runCatching {
                Turns.write(Turns.withLead((leadFrames * frameMs).toInt(), Turns.from(analysis.caller, analysis.talking)), it)
            }
        }

        onStep(Capture.Step.Levelling)
        val youLeveler = Leveler(
            Mixdown.RATE,
            gate = (sqrt(analysis.youNoise) * 3f).coerceIn(0.0005f, 0.02f),
            maxGain = DUAL_YOU_MAX_GAIN,
        )
        val themLeveler = Leveler(
            Mixdown.RATE,
            gate = (sqrt(analysis.themNoise) * 3f).coerceIn(0.0005f, 0.02f),
            maxGain = DUAL_THEM_MAX_GAIN,
        )
        val encoder = Capture.Encoder(output)
        val out = ShortArray(Mixdown.FRAME)
        lead?.let { writeLead(encoder, it, out) }
        var f = 0
        stereoFrames(scratch) { you, them ->
            val idx = f.coerceAtMost(analysis.talking.lastIndex)
            mixDualFrame(
                you = you,
                them = them,
                youTalking = analysis.youTalking[idx],
                themTalking = analysis.themTalking[idx],
                callerWeight = analysis.caller[idx],
                youLeveler = youLeveler,
                themLeveler = themLeveler,
                out = out,
            )
            encoder.write(out)
            f++
        }
        return encoder.finish()
    }

    private fun mixSingleAndEncode(
        hdr: Header,
        output: FileDescriptor,
        turns: File?,
        lead: ShortArray?,
        onStep: (Capture.Step) -> Unit,
    ): Boolean {
        val channels = hdr.channels
        val mixed = File(scratch.path + ".mixed")
        val clean = File(scratch.path + ".clean")
        try {
            onStep(Capture.Step.Following)
            val weights = if (channels >= 2) {
                val ch0Energy = ArrayList<Float>()
                val ch1Energy = ArrayList<Float>()
                rawFrames(scratch, channels) { ch0, ch1 ->
                    ch0Energy += frameEnergy(ch0)
                    ch1Energy += frameEnergy(ch1)
                }
                Mixdown.topWeights(ch0Energy.toFloatArray(), ch1Energy.toFloatArray())
            } else {
                null
            }

            onStep(Capture.Step.Merging)
            val bytes = ByteBuffer.allocate(Mixdown.FRAME * 2).order(ByteOrder.LITTLE_ENDIAN)
            var index = 0
            BufferedOutputStream(mixed.outputStream(), 1 shl 16).use { out ->
                rawFrames(scratch, channels) { ch0, ch1 ->
                    bytes.clear()
                    if (weights != null && weights.isNotEmpty()) {
                        val from = weights.getOrElse(index - 1) { weights[0] }
                        val to = weights[index.coerceAtMost(weights.lastIndex)]
                        for (i in 0 until Mixdown.FRAME) {
                            val w = from + (to - from) * i / Mixdown.FRAME
                            bytes.putShort(((w * ch1[i] + (1f - w) * ch0[i]).coerceIn(-1f, 1f) * 32767f).toInt().toShort())
                        }
                    } else {
                        for (i in 0 until Mixdown.FRAME) {
                            bytes.putShort((ch0[i].coerceIn(-1f, 1f) * 32767f).toInt().toShort())
                        }
                    }
                    out.write(bytes.array())
                    index++
                }
            }
            if (index == 0) return false

            onStep(Capture.Step.Cleaning)
            val denoised = Denoiser.run(mixed, clean)
            mixed.delete()

            onStep(Capture.Step.Voices)
            val meter = Voices.Meter(Mixdown.RATE)
            val shapes = ArrayList<Voices.Shape>()
            pcmFrames(clean) { shapes += meter.shape(it) }
            if (shapes.isEmpty()) return false
            val talking = BooleanArray(shapes.size) { denoised.speechAt(it * Mixdown.FRAME + Mixdown.FRAME / 2) }
            val frameMs = Mixdown.FRAME * 1_000L / Mixdown.RATE
            if (lead == null && !Keep.worth(shapes.size * frameMs, talking.count { it } * frameMs)) return false
            val caller = Voices.callerWeights(shapes, talking)
            reportSingle(hdr, denoised, shapes, talking, caller)
            val leadFrames = lead?.let { (it.size + Mixdown.FRAME - 1) / Mixdown.FRAME } ?: 0
            turns?.let {
                runCatching {
                    Turns.write(Turns.withLead((leadFrames * frameMs).toInt(), Turns.from(caller, talking)), it)
                }
            }

            onStep(Capture.Step.Levelling)
            val residual = denoised.noise * RESIDUAL
            val isMicFallback = hdr.strategy == STRATEGY_MIC
            val you = Leveler(
                Mixdown.RATE,
                gate = (residual * 3f).coerceIn(0.0003f, 0.02f),
                maxGain = if (isMicFallback) Leveler.MAX_GAIN else VOICE_CALL_YOU_MAX_GAIN,
            )
            val them = Leveler(
                Mixdown.RATE,
                gate = (residual * 2f).coerceIn(0.0002f, 0.02f),
                maxGain = if (isMicFallback) MIC_CALLER_MAX_GAIN else VOICE_CALL_THEM_MAX_GAIN,
            )
            val presence = if (isMicFallback) Biquad.peak(Mixdown.RATE, 2_000f, 4f) else null
            val encoder = Capture.Encoder(output)
            val out = ShortArray(Mixdown.FRAME)
            lead?.let { writeLead(encoder, it, out) }
            var f = 0
            pcmFrames(clean) { frame ->
                val c = caller[f.coerceAtMost(caller.lastIndex)]
                for (i in 0 until Mixdown.FRAME) {
                    val x = frame[i]
                    val speech = denoised.speechAt(f * Mixdown.FRAME + i)
                    val callerInput = presence?.process(x) ?: x
                    val y = c * them.process(callerInput, listen = c > 0.5f, speech = speech) +
                        (1f - c) * you.process(x, listen = c <= 0.5f, speech = speech)
                    out[i] = (softClip(y) * 32767f).toInt().toShort()
                }
                encoder.write(out)
                f++
            }
            return encoder.finish()
        } finally {
            mixed.delete()
            clean.delete()
        }
    }

    private fun writeLead(encoder: Capture.Encoder, lead: ShortArray, out: ShortArray) {
        val leveler = Leveler(Mixdown.RATE)
        for (start in lead.indices step Mixdown.FRAME) {
            for (i in 0 until Mixdown.FRAME) {
                out[i] = lead.getOrNull(start + i)?.let { (leveler.process(it / 32768f) * 32767f).toInt().toShort() } ?: 0
            }
            encoder.write(out)
        }
    }

    private fun stereoFrames(file: File, block: (you: FloatArray, them: FloatArray) -> Unit) {
        val you = FloatArray(Mixdown.FRAME)
        val them = FloatArray(Mixdown.FRAME)
        val raw = ByteArray(Mixdown.FRAME * 2 * 2)
        val youFilter = HighPass()
        val themFilter = HighPass()
        DataInputStream(BufferedInputStream(file.inputStream(), 1 shl 16)).use { input ->
            while (true) {
                try {
                    input.readFully(raw)
                } catch (_: EOFException) {
                    return
                }
                val samples = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                for (i in 0 until Mixdown.FRAME) {
                    you[i] = youFilter.process(samples.get(i * 2) / 32768f)
                    them[i] = themFilter.process(samples.get(i * 2 + 1) / 32768f)
                }
                block(you, them)
            }
        }
    }

    private fun rawFrames(file: File, channels: Int, block: (ch0: FloatArray, ch1: FloatArray) -> Unit) {
        val ch0 = FloatArray(Mixdown.FRAME)
        val ch1 = FloatArray(Mixdown.FRAME)
        val raw = ByteArray(Mixdown.FRAME * channels * 2)
        val ch0Filter = HighPass()
        val ch1Filter = HighPass()
        DataInputStream(BufferedInputStream(file.inputStream(), 1 shl 16)).use { input ->
            while (true) {
                try {
                    input.readFully(raw)
                } catch (_: EOFException) {
                    return
                }
                val samples = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                for (i in 0 until Mixdown.FRAME) {
                    ch0[i] = ch0Filter.process(samples.get(i * channels) / 32768f)
                    ch1[i] = if (channels == 1) ch0[i] else ch1Filter.process(samples.get(i * channels + 1) / 32768f)
                }
                block(ch0, ch1)
            }
        }
    }

    private fun pcmFrames(file: File, block: (FloatArray) -> Unit) {
        val frame = FloatArray(Mixdown.FRAME)
        val raw = ByteArray(Mixdown.FRAME * 2)
        DataInputStream(BufferedInputStream(file.inputStream(), 1 shl 16)).use { input ->
            while (true) {
                try {
                    input.readFully(raw)
                } catch (_: EOFException) {
                    return
                }
                val samples = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                for (i in 0 until Mixdown.FRAME) frame[i] = samples.get(i) / 32768f
                block(frame)
            }
        }
    }

    private fun reportDual(hdr: Header, youEnergy: FloatArray, themEnergy: FloatArray, analysis: DualAnalysis) {
        val n = analysis.talking.size
        val spoken = (0 until n).filter { analysis.talking[it] }
        fun medianDb(values: List<Float>) = values.sorted().let {
            if (it.isEmpty()) Float.NaN else (10f * log10(it[it.size / 2] + 1e-18f))
        }
        val youDb = medianDb(spoken.filter { analysis.caller[it] <= 0.5f }.map { youEnergy[it] })
        val themDb = medianDb(spoken.filter { analysis.caller[it] > 0.5f }.map { themEnergy[it] })
        val line = String.format(
            Locale.ROOT,
            "%s  %ds  line[%d:%s] %dch  youNoise %.0f dB  themNoise %.0f dB  talking %d%%  caller %d%% of it  you %.0f dB  caller %.0f dB",
            SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.ROOT).format(Date()),
            n / 50,
            hdr.strategy,
            strategyLabel(hdr.strategy),
            hdr.channels,
            10f * log10(analysis.youNoise + 1e-18f),
            10f * log10(analysis.themNoise + 1e-18f),
            spoken.size * 100 / n.coerceAtLeast(1),
            spoken.count { analysis.caller[it] > 0.5f } * 100 / spoken.size.coerceAtLeast(1),
            youDb,
            themDb,
        )
        writeStats(line)
    }

    private fun reportSingle(
        hdr: Header,
        denoised: Denoiser.Result,
        shapes: List<Voices.Shape>,
        talking: BooleanArray,
        caller: FloatArray,
    ) {
        val spoken = shapes.indices.filter { talking[it] }
        fun median(frames: List<Int>) = frames.map { shapes[it].levelDb }.sorted().let {
            if (it.isEmpty()) Float.NaN else it[it.size / 2]
        }
        val you = median(spoken.filter { caller[it] <= 0.5f })
        val them = median(spoken.filter { caller[it] > 0.5f })
        val line = String.format(
            Locale.ROOT,
            "%s  %ds  line[%d:%s] %dch  hiss %.0f dB  talking %d%%  caller %d%% of it  you %.0f dB  caller %.0f dB",
            SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.ROOT).format(Date()),
            shapes.size / 50,
            hdr.strategy,
            strategyLabel(hdr.strategy),
            hdr.channels,
            denoised.noiseDb,
            spoken.size * 100 / shapes.size.coerceAtLeast(1),
            spoken.count { caller[it] > 0.5f } * 100 / spoken.size.coerceAtLeast(1),
            you,
            them,
        )
        writeStats(line)
    }

    private fun writeStats(line: String) {
        Log.i(TAG, line)
        val file = stats ?: return
        runCatching {
            val lines = if (file.exists()) file.readLines().takeLast(300) else emptyList()
            file.writeText((lines + line).joinToString("\n", postfix = "\n"))
        }
    }

    private fun readExact(input: InputStream, target: ByteArray): Boolean {
        var offset = 0
        while (offset < target.size) {
            val n = input.read(target, offset, target.size - offset)
            if (n < 0) return false
            offset += n
        }
        return true
    }

    private class HighPass {
        private val a = 1f / (1f + 2f * PI.toFloat() * 80f / Mixdown.RATE)
        private var lastIn = 0f
        private var lastOut = 0f
        fun process(x: Float): Float {
            lastOut = a * (lastOut + x - lastIn)
            lastIn = x
            return lastOut
        }
    }

    companion object {
        private const val TAG = "LineCapture"
        const val MAGIC = "TRCR"
        const val HEADER_BYTES = 16
        const val HEADER_VERSION = 1

        const val STRATEGY_DUAL_UPLINK_DOWNLINK = 1
        const val STRATEGY_VOICE_CALL_MONO = 2
        const val STRATEGY_VOICE_CALL_STEREO = 3
        const val STRATEGY_DUAL_MIC_DOWNLINK = 4
        const val STRATEGY_MIC = 5

        private const val READY_TIMEOUT_MS = 3_500L
        private const val DRAIN_TIMEOUT_MS = 2_000L
        private const val FORCE_JOIN_TIMEOUT_MS = 3_000L

        /** Moderate max gains for clean digital call lines so neither voice distorts or pumps noise. */
        internal const val DUAL_YOU_MAX_GAIN = 8f
        internal const val DUAL_THEM_MAX_GAIN = 10f
        private const val VOICE_CALL_YOU_MAX_GAIN = 8f
        private const val VOICE_CALL_THEM_MAX_GAIN = 12f
        private const val MIC_CALLER_MAX_GAIN = 64f
        private const val RESIDUAL = 0.18f

        private const val MIN_SPEECH_RMS = 0.004f
        private const val CONTINUOUS_SPEECH_RMS = 0.025f
        private const val SPEECH_ENERGY_RATIO = 6f
        private const val SPEECH_LEAD_FRAMES = 1
        private const val SPEECH_HANG_FRAMES = 4
        private const val REF_FLOOR_ENERGY = 0.0025f

        private const val SOFT_CLIP_KNEE = 0.80f
        private const val SOFT_CLIP_CEIL = 0.96f

        /** five minutes of one channel of the raw call */
        private const val KEEP_BYTES = 5L * 60 * Mixdown.RATE * 2

        fun isDualTrack(strategy: Int): Boolean =
            strategy == STRATEGY_DUAL_UPLINK_DOWNLINK || strategy == STRATEGY_DUAL_MIC_DOWNLINK

        fun strategyLabel(strategy: Int): String = when (strategy) {
            STRATEGY_DUAL_UPLINK_DOWNLINK -> "dual-uplink-downlink"
            STRATEGY_VOICE_CALL_MONO -> "voice-call-mono"
            STRATEGY_VOICE_CALL_STEREO -> "voice-call-stereo"
            STRATEGY_DUAL_MIC_DOWNLINK -> "dual-mic-downlink"
            STRATEGY_MIC -> "voice-recognition"
            else -> "unknown($strategy)"
        }

        fun encodeHeader(strategy: Int, channels: Int, version: Int = HEADER_VERSION): ByteArray {
            val buf = ByteBuffer.allocate(HEADER_BYTES).order(ByteOrder.LITTLE_ENDIAN)
            buf.put('T'.code.toByte())
            buf.put('R'.code.toByte())
            buf.put('C'.code.toByte())
            buf.put('R'.code.toByte())
            buf.putInt(version)
            buf.putInt(strategy)
            buf.putInt(channels)
            return buf.array()
        }

        fun decodeHeader(bytes: ByteArray): Header? {
            if (bytes.size < HEADER_BYTES) return null
            if (bytes[0] != 'T'.code.toByte() ||
                bytes[1] != 'R'.code.toByte() ||
                bytes[2] != 'C'.code.toByte() ||
                bytes[3] != 'R'.code.toByte()
            ) return null
            val buf = ByteBuffer.wrap(bytes, 0, HEADER_BYTES).order(ByteOrder.LITTLE_ENDIAN)
            buf.position(4)
            val version = buf.int
            val strategy = buf.int
            val channels = buf.int
            if (version != HEADER_VERSION) return null
            if (strategy !in STRATEGY_DUAL_UPLINK_DOWNLINK..STRATEGY_MIC) return null
            val validChannels = when (strategy) {
                STRATEGY_DUAL_UPLINK_DOWNLINK, STRATEGY_DUAL_MIC_DOWNLINK -> channels == 2
                STRATEGY_VOICE_CALL_MONO -> channels == 1
                STRATEGY_VOICE_CALL_STEREO -> channels == 2
                STRATEGY_MIC -> channels in 1..2
                else -> false
            }
            if (!validChannels) return null
            return Header(version, strategy, channels)
        }

        /** Smooth soft-knee limiter that is transparent below [SOFT_CLIP_KNEE] and never exceeds [SOFT_CLIP_CEIL]. */
        internal fun softClip(x: Float): Float {
            val a = abs(x)
            if (a <= SOFT_CLIP_KNEE) return x
            val excess = a - SOFT_CLIP_KNEE
            val span = SOFT_CLIP_CEIL - SOFT_CLIP_KNEE
            val limited = SOFT_CLIP_KNEE + span * (excess / (excess + span))
            return if (x >= 0f) limited else -limited
        }

        /**
         * Detects speech on You (ch0) and Them (ch1) independently and computes exact per-frame
         * speaker attribution (`caller` weight in 0..1) and combined `talking` mask.
         */
        internal fun analyzeDualChannels(youEnergy: FloatArray, themEnergy: FloatArray): DualAnalysis {
            val n = minOf(youEnergy.size, themEnergy.size)
            if (n == 0) {
                return DualAnalysis(
                    youTalking = BooleanArray(0),
                    themTalking = BooleanArray(0),
                    talking = BooleanArray(0),
                    caller = FloatArray(0),
                    youNoise = 1e-9f,
                    themNoise = 1e-9f,
                )
            }
            val youNoise = Mixdown.noiseFloor(youEnergy)
            val themNoise = Mixdown.noiseFloor(themEnergy)
            val youTalking = holdSpeech(
                BooleanArray(n) { i -> isSpeechFrame(youEnergy[i], youNoise) },
            )
            val themTalking = holdSpeech(
                BooleanArray(n) { i -> isSpeechFrame(themEnergy[i], themNoise) },
            )
            val talking = BooleanArray(n) { i -> youTalking[i] || themTalking[i] }

            val youRef = referenceEnergy(youEnergy, youTalking, n)
            val themRef = referenceEnergy(themEnergy, themTalking, n)

            val caller = FloatArray(n)
            var last = 0f
            for (i in 0 until n) {
                if (talking[i]) {
                    last = when {
                        themTalking[i] && !youTalking[i] -> 1f
                        youTalking[i] && !themTalking[i] -> 0f
                        else -> {
                            val youNorm = youEnergy[i] / youRef
                            val themNorm = themEnergy[i] / themRef
                            if (themNorm >= youNorm) 1f else 0f
                        }
                    }
                }
                caller[i] = last
            }
            return DualAnalysis(youTalking, themTalking, talking, caller, youNoise, themNoise)
        }

        /**
         * Pure in-memory dual-track pipeline (high-pass -> per-channel speech & turn attribution ->
         * independent leveling -> soft-clipped mono mix) sharing the exact DSP used in production.
         */
        internal fun mixDualPcm(interleavedStereo: ShortArray, leadMs: Int = 0): DualMixResult {
            val frameCount = interleavedStereo.size / (Mixdown.FRAME * 2)
            if (frameCount <= 0) {
                return DualMixResult(
                    pcm = ShortArray(0),
                    analysis = analyzeDualChannels(FloatArray(0), FloatArray(0)),
                    turns = Turns.withLead(leadMs, emptyList()),
                )
            }
            val youFrames = Array(frameCount) { FloatArray(Mixdown.FRAME) }
            val themFrames = Array(frameCount) { FloatArray(Mixdown.FRAME) }
            val youEnergy = FloatArray(frameCount)
            val themEnergy = FloatArray(frameCount)
            val youFilter = HighPass()
            val themFilter = HighPass()
            for (f in 0 until frameCount) {
                val base = f * Mixdown.FRAME * 2
                val yFrame = youFrames[f]
                val tFrame = themFrames[f]
                for (i in 0 until Mixdown.FRAME) {
                    yFrame[i] = youFilter.process(interleavedStereo[base + i * 2] / 32768f)
                    tFrame[i] = themFilter.process(interleavedStereo[base + i * 2 + 1] / 32768f)
                }
                youEnergy[f] = frameEnergy(yFrame)
                themEnergy[f] = frameEnergy(tFrame)
            }

            val analysis = analyzeDualChannels(youEnergy, themEnergy)
            val turns = Turns.withLead(leadMs, Turns.from(analysis.caller, analysis.talking))
            val youLeveler = Leveler(
                Mixdown.RATE,
                gate = (sqrt(analysis.youNoise) * 3f).coerceIn(0.0005f, 0.02f),
                maxGain = DUAL_YOU_MAX_GAIN,
            )
            val themLeveler = Leveler(
                Mixdown.RATE,
                gate = (sqrt(analysis.themNoise) * 3f).coerceIn(0.0005f, 0.02f),
                maxGain = DUAL_THEM_MAX_GAIN,
            )
            val mixed = ShortArray(frameCount * Mixdown.FRAME)
            val frameOut = ShortArray(Mixdown.FRAME)
            for (f in 0 until frameCount) {
                mixDualFrame(
                    you = youFrames[f],
                    them = themFrames[f],
                    youTalking = analysis.youTalking[f],
                    themTalking = analysis.themTalking[f],
                    callerWeight = analysis.caller[f],
                    youLeveler = youLeveler,
                    themLeveler = themLeveler,
                    out = frameOut,
                )
                System.arraycopy(frameOut, 0, mixed, f * Mixdown.FRAME, Mixdown.FRAME)
            }
            return DualMixResult(mixed, analysis, turns)
        }

        private fun mixDualFrame(
            you: FloatArray,
            them: FloatArray,
            youTalking: Boolean,
            themTalking: Boolean,
            callerWeight: Float,
            youLeveler: Leveler,
            themLeveler: Leveler,
            out: ShortArray,
        ) {
            val youListen = youTalking && callerWeight <= 0.5f
            val themListen = themTalking && callerWeight > 0.5f
            for (i in 0 until Mixdown.FRAME) {
                val y = youLeveler.process(you[i], listen = youListen, speech = youTalking)
                val t = themLeveler.process(them[i], listen = themListen, speech = themTalking)
                out[i] = (softClip(y + t) * 32767f).toInt().toShort()
            }
        }

        private fun frameEnergy(frame: FloatArray): Float {
            var sum = 0f
            for (x in frame) sum += x * x
            return sum / frame.size
        }

        private fun isSpeechFrame(energy: Float, noise: Float): Boolean {
            val rms = sqrt(energy)
            return rms >= CONTINUOUS_SPEECH_RMS || (rms >= MIN_SPEECH_RMS && energy >= noise * SPEECH_ENERGY_RATIO)
        }

        private fun holdSpeech(raw: BooleanArray): BooleanArray = BooleanArray(raw.size) { i ->
            (i - SPEECH_HANG_FRAMES..i + SPEECH_LEAD_FRAMES).any { it in raw.indices && raw[it] }
        }

        private fun referenceEnergy(energy: FloatArray, talking: BooleanArray, n: Int): Float {
            val active = (0 until n).filter { talking[it] }.map { energy[it] }.sorted()
            if (active.isEmpty()) return REF_FLOOR_ENERGY
            return active[(active.size * 0.9f).toInt().coerceAtMost(active.lastIndex)]
                .coerceAtLeast(REF_FLOOR_ENERGY)
        }
    }
}
