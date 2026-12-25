package com.animestream.tv.data

import android.content.Context
import androidx.annotation.VisibleForTesting
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Persistent cache for catalogue pages (the four Home rows), stale-while-revalidate with a
 * short TTL: cached items are rendered immediately, then the network refreshes them in the
 * background. One small JSON file per key; pure JVM class so it can be tested with a
 * temporary folder.
 */
class ArchiveCacheStore(
    private val dir: File,
    val ttlMs: Long = DEFAULT_TTL_MS,
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
    private val nowMs: () -> Long = System::currentTimeMillis,
) {
    init {
        require(ttlMs > 0L) { "ttlMs must be > 0" }
        require(maxEntries > 0) { "maxEntries must be > 0" }
        if (!dir.exists()) dir.mkdirs()
    }

    @Synchronized
    fun get(key: String): List<AnimeRecord>? {
        val file = fileFor(key)
        if (!file.isFile) return null
        return try {
            val o = JSONObject(file.readText(Charsets.UTF_8))
            if (o.optString("key") != key) return null
            val fetchedAt = o.optLong("fetchedAtMs", 0L)
            if (fetchedAt <= 0L || nowMs() - fetchedAt > ttlMs) {
                file.delete()
                return null
            }
            val arr = o.optJSONArray("items") ?: JSONArray()
            val items = ArrayList<AnimeRecord>(arr.length())
            for (i in 0 until arr.length()) {
                arr.optJSONObject(i)?.let { items.add(AnimeRecord.fromJson(it.toString())) }
            }
            items
        } catch (e: Exception) {
            file.delete()
            null
        }
    }

    @Synchronized
    fun put(key: String, items: List<AnimeRecord>) {
        if (!dir.exists()) dir.mkdirs()
        val json = JSONObject().apply {
            put("version", 1)
            put("key", key)
            put("fetchedAtMs", nowMs())
            put("items", JSONArray().apply {
                for (item in items) put(JSONObject(item.toJson()))
            })
        }
        val file = fileFor(key)
        val tmp = File(dir, file.name + ".tmp")
        tmp.writeText(json.toString(), Charsets.UTF_8)
        if (file.exists()) file.delete()
        if (!tmp.renameTo(file)) {
            tmp.copyTo(file, overwrite = true)
            tmp.delete()
        }
        evictIfNeeded()
    }

    @Synchronized
    fun invalidate(key: String) {
        fileFor(key).delete()
    }

    @Synchronized
    fun clear() {
        for (file in cacheFiles()) file.delete()
    }

    private fun evictIfNeeded() {
        val files = cacheFiles()
        if (files.size <= maxEntries) return
        val ranked = files.map { file ->
            val fetchedAt = try {
                JSONObject(file.readText(Charsets.UTF_8)).optLong("fetchedAtMs", 0L)
            } catch (e: Exception) {
                0L
            }
            file to fetchedAt
        }.sortedWith(compareBy<Pair<File, Long>> { it.second }.thenBy { it.first.name })
        val excess = files.size - maxEntries
        for (i in 0 until excess) ranked[i].first.delete()
    }

    private fun cacheFiles(): List<File> =
        dir.listFiles { f -> f.isFile && f.name.startsWith(PREFIX) && f.name.endsWith(SUFFIX) }
            ?.toList()
            .orEmpty()

    private fun fileFor(key: String): File {
        val safe = buildString(key.length) {
            for (c in key) append(if (c.isLetterOrDigit() || c == '-' || c == '_') c else '_')
        }
        return File(dir, "$PREFIX$safe$SUFFIX")
    }

    companion object {
        const val DEFAULT_TTL_MS = 10L * 60L * 1000L
        const val DEFAULT_MAX_ENTRIES = 12
        private const val PREFIX = "archive_"
        private const val SUFFIX = ".json"
    }
}

/** Android singleton wiring the archive cache to `filesDir/archive-cache`. */
object ArchiveCache {

    @Volatile
    private var store: ArchiveCacheStore? = null

    fun init(context: Context) {
        if (store != null) return
        synchronized(this) {
            if (store == null) {
                store = ArchiveCacheStore(File(context.applicationContext.filesDir, "archive-cache"))
            }
        }
    }

    fun get(key: String): List<AnimeRecord>? = store?.get(key)

    fun put(key: String, items: List<AnimeRecord>) {
        store?.put(key, items)
    }

    fun invalidate(key: String) {
        store?.invalidate(key)
    }

    @VisibleForTesting
    fun initForTests(store: ArchiveCacheStore) {
        this.store = store
    }

    @VisibleForTesting
    fun resetForTests() {
        store = null
    }
}
