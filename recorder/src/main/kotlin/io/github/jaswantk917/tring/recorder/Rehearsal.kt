package io.github.jaswantk917.tring.recorder

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File

/** What a caller hears, played out loud on this phone: the same sound that goes down the line. */
object Rehearsal {
    /** files of 16 kHz mono sound, with [gapMs] of quiet between them; returns once it has played (or was stopped) */
    suspend fun play(parts: List<File>, gapMs: Int = 0) {
        val sound = withContext(Dispatchers.IO) {
            parts.filter { it.length() > 0 }.map { it.readBytes() }
                .reduceOrNull { a, b -> a + Pcm.bytes(Pcm.silence(gapMs)) + b }
        } ?: return
        playPcm(sound)
    }

    /** Plays raw 16 kHz 16-bit mono PCM bytes on the phone speaker until done or cancelled. */
    suspend fun playPcm(sound: ByteArray) {
        if (sound.isEmpty()) return
        val track = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(Pcm.RATE).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setTransferMode(AudioTrack.MODE_STATIC)
            .setBufferSizeInBytes(sound.size)
            .build()
        try {
            track.write(sound, 0, sound.size)
            track.play()
            delay(sound.size / 2 * 1_000L / Pcm.RATE + 150)
        } finally {
            // stopped early when the screen goes or another line starts: the coroutine is cancelled
            runCatching { track.stop() }
            track.release()
        }
    }
}
