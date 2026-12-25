package com.animestream.tv.data

import android.content.Context
import androidx.annotation.VisibleForTesting
import org.json.JSONObject
import java.io.File

/** Result of a trailer cache lookup. */
sealed class TrailerLookup {
    data class Found(val youtubeId: String) : TrailerLookup()

    /** Cached "this anime has no YouTube trailer" (short TTL, avoids repeated GraphQL calls). */
    object NotFound : TrailerLookup()

    /** Not cached or expired: the caller may query AniList. */
    object Missing : TrailerLookup()
}

/**
 * Small JSON file cache for AniList trailer ids. Positive hits live [ttlMs] (30 days);
 * negative hits live [negativeTtlMs] (7 days). Pure JVM class (directory injected) so it
 * can be unit-tested with a temporary folder.
 */
class TrailerCacheStore(
    private val dir: File,
    private val ttlMs: Long = DEFAULT_TTL_MS,
    private val negativeTtlMs: Long = DEFAULT_NEGATIVE_TTL_MS,
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
    private val nowMs: () -> Long = System::currentTimeMillis,
) {
    init {
        require(maxEntries > 0) { "maxEntries must be > 0" }
        require(ttlMs > 0L) { "ttlMs must be > 0" }
        require(negativeTtlMs > 0L) { "negativeTtlMs must be > 0" }
    }

    @Synchronized
    fun get(anilistId: Long): TrailerLookup {
        if (anilistId <= 0L) return TrailerLookup.Missing
        val entry = readAll().optJSONObject(anilistId.toString()) ?: return TrailerLookup.Missing
        val fetchedAt = entry.optLong("fetchedAtMs", 0L)
        val youtubeId = if (entry.isNull("youtubeId")) null else entry.optString("youtubeId").takeIf { it.isNotBlank() }
        val maxAge = if (youtubeId == null) negativeTtlMs else ttlMs
        if (fetchedAt <= 0L || nowMs() - fetchedAt > maxAge) return TrailerLookup.Missing
        return if (youtubeId == null) TrailerLookup.NotFound else TrailerLookup.Found(youtubeId)
    }

    @Synchronized
    fun putFound(anilistId: Long, youtubeId: String) {
        if (youtubeId.isBlank()) return
        put(anilistId, youtubeId)
    }

    @Synchronized
    fun putNotFound(anilistId: Long) {
        put(anilistId, null)
    }

    @Synchronized
    fun clear() {
        file.delete()
    }

    private fun put(anilistId: Long, youtubeId: String?) {
        if (anilistId <= 0L) return
        val all = readAll()
        all.put(anilistId.toString(), JSONObject().apply {
            if (youtubeId == null) put("youtubeId", JSONObject.NULL) else put("youtubeId", youtubeId)
            put("fetchedAtMs", nowMs())
        })
        if (all.length() > maxEntries) {
            val excess = all.length() - maxEntries
            all.keys().asSequence().toList()
                .sortedBy { all.optJSONObject(it)?.optLong("fetchedAtMs", 0L) ?: 0L }
                .take(excess)
                .forEach { all.remove(it) }
        }
        write(all)
    }

    private fun readAll(): JSONObject {
        if (!file.isFile) return JSONObject()
        return try {
            JSONObject(file.readText(Charsets.UTF_8))
        } catch (e: Exception) {
            file.delete()
            JSONObject()
        }
    }

    private fun write(all: JSONObject) {
        if (!dir.exists()) dir.mkdirs()
        val tmp = File(dir, "$FILE_NAME.tmp")
        tmp.writeText(all.toString(), Charsets.UTF_8)
        if (file.exists()) file.delete()
        if (!tmp.renameTo(file)) {
            tmp.copyTo(file, overwrite = true)
            tmp.delete()
        }
    }

    private val file: File get() = File(dir, FILE_NAME)

    companion object {
        const val DEFAULT_TTL_MS = 30L * 24L * 60L * 60L * 1000L
        const val DEFAULT_NEGATIVE_TTL_MS = 7L * 24L * 60L * 60L * 1000L
        const val DEFAULT_MAX_ENTRIES = 300
        private const val FILE_NAME = "trailers-v1.json"
    }
}

/**
 * Cache-first trailer lookup: Found/NotFound are served from disk, Missing queries AniList.
 * [AniListApi.TrailerResult.Unavailable] (network/HTTP error) is never cached so a transient
 * failure does not hide the trailer for days.
 */
class TrailerRepository(
    private val store: TrailerCacheStore,
    private val fetcher: suspend (Long) -> AniListApi.TrailerResult = { AniListApi.trailerResult(it) },
) {
    suspend fun trailerFor(anilistId: Long): String? {
        if (anilistId <= 0L) return null
        when (val cached = store.get(anilistId)) {
            is TrailerLookup.Found -> return cached.youtubeId
            TrailerLookup.NotFound -> return null
            TrailerLookup.Missing -> Unit
        }
        return when (val fetched = fetcher(anilistId)) {
            is AniListApi.TrailerResult.Found -> {
                store.putFound(anilistId, fetched.youtubeId)
                fetched.youtubeId
            }
            AniListApi.TrailerResult.None -> {
                store.putNotFound(anilistId)
                null
            }
            AniListApi.TrailerResult.Unavailable -> null
        }
    }
}

/** Android singleton wiring the trailer cache to `filesDir/trailer-cache`. */
object TrailerCache {

    @Volatile
    private var repository: TrailerRepository? = null

    fun init(context: Context) {
        if (repository != null) return
        synchronized(this) {
            if (repository == null) {
                repository = TrailerRepository(
                    TrailerCacheStore(File(context.applicationContext.filesDir, "trailer-cache"))
                )
            }
        }
    }

    suspend fun trailerFor(anilistId: Long): String? {
        val repo = repository ?: return AniListApi.trailer(anilistId)
        return repo.trailerFor(anilistId)
    }

    @VisibleForTesting
    fun initForTests(repository: TrailerRepository) {
        this.repository = repository
    }

    @VisibleForTesting
    fun resetForTests() {
        repository = null
    }
}
