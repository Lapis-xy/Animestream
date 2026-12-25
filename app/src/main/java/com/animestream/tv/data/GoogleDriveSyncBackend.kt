package com.animestream.tv.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException

/**
 * Google Drive implementation of [CloudSyncBackend] using the OAuth 2.0 device flow
 * ("TVs and Limited Input devices" client) and the `drive.file` scope, the only Drive scope
 * Google allows on the device flow.
 *
 * The snapshot lives in the user's own Drive as `animestream-sync.json.gz`, created by the
 * app. With `drive.file` the app can only see/change files it created itself, and every user
 * signs in with their own Google account so no server or paid service is involved.
 *
 * Endpoints (overridable for tests):
 *   POST {deviceCodeUrl} -> device_code / user_code / verification_url / expires_in / interval
 *   POST {tokenUrl}      -> device_code grant | refresh_token grant
 *   GET  {driveApi}/about?fields=user(...) for the account name shown in Settings
 *   GET  {driveApi}/files?q=name='animestream-sync.json.gz' and trashed=false
 *   GET  {driveApi}/files/{id}?alt=media
 *   PATCH/POST {uploadApi}/files... (media update / multipart create)
 *
 * Uploads use If-Match with the ETag seen on the last download; a 412 conflict returns
 * false so the next sync downloads the fresher snapshot and merges it (deterministic merge).
 */
