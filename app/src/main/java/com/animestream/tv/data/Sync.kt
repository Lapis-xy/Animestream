package com.animestream.tv.data

import kotlinx.coroutines.CancellationException
import okio.ByteString.Companion.decodeBase64
import okio.ByteString.Companion.toByteString
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/** Compact per-anime entry shared across devices (no episodes, only count + base metadata). */
data class EpisodeIndexEntry(
    val animeId: Long,
    val title: String,
    val posterUrl: String,
    val totalEpisodes: Int,
    val updatedAtMs: Long,
)

data class AuthSession(
    val accountId: String,
    val displayName: String,
    val token: String,
    val linkedAtMs: Long,
    /** OAuth refresh token (Google Drive); empty for simple bearer backends. */
    val refreshToken: String = "",
    /** Access-token expiry on the device clock, 0 when unknown (Google Drive). */
    val expiresAtMs: Long = 0L,
    /** Custom user nickname shown in the UI and synced via Drive. */
    val nickname: String = "",
    /** Timestamp of the latest nickname update (for deterministic cross-device merge). */
    val nicknameUpdatedAtMs: Long = 0L,
) {
    val label: String get() = nickname.trim().ifBlank { displayName.trim() }.ifBlank { accountId }
}

data class DeviceCodeChallenge(
    val deviceCode: String,
    val userCode: String,
    val verificationUrl: String,
    val expiresInSec: Int,
    val intervalSec: Int,
)

sealed class DeviceTokenResult {
    data class Authorized(val session: AuthSession) : DeviceTokenResult()
    data class Pending(val slowDown: Boolean = false) : DeviceTokenResult()
    data class Failed(val message: String) : DeviceTokenResult()
}

/**
 * Cloud contract. Implementations must be stateless/thread-safe and may throw on network
 * errors; [SyncEngine] turns any exception into an offline-safe failure.
 */
interface CloudSyncBackend {
    suspend fun requestDeviceCode(): DeviceCodeChallenge
    suspend fun pollDeviceToken(deviceCode: String): DeviceTokenResult

    /** GZIP bytes of the last snapshot, or null when the account has none yet. */
    suspend fun downloadSnapshot(token: String): ByteArray?

    /** Uploads a GZIP payload; returns true on 2xx. */
    suspend fun uploadSnapshot(token: String, gzipPayload: ByteArray): Boolean

    /**
     * Obtains a fresh access token from a refresh token, when the backend supports it
     * (Google OAuth). Returns null when refresh is unsupported or rejected.
     */
    suspend fun refreshSession(session: AuthSession): AuthSession? = null
}

/** Account-wide state shared between devices; compressed with GZIP on the wire. */
data class SyncPayload(
    val version: Int = 1,
    val continueEntries: List<ContinueEntry> = emptyList(),
    val watchedIds: List<Long> = emptyList(),
    val episodeIndex: List<EpisodeIndexEntry> = emptyList(),
    val updatedAtMs: Long = 0L,
    val nickname: String = "",
    val nicknameUpdatedAtMs: Long = 0L,
    val savedAnime: List<SavedAnimeEntry> = emptyList(),
    val removedContinue: List<RemovedContinueEntry> = emptyList(),
    val avatarData: String = "",
    val avatarUpdatedAtMs: Long = 0L,
)

internal fun SyncPayload.toJson(): JSONObject = JSONObject().apply {
    put("version", version)
    put("updatedAtMs", updatedAtMs)
    if (nickname.isNotBlank()) put("nickname", nickname)
    if (nicknameUpdatedAtMs > 0L) put("nicknameUpdatedAtMs", nicknameUpdatedAtMs)
    if (avatarData.isNotBlank()) put("avatarData", avatarData)
    if (avatarUpdatedAtMs > 0L) put("avatarUpdatedAtMs", avatarUpdatedAtMs)
    put("continueEntries", JSONArray().apply { for (e in continueEntries) put(e.toJsonObject()) })
    if (removedContinue.isNotEmpty()) {
        put("removedContinue", JSONArray().apply { for (e in removedContinue) put(e.toJsonObject()) })
    }
    put("watchedIds", JSONArray().apply { for (id in watchedIds) put(id) })
    put("savedAnime", JSONArray().apply { for (e in savedAnime) put(e.toJsonObject()) })
    put("episodeIndex", JSONArray().apply {
        for (e in episodeIndex) {
            put(JSONObject().apply {
                put("animeId", e.animeId)
                put("title", e.title)
                put("posterUrl", e.posterUrl)
                put("totalEpisodes", e.totalEpisodes)
                put("updatedAtMs", e.updatedAtMs)
            })
        }
    })
}

