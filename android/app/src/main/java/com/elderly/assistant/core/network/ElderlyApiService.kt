package com.elderly.assistant.core.network

import okhttp3.MultipartBody
import retrofit2.http.Body
import retrofit2.http.DELETE
import retrofit2.http.GET
import retrofit2.http.Multipart
import retrofit2.http.PATCH
import retrofit2.http.POST
import retrofit2.http.Part
import retrofit2.http.Path
import retrofit2.http.Query

/**
 * Full Retrofit API contract matching docs/spec.md Section 5 (/api/v1 prefix).
 */
interface ElderlyApiService {

    // ---- Health ----

    @GET("api/v1/health")
    suspend fun health(): ApiResponse<HealthData>

    // ---- Auth & Care Binding ----

    @POST("api/v1/auth/register")
    suspend fun register(@Body body: RegisterRequest): ApiResponse<AuthResponse>

    @POST("api/v1/auth/login")
    suspend fun login(@Body body: LoginRequest): ApiResponse<AuthResponse>

    @POST("api/v1/family/bind-code")
    suspend fun createBindCode(@Body body: BindCodeRequest): ApiResponse<BindCodeResponse>

    @POST("api/v1/elder/bind")
    suspend fun bindElderDevice(@Body body: ElderBindRequest): ApiResponse<ElderBindResponse>

    @POST("api/v1/elder/heartbeat")
    suspend fun sendHeartbeat(@Body body: HeartbeatRequest): ApiResponse<HeartbeatResponse>

    @GET("api/v1/family/overview")
    suspend fun getFamilyOverview(): ApiResponse<FamilyOverviewResponse>

    @PATCH("api/v1/family/guard-pin")
    suspend fun updateGuardPin(@Body body: UpdateGuardPinRequest): ApiResponse<UpdateGuardPinResponse>

    @DELETE("api/v1/family/devices/{id}")
    suspend fun unbindDevice(@Path("id") deviceId: String): ApiResponse<DeleteDeviceResponse>

    // ---- Fraud Protection & Rule Hot-Update ----

    @GET("api/v1/rules/latest")
    suspend fun getLatestRules(@Query("version") currentVersion: Int): ApiResponse<LatestRulesResponse>

    @POST("api/v1/fraud/review")
    suspend fun reviewFraud(@Body body: FraudReviewRequest): ApiResponse<FraudReviewResponse>

    @POST("api/v1/alerts")
    suspend fun reportAlert(@Body body: CreateAlertRequest): ApiResponse<CreateAlertResponse>

    @GET("api/v1/alerts")
    suspend fun listAlerts(
        @Query("status") status: String? = null,
        @Query("limit") limit: Int? = null,
    ): ApiResponse<AlertListResponse>

    @PATCH("api/v1/alerts/{id}/ack")
    suspend fun acknowledgeAlert(@Path("id") alertId: String): ApiResponse<AckAlertResponse>

    // ---- Utility Bills ----

    @POST("api/v1/bills")
    suspend fun createBill(@Body body: CreateBillRequest): ApiResponse<BillSingleResponse>

    @GET("api/v1/bills")
    suspend fun listBills(@Query("status") status: String? = null): ApiResponse<BillListResponse>

    @PATCH("api/v1/bills/{id}/status")
    suspend fun updateBillStatus(
        @Path("id") billId: String,
        @Body body: UpdateBillStatusRequest,
    ): ApiResponse<BillSingleResponse>

    // ---- Voice ASR & Guide AI Gateway ----

    @Multipart
    @POST("api/v1/asr/recognize")
    suspend fun recognizeSpeech(@Part audio: MultipartBody.Part): ApiResponse<AsrRecognizeResponse>

    @POST("api/v1/guide/intent")
    suspend fun resolveGuideIntent(@Body body: GuideIntentRequest): ApiResponse<GuideIntentResponse>

    @POST("api/v1/guide/fallback")
    suspend fun requestGuideFallback(@Body body: GuideFallbackRequest): ApiResponse<GuideFallbackResponse>

    // ---- Family Realtime Sync & News ----

    @GET("api/v1/family/sync")
    suspend fun syncFamily(@Query("since") sinceTimestampMs: Long): ApiResponse<FamilySyncResponse>

    @GET("api/v1/news")
    suspend fun listNews(
        @Query("category") category: String? = null,
        @Query("limit") limit: Int? = null,
    ): ApiResponse<NewsListResponse>
}
