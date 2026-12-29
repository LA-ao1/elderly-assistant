package com.elderly.assistant.voice

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.core.content.ContextCompat
import com.elderly.assistant.core.network.ApiResult
import com.elderly.assistant.core.network.ElderlyApiService
import com.elderly.assistant.core.network.safeApiCall
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.Locale
import kotlin.coroutines.resume

/**
 * Default [VoiceAssistantController] implementation (spec §3.3.1, ticket 012):
 * - Records 16kHz mono WAV (<= 10s + auto silence cutoff)
 * - Uploads to `POST /api/v1/asr/recognize` (3s timeout degradation)
 * - Automatically degrades to system [SpeechRecognizer] when offline / cloud ASR fails
 * - Matches offline keyword dictionary first, then `POST /api/v1/guide/intent`
 */
class DefaultVoiceAssistantController(
    context: Context,
    private val apiServiceProvider: () -> ElderlyApiService,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
    private val asrTimeoutMs: Long = DEFAULT_ASR_TIMEOUT_MS,
) : VoiceAssistantController {

    private val appContext = context.applicationContext
    private val recorder = WavAudioRecorder()

    private val _isListening = MutableStateFlow(false)
    override val isListening: StateFlow<Boolean> = _isListening.asStateFlow()

    private var activeJob: Job? = null
    private var activeRecognizer: SpeechRecognizer? = null

    override fun matchOfflineKeywords(utterance: String): String? =
        OfflineKeywordMatcher.match(utterance)

    override fun startListening(
        onResult: (VoiceIntentResult) -> Unit,
        onError: (String) -> Unit,
    ) {
        if (!hasAudioPermission()) {
            onError("请先在权限体检中开启麦克风权限")
            return
        }

        // Toggle behavior: if already recording, request graceful early stop so audio gets processed.
        if (_isListening.value) {
            recorder.requestStop()
            return
        }

        activeJob?.cancel()
        activeJob = scope.launch {
            _isListening.value = true
            try {
                val audio = recorder.record()
                _isListening.value = false

                val cloudText = if (audio.wavBytes.size > 44) {
                    recognizeViaCloudAsr(audio.wavBytes)
                } else {
                    null
                }

                val recognizedText = cloudText?.takeIf { it.isNotBlank() }
                    ?: recognizeViaSystemSpeechRecognizer()

                if (recognizedText.isNullOrBlank()) {
                    onError("没听清您说什么，点下面的大图标也一样哦")
                    return@launch
                }

                val resolver = VoiceIntentResolver(apiServiceProvider())
                val intentResult = resolver.resolve(recognizedText)
                onResult(intentResult)
            } catch (_: CancellationException) {
                _isListening.value = false
            } catch (t: Throwable) {
                _isListening.value = false
                // Last-resort fallback to system recognizer if AudioRecord failed (e.g. emulator).
                val systemText = runCatching { recognizeViaSystemSpeechRecognizer() }.getOrNull()
                if (!systemText.isNullOrBlank()) {
                    val resolver = VoiceIntentResolver(apiServiceProvider())
                    onResult(resolver.resolve(systemText))
                } else {
                    onError(t.message ?: "没听清您说什么，点下面的大图标也一样哦")
                }
            }
        }
    }

    override fun stopListening() {
        recorder.requestStop()
        activeJob?.cancel()
        activeJob = null
        releaseRecognizer()
        _isListening.value = false
    }

    private fun hasAudioPermission(): Boolean =
        ContextCompat.checkSelfPermission(appContext, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    private suspend fun recognizeViaCloudAsr(wavBytes: ByteArray): String? {
        return withTimeoutOrNull(asrTimeoutMs) {
            val part = MultipartBody.Part.createFormData(
                name = "audio",
                filename = "elder_voice.wav",
                body = wavBytes.toRequestBody("audio/wav".toMediaType()),
            )
            when (val res = safeApiCall { apiServiceProvider().recognizeSpeech(part) }) {
                is ApiResult.Success -> res.data.text.trim()
                else -> null
            }
        }
    }

    private suspend fun recognizeViaSystemSpeechRecognizer(): String? = withContext(Dispatchers.Main) {
        if (!SpeechRecognizer.isRecognitionAvailable(appContext)) {
            return@withContext null
        }

        withTimeoutOrNull(SYSTEM_SR_TIMEOUT_MS) {
            suspendCancellableCoroutine { cont ->
                releaseRecognizer()
                val recognizer = SpeechRecognizer.createSpeechRecognizer(appContext)
                activeRecognizer = recognizer

                recognizer.setRecognitionListener(object : RecognitionListener {
                    override fun onReadyForSpeech(params: Bundle?) = Unit
                    override fun onBeginningOfSpeech() = Unit
                    override fun onRmsChanged(rmsdB: Float) = Unit
                    override fun onBufferReceived(buffer: ByteArray?) = Unit
                    override fun onEndOfSpeech() = Unit
                    override fun onPartialResults(partialResults: Bundle?) = Unit
                    override fun onEvent(eventType: Int, params: Bundle?) = Unit

                    override fun onError(error: Int) {
                        releaseRecognizer()
                        if (cont.isActive) cont.resume(null)
                    }

                    override fun onResults(results: Bundle?) {
                        val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        val best = matches?.firstOrNull()?.trim()
                        releaseRecognizer()
                        if (cont.isActive) cont.resume(best)
                    }
                })

                val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                    putExtra(
                        RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                        RecognizerIntent.LANGUAGE_MODEL_FREE_FORM,
                    )
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.CHINA.toLanguageTag())
                    putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
                    putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                }

                cont.invokeOnCancellation {
                    releaseRecognizer()
                }

                runCatching {
                    recognizer.startListening(intent)
                }.onFailure {
                    releaseRecognizer()
                    if (cont.isActive) cont.resume(null)
                }
            }
        }
    }

    private fun releaseRecognizer() {
        runCatching {
            activeRecognizer?.cancel()
            activeRecognizer?.destroy()
        }
        activeRecognizer = null
    }

    companion object {
        // Ticket 012: cloud ASR timeout <= 3s before fallback degradation.
        const val DEFAULT_ASR_TIMEOUT_MS = 3_000L
        private const val SYSTEM_SR_TIMEOUT_MS = 5_000L
    }
}
