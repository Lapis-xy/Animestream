package com.animestream.tv.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException

/**
 * Minimal HTTP implementation of [CloudSyncBackend], enabled only when the build defines
 * `animestream.syncBaseUrl` (BuildConfig.SYNC_BASE_URL):
 *   POST {base}/device/code  -> {device_code, user_code, verification_uri, expires_in, interval}
 *   POST {base}/device/token -> 200 {access_token, account_id, display_name} | 202/428 pending
 *   GET  {base}/sync         -> 200 application/gzip snapshot | 204/404 none
 *   PUT  {base}/sync         -> 2xx stored
 * Requests reuse the shared OkHttp client/pool and legacy TLS stack.
 */
class HttpCloudSyncBackend(
    baseUrl: String,
    private val client: OkHttpClient? = null,
) : CloudSyncBackend {

    private val root = baseUrl.trim().trimEnd('/')
    private val jsonType = "application/json; charset=utf-8".toMediaType()
    private val gzipType = "application/gzip".toMediaType()

    /** Resolved on the first IO call, so constructing the backend on the main thread is cheap. */
    private fun http(): OkHttpClient = client ?: HttpClient.base

    override suspend fun requestDeviceCode(): DeviceCodeChallenge = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url("$root/device/code")
            .post(JSONObject().toString().toRequestBody(jsonType))
            .header("Accept", "application/json")
            .header("User-Agent", AnimeUnityApi.USER_AGENT)
            .build()
        http().newCall(request).awaitResponse().use { response ->
            if (!response.isSuccessful) throw IOException("Device code HTTP ${response.code}")
            val o = JSONObject(response.body?.string().orEmpty())
            val deviceCode = o.optString("device_code")
            if (deviceCode.isBlank()) throw IOException("device_code mancante")
            DeviceCodeChallenge(
                deviceCode = deviceCode,
                userCode = o.optString("user_code"),
                verificationUrl = o.optString("verification_uri").ifBlank { o.optString("verification_url") },
                expiresInSec = o.optInt("expires_in", 600),
                intervalSec = o.optInt("interval", 5),
            )
        }
    }

    override suspend fun pollDeviceToken(deviceCode: String): DeviceTokenResult = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url("$root/device/token")
            .post(JSONObject().put("device_code", deviceCode).toString().toRequestBody(jsonType))
            .header("Accept", "application/json")
            .header("User-Agent", AnimeUnityApi.USER_AGENT)
            .build()
        http().newCall(request).awaitResponse().use { response ->
            when (response.code) {
                200 -> {
                    val o = JSONObject(response.body?.string().orEmpty())
                    val token = o.optString("access_token")
                    val accountId = o.optString("account_id")
                    if (token.isBlank() || accountId.isBlank()) {
                        DeviceTokenResult.Failed("Risposta di login non valida")
                    } else {
                        DeviceTokenResult.Authorized(
                            AuthSession(
                                accountId = accountId,
                                displayName = o.optString("display_name"),
                                token = token,
                                linkedAtMs = System.currentTimeMillis(),
                            )
                        )
                    }
                }
                202, 428 -> DeviceTokenResult.Pending()
                else -> DeviceTokenResult.Failed("Login HTTP ${response.code}")
            }
        }
    }

    override suspend fun downloadSnapshot(token: String): ByteArray? = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url("$root/sync")
            .get()
            .header("Authorization", "Bearer $token")
            .header("Accept", "application/gzip, application/json")
            .header("User-Agent", AnimeUnityApi.USER_AGENT)
            .build()
        http().newCall(request).awaitResponse().use { response ->
            when (response.code) {
                200 -> response.body?.bytes()
                204, 404 -> null
                else -> throw IOException("Download sync HTTP ${response.code}")
            }
        }
    }

    override suspend fun uploadSnapshot(token: String, gzipPayload: ByteArray): Boolean =
        withContext(Dispatchers.IO) {
            val request = Request.Builder()
                .url("$root/sync")
                .put(gzipPayload.toRequestBody(gzipType))
                .header("Authorization", "Bearer $token")
                .header("User-Agent", AnimeUnityApi.USER_AGENT)
                .build()
            http().newCall(request).awaitResponse().use { it.isSuccessful }
        }
}
