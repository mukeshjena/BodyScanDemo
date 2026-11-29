package com.p2m.bodyscan.scan

import android.content.Context
import android.speech.tts.TextToSpeech
import java.util.Locale

/**
 * Thin TextToSpeech wrapper. Create with the Activity/application context, call [shutdown] when done
 * (the Compose screen does it in a DisposableEffect). Speech is queued until the engine is ready; texts come from
 * string resources via the caller.
 */
class VoicePrompter(context: Context, enabled: Boolean) {
    @Volatile var enabled: Boolean = enabled
        set(value) {
            field = value
            if (!value) runCatching { tts?.stop() }
        }

    private var tts: TextToSpeech? = null
    private var ready = false
    private var pending: String? = null
    private var lastSpoken: String? = null

    init {
        tts = TextToSpeech(context.applicationContext) { status ->
            if (status == TextToSpeech.SUCCESS) {
                runCatching { tts?.language = Locale.getDefault() }
                ready = true
                pending?.let { speak(it) }
                pending = null
            }
        }
    }

    /** Speaks [text] (interrupting earlier speech). Repeats of the identical text are ignored unless [force]. */
    fun speak(text: String, force: Boolean = false) {
        if (!enabled) return
        if (!force && text == lastSpoken) return
        if (!ready) { pending = text; lastSpoken = text; return }
        lastSpoken = text
        runCatching { tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "scan-prompt") }
    }

    fun shutdown() {
        runCatching { tts?.stop(); tts?.shutdown() }
        tts = null
        ready = false
        pending = null
    }
}
