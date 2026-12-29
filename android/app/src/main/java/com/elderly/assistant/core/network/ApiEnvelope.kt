package com.elderly.assistant.core.network

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import retrofit2.HttpException
import java.io.IOException

/**
 * Standard backend error codes (spec §5.1).
 */
object ApiErrorCode {
    const val SUCCESS = 0
    const val VALIDATION_ERROR = 40001
    const val UNAUTHORIZED = 40101
    const val FORBIDDEN = 40301
    const val NOT_FOUND = 40401
    const val CONFLICT = 40901
    const val UPSTREAM_AI_ERROR = 50201
}

/**
 * Unified backend response envelope (spec §5.1):
 * { "code": 0, "message": "ok", "data": {}, "request_id": "req_..." }
 */
@Serializable
data class ApiResponse<T>(
    val code: Int,
    val message: String,
    val data: T? = null,
    @SerialName("request_id") val requestId: String? = null,
) {
    val isSuccess: Boolean
        get() = code == ApiErrorCode.SUCCESS && data != null
}

sealed class ApiResult<out T> {
    data class Success<T>(
        val data: T,
        val requestId: String? = null,
    ) : ApiResult<T>()

    data class ApiError(
        val code: Int,
        val message: String,
        val requestId: String? = null,
        val httpStatus: Int? = null,
    ) : ApiResult<Nothing>()

    data class NetworkError(
        val cause: Throwable,
        val message: String = cause.message ?: "网络连接失败",
    ) : ApiResult<Nothing>()
}

private val errorJson = Json { ignoreUnknownKeys = true }

suspend fun <T> safeApiCall(call: suspend () -> ApiResponse<T>): ApiResult<T> {
    return try {
        val response = call()
        if (response.code == ApiErrorCode.SUCCESS && response.data != null) {
            ApiResult.Success(data = response.data, requestId = response.requestId)
        } else {
            ApiResult.ApiError(
                code = response.code,
                message = response.message,
                requestId = response.requestId,
            )
        }
    } catch (http: HttpException) {
        val rawBody = runCatching { http.response()?.errorBody()?.string() }.getOrNull()
        val parsed = rawBody?.let {
            runCatching { errorJson.decodeFromString<ApiResponse<Unit>>(it) }.getOrNull()
        }
        ApiResult.ApiError(
            code = parsed?.code ?: http.code(),
            message = parsed?.message ?: (http.message() ?: "HTTP ${http.code()}"),
            requestId = parsed?.requestId,
            httpStatus = http.code(),
        )
    } catch (io: IOException) {
        ApiResult.NetworkError(cause = io)
    } catch (t: Throwable) {
        ApiResult.NetworkError(cause = t)
    }
}
