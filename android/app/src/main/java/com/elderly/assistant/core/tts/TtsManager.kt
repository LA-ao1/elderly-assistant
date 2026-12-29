package com.elderly.assistant.core.tts

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue

/**
 * Elder-friendly offline-first TTS interface.
 */
interface TtsSpeaker {
    val isReady: StateFlow<Boolean>
    val isSpeaking: StateFlow<Boolean>

    fun speak(text: String, interrupt: Boolean = true)
    fun stop()
    fun setSpeechRate(rate: Float)
    fun shutdown()
}

/**
 * Android [TextToSpeech] manager tuned for elderly users (slower clear pace, queue/interrupt,
 * buffered utterances before engine init completes, and clean lifecycle shutdown).
 */
class AndroidTtsManager(
    context: Context,
    initialSpeechRate: Float = DEFAULT_ELDER_SPEECH_RATE,
) : TtsSpeaker {

    private data class PendingUtterance(
        val text: String,
        val interrupt: Boolean,
    )

    private val appContext = context.applicationContext
    private val pendingQueue = ConcurrentLinkedQueue<PendingUtterance>()

    private val _isReady = MutableStateFlow(false)
    override val isReady: StateFlow<Boolean> = _isReady.asStateFlow()

    private val _isSpeaking = MutableStateFlow(false)
    override val isSpeaking: StateFlow<Boolean> = _isSpeaking.asStateFlow()

    @Volatile
    private var speechRate: Float = initialSpeechRate.coerceIn(MIN_SPEECH_RATE, MAX_SPEECH_RATE)

    @Volatile
    private var isShutdown: Boolean = false

    private var engine: TextToSpeech? = null

    init {
        engine = TextToSpeech(appContext) { status ->
            if (isShutdown) return@TextToSpeech
            if (status == TextToSpeech.SUCCESS) {
                val tts = engine ?: return@TextToSpeech
                val langResult = tts.setLanguage(Locale.CHINA)
                if (langResult == TextToSpeech.LANG_MISSING_DATA ||
                    langResult == TextToSpeech.LANG_NOT_SUPPORTED
                ) {
                    tts.setLanguage(Locale.CHINESE)
                }
                tts.setSpeechRate(speechRate)
                tts.setPitch(1.0f)
                tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {
                        _isSpeaking.value = true
                    }

                    override fun onDone(utteranceId: String?) {
                        _isSpeaking.value = false
                    }

                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) {
                        _isSpeaking.value = false
                    }

                    override fun onError(utteranceId: String?, errorCode: Int) {
                        _isSpeaking.value = false
                    }
                })
                _isReady.value = true
                flushPending()
            }
        }
    }

    override fun speak(text: String, interrupt: Boolean) {
        val cleaned = text.trim()
        if (cleaned.isEmpty() || isShutdown) return

        val tts = engine
        if (!_isReady.value || tts == null) {
            if (interrupt) {
                pendingQueue.clear()
            }
            pendingQueue.offer(PendingUtterance(cleaned, interrupt))
            return
        }

        val queueMode = if (interrupt) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
        val utteranceId = "utt_${UUID.randomUUID()}"
        tts.speak(cleaned, queueMode, null, utteranceId)
    }

    override fun stop() {
        pendingQueue.clear()
        engine?.stop()
        _isSpeaking.value = false
    }

    override fun setSpeechRate(rate: Float) {
        val clamped = rate.coerceIn(MIN_SPEECH_RATE, MAX_SPEECH_RATE)
        speechRate = clamped
        if (_isReady.value) {
            engine?.setSpeechRate(clamped)
        }
    }

    override fun shutdown() {
        if (isShutdown) return
        isShutdown = true
        pendingQueue.clear()
        _isReady.value = false
        _isSpeaking.value = false
        engine?.stop()
        engine?.shutdown()
        engine = null
    }

    private fun flushPending() {
        while (true) {
            val next = pendingQueue.poll() ?: break
            speak(next.text, next.interrupt)
        }
    }

    companion object {
        const val DEFAULT_ELDER_SPEECH_RATE = 0.85f
        const val MIN_SPEECH_RATE = 0.6f
        const val MAX_SPEECH_RATE = 1.3f
    }
}

/**
 * No-op [TtsSpeaker] for tests and previews.
 */
class NoOpTtsSpeaker : TtsSpeaker {
    private val _isReady = MutableStateFlow(true)
    override val isReady: StateFlow<Boolean> = _isReady.asStateFlow()

    private val _isSpeaking = MutableStateFlow(false)
    override val isSpeaking: StateFlow<Boolean> = _isSpeaking.asStateFlow()

    val spokenHistory: MutableList<String> = mutableListOf()

    override fun speak(text: String, interrupt: Boolean) {
        val cleaned = text.trim()
        if (cleaned.isNotEmpty()) {
            spokenHistory.add(cleaned)
        }
    }

    override fun stop() {
        _isSpeaking.value = false
    }

    override fun setSpeechRate(rate: Float) = Unit

    override fun shutdown() {
        _isReady.value = false
        _isSpeaking.value = false
    }
}
