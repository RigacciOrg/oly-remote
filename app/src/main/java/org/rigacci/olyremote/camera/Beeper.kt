package org.rigacci.olyremote.camera

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.util.Log
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin

/**
 * The self-timer's beeps, generated as sine waves so pitch and length are exact
 * (the stock ToneGenerator beeps all sound alike): a short [tick] on each of the
 * last seconds, a higher, longer [go] at zero, as the shot is triggered.
 * Played at the notification volume (silent mode: no beep). Main thread.
 */
class Beeper {
    private val tickTrack by lazy { track(TICK_HZ, TICK_MS) }
    private val goTrack by lazy { track(GO_HZ, GO_MS) }

    fun tick() = play(tickTrack)
    fun go() = play(goTrack)

    fun release() {
        listOf(tickTrackOrNull(), goTrackOrNull()).forEach { it?.release() }
    }

    private var tickBuilt = false
    private var goBuilt = false
    private fun tickTrackOrNull() = if (tickBuilt) tickTrack else null
    private fun goTrackOrNull() = if (goBuilt) goTrack else null

    private fun play(t: AudioTrack?) {
        if (t == null) return
        try {
            // A static track replays from the start after stop() + reloadStaticData().
            if (t.playState == AudioTrack.PLAYSTATE_PLAYING) t.stop()
            t.reloadStaticData()
            t.play()
        } catch (e: RuntimeException) {
            Log.w(TAG, "Beep not played: $e")
        }
    }

    /** One tone as a static track; null if audio is unavailable (the countdown still runs). */
    private fun track(hz: Double, ms: Int): AudioTrack? = try {
        if (hz == TICK_HZ) tickBuilt = true else goBuilt = true
        val pcm = sine(hz, ms)
        AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_NOTIFICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build(),
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(SAMPLE_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build(),
            )
            .setTransferMode(AudioTrack.MODE_STATIC)
            .setBufferSizeInBytes(pcm.size * 2)
            .build()
            .also { it.write(pcm, 0, pcm.size) }
    } catch (e: RuntimeException) {
        Log.w(TAG, "Beep unavailable: $e")
        null
    }

    companion object {
        private const val TAG = "OlyRemote"
        private const val SAMPLE_RATE = 44_100
        /** Countdown: 4, 3, 2, 1. */
        const val TICK_HZ = 1000.0
        const val TICK_MS = 150
        /** Zero: a fifth higher, four times longer (an octave, 2000 Hz, was too shrill). */
        const val GO_HZ = 1500.0
        const val GO_MS = 600
        private const val AMPLITUDE = 0.8
        /** Fade in/out, so the tone starts and stops without a click. */
        private const val FADE_MS = 8

        /** [ms] of a [hz] sine, 16-bit mono, with short fades at both ends. */
        fun sine(hz: Double, ms: Int): ShortArray {
            val n = SAMPLE_RATE * ms / 1000
            val fade = SAMPLE_RATE * FADE_MS / 1000
            return ShortArray(n) { i ->
                val envelope = min(1.0, min(i, n - 1 - i).toDouble() / fade)
                (sin(2 * PI * hz * i / SAMPLE_RATE) * AMPLITUDE * envelope * Short.MAX_VALUE).toInt().toShort()
            }
        }
    }
}
