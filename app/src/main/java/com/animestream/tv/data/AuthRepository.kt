package com.animestream.tv.data

import android.content.Context
import android.content.SharedPreferences
import androidx.annotation.VisibleForTesting
import org.json.JSONObject

/**
 * Account abstraction for TV: no email/password typing. A device obtains a short code to
 * confirm on another screen (QR-friendly URL), or the user moves a compact token between
 * devices. The session is optional: without it every feature keeps working offline.
 */
object AuthRepository {

    private const val PREFS = "anime_stream_auth"
    private const val KEY_SESSION = "session_v1"

    private var prefs: SharedPreferences? = null

    @Synchronized
    fun init(context: Context) {
        if (prefs == null) {
            prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        }
    }

    @Synchronized
    fun session(): AuthSession? {
        val raw = prefs?.getString(KEY_SESSION, null) ?: return null
        return try {
            val o = JSONObject(raw)
            val accountId = o.optString("accountId").trim()
            val token = o.optString("token").trim()
            if (accountId.isEmpty() || token.isEmpty()) {
                null
            } else {
                AuthSession(
                    accountId = accountId,
                    displayName = o.optString("displayName"),
                    token = token,
                    linkedAtMs = o.optLong("linkedAtMs", 0L),
                    refreshToken = o.optString("refreshToken"),
                    expiresAtMs = o.optLong("expiresAtMs", 0L),
                    nickname = o.optString("nickname"),
                    nicknameUpdatedAtMs = o.optLong("nicknameUpdatedAtMs", 0L),
                )
            }
        } catch (e: Exception) {
            null
        }
    }

    @Synchronized
    fun saveSession(session: AuthSession) {
        val json = JSONObject().apply {
            put("accountId", session.accountId)
            put("displayName", session.displayName)
            put("token", session.token)
            put("linkedAtMs", session.linkedAtMs)
            put("refreshToken", session.refreshToken)
            put("expiresAtMs", session.expiresAtMs)
            put("nickname", session.nickname)
            put("nicknameUpdatedAtMs", session.nicknameUpdatedAtMs)
        }.toString()
        prefs?.edit()?.putString(KEY_SESSION, json)?.apply()
    }

    @Synchronized
    fun logout() {
        prefs?.edit()?.remove(KEY_SESSION)?.apply()
    }

    @Synchronized
    fun updateNickname(nickname: String, nowMs: Long = System.currentTimeMillis()): Boolean {
        val current = session() ?: return false
        val cleaned = nickname.trim().take(24)
        saveSession(current.copy(nickname = cleaned, nicknameUpdatedAtMs = nowMs))
        return true
    }

    fun exportToken(): String? = session()?.let { AuthTokenCodec.encode(it) }

    fun importToken(token: String): Boolean {
        val decoded = AuthTokenCodec.decode(token) ?: return false
        saveSession(decoded)
        return true
    }

    suspend fun beginDeviceLogin(backend: CloudSyncBackend): DeviceCodeChallenge =
        backend.requestDeviceCode()

    suspend fun pollDeviceLogin(backend: CloudSyncBackend, challenge: DeviceCodeChallenge): DeviceTokenResult {
        val result = backend.pollDeviceToken(challenge.deviceCode)
        if (result is DeviceTokenResult.Authorized) saveSession(result.session)
        return result
    }

    /**
     * Returns the current session, refreshing the Google OAuth access token when it is about
     * to expire (or is already expired). Network/refresh errors fall back to the stored
     * session so sync can still try and report an offline-safe failure.
     */
    suspend fun ensureFreshSession(
        backend: CloudSyncBackend,
        nowMs: Long = System.currentTimeMillis(),
    ): AuthSession? {
        val current = session() ?: return null
        if (current.refreshToken.isBlank()) return current
        if (current.expiresAtMs > 0L && current.expiresAtMs - nowMs > REFRESH_SKEW_MS) return current
        val refreshed = try {
            backend.refreshSession(current)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
        if (refreshed != null) {
            saveSession(refreshed)
            return refreshed
        }
        return current
    }

    private const val REFRESH_SKEW_MS = 120_000L

    @VisibleForTesting
    fun resetForTests() {
        prefs = null
    }
}
