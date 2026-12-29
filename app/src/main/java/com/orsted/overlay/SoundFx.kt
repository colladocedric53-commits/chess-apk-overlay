package com.orsted.overlay

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sin

class SoundFx(private val prefs: Prefs) {
    private val sampleRate = 22050
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val playing = AtomicBoolean(false)
    private val lastPlayAt = AtomicLong(0L)

    private val clips: Map<String, ShortArray> by lazy {
        mapOf(
            "move" to synth("triangle", 400.0, 0.25, 0.08),
            "capture" to synth("square", 250.0, 0.15, 0.12),
            "castle" to synth("sine", 500.0, 0.15, 0.08),
            "check" to synth("sawtooth", 800.0, 0.12, 0.15),
            "checkmate" to synth("sawtooth", 600.0, 0.20, 0.42)
        )
    }

    private fun synth(wave: String, freq: Double, startGain: Double, durSec: Double): ShortArray {
        val n = (sampleRate * durSec).toInt().coerceAtLeast(1)
        val out = ShortArray(n)
        val k = ln(0.001 / startGain) / durSec
        for (i in 0 until n) {
            val t = i.toDouble() / sampleRate
            val env = startGain * exp(k * t)
            val phase = (t * freq) % 1.0
            val raw = when (wave) {
                "triangle" -> 4.0 * kotlin.math.abs(phase - 0.5) - 1.0
                "square" -> if (phase < 0.5) 1.0 else -1.0
                "sawtooth" -> 2.0 * phase - 1.0
                else -> sin(2.0 * PI * phase)
            }
            val sample = (raw * env * 32767.0).toInt().coerceIn(-32767, 32767)
            out[i] = sample.toShort()
        }
        return out
    }

    fun play(type: String) {
        if (prefs.useSmoothMode || prefs.useLiteMode) return
        val now = System.currentTimeMillis()
        if (now - lastPlayAt.get() < 90L) return
        if (!playing.compareAndSet(false, true)) return
        lastPlayAt.set(now)

        val pcm = clips[type] ?: clips["move"] ?: run {
            playing.set(false)
            return
        }
        scope.launch {
            var track: AudioTrack? = null
            try {
                val byteSize = pcm.size * 2
                track = AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_GAME)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .build()
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(sampleRate)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build()
                    )
                    .setBufferSizeInBytes(byteSize)
                    .setTransferMode(AudioTrack.MODE_STATIC)
                    .build()
                track.write(pcm, 0, pcm.size)
                track.play()
                val sleepMs = ((pcm.size * 1000L) / sampleRate) + 25L
                Thread.sleep(sleepMs)
            } catch (_: Exception) {
            } finally {
                try { track?.stop() } catch (_: Exception) {}
                try { track?.release() } catch (_: Exception) {}
                playing.set(false)
            }
        }
    }

    fun release() {
        scope.cancel()
    }
}