internal fun syncPayloadFromJson(o: JSONObject): SyncPayload {
    val contArr = o.optJSONArray("continueEntries") ?: JSONArray()
    val cont = ArrayList<ContinueEntry>(contArr.length())
    for (i in 0 until contArr.length()) {
        contArr.optJSONObject(i)?.let { cont.add(continueEntryFromJson(it)) }
    }
    val watchedArr = o.optJSONArray("watchedIds") ?: JSONArray()
    val watched = ArrayList<Long>(watchedArr.length())
    for (i in 0 until watchedArr.length()) {
        val id = watchedArr.optLong(i, 0L)
        if (id > 0) watched.add(id)
    }
    val indexArr = o.optJSONArray("episodeIndex") ?: JSONArray()
    val index = ArrayList<EpisodeIndexEntry>(indexArr.length())
    for (i in 0 until indexArr.length()) {
        val e = indexArr.optJSONObject(i) ?: continue
        val animeId = e.optLong("animeId", 0L)
        if (animeId <= 0) continue
        index.add(
            EpisodeIndexEntry(
                animeId = animeId,
                title = e.optString("title"),
                posterUrl = e.optString("posterUrl"),
                totalEpisodes = e.optInt("totalEpisodes", 0),
                updatedAtMs = e.optLong("updatedAtMs", 0L),
            )
        )
    }
    val savedArr = o.optJSONArray("savedAnime") ?: JSONArray()
    val saved = ArrayList<SavedAnimeEntry>(savedArr.length())
    for (i in 0 until savedArr.length()) {
        val e = savedArr.optJSONObject(i)?.let { savedAnimeEntryFromJson(it) } ?: continue
        if (e.animeId > 0L) saved.add(e)
    }
    val removedArr = o.optJSONArray("removedContinue") ?: JSONArray()
    val removed = ArrayList<RemovedContinueEntry>(removedArr.length())
    for (i in 0 until removedArr.length()) {
        val e = removedArr.optJSONObject(i)?.let { removedContinueFromJson(it) } ?: continue
        if (e.episodeId > 0L) removed.add(e)
    }
    return SyncPayload(
        version = o.optInt("version", 1),
        continueEntries = cont,
        watchedIds = watched,
        episodeIndex = index,
        updatedAtMs = o.optLong("updatedAtMs", 0L),
        nickname = o.optString("nickname"),
        nicknameUpdatedAtMs = o.optLong("nicknameUpdatedAtMs", 0L),
        savedAnime = saved,
        removedContinue = removed,
        avatarData = o.optString("avatarData"),
        avatarUpdatedAtMs = o.optLong("avatarUpdatedAtMs", 0L),
    )
}

internal fun gzip(data: ByteArray): ByteArray {
    val out = ByteArrayOutputStream()
    GZIPOutputStream(out).use { it.write(data) }
    return out.toByteArray()
}

/** Inflates [data] refusing anything larger than [maxBytes] (zip-bomb guard on low-RAM TV). */
internal fun gunzip(data: ByteArray, maxBytes: Int): ByteArray? {
    GZIPInputStream(ByteArrayInputStream(data)).use { input ->
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8 * 1024)
        var total = 0
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            total += read
            if (total > maxBytes) return null
            out.write(buffer, 0, read)
        }
        return out.toByteArray()
    }
}

object SyncPayloadCodec {
    const val CURRENT_VERSION = 1
    private const val MAX_DECOMPRESSED_BYTES = 4 * 1024 * 1024

    fun encode(payload: SyncPayload): ByteArray =
        gzip(payload.toJson().toString().toByteArray(Charsets.UTF_8))

    fun decode(bytes: ByteArray): SyncPayload? = try {
        val raw = gunzip(bytes, MAX_DECOMPRESSED_BYTES) ?: return null
        val payload = syncPayloadFromJson(JSONObject(String(raw, Charsets.UTF_8)))
        if (payload.version > CURRENT_VERSION) null else payload
    } catch (e: Exception) {
        null
    }
}

/** Import/export token: a GZIP+Base64 snapshot of the session, small enough to copy by hand. */
object AuthTokenCodec {
    private const val VERSION = 1
    private const val MAX_BYTES = 64 * 1024

    fun encode(session: AuthSession): String {
        val json = JSONObject().apply {
            put("version", VERSION)
            put("accountId", session.accountId)
            put("displayName", session.displayName)
            put("token", session.token)
            put("linkedAtMs", session.linkedAtMs)
            put("refreshToken", session.refreshToken)
            put("expiresAtMs", session.expiresAtMs)
            put("nickname", session.nickname)
            put("nicknameUpdatedAtMs", session.nicknameUpdatedAtMs)
        }.toString().toByteArray(Charsets.UTF_8)
        return gzip(json).toByteString().base64()
    }

