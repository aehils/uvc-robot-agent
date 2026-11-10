package com.expiation.robotagent

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.io.File
import java.util.Locale

/**
 * R13 with Android's own text-to-speech: Google TTS with an offline en-US voice is on the
 * unit [TESTED 2026-11-05].
 *
 * It must be working (decided 2026-11-10): until the engine starts it tries again every
 * [RETRY_MS] (at boot the speech service may not be ready yet), and once running it checks itself
 * every [CHECK_MS] by rendering a short line to a file, starting the engine again if that fails.
 *
 * It speaks as an alarm, so its loudness is the alarm stream's. Before each line that stream is
 * set to [volume] percent of its range (the phone's setting, floored in core).
 */
class Voice(context: Context, private val volume: () -> Int, private val onStatus: (String) -> Unit) {
    private val app = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val audio: AudioManager? = app.getSystemService(AudioManager::class.java)
    private val probe = File(app.cacheDir, "voice-check.wav")
    @Volatile private var ready = false
    @Volatile private var stopped = false
    private var tts: TextToSpeech? = null
    private var checking: String? = null

    init { main.post { open() } }

    /** The engine, new. Called again whenever it isn't running or failed a check. */
    private fun open() {
        if (stopped) return
        ready = false
        runCatching { tts?.shutdown() }
        tts = TextToSpeech(app) { status -> main.post { onInit(status) } }
    }

    private fun onInit(status: Int) {
        val t = tts ?: return
        if (status != TextToSpeech.SUCCESS) {
            onStatus("text-to-speech didn't start ($status): trying again in ${RETRY_MS / 1000} s")
            main.postDelayed({ open() }, RETRY_MS)
            return
        }
        val lang = t.setLanguage(Locale.US)
        if (lang < TextToSpeech.LANG_AVAILABLE) {
            onStatus("no English voice ($lang): trying again in ${RETRY_MS / 1000} s")
            main.postDelayed({ open() }, RETRY_MS)
            return
        }
        t.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build())
        t.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) {}
            override fun onDone(id: String?) { if (id != null && id == checking) main.post { checked(true) } }
            @Deprecated("Deprecated in Java") override fun onError(id: String?) { if (id != null && id == checking) main.post { checked(false) } }
            override fun onError(id: String?, code: Int) { if (id != null && id == checking) main.post { checked(false) } }
        })
        ready = true
        onStatus("ready (${t.defaultEngine})")
        main.removeCallbacks(check)
        main.postDelayed(check, CHECK_MS)
    }

    /** Every [CHECK_MS]: can the engine still make speech? Rendered to a file, so nobody hears it. */
    private val check = Runnable {
        val t = tts
        if (stopped) return@Runnable
        if (t == null || !ready) { open(); return@Runnable }
        val id = "check-${System.currentTimeMillis()}"
        checking = id
        val r = runCatching { t.synthesizeToFile("Check.", null, probe, id) }.getOrDefault(TextToSpeech.ERROR)
        if (r != TextToSpeech.SUCCESS) { checked(false); return@Runnable }
        main.postDelayed({ if (checking == id) checked(false) }, CHECK_TIMEOUT_MS)
    }

    private fun checked(ok: Boolean) {
        checking = null
        runCatching { probe.delete() }
        if (ok) {
            main.removeCallbacks(check)
            main.postDelayed(check, CHECK_MS)
        } else {
            onStatus("text-to-speech stopped working: starting it again")
            open()
        }
    }

    /**
     * [urgent] (the lamp warnings): the newest line cuts off whatever is being said, since the
     * lamps' state now matters more. Other lines (charging, the volume test) wait their turn.
     */
    fun speak(text: String, urgent: Boolean = true) {
        val t = tts
        if (!ready || t == null) {
            onStatus("not ready: \"$text\"")
            main.post { if (!ready) open() }
            return
        }
        applyVolume()
        val r = t.speak(text, if (urgent) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD, null, text.hashCode().toString())
        if (r != TextToSpeech.SUCCESS) { onStatus("couldn't speak: starting text-to-speech again"); main.post { open() } }
    }

    private fun applyVolume() {
        val a = audio ?: return
        val max = a.getStreamMaxVolume(AudioManager.STREAM_ALARM)
        val want = stepFor(volume(), max)
        if (a.getStreamVolume(AudioManager.STREAM_ALARM) == want) return
        runCatching { a.setStreamVolume(AudioManager.STREAM_ALARM, want, 0) }
            .onFailure { onStatus("couldn't set the volume: ${it.message}") }
    }

    fun shutdown() {
        stopped = true
        main.removeCallbacksAndMessages(null)
        runCatching { tts?.shutdown() }
    }

    companion object {
        const val TEST_LINE = "This is the robot agent speaking. Voice test."
        const val RETRY_MS = 15_000L
        const val CHECK_MS = 60 * 60_000L
        const val CHECK_TIMEOUT_MS = 20_000L

        /** [percent] of a stream with steps 0..[max], rounded, never 0: a set volume is never mute. */
        fun stepFor(percent: Int, max: Int): Int = ((max * percent.coerceIn(0, 100) + 50) / 100).coerceIn(1, maxOf(1, max))
    }

    // The wording itself is in core (`Say` in Signage.kt), tested with the signs.
}
