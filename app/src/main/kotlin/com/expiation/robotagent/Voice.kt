package com.expiation.robotagent

import android.content.Context
import android.media.AudioAttributes
import android.speech.tts.TextToSpeech
import java.util.Locale

/**
 * R13 with Android's own text-to-speech: Google TTS with an offline en-US voice is on the
 * unit [TESTED 2026-11-05]. Whether it actually speaks is runbook row 10.
 */
class Voice(context: Context, private val onStatus: (String) -> Unit) {
    @Volatile private var ready = false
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
        tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, text.hashCode().toString())
    }

    fun shutdown() = tts.shutdown()

    // The wording itself is in core (`Say` in Signage.kt), tested with the signs.
}