    fun decode(token: String): AuthSession? {
        return try {
            val cleaned = token.filterNot { it.isWhitespace() }
            val bytes = cleaned.decodeBase64()?.toByteArray() ?: return null
            val raw = gunzip(bytes, MAX_BYTES) ?: return null
            val o = JSONObject(String(raw, Charsets.UTF_8))
            if (o.optInt("version", 0) != VERSION) return null
            val accountId = o.optString("accountId").trim()
            val access = o.optString("token").trim()
            if (accountId.isEmpty() || access.isEmpty()) {
                null
            } else {
                AuthSession(
                    accountId = accountId,
                    displayName = o.optString("displayName"),
                    token = access,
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
}

/**
 * Deterministic, commutative merge used on every device:
 *  - continue watching: per episode the newest `updatedAt` wins; equal timestamps fall back
 *    to the greater position/duration and then to a stable field order;
 *  - watched episodes: union (sorted by id, keeping the newest [MAX_WATCHED]);
 *  - episode index: per anime the higher total, then the newer timestamp, then a stable order.
 * Merging the same inputs in any order yields the same payload.
 */
object SyncMergePolicy {
    const val MAX_CONTINUE = 40
    const val MAX_REMOVED_CONTINUE = 200
    const val MAX_WATCHED = 3000
    const val MAX_EPISODE_INDEX = 200
    const val MAX_SAVED_ANIME = 500

    fun merge(local: SyncPayload, remote: SyncPayload): SyncPayload {
        val updatedAt = maxOf(local.updatedAtMs, remote.updatedAtMs)

        val removedById = HashMap<Long, RemovedContinueEntry>()
        for (entry in local.removedContinue + remote.removedContinue) {
            if (entry.episodeId <= 0L) continue
            val prev = removedById[entry.episodeId]
            if (prev == null || entry.removedAtMs > prev.removedAtMs) removedById[entry.episodeId] = entry
        }
        val continueById = HashMap<Long, ContinueEntry>()
        for (entry in local.continueEntries + remote.continueEntries) {
            if (entry.episodeId <= 0L) continue
            val previous = continueById[entry.episodeId]
            continueById[entry.episodeId] = if (previous == null) entry else newerContinue(previous, entry)
        }
        val candidates = continueById.values
            .filter { e -> (removedById[e.episodeId]?.removedAtMs ?: Long.MIN_VALUE) < e.updatedAt }
            .sortedWith(compareByDescending<ContinueEntry> { it.updatedAt }.thenByDescending { it.episodeId })
        val seenAnimeIds = HashSet<Long>()
        val continueEntries = ArrayList<ContinueEntry>()
        val duplicateEntries = ArrayList<ContinueEntry>()
        for (entry in candidates) {
            if (entry.animeId > 0L && seenAnimeIds.contains(entry.animeId)) {
                duplicateEntries.add(entry)
                continue
            }
            if (entry.animeId > 0L) seenAnimeIds.add(entry.animeId)
            continueEntries.add(entry)
            if (continueEntries.size >= MAX_CONTINUE) break
        }
        val duplicateRemovedAt = if (duplicateEntries.isNotEmpty()) {
            maxOf(updatedAt, candidates.maxOfOrNull { it.updatedAt } ?: 0L) + 1L
        } else {
            0L
        }
        for (entry in duplicateEntries) {
            val previous = removedById[entry.episodeId]
            if (previous == null || duplicateRemovedAt > previous.removedAtMs) {
                removedById[entry.episodeId] = RemovedContinueEntry(entry.episodeId, duplicateRemovedAt)
            }
        }
        val removedContinue = removedById.values
            .sortedWith(compareByDescending<RemovedContinueEntry> { it.removedAtMs }.thenByDescending { it.episodeId })
            .take(MAX_REMOVED_CONTINUE)
        val mergedUpdatedAt = maxOf(updatedAt, duplicateRemovedAt)

        val watched = (local.watchedIds + remote.watchedIds)
            .filter { it > 0L }
            .distinct()
            .sorted()
            .let { if (it.size > MAX_WATCHED) it.takeLast(MAX_WATCHED) else it }

        val indexById = HashMap<Long, EpisodeIndexEntry>()
        for (entry in local.episodeIndex + remote.episodeIndex) {
            if (entry.animeId <= 0L) continue
            val previous = indexById[entry.animeId]
            indexById[entry.animeId] = if (previous == null) entry else betterIndex(previous, entry)
        }
        val episodeIndex = indexById.values
            .sortedWith(
                compareByDescending<EpisodeIndexEntry> { it.updatedAtMs }
                    .thenByDescending { it.totalEpisodes }
                    .thenBy { it.animeId }
            )
            .take(MAX_EPISODE_INDEX)

        val (nick, nickAt) = when {
            local.nicknameUpdatedAtMs > remote.nicknameUpdatedAtMs -> local.nickname to local.nicknameUpdatedAtMs
            remote.nicknameUpdatedAtMs > local.nicknameUpdatedAtMs -> remote.nickname to remote.nicknameUpdatedAtMs
            local.nickname >= remote.nickname -> local.nickname to local.nicknameUpdatedAtMs
            else -> remote.nickname to remote.nicknameUpdatedAtMs
        }

        val (avatarData, avatarAt) = when {
            local.avatarUpdatedAtMs > remote.avatarUpdatedAtMs -> local.avatarData to local.avatarUpdatedAtMs
            remote.avatarUpdatedAtMs > local.avatarUpdatedAtMs -> remote.avatarData to remote.avatarUpdatedAtMs
            local.avatarData >= remote.avatarData -> local.avatarData to local.avatarUpdatedAtMs
            else -> remote.avatarData to remote.avatarUpdatedAtMs
        }

        val savedById = HashMap<Long, SavedAnimeEntry>()
        for (entry in local.savedAnime + remote.savedAnime) {
            if (entry.animeId <= 0L) continue
            val prev = savedById[entry.animeId]
            savedById[entry.animeId] = if (prev == null) entry else newerSaved(prev, entry)
        }
        val savedAnime = savedById.values
            .sortedWith(compareByDescending<SavedAnimeEntry> { it.updatedAtMs }.thenBy { it.animeId })
            .take(MAX_SAVED_ANIME)

        return SyncPayload(
            version = maxOf(local.version, remote.version),
            continueEntries = continueEntries,
            watchedIds = watched,
            episodeIndex = episodeIndex,
            updatedAtMs = mergedUpdatedAt,
            nickname = nick,
            nicknameUpdatedAtMs = nickAt,
            savedAnime = savedAnime,
            removedContinue = removedContinue,
            avatarData = avatarData,
            avatarUpdatedAtMs = avatarAt,
        )
    }

    private fun newerSaved(a: SavedAnimeEntry, b: SavedAnimeEntry): SavedAnimeEntry = when {
        a.updatedAtMs != b.updatedAtMs -> if (a.updatedAtMs > b.updatedAtMs) a else b
        a.status != b.status -> if (a.status >= b.status) a else b
        else -> if (a.recordJson >= b.recordJson) a else b
    }

    private fun newerContinue(a: ContinueEntry, b: ContinueEntry): ContinueEntry = when {
        a.updatedAt != b.updatedAt -> if (a.updatedAt > b.updatedAt) a else b
        a.positionMs != b.positionMs -> if (a.positionMs > b.positionMs) a else b
        a.durationMs != b.durationMs -> if (a.durationMs > b.durationMs) a else b
        else -> if (continueKey(a) >= continueKey(b)) a else b
    }

    private fun continueKey(e: ContinueEntry): String = listOf(
        e.animeId, e.slug, e.title, e.posterUrl, e.videoId, e.episodeNumber, e.language, e.quality,
    ).joinToString("|")

    private fun betterIndex(a: EpisodeIndexEntry, b: EpisodeIndexEntry): EpisodeIndexEntry = when {
        a.totalEpisodes != b.totalEpisodes -> if (a.totalEpisodes > b.totalEpisodes) a else b
        a.updatedAtMs != b.updatedAtMs -> if (a.updatedAtMs > b.updatedAtMs) a else b
        else -> if (indexKey(a) >= indexKey(b)) a else b
    }

    private fun indexKey(e: EpisodeIndexEntry): String = listOf(e.title, e.posterUrl).joinToString("|")
}

sealed class SyncOutcome {
    data class Synced(val merged: SyncPayload, val uploaded: Boolean) : SyncOutcome()
    data class Failed(val message: String) : SyncOutcome()
    object NotLoggedIn : SyncOutcome()
    object NotConfigured : SyncOutcome()
}

/** Pure cloud round-trip: download -> decode -> deterministic merge -> upload only if needed. */
object SyncEngine {

    suspend fun syncOnce(local: SyncPayload, token: String, backend: CloudSyncBackend): SyncOutcome {
        return try {
            val remoteBytes = backend.downloadSnapshot(token)
            val remote = remoteBytes?.let { SyncPayloadCodec.decode(it) }
            if (remoteBytes != null && remote == null) {
                return SyncOutcome.Failed("Snapshot remoto non valido")
            }
            val merged = if (remote != null) SyncMergePolicy.merge(local, remote) else local
            val needsUpload = remote == null || merged != remote
            if (needsUpload) {
                if (!backend.uploadSnapshot(token, SyncPayloadCodec.encode(merged))) {
                    return SyncOutcome.Failed("Caricamento dello snapshot non riuscito")
                }
                SyncOutcome.Synced(merged, uploaded = true)
            } else {
                SyncOutcome.Synced(merged, uploaded = false)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            SyncOutcome.Failed(e.message ?: "Errore di sincronizzazione")
        }
    }
}
