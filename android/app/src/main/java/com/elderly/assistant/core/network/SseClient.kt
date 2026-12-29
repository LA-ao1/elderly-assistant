package com.elderly.assistant.core.network

import com.elderly.assistant.core.storage.SessionStore
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.sse.EventSource
import okhttp3.sse.EventSourceListener
import okhttp3.sse.EventSources

sealed class FamilySseEvent {
    data object Connected : FamilySseEvent()
    data class NewAlert(val rawJson: String) : FamilySseEvent()
    data class NewBill(val rawJson: String) : FamilySseEvent()
    data class BindSuccess(val rawJson: String) : FamilySseEvent()
    data class Heartbeat(val rawData: String) : FamilySseEvent()
    data class Unknown(val type: String?, val rawData: String) : FamilySseEvent()
    data class Disconnected(val cause: Throwable?) : FamilySseEvent()
}

/**
 * OkHttp SSE client for `GET /api/v1/family/events/stream` (spec §5.2).
 */
class FamilySseClient(
    private val sseOkHttpClient: OkHttpClient,
    private val baseUrlProvider: () -> String,
    private val tokenProvider: () -> String?,
) {
    constructor(
        sseOkHttpClient: OkHttpClient,
        sessionStore: SessionStore,
    ) : this(
        sseOkHttpClient = sseOkHttpClient,
        baseUrlProvider = { sessionStore.serverBaseUrl },
        tokenProvider = { sessionStore.activeAuthToken() },
    )

    fun observeEvents(): Flow<FamilySseEvent> = callbackFlow {
        val baseUrl = baseUrlProvider().trim().removeSuffix("/")
        val requestBuilder = Request.Builder()
            .url("$baseUrl/api/v1/family/events/stream")
            .header("Accept", "text/event-stream")
            .header("Cache-Control", "no-cache")

        tokenProvider()?.trim()?.takeIf { it.isNotEmpty() }?.let { token ->
            requestBuilder.header(AuthInterceptor.HEADER_AUTHORIZATION, "Bearer $token")
        }

        val factory = EventSources.createFactory(sseOkHttpClient)
        val listener = object : EventSourceListener() {
            override fun onOpen(eventSource: EventSource, response: Response) {
                trySend(FamilySseEvent.Connected)
            }

            override fun onEvent(
                eventSource: EventSource,
                id: String?,
                type: String?,
                data: String,
            ) {
                val event = when (type?.uppercase()) {
                    "NEW_ALERT" -> FamilySseEvent.NewAlert(data)
                    "NEW_BILL" -> FamilySseEvent.NewBill(data)
                    "BIND_SUCCESS" -> FamilySseEvent.BindSuccess(data)
                    "HEARTBEAT" -> FamilySseEvent.Heartbeat(data)
                    else -> FamilySseEvent.Unknown(type, data)
                }
                trySend(event)
            }

            override fun onClosed(eventSource: EventSource) {
                trySend(FamilySseEvent.Disconnected(null))
                close()
            }

            override fun onFailure(
                eventSource: EventSource,
                t: Throwable?,
                response: Response?,
            ) {
                val failure = t ?: IllegalStateException("SSE failed with HTTP ${response?.code}")
                trySend(FamilySseEvent.Disconnected(failure))
                close()
            }
        }

        val source = factory.newEventSource(requestBuilder.build(), listener)
        awaitClose {
            source.cancel()
        }
    }
}
