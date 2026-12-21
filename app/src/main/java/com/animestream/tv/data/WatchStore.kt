package com.animestream.tv.data

import android.content.Context
import android.content.SharedPreferences
import androidx.annotation.VisibleForTesting
import org.json.JSONArray
import org.json.JSONObject

/** One "continue watching" record. No video is ever stored: only where playback stopped. */
data class ContinueEntry(
    val animeId: Long,
    val slug: String,
    val title: String,
    val posterUrl: String,
    val episodeId: Long,
    val videoId: Long,
    val episodeNumber: String,
    val language: String,
    val quality: Int,
    val positionMs: Long,
    val durationMs: Long,
    val updatedAt: Long,
    val malId: Long = 0L,
) {
    val progress: Float
        get() = if (durationMs > 0) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
}

internal fun ContinueEntry.toJsonObject(): JSONObject = JSONObject().apply {
    put("animeId", animeId)
    put("slug", slug)
    put("title", title)
    put("posterUrl", posterUrl)
    put("episodeId", episodeId)
    put("videoId", videoId)
    put("episodeNumber", episodeNumber)
    put("language", language)
    put("quality", quality)
    put("positionMs", positionMs)
    put("durationMs", durationMs)
    put("updatedAt", updatedAt)
    if (malId > 0L) put("malId", malId)
}

internal fun continueEntryFromJson(o: JSONObject): ContinueEntry = ContinueEntry(
    animeId = o.optLong("animeId"),
    slug = o.optString("slug"),
    title = o.optString("title"),
    posterUrl = o.optString("posterUrl"),
    episodeId = o.optLong("episodeId"),
    videoId = o.optLong("videoId"),
    episodeNumber = o.optString("episodeNumber"),
    language = o.optString("language"),
    quality = o.optInt("quality"),
    positionMs = o.optLong("positionMs"),
    durationMs = o.optLong("durationMs"),
    updatedAt = o.optLong("updatedAt"),
    malId = o.optLong("malId", 0L),
)

/** Tombstone for a removed continue-watching entry so deletions survive cloud sync. */
data class RemovedContinueEntry(
    val episodeId: Long,
    val removedAtMs: Long,
)

internal fun RemovedContinueEntry.toJsonObject(): JSONObject = JSONObject().apply {
    put("episodeId", episodeId)
    put("removedAtMs", removedAtMs)
}

internal fun removedContinueFromJson(o: JSONObject): RemovedContinueEntry = RemovedContinueEntry(
    episodeId = o.optLong("episodeId"),
    removedAtMs = o.optLong("removedAtMs"),
)

/**
 * Saved anime entry for AnimeUnity-style lists ("plan", "watching", "completed",
 * or "removed" as a sync tombstone so deletions propagate across devices).
 */
data class SavedAnimeEntry(
    val animeId: Long,
    val recordJson: String,
    val status: String,
    val updatedAtMs: Long,
) {
    fun toRecord(): AnimeRecord? =
        if (recordJson.isBlank()) null else runCatching { AnimeRecord.fromJson(recordJson) }.getOrNull()
}

internal fun SavedAnimeEntry.toJsonObject(): JSONObject = JSONObject().apply {
    put("animeId", animeId)
    put("recordJson", recordJson)
    put("status", status)
    put("updatedAtMs", updatedAtMs)
}

internal fun savedAnimeEntryFromJson(o: JSONObject): SavedAnimeEntry = SavedAnimeEntry(
    animeId = o.optLong("animeId"),
    recordJson = o.optString("recordJson"),
    status = o.optString("status"),
    updatedAtMs = o.optLong("updatedAtMs"),
)

object ListStatus {
    const val PLAN = "plan"
    const val WATCHING = "watching"
    const val COMPLETED = "completed"
    const val REMOVED = "removed"

    fun label(status: String?): String = when (status) {
        PLAN -> "Da vedere"
        WATCHING -> "In visione"
        COMPLETED -> "Completato"
        else -> "+ Da vedere"
    }
}

/**
 * Local watch state in SharedPreferences: continue-watching, watched episode marks and
 * the default quality. Small JSON blobs, no database, no files. Works fully offline; every
 * local change only bumps a dirty flag so the optional account sync can run later.
 */
object WatchStore {

    private const val PREFS = "anime_stream_store"
    private const val KEY_CONTINUE = "continue_v1"
    private const val KEY_REMOVED_CONTINUE = "removed_continue_v1"
    private const val KEY_WATCHED = "watched_v1"
    private const val KEY_SAVED_ANIME = "saved_anime_v1"
    private const val KEY_QUALITY = "default_quality"
    private const val KEY_SKIP_MODE = "aniskip_mode_v1"
    private const val KEY_SKIP_ED = "aniskip_include_ed_v1"
    private const val KEY_SKIP_RECAP = "aniskip_include_recap_v1"
    private const val KEY_UPDATED_AT = "updated_at_v1"
    private const val MAX_CONTINUE = 40
    private const val MAX_REMOVED_CONTINUE = 200
    private const val MAX_WATCHED = 3000
    private const val MAX_SAVED_ANIME = 500

