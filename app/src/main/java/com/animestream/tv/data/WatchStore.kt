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
)

/**
 * Local watch state in SharedPreferences: continue-watching, watched episode marks and
 * the default quality. Small JSON blobs, no database, no files. Works fully offline; every
 * local change only bumps a dirty flag so the optional account sync can run later.
 */
object WatchStore {

    private const val PREFS = "anime_stream_store"
    private const val KEY_CONTINUE = "continue_v1"
    private const val KEY_WATCHED = "watched_v1"
    private const val KEY_QUALITY = "default_quality"
    private const val KEY_UPDATED_AT = "updated_at_v1"
    private const val MAX_CONTINUE = 40
    private const val MAX_WATCHED = 3000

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
        markChanged()
    }

    @Synchronized
    fun removeContinue(episodeId: Long) {
        val current = continueEntries()
        if (current.none { it.episodeId == episodeId }) return
        writeContinue(current.filter { it.episodeId != episodeId })
        markChanged()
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
        writeContinue(payload.continueEntries.distinctBy { it.episodeId }.take(MAX_CONTINUE))
        val watched = payload.watchedIds.filter { it > 0L }.distinct().sorted().takeLast(MAX_WATCHED)
        prefs.edit()
            .putString(KEY_WATCHED, JSONArray(watched).toString())
            .putLong(KEY_UPDATED_AT, maxOf(updatedAt(), payload.updatedAtMs))
            .apply()
    }

    @Synchronized
    fun clearAll() {
        p().edit().remove(KEY_CONTINUE).remove(KEY_WATCHED).apply()
    }

    fun defaultQuality(): String = p().getString(KEY_QUALITY, "auto") ?: "auto"

    fun setDefaultQuality(quality: String) {
        p().edit().putString(KEY_QUALITY, quality).apply()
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

    private fun markChanged() {
        val now = System.currentTimeMillis()
        val current = p().getLong(KEY_UPDATED_AT, 0L)
        if (now > current) p().edit().putLong(KEY_UPDATED_AT, now).apply()
        SyncManager.markDirty()
    }
}
