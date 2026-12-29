package com.elderly.assistant.voice

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.sqrt

/**
 * Pure PCM16 -> RIFF WAV encoder (16kHz mono 16-bit PCM) for JVM unit testing & ASR upload.
 */
object WavEncoder {
    const val SAMPLE_RATE_HZ = 16_000
    const val CHANNELS = 1
    const val BITS_PER_SAMPLE = 16

    fun encodePcm16ToWav(
        pcmData: ByteArray,
        sampleRate: Int = SAMPLE_RATE_HZ,
        channels: Int = CHANNELS,
        bitsPerSample: Int = BITS_PER_SAMPLE,
    ): ByteArray {
        val byteRate = sampleRate * channels * bitsPerSample / 8
        val blockAlign = (channels * bitsPerSample / 8).toShort()
        val dataSize = pcmData.size
        val chunkSize = 36 + dataSize

        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt(chunkSize)
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(16) // Subchunk1Size for PCM
            putShort(1) // AudioFormat = PCM
            putShort(channels.toShort())
            putInt(sampleRate)
            putInt(byteRate)
            putShort(blockAlign)
            putShort(bitsPerSample.toShort())
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(dataSize)
        }.array()

        return header + pcmData
    }

    fun computeRms(pcmShorts: ShortArray, length: Int): Double {
        if (length <= 0) return 0.0
        var sumSquares = 0.0
        for (i in 0 until length) {
            val v = pcmShorts[i].toDouble()
            sumSquares += v * v
        }
        return sqrt(sumSquares / length)
    }
}

/**
 * Pure voice-activity & silence cutoff detector (spec §3.3.1: max 10s + auto silence stop).
 */
class SilenceDetector(
    private val speechRmsThreshold: Double = DEFAULT_SPEECH_RMS_THRESHOLD,
    private val trailingSilenceMs: Long = DEFAULT_TRAILING_SILENCE_MS,
    private val initialNoSpeechTimeoutMs: Long = DEFAULT_INITIAL_NO_SPEECH_TIMEOUT_MS,
    private val maxDurationMs: Long = DEFAULT_MAX_DURATION_MS,
) {
    private var speechDetected: Boolean = false
    private var speechEndedAtMs: Long = -1L

    fun hasDetectedSpeech(): Boolean = speechDetected

    /**
     * Evaluates a frame at [elapsedMs] with amplitude [rms].
     * Returns true when recording should stop automatically.
     */
    fun shouldStop(elapsedMs: Long, rms: Double): Boolean {
        if (elapsedMs >= maxDurationMs) return true

        if (rms >= speechRmsThreshold) {
            speechDetected = true
            speechEndedAtMs = -1L
            return false
        }

        if (speechDetected) {
            if (speechEndedAtMs < 0L) {
                speechEndedAtMs = elapsedMs
            }
            return (elapsedMs - speechEndedAtMs) >= trailingSilenceMs
        }

        return elapsedMs >= initialNoSpeechTimeoutMs
    }

    companion object {
        const val DEFAULT_SPEECH_RMS_THRESHOLD = 550.0
        const val DEFAULT_TRAILING_SILENCE_MS = 1_500L
        const val DEFAULT_INITIAL_NO_SPEECH_TIMEOUT_MS = 4_500L
        const val DEFAULT_MAX_DURATION_MS = 10_000L
    }
}

data class RecordedAudio(
    val wavBytes: ByteArray,
    val durationMs: Long,
    val detectedSpeech: Boolean,
)

/**
 * Records 16kHz mono 16-bit PCM WAV via [AudioRecord] with max 10s duration & silence auto-cutoff.
 */
class WavAudioRecorder(
    private val maxDurationMs: Long = SilenceDetector.DEFAULT_MAX_DURATION_MS,
) {
    private val stopRequested = AtomicBoolean(false)

    fun requestStop() {
        stopRequested.set(true)
    }

    @SuppressLint("MissingPermission")
    suspend fun record(): RecordedAudio = withContext(Dispatchers.IO) {
        stopRequested.set(false)
        val minBuf = AudioRecord.getMinBufferSize(
            WavEncoder.SAMPLE_RATE_HZ,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        require(minBuf > 0) { "设备不支持 16kHz 录音" }

        val bufferSize = maxOf(minBuf * 2, 4096)
        val recorder = AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            WavEncoder.SAMPLE_RATE_HZ,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            bufferSize,
        )

        check(recorder.state == AudioRecord.STATE_INITIALIZED) {
            recorder.release()
            "麦克风初始化失败，请检查权限或重试"
        }

        val pcmOutput = ByteArrayOutputStream()
        val shortBuffer = ShortArray(1024)
        val detector = SilenceDetector(maxDurationMs = maxDurationMs)
        val startedAt = System.currentTimeMillis()

        try {
            recorder.startRecording()
            while (currentCoroutineContext().isActive && !stopRequested.get()) {
                val read = recorder.read(shortBuffer, 0, shortBuffer.size)
                if (read > 0) {
                    val byteBuffer = ByteBuffer.allocate(read * 2).order(ByteOrder.LITTLE_ENDIAN)
                    for (i in 0 until read) {
                        byteBuffer.putShort(shortBuffer[i])
                    }
                    pcmOutput.write(byteBuffer.array())

                    val elapsed = System.currentTimeMillis() - startedAt
                    val rms = WavEncoder.computeRms(shortBuffer, read)
                    if (detector.shouldStop(elapsed, rms)) {
                        break
                    }
                } else if (read < 0) {
                    break
                }
            }
        } finally {
            runCatching { recorder.stop() }
            runCatching { recorder.release() }
        }

        val durationMs = (System.currentTimeMillis() - startedAt).coerceAtLeast(0L)
        val wavBytes = WavEncoder.encodePcm16ToWav(pcmOutput.toByteArray())
        RecordedAudio(
            wavBytes = wavBytes,
            durationMs = durationMs,
            detectedSpeech = detector.hasDetectedSpeech(),
        )
    }
}
