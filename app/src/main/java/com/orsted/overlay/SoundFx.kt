package com.orsted.overlay

import android.media.AudioManager
import android.media.ToneGenerator

class SoundFx(private val prefs: Prefs) {
    private var tg: ToneGenerator? = null

    fun play(type: String) {
        if (prefs.useSmoothMode || prefs.useLiteMode) return
        try {
            if (tg == null) tg = ToneGenerator(AudioManager.STREAM_MUSIC, 55)
            val tone = when (type) {
                "capture" -> ToneGenerator.TONE_PROP_ACK
                "castle" -> ToneGenerator.TONE_PROP_BEEP2
                "check" -> ToneGenerator.TONE_CDMA_ALERT_CALL_GUARD
                "checkmate" -> ToneGenerator.TONE_CDMA_ABBR_ALERT
                else -> ToneGenerator.TONE_PROP_BEEP
            }
            val dur = if (type == "checkmate") 250 else 70
            tg?.startTone(tone, dur)
        } catch (_: Exception) {}
    }

    fun release() {
        try { tg?.release() } catch (_: Exception) {}
        tg = null
    }
}
