package com.elderly.assistant.core.network

import com.elderly.assistant.core.storage.SessionStore
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.Response

/**
 * Injects `Authorization: Bearer <token>` from [SessionStore] when available.
 */
class AuthInterceptor(
    private val tokenProvider: () -> String?,
) : Interceptor {

    constructor(sessionStore: SessionStore) : this(tokenProvider = { sessionStore.activeAuthToken() })

    override fun intercept(chain: Interceptor.Chain): Response {
        val original = chain.request()
        if (original.header(HEADER_AUTHORIZATION) != null) {
            return chain.proceed(original)
        }
        val token = tokenProvider()?.trim()
        if (token.isNullOrEmpty()) {
            return chain.proceed(original)
        }
        val authenticated = original.newBuilder()
            .header(HEADER_AUTHORIZATION, "Bearer $token")
            .build()
        return chain.proceed(authenticated)
    }

    companion object {
        const val HEADER_AUTHORIZATION = "Authorization"
    }
}

/**
 * Rewrites request scheme/host/port dynamically from [baseUrlProvider], allowing runtime
 * server URL changes (e.g. switching between emulator 10.0.2.2 and LAN IP) without recreating Retrofit.
 */
class DynamicBaseUrlInterceptor(
    private val baseUrlProvider: () -> String,
) : Interceptor {

    constructor(sessionStore: SessionStore) : this(baseUrlProvider = { sessionStore.serverBaseUrl })

    override fun intercept(chain: Interceptor.Chain): Response {
        val original = chain.request()
        val targetBase = baseUrlProvider().trim().removeSuffix("/").toHttpUrlOrNull()
            ?: return chain.proceed(original)

        val rebuiltUrl = original.url.newBuilder()
            .scheme(targetBase.scheme)
            .host(targetBase.host)
            .port(targetBase.port)
            .build()

        val updated = original.newBuilder()
            .url(rebuiltUrl)
            .build()
        return chain.proceed(updated)
    }
}
