package com.elderly.assistant.voice

import com.elderly.assistant.core.network.NetworkClientFactory
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class VoiceIntentTest {

    private lateinit var mockWebServer: MockWebServer

    @Before
    fun setUp() {
        mockWebServer = MockWebServer()
        mockWebServer.start()
    }

    @After
    fun tearDown() {
        mockWebServer.shutdown()
    }

    @Test
    fun offlineKeywordMatcher_matchesAllFourBuiltInScripts() {
        assertEquals(
            OfflineKeywordMatcher.SCRIPT_RED_PACKET,
            OfflineKeywordMatcher.match("我想给孙子发红包！"),
        )
        assertEquals(
            OfflineKeywordMatcher.SCRIPT_SCAN,
            OfflineKeywordMatcher.match("怎么打开微信扫一扫付钱？"),
        )
        assertEquals(
            OfflineKeywordMatcher.SCRIPT_VIDEO_CALL,
            OfflineKeywordMatcher.match("我要给女儿打视频"),
        )
        assertEquals(
            OfflineKeywordMatcher.SCRIPT_HOSPITAL_REGISTER,
            OfflineKeywordMatcher.match("帮我手机挂号看医生"),
        )
        assertNull(OfflineKeywordMatcher.match("明天天气怎么样"))
        assertNull(OfflineKeywordMatcher.match("   "))
    }

    @Test
    fun voiceIntentResolver_prioritizesOfflineKeywordsWithoutNetworkCall() = runBlocking {
        val api = NetworkClientFactory.createForFixedBaseUrl(mockWebServer.url("/").toString())
        val resolver = VoiceIntentResolver(apiService = api)

        val result = resolver.resolve("教我发红包")
        assertTrue(result is VoiceIntentResult.MatchedScript)
        assertEquals("wx_red_packet", (result as VoiceIntentResult.MatchedScript).scriptId)
        assertEquals(0, mockWebServer.requestCount)
    }

    @Test
    fun voiceIntentResolver_callsOnlineIntentAndMapsScriptAndFallback() = runBlocking {
        mockWebServer.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """{"code":0,"message":"ok","data":{"mode":"SCRIPT","script_id":"wx_video_call","task_goal":"微信视频通话"}}""",
                ),
        )
        mockWebServer.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """{"code":0,"message":"ok","data":{"mode":"FALLBACK","task_goal":"调整微信字体大小"}}""",
                ),
        )

        val api = NetworkClientFactory.createForFixedBaseUrl(mockWebServer.url("/").toString())
        val resolver = VoiceIntentResolver(apiService = api)

        val scriptResult = resolver.resolve("我想见一下远方的外孙")
        assertTrue(scriptResult is VoiceIntentResult.MatchedScript)
        assertEquals("wx_video_call", (scriptResult as VoiceIntentResult.MatchedScript).scriptId)

        val fallbackResult = resolver.resolve("帮我把字调大一点")
        assertTrue(fallbackResult is VoiceIntentResult.FallbackGoal)
        assertEquals("调整微信字体大小", (fallbackResult as VoiceIntentResult.FallbackGoal).taskGoal)
    }

    @Test
    fun voiceIntentResolver_degradesGracefullyWhenServerUnavailable() = runBlocking {
        mockWebServer.enqueue(
            MockResponse().setResponseCode(502).setBody("""{"code":50201,"message":"upstream timeout"}"""),
        )

        val api = NetworkClientFactory.createForFixedBaseUrl(mockWebServer.url("/").toString())
        val resolver = VoiceIntentResolver(apiService = api)

        val result = resolver.resolve("帮我查一下公交车")
        assertTrue(result is VoiceIntentResult.Unrecognized)
        assertEquals("帮我查一下公交车", (result as VoiceIntentResult.Unrecognized).utterance)
    }

    @Test
    fun wavEncoder_generatesValid16kHzMonoHeader() {
        val pcm = ByteArray(320) { (it % 127).toByte() }
        val wav = WavEncoder.encodePcm16ToWav(pcm)

        assertEquals(44 + pcm.size, wav.size)
        assertEquals("RIFF", String(wav.copyOfRange(0, 4), Charsets.US_ASCII))
        assertEquals("WAVE", String(wav.copyOfRange(8, 12), Charsets.US_ASCII))
        assertEquals("data", String(wav.copyOfRange(36, 40), Charsets.US_ASCII))

        val header = ByteBuffer.wrap(wav, 0, 44).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(1.toShort(), header.getShort(22)) // mono
        assertEquals(16_000, header.getInt(24)) // 16kHz
        assertEquals(16.toShort(), header.getShort(34)) // 16-bit
        assertEquals(pcm.size, header.getInt(40))
    }

    @Test
    fun silenceDetector_cutsOffOnTrailingSilenceAndMaxDuration() {
        val detector = SilenceDetector(
            speechRmsThreshold = 500.0,
            trailingSilenceMs = 1_500L,
            initialNoSpeechTimeoutMs = 4_000L,
            maxDurationMs = 10_000L,
        )

        assertFalse(detector.shouldStop(elapsedMs = 300L, rms = 1200.0))
        assertTrue(detector.hasDetectedSpeech())
        assertFalse(detector.shouldStop(elapsedMs = 1_000L, rms = 100.0))
        assertFalse(detector.shouldStop(elapsedMs = 2_400L, rms = 80.0))
        assertTrue(detector.shouldStop(elapsedMs = 2_500L, rms = 50.0))

        // Continuous speech stops at 10s hard cap.
        val continuousDetector = SilenceDetector(maxDurationMs = 10_000L)
        assertFalse(continuousDetector.shouldStop(elapsedMs = 9_900L, rms = 2_000.0))
        assertTrue(continuousDetector.shouldStop(elapsedMs = 10_000L, rms = 2_000.0))
    }
}
