package com.animestream.tv.data

import android.content.Context
import android.content.SharedPreferences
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

/**
 * Local watch state in SharedPreferences: continue-watching, watched episode marks and
 * the default quality. Small JSON blobs, no database, no files.
 */
object WatchStore {

    private const val PREFS = "anime_stream_store"
    private const val KEY_CONTINUE = "continue_v1"
    private const val KEY_WATCHED = "watched_v1"
    private const val KEY_QUALITY = "default_quality"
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
                arr.optJSONObject(i)?.let { out.add(entryFromJson(it)) }
            }
            out.sortedByDescending { it.updatedAt }
        } catch (e: Exception) {
            emptyList()
        }
    }

    @Synchronized
    fun saveProgress(entry: ContinueEntry) {
        val list = continueEntries().filter { it.episodeId != entry.episodeId }.toMutableList()
        list.add(0, entry)
        writeContinue(list.take(MAX_CONTINUE))
    }

    @Synchronized
    fun removeContinue(episodeId: Long) {
        writeContinue(continueEntries().filter { it.episodeId != episodeId })
    }

    @Synchronized
    fun markCompleted(episodeId: Long) {
        writeContinue(continueEntries().filter { it.episodeId != episodeId })
        val watched = watchedIds().toMutableList()
        watched.remove(episodeId)
        watched.add(episodeId)
        while (watched.size > MAX_WATCHED) watched.removeAt(0)
        p().edit().putString(KEY_WATCHED, JSONArray(watched).toString()).apply()
    }

    @Synchronized
    fun isWatched(episodeId: Long): Boolean = watchedIds().contains(episodeId)

    @Synchronized
    fun clearAll() {
        p().edit().remove(KEY_CONTINUE).remove(KEY_WATCHED).apply()
    }

    fun defaultQuality(): String = p().getString(KEY_QUALITY, "auto") ?: "auto"

    fun setDefaultQuality(quality: String) {
        p().edit().putString(KEY_QUALITY, quality).apply()
    }

    private fun watchedIds(): List<Long> {
        val raw = p().getString(KEY_WATCHED, null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            val out = ArrayList<Long>(arr.length())
            for (i in 0 until arr.length()) out.add(arr.optLong(i))
            out
        } catch (e: Exception) {
            emptyList()
        }
    }

    private fun writeContinue(list: List<ContinueEntry>) {
        val arr = JSONArray()
        for (e in list) arr.put(entryToJson(e))
        p().edit().putString(KEY_CONTINUE, arr.toString()).apply()
    }

    private fun entryToJson(e: ContinueEntry): JSONObject = JSONObject().apply {
        put("animeId", e.animeId)
        put("slug", e.slug)
        put("title", e.title)
        put("posterUrl", e.posterUrl)
        put("episodeId", e.episodeId)
        put("videoId", e.videoId)
        put("episodeNumber", e.episodeNumber)
        put("language", e.language)
        put("quality", e.quality)
        put("positionMs", e.positionMs)
        put("durationMs", e.durationMs)
        put("updatedAt", e.updatedAt)
    }

    private fun entryFromJson(o: JSONObject): ContinueEntry = ContinueEntry(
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
}
