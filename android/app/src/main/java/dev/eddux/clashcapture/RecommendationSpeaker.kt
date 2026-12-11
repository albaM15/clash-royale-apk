package dev.eddux.clashcapture

import android.content.Context
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import java.util.Locale

class RecommendationSpeaker(context: Context) {
    private var tts: TextToSpeech? = null
    @Volatile private var ready = false
    @Volatile var muted = false
    private var lastSpoken = ""
    private var lastSpokenElapsedMs = 0L

    init {
        tts = TextToSpeech(context.applicationContext) { status ->
            if (status == TextToSpeech.SUCCESS) {
                val engine = tts ?: return@TextToSpeech
                val es = Locale("es", "ES")
                val res = engine.setLanguage(es)
                if (res == TextToSpeech.LANG_MISSING_DATA || res == TextToSpeech.LANG_NOT_SUPPORTED) {
                    engine.setLanguage(Locale("es", "MX"))
                }
                engine.setSpeechRate(1.1f)
                ready = true
            }
        }
    }

    fun speak(recommendation: String) {
        if (muted || !ready) return
        val normalized = recommendation.trim()
        if (normalized.isEmpty()) return

        val lower = normalized.lowercase(Locale.ROOT)
        if (lower == "wait" || lower == "esperar" || lower == "espera") return

        val now = SystemClock.elapsedRealtime()
        if (normalized.equals(lastSpoken, ignoreCase = true) && now - lastSpokenElapsedMs < 4000L) {
            return
        }

        lastSpoken = normalized
        lastSpokenElapsedMs = now
        tts?.speak(normalized, TextToSpeech.QUEUE_FLUSH, null, "cr-rec-$now")
    }

    fun stopSpeaking() {
        tts?.stop()
    }

    fun shutdown() {
        ready = false
        tts?.stop()
        tts?.shutdown()
        tts = null
    }
}