    private var prefs: SharedPreferences? = null

    @Synchronized
    fun init(context: Context) {
        if (prefs == null) {
            prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        }
    }

    private fun p(): SharedPreferences =
        prefs ?: throw IllegalStateException("WatchStore.init() non chiamata")

    @Synchronized
    fun continueEntries(): List<ContinueEntry> {
        val raw = p().getString(KEY_CONTINUE, null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            val out = ArrayList<ContinueEntry>(arr.length())
            for (i in 0 until arr.length()) {
                arr.optJSONObject(i)?.let { out.add(continueEntryFromJson(it)) }
            }
            out.sortedWith(compareByDescending<ContinueEntry> { it.updatedAt }.thenByDescending { it.episodeId })
        } catch (e: Exception) {
            emptyList()
        }
    }

    @Synchronized
    fun saveProgress(entry: ContinueEntry) {
        val list = continueEntries().filter { it.episodeId != entry.episodeId }.toMutableList()
        list.add(0, entry)
        writeContinue(list.take(MAX_CONTINUE))
        val removed = removedContinueEntries()
        val kept = removed.filter { it.episodeId != entry.episodeId || it.removedAtMs > entry.updatedAt }
        if (kept.size != removed.size) writeRemovedContinue(kept)
        markChanged()
    }

