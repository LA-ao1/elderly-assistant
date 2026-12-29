package com.elderly.assistant.core.network

import com.elderly.assistant.BuildConfig
import com.elderly.assistant.core.storage.SessionStore
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import java.util.concurrent.TimeUnit

data class NetworkClients(
    val apiService: ElderlyApiService,
    val fraudReviewApiService: ElderlyApiService,
    val guideFallbackApiService: ElderlyApiService,
    val sseClient: FamilySseClient,
    val okHttpClient: OkHttpClient,
    val json: Json,
)

object NetworkClientFactory {

    private const val PLACEHOLDER_BASE_URL = "http://localhost/"

    val defaultJson: Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
        isLenient = true
    }

    fun create(
        sessionStore: SessionStore,
        enableHttpLogging: Boolean = BuildConfig.DEBUG,
    ): NetworkClients {
        val baseBuilder = OkHttpClient.Builder()
            .addInterceptor(DynamicBaseUrlInterceptor(sessionStore))
            .addInterceptor(AuthInterceptor(sessionStore))

        if (enableHttpLogging) {
            // BASIC level only so redacted/sensitive request bodies are never dumped to logcat.
            val logging = HttpLoggingInterceptor().apply {
                level = HttpLoggingInterceptor.Level.BASIC
            }
            baseBuilder.addInterceptor(logging)
        }

        val standardClient = baseBuilder
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .build()

        // Spec §3.5.2 & §6.1: Fraud LLM review hard timeout = 6s
        val fraudClient = standardClient.newBuilder()
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(6, TimeUnit.SECONDS)
            .writeTimeout(6, TimeUnit.SECONDS)
            .callTimeout(6, TimeUnit.SECONDS)
            .build()

        // Spec §3.3.5 & §6.1: SoM vision fallback hard timeout = 8s
        val guideFallbackClient = standardClient.newBuilder()
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .writeTimeout(8, TimeUnit.SECONDS)
            .callTimeout(8, TimeUnit.SECONDS)
            .build()

        // SSE long-lived connection (readTimeout = 0 for infinite stream)
        val sseClientOkHttp = baseBuilder
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()

        return NetworkClients(
            apiService = buildRetrofit(standardClient, defaultJson).create(ElderlyApiService::class.java),
            fraudReviewApiService = buildRetrofit(fraudClient, defaultJson).create(ElderlyApiService::class.java),
            guideFallbackApiService = buildRetrofit(guideFallbackClient, defaultJson).create(ElderlyApiService::class.java),
            sseClient = FamilySseClient(sseClientOkHttp, sessionStore),
            okHttpClient = standardClient,
            json = defaultJson,
        )
    }

    fun createForFixedBaseUrl(
        baseUrl: String,
        tokenProvider: () -> String? = { null },
    ): ElderlyApiService {
        val normalized = if (baseUrl.endsWith("/")) baseUrl else "$baseUrl/"
        val client = OkHttpClient.Builder()
            .addInterceptor(AuthInterceptor(tokenProvider))
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .writeTimeout(5, TimeUnit.SECONDS)
            .build()
        return buildRetrofit(client, defaultJson, normalized).create(ElderlyApiService::class.java)
    }

    private fun buildRetrofit(
        client: OkHttpClient,
        json: Json,
        baseUrl: String = PLACEHOLDER_BASE_URL,
    ): Retrofit {
        val contentType = "application/json; charset=UTF-8".toMediaType()
        return Retrofit.Builder()
            .baseUrl(baseUrl)
            .client(client)
            .addConverterFactory(json.asConverterFactory(contentType))
            .build()
    }
}
