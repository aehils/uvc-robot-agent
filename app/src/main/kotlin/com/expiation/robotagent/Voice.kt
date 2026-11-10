package com.expiation.robotagent

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.speech.tts.TextToSpeech
import java.util.Locale

/**
 * R13 with Android's own text-to-speech: Google TTS with an offline en-US voice is on the
 * unit [TESTED 2026-11-05]. Whether it actually speaks is runbook row 10.
 *
 * It speaks as an alarm, so its loudness is the alarm stream's. Before each line that stream is
 * set to [volume] percent of its range (the phone's setting, floored in core): whatever someone
 * last left the robot's volume at, a warning comes out at the set level. At the unit's max it
 * was too loud in a hallway (2026-11-09).
 */
class Voice(context: Context, private val volume: () -> Int, private val onStatus: (String) -> Unit) {
    @Volatile private var ready = false
    private val audio: AudioManager? = context.getSystemService(AudioManager::class.java)
    private val tts: TextToSpeech = TextToSpeech(context.applicationContext) { status ->
        ready = status == TextToSpeech.SUCCESS
        if (ready) {
            val r = tts.setLanguage(Locale.US)
            tts.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build())
            onStatus(if (r >= TextToSpeech.LANG_AVAILABLE) "ready (${tts.defaultEngine})" else "no English voice ($r)")
        } else onStatus("text-to-speech failed to start ($status)")
    }

    fun speak(text: String) {
        if (!ready) { onStatus("not ready: \"$text\""); return }
        applyVolume()
        tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, text.hashCode().toString())
    }

    private fun applyVolume() {
        val a = audio ?: return
        val max = a.getStreamMaxVolume(AudioManager.STREAM_ALARM)
        val want = stepFor(volume(), max)
        if (a.getStreamVolume(AudioManager.STREAM_ALARM) == want) return
        runCatching { a.setStreamVolume(AudioManager.STREAM_ALARM, want, 0) }
            .onFailure { onStatus("couldn't set the volume: ${it.message}") }
    }

    fun shutdown() = tts.shutdown()

    companion object {
        const val TEST_LINE = "This is the robot agent speaking. Voice test."

        /** [percent] of a stream with steps 0..[max], rounded, never 0: a set volume is never mute. */
        fun stepFor(percent: Int, max: Int): Int = ((max * percent.coerceIn(0, 100) + 50) / 100).coerceIn(1, maxOf(1, max))
    }

    // The wording itself is in core (`Say` in Signage.kt), tested with the signs.
}