class GoogleDriveSyncBackend(
    private val clientId: String,
    private val clientSecret: String,
    private val client: OkHttpClient? = null,
    private val deviceCodeUrl: String = DEFAULT_DEVICE_CODE_URL,
    private val tokenUrl: String = DEFAULT_TOKEN_URL,
    private val driveApi: String = DEFAULT_DRIVE_API,
    private val uploadApi: String = DEFAULT_UPLOAD_API,
    private val userAgent: String = AnimeUnityApi.USER_AGENT,
    private val clock: () -> Long = { System.currentTimeMillis() },
) : CloudSyncBackend {

    private val jsonType = "application/json; charset=utf-8".toMediaType()
    private val gzipType = "application/gzip".toMediaType()

    /** Resolved on the first IO call, so constructing the backend on the main thread is cheap. */
    private fun http(): OkHttpClient = client ?: HttpClient.base

    @Volatile
    private var cachedFileId: String? = null

    @Volatile
    private var cachedEtag: String? = null

    override suspend fun requestDeviceCode(): DeviceCodeChallenge = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url(deviceCodeUrl)
            .post(
                FormBody.Builder()
                    .add("client_id", clientId)
                    .add("scope", SCOPE)
                    .build()
            )
            .header("Accept", "application/json")
            .header("User-Agent", userAgent)
            .build()
        http().newCall(request).awaitResponse().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw IOException("Avvio login Google non riuscito: ${oauthError(response.code, body)}")
            }
            val o = JSONObject(body)
            val deviceCode = o.optString("device_code")
            if (deviceCode.isBlank()) throw IOException("device_code mancante")
            DeviceCodeChallenge(
                deviceCode = deviceCode,
                userCode = o.optString("user_code"),
                verificationUrl = o.optString("verification_uri_complete")
                    .ifBlank { o.optString("verification_url") }
                    .ifBlank { o.optString("verification_uri") }
                    .ifBlank { DEFAULT_VERIFICATION_URL },
                expiresInSec = o.optInt("expires_in", 1800),
                intervalSec = o.optInt("interval", 5),
            )
        }
    }

    override suspend fun pollDeviceToken(deviceCode: String): DeviceTokenResult = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url(tokenUrl)
            .post(
                FormBody.Builder()
                    .add("client_id", clientId)
                    .add("client_secret", clientSecret)
                    .add("device_code", deviceCode)
                    .add("grant_type", GRANT_DEVICE_CODE)
                    .build()
            )
            .header("Accept", "application/json")
            .header("User-Agent", userAgent)
            .build()
        http().newCall(request).awaitResponse().use { response ->
            val body = response.body?.string().orEmpty()
            if (response.isSuccessful) {
                val o = JSONObject(body)
                val access = o.optString("access_token")
                if (access.isBlank()) return@use DeviceTokenResult.Failed("Risposta di login non valida")
                val refresh = o.optString("refresh_token")
                val expiresIn = o.optLong("expires_in", 3600L)
                val now = clock()
                val user = fetchUserInfo(access)
                clearCache()
                DeviceTokenResult.Authorized(
                    AuthSession(
                        accountId = user.first.ifBlank { "google-drive" },
                        displayName = user.second.ifBlank { "Google Drive" },
                        token = access,
                        linkedAtMs = now,
                        refreshToken = refresh,
                        expiresAtMs = if (expiresIn > 0L) now + expiresIn * 1000L else 0L,
                    )
                )
            } else {
                when (val error = oauthErrorCode(body)) {
                    "authorization_pending" -> DeviceTokenResult.Pending(slowDown = false)
                    "slow_down" -> DeviceTokenResult.Pending(slowDown = true)
                    "access_denied" -> DeviceTokenResult.Failed("Accesso negato")
                    "expired_token" -> DeviceTokenResult.Failed("Codice scaduto, riprova")
                    else -> DeviceTokenResult.Failed("Login Google non riuscito: ${oauthError(response.code, body, error)}")
                }
            }
        }
    }

    override suspend fun refreshSession(session: AuthSession): AuthSession? = withContext(Dispatchers.IO) {
        if (session.refreshToken.isBlank()) return@withContext null
        val request = Request.Builder()
            .url(tokenUrl)
            .post(
                FormBody.Builder()
                    .add("client_id", clientId)
                    .add("client_secret", clientSecret)
                    .add("refresh_token", session.refreshToken)
                    .add("grant_type", "refresh_token")
                    .build()
            )
            .header("Accept", "application/json")
            .header("User-Agent", userAgent)
            .build()
        try {
            http().newCall(request).awaitResponse().use { response ->
                val body = response.body?.string().orEmpty()
                if (!response.isSuccessful) return@withContext null
                val o = JSONObject(body)
                val access = o.optString("access_token")
                if (access.isBlank()) return@withContext null
                val expiresIn = o.optLong("expires_in", 3600L)
                val rotated = o.optString("refresh_token")
                session.copy(
                    token = access,
                    refreshToken = rotated.ifBlank { session.refreshToken },
                    expiresAtMs = if (expiresIn > 0L) clock() + expiresIn * 1000L else 0L,
                )
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
    }

    override suspend fun downloadSnapshot(token: String): ByteArray? = withContext(Dispatchers.IO) {
        val fileId = findFileId(token)
        if (fileId == null) {
            cachedFileId = null
            cachedEtag = null
            return@withContext null
        }
        val url = "$driveApi/files/$fileId".toHttpUrl().newBuilder()
            .addQueryParameter("alt", "media")
            .build()
        val request = Request.Builder()
            .url(url)
            .get()
            .header("Authorization", "Bearer $token")
            .header("Accept", "application/gzip, */*")
            .header("User-Agent", userAgent)
            .build()
        http().newCall(request).awaitResponse().use { response ->
            when {
                response.isSuccessful -> {
                    cachedFileId = fileId
                    cachedEtag = response.header("ETag")
                    response.body?.bytes()
                }
                response.code == 404 || response.code == 410 -> {
                    cachedFileId = null
                    cachedEtag = null
                    null
                }
                response.code == 401 -> throw IOException(AUTH_EXPIRED_MESSAGE)
                else -> throw IOException("Download Drive HTTP ${response.code}")
            }
        }
    }

    override suspend fun uploadSnapshot(token: String, gzipPayload: ByteArray): Boolean =
        withContext(Dispatchers.IO) {
            val fileId = cachedFileId ?: findFileId(token)
            if (fileId != null) {
                val url = "$uploadApi/files/$fileId".toHttpUrl().newBuilder()
                    .addQueryParameter("uploadType", "media")
                    .addQueryParameter("fields", "id")
                    .build()
                val builder = Request.Builder()
                    .url(url)
                    .patch(gzipPayload.toRequestBody(gzipType))
                    .header("Authorization", "Bearer $token")
                    .header("User-Agent", userAgent)
                cachedEtag?.let { builder.header("If-Match", it) }
                http().newCall(builder.build()).awaitResponse().use { response ->
                    when {
                        response.isSuccessful -> {
                            cachedFileId = fileId
                            response.header("ETag")?.let { cachedEtag = it }
                            return@withContext true
                        }
                        response.code == 412 -> return@withContext false // conflict: next sync merges
                        response.code == 404 -> {
                            cachedFileId = null
                            cachedEtag = null
                        }
                        response.code == 401 -> throw IOException(AUTH_EXPIRED_MESSAGE)
                        else -> return@withContext false
                    }
                }
            }
            createFile(token, gzipPayload)
        }

    fun clearCache() {
        cachedFileId = null
        cachedEtag = null
    }

    private suspend fun findFileId(token: String): String? {
        val url = "$driveApi/files".toHttpUrl().newBuilder()
            .addQueryParameter("q", "name = '$FILE_NAME' and trashed = false")
            .addQueryParameter("spaces", "drive")
            .addQueryParameter("orderBy", "modifiedTime desc")
            .addQueryParameter("fields", "files(id,modifiedTime)")
            .addQueryParameter("pageSize", "10")
            .build()
        val request = Request.Builder()
            .url(url)
            .get()
            .header("Authorization", "Bearer $token")
            .header("Accept", "application/json")
            .header("User-Agent", userAgent)
            .build()
        http().newCall(request).awaitResponse().use { response ->
            if (response.code == 401) throw IOException(AUTH_EXPIRED_MESSAGE)
            if (!response.isSuccessful) throw IOException("Ricerca snapshot Drive HTTP ${response.code}")
            val files = JSONObject(response.body?.string().orEmpty()).optJSONArray("files")
                ?: return null
            for (i in 0 until files.length()) {
                val id = files.optJSONObject(i)?.optString("id").orEmpty()
                if (id.isNotBlank()) return id
            }
            return null
        }
    }

    private suspend fun createFile(token: String, gzipPayload: ByteArray): Boolean {
        val metadata = JSONObject().apply {
            put("name", FILE_NAME)
            put("description", "AnimeStream: avanzamento visione e cronologia (sincronizzazione tra dispositivi)")
            put("mimeType", "application/gzip")
        }
        val body = MultipartBody.Builder()
            .setType("multipart/related".toMediaType())
            .addPart(metadata.toString().toRequestBody(jsonType))
            .addPart(gzipPayload.toRequestBody(gzipType))
            .build()
        val url = "$uploadApi/files".toHttpUrl().newBuilder()
            .addQueryParameter("uploadType", "multipart")
            .addQueryParameter("fields", "id")
            .build()
        val request = Request.Builder()
            .url(url)
            .post(body)
            .header("Authorization", "Bearer $token")
            .header("User-Agent", userAgent)
            .build()
        http().newCall(request).awaitResponse().use { response ->
            if (response.code == 401) throw IOException(AUTH_EXPIRED_MESSAGE)
            if (!response.isSuccessful) return false
            val o = JSONObject(response.body?.string().orEmpty())
            val id = o.optString("id")
            if (id.isBlank()) return false
            cachedFileId = id
            cachedEtag = response.header("ETag")
            return true
        }
    }

    /** Best-effort: Drive `about` gives display name + stable account id for the session. */
    private suspend fun fetchUserInfo(accessToken: String): Pair<String, String> {
        return try {
            val url = "$driveApi/about".toHttpUrl().newBuilder()
                .addQueryParameter("fields", "user(displayName,emailAddress,permissionId)")
                .build()
            val request = Request.Builder()
                .url(url)
                .get()
                .header("Authorization", "Bearer $accessToken")
                .header("Accept", "application/json")
                .header("User-Agent", userAgent)
                .build()
            http().newCall(request).awaitResponse().use { response ->
                if (!response.isSuccessful) return Pair("", "")
                val user = JSONObject(response.body?.string().orEmpty()).optJSONObject("user")
                    ?: return Pair("", "")
                val accountId = user.optString("permissionId").ifBlank { user.optString("emailAddress") }
                val name = user.optString("displayName").ifBlank { user.optString("emailAddress") }
                Pair(accountId, name)
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Pair("", "")
        }
    }

    private fun oauthErrorCode(body: String): String = try {
        JSONObject(body).optString("error")
    } catch (e: Exception) {
        ""
    }

    private fun oauthError(code: Int, body: String, known: String = oauthErrorCode(body)): String {
        val description = try {
            JSONObject(body).optString("error_description")
        } catch (e: Exception) {
            ""
        }
        return description.ifBlank { known }.ifBlank { "HTTP $code" }
    }

    companion object {
        const val FILE_NAME = "animestream-sync.json.gz"
        const val SCOPE = "https://www.googleapis.com/auth/drive.file"
        const val DEFAULT_DEVICE_CODE_URL = "https://oauth2.googleapis.com/device/code"
        const val DEFAULT_TOKEN_URL = "https://oauth2.googleapis.com/token"
        const val DEFAULT_DRIVE_API = "https://www.googleapis.com/drive/v3"
        const val DEFAULT_UPLOAD_API = "https://www.googleapis.com/upload/drive/v3"
        const val DEFAULT_VERIFICATION_URL = "https://www.google.com/device"
        const val GRANT_DEVICE_CODE = "urn:ietf:params:oauth:grant-type:device_code"
        const val AUTH_EXPIRED_MESSAGE = "Sessione Google scaduta: ricollega l'account"
    }
}
