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
        }.toString()
        prefs?.edit()?.putString(KEY_SESSION, json)?.apply()
    }

    @Synchronized
    fun logout() {
        prefs?.edit()?.remove(KEY_SESSION)?.apply()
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

    @VisibleForTesting
    fun resetForTests() {
        prefs = null
    }
}