    @Synchronized
    fun removedContinueEntries(): List<RemovedContinueEntry> {
        val raw = p().getString(KEY_REMOVED_CONTINUE, null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            val out = ArrayList<RemovedContinueEntry>(arr.length())
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i)?.let { removedContinueFromJson(it) } ?: continue
                if (item.episodeId > 0L) out.add(item)
            }
            out.sortedWith(compareByDescending<RemovedContinueEntry> { it.removedAtMs }.thenByDescending { it.episodeId })
        } catch (e: Exception) {
            emptyList()
        }
    }

    @Synchronized
    fun removeContinue(episodeId: Long, nowMs: Long = System.currentTimeMillis()) {
        val current = continueEntries()
        if (current.none { it.episodeId == episodeId }) return
        writeContinue(current.filter { it.episodeId != episodeId })
        val removed = removedContinueEntries().filter { it.episodeId != episodeId }.toMutableList()
        removed.add(0, RemovedContinueEntry(episodeId, nowMs))
        writeRemovedContinue(removed.take(MAX_REMOVED_CONTINUE))
        markChanged()
    }

    @Synchronized
    fun removeContinueByAnime(animeId: Long, nowMs: Long = System.currentTimeMillis()): Int {
        val current = continueEntries()
        val toRemove = current.filter { it.animeId == animeId }
        if (toRemove.isEmpty()) return 0
        val removeIds = toRemove.mapTo(HashSet()) { it.episodeId }
        writeContinue(current.filter { it.episodeId !in removeIds })
        val removed = removedContinueEntries().filter { it.episodeId !in removeIds }.toMutableList()
        for (epId in removeIds) removed.add(0, RemovedContinueEntry(epId, nowMs))
        writeRemovedContinue(removed.take(MAX_REMOVED_CONTINUE))
        markChanged()
        return toRemove.size
    }

    @Synchronized
    fun markCompleted(episodeId: Long) {
        val current = continueEntries()
        val filtered = current.filter { it.episodeId != episodeId }
        if (filtered.size != current.size) writeContinue(filtered)
        val watched = watchedIdsInternal().toMutableList()
        watched.remove(episodeId)
        watched.add(episodeId)
        while (watched.size > MAX_WATCHED) watched.removeAt(0)
        p().edit().putString(KEY_WATCHED, JSONArray(watched).toString()).apply()
        markChanged()
    }

    @Synchronized
    fun isWatched(episodeId: Long): Boolean = watchedIdsInternal().contains(episodeId)

    /** Snapshot of the watched ids in insertion order (used by adapters and by sync). */
    @Synchronized
    fun watchedIds(): List<Long> = watchedIdsInternal()

    @Synchronized
    fun watchedEpisodeIdSet(): Set<Long> = watchedIdsInternal().toHashSet()

    @Synchronized
    fun continueEpisodeIds(): Set<Long> = continueEntries().mapTo(HashSet()) { it.episodeId }

    @Synchronized
    fun savedAnimeEntries(includeRemoved: Boolean = false): List<SavedAnimeEntry> {
        val raw = p().getString(KEY_SAVED_ANIME, null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            val out = ArrayList<SavedAnimeEntry>(arr.length())
            for (i in 0 until arr.length()) {
                val entry = arr.optJSONObject(i)?.let { savedAnimeEntryFromJson(it) } ?: continue
                if (entry.animeId <= 0L) continue
                if (!includeRemoved && entry.status == ListStatus.REMOVED) continue
                out.add(entry)
            }
            out.sortedWith(compareByDescending<SavedAnimeEntry> { it.updatedAtMs }.thenBy { it.animeId })
        } catch (e: Exception) {
            emptyList()
        }
    }

    @Synchronized
    fun savedAnimeByStatus(status: String): List<AnimeRecord> =
        savedAnimeEntries(includeRemoved = false)
            .filter { it.status == status }
            .mapNotNull { it.toRecord() }

    @Synchronized
    fun savedStatusOf(animeId: Long): String? =
        savedAnimeEntries(includeRemoved = false).firstOrNull { it.animeId == animeId }?.status

    @Synchronized
    fun setAnimeStatus(record: AnimeRecord, status: String?, nowMs: Long = System.currentTimeMillis()) {
        val current = savedAnimeEntries(includeRemoved = true)
            .filter { it.animeId != record.id }
            .toMutableList()
        val finalStatus = status ?: ListStatus.REMOVED
        val json = if (finalStatus == ListStatus.REMOVED) "" else record.toJson()
        current.add(0, SavedAnimeEntry(record.id, json, finalStatus, nowMs))
        writeSavedAnime(current.take(MAX_SAVED_ANIME))
        markChanged()
    }

    /** Last local change timestamp, used to compare snapshots with other devices. */
    @Synchronized
    fun updatedAt(): Long = p().getLong(KEY_UPDATED_AT, 0L)

    /**
     * Applies a merged payload coming from the account sync. The data is already the result
     * of [SyncMergePolicy], so it is written verbatim (with local size limits).
     */
    @Synchronized
    fun applyMerged(payload: SyncPayload) {
        val prefs = p()
        val removedMap = payload.removedContinue.associate { it.episodeId to it.removedAtMs }
        val filteredContinue = payload.continueEntries
            .distinctBy { it.episodeId }
            .filter { e -> (removedMap[e.episodeId] ?: Long.MIN_VALUE) < e.updatedAt }
            .take(MAX_CONTINUE)
        writeContinue(filteredContinue)
        writeRemovedContinue(payload.removedContinue.distinctBy { it.episodeId }.take(MAX_REMOVED_CONTINUE))
        val watched = payload.watchedIds.filter { it > 0L }.distinct().sorted().takeLast(MAX_WATCHED)
        if (payload.savedAnime.isNotEmpty()) {
            writeSavedAnime(payload.savedAnime.distinctBy { it.animeId }.take(MAX_SAVED_ANIME))
        }
        prefs.edit()
            .putString(KEY_WATCHED, JSONArray(watched).toString())
            .putLong(KEY_UPDATED_AT, maxOf(updatedAt(), payload.updatedAtMs))
            .apply()
    }

    @Synchronized
    fun clearAll() {
        p().edit().remove(KEY_CONTINUE).remove(KEY_REMOVED_CONTINUE).remove(KEY_WATCHED).apply()
    }

    fun defaultQuality(): String = p().getString(KEY_QUALITY, "auto") ?: "auto"

    fun setDefaultQuality(quality: String) {
        p().edit().putString(KEY_QUALITY, quality).apply()
    }

    fun skipMode(): String = SkipMode.normalize(p().getString(KEY_SKIP_MODE, SkipMode.BUTTON))

    fun setSkipMode(mode: String) {
        p().edit().putString(KEY_SKIP_MODE, SkipMode.normalize(mode)).apply()
    }

    fun skipIncludeEd(): Boolean = p().getBoolean(KEY_SKIP_ED, false)

    fun setSkipIncludeEd(enabled: Boolean) {
        p().edit().putBoolean(KEY_SKIP_ED, enabled).apply()
    }

    fun skipIncludeRecap(): Boolean = p().getBoolean(KEY_SKIP_RECAP, true)

    fun setSkipIncludeRecap(enabled: Boolean) {
        p().edit().putBoolean(KEY_SKIP_RECAP, enabled).apply()
    }

    @VisibleForTesting
    fun resetForTests() {
        prefs = null
    }

    // ------------------------------------------------------------------ //

    private fun watchedIdsInternal(): List<Long> {
        val raw = p().getString(KEY_WATCHED, null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            val out = ArrayList<Long>(arr.length())
            for (i in 0 until arr.length()) {
                val id = arr.optLong(i)
                if (id > 0L) out.add(id)
            }
            out
        } catch (e: Exception) {
            emptyList()
        }
    }

    private fun writeContinue(list: List<ContinueEntry>) {
        val arr = JSONArray()
        for (e in list) arr.put(e.toJsonObject())
        p().edit().putString(KEY_CONTINUE, arr.toString()).apply()
    }

    private fun writeRemovedContinue(list: List<RemovedContinueEntry>) {
        val arr = JSONArray()
        for (e in list) arr.put(e.toJsonObject())
        p().edit().putString(KEY_REMOVED_CONTINUE, arr.toString()).apply()
    }

    private fun writeSavedAnime(list: List<SavedAnimeEntry>) {
        val arr = JSONArray()
        for (e in list) arr.put(e.toJsonObject())
        p().edit().putString(KEY_SAVED_ANIME, arr.toString()).apply()
    }

    private fun markChanged() {
        val now = System.currentTimeMillis()
        val current = p().getLong(KEY_UPDATED_AT, 0L)
        if (now > current) p().edit().putLong(KEY_UPDATED_AT, now).apply()
        SyncManager.markDirty()
    }
}
