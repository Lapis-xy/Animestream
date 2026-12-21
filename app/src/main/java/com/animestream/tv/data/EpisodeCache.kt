package com.animestream.tv.data

import android.content.Context
import androidx.annotation.VisibleForTesting
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** One downloaded episode block ("fascia"), identified by the `start` value used in the API call. */
data class EpisodeBlock(val start: Int, val episodes: List<Episode>)

/**
 * Everything known locally about an anime's episodes. [contentUpdatedAtMs] tracks the last
 * real change (used for account sync conflict resolution); [lastAccessMs] is only the LRU
 * marker for disk eviction.
 */
data class EpisodeCacheEntry(
    val animeId: Long,
    val record: AnimeRecord?,
    val total: Int,
    val tabSize: Int,
    val blocks: List<EpisodeBlock>,
    val contentUpdatedAtMs: Long,
    val lastAccessMs: Long,
)

/**
 * Pure rules for lazy pagination and stale-while-revalidate:
 *  - on open, only the first page is fetched; if the total is unchanged nothing else is
 *    requested, if it grew only the tail block is refreshed;
 *  - scrolling asks on demand for the next missing block.
 */
object EpisodeCachePolicy {

    const val DEFAULT_TAB_SIZE = 120

    sealed class RevalidatePlan {
        object UseFreshFirstPage : RevalidatePlan()
        object Unchanged : RevalidatePlan()
        data class FetchTail(val start: Int) : RevalidatePlan()
        object Rebuild : RevalidatePlan()
    }

    fun effectiveTotal(page: EpisodePage, fallback: Int): Int =
        if (page.total > 0) page.total else fallback.coerceAtLeast(0)

    fun effectiveTabSize(page: EpisodePage, fallback: Int): Int =
        if (page.tabSize > 0) page.tabSize else fallback.coerceAtLeast(1)

    fun tailStart(total: Int, tabSize: Int): Int {
        if (total <= 0) return 1
        val tab = tabSize.coerceAtLeast(1)
        return ((total - 1) / tab) * tab + 1
    }

    fun revalidatePlan(
        cached: EpisodeCacheEntry?,
        freshFirstPage: EpisodePage,
        record: AnimeRecord?,
    ): RevalidatePlan {
        if (cached == null || cached.blocks.isEmpty()) return RevalidatePlan.UseFreshFirstPage
        val freshTab = effectiveTabSize(freshFirstPage, cached.tabSize)
        if (freshTab != cached.tabSize) return RevalidatePlan.Rebuild
        val fallbackTotal = maxOf(cached.total, record?.episodeCount ?: 0)
        val freshTotal = effectiveTotal(freshFirstPage, fallbackTotal)
        return when {
            freshTotal == cached.total -> RevalidatePlan.Unchanged
            freshTotal > cached.total -> RevalidatePlan.FetchTail(tailStart(freshTotal, freshTab))
            else -> RevalidatePlan.Rebuild
        }
    }

    /** Builds/updates the entry with the freshly fetched first page, keeping other cached blocks. */
    fun withFirstPage(
        animeId: Long,
        cached: EpisodeCacheEntry?,
        record: AnimeRecord?,
        page: EpisodePage,
        nowMs: Long,
    ): EpisodeCacheEntry {
        val tab = effectiveTabSize(page, cached?.tabSize ?: DEFAULT_TAB_SIZE)
        val total = effectiveTotal(page, cached?.total ?: (record?.episodeCount ?: 0))
        val cachedFirst = cached?.blocks?.firstOrNull { it.start == 1 }
        val kept = cached?.blocks?.filter { it.start != 1 }.orEmpty()
        val firstEpisodes = if (page.episodes.isEmpty() && cachedFirst != null) cachedFirst.episodes else page.episodes
        val blocks = (kept + EpisodeBlock(1, firstEpisodes)).sortedBy { it.start }
        return EpisodeCacheEntry(
            animeId = animeId,
            record = record ?: cached?.record,
            total = total,
            tabSize = tab,
            blocks = blocks,
            contentUpdatedAtMs = nowMs,
            lastAccessMs = nowMs,
        )
    }

    /** Inserts/replaces one block; [totalOverride] updates the known total after a tail refresh. */
    fun withBlock(
        entry: EpisodeCacheEntry,
        page: EpisodePage,
        start: Int,
        nowMs: Long,
        totalOverride: Int? = null,
    ): EpisodeCacheEntry {
        val tab = effectiveTabSize(page, entry.tabSize)
        val total = totalOverride ?: effectiveTotal(page, entry.total)
        val blocks = (entry.blocks.filter { it.start != start } + EpisodeBlock(start, page.episodes))
            .sortedBy { it.start }
        return entry.copy(
            total = total,
            tabSize = tab,
            blocks = blocks,
            contentUpdatedAtMs = nowMs,
            lastAccessMs = nowMs,
        )
    }

    /** First missing block start <= total, or null when every block is cached/downloaded. */
    fun nextBlockStart(entry: EpisodeCacheEntry): Int? {
        if (entry.total <= 0) return null
        val tab = entry.tabSize.coerceAtLeast(1)
        val loaded = entry.blocks.mapTo(HashSet()) { it.start }
        var start = 1
        while (start <= entry.total) {
            if (start !in loaded) return start
            start += tab
        }
        return null
    }

    /** All cached episodes in block order, de-duplicated by episode id. */
    fun episodes(entry: EpisodeCacheEntry): List<Episode> {
        val seen = HashSet<Long>()
        val out = ArrayList<Episode>()
        for (block in entry.blocks.sortedBy { it.start }) {
            for (ep in block.episodes) {
                if (seen.add(ep.id)) out.add(ep)
            }
        }
        return out
    }
}

/**
 * JSON-per-anime persistent cache with LRU eviction. Pure JVM class (takes the directory in
 * its constructor) so it can be tested with a temporary folder.
 */
class EpisodeCacheStore(
    private val dir: File,
    private val maxEntries: Int = 40,
    private val nowMs: () -> Long = System::currentTimeMillis,
) {
    init {
        require(maxEntries > 0) { "maxEntries must be > 0" }
        if (!dir.exists()) dir.mkdirs()
    }

    @Synchronized
    fun load(animeId: Long): EpisodeCacheEntry? {
        val file = fileFor(animeId)
        if (!file.isFile) return null
        val decoded = try {
            decodeEntry(JSONObject(file.readText(Charsets.UTF_8)), animeId)
        } catch (e: Exception) {
            null
        }
        if (decoded == null) {
            file.delete()
            return null
        }
        val touched = decoded.copy(lastAccessMs = maxOf(nowMs(), decoded.lastAccessMs))
        if (touched.lastAccessMs != decoded.lastAccessMs) {
            runCatching { write(touched) }
        }
        return touched
    }

    @Synchronized
    fun save(entry: EpisodeCacheEntry) {
        write(entry)
        evictIfNeeded()
    }

    /** Raw entries on disk without touching the LRU clock. */
    @Synchronized
    fun all(): List<EpisodeCacheEntry> {
        val out = ArrayList<EpisodeCacheEntry>()
        for (file in cacheFiles()) {
            try {
                val id = animeIdFromName(file.name) ?: continue
                decodeEntry(JSONObject(file.readText(Charsets.UTF_8)), id)?.let { out.add(it) }
            } catch (e: Exception) {
                // A corrupt file only loses that cache entry.
            }
        }
        return out
    }

    @Synchronized
    fun indexEntries(limit: Int = 200): List<EpisodeIndexEntry> =
        all()
            .filter { it.total > 0 && it.animeId > 0 }
            .map { entry ->
                EpisodeIndexEntry(
                    animeId = entry.animeId,
                    title = entry.record?.title.orEmpty(),
                    posterUrl = entry.record?.posterUrl.orEmpty(),
                    totalEpisodes = entry.total,
                    updatedAtMs = entry.contentUpdatedAtMs,
                )
            }
            .sortedWith(
                compareByDescending<EpisodeIndexEntry> { it.updatedAtMs }
                    .thenByDescending { it.totalEpisodes }
                    .thenBy { it.animeId }
            )
            .take(limit.coerceAtLeast(1))

    /**
     * Merges the episode index received from another device: existing entries get the
     * highest known total/metadata, missing anime get header-only placeholders that use
     * free slots (and are evicted first thanks to `lastAccessMs = 0`).
     */
    @Synchronized
    fun mergeIndex(entries: List<EpisodeIndexEntry>) {
        if (entries.isEmpty()) return
        val existing = all().associateBy { it.animeId }.toMutableMap()
        var freeSlots = (maxEntries - existing.size).coerceAtLeast(0)
        var changed = false
        val ordered = entries.sortedWith(
            compareByDescending<EpisodeIndexEntry> { it.updatedAtMs }.thenByDescending { it.totalEpisodes }
        )
        for (remote in ordered) {
            if (remote.animeId <= 0 || remote.totalEpisodes <= 0) continue
            val local = existing[remote.animeId]
            if (local != null) {
                val merged = local.copy(
                    record = if (local.record == null) placeholderRecord(remote) else local.record,
                    total = maxOf(local.total, remote.totalEpisodes),
                    contentUpdatedAtMs = maxOf(local.contentUpdatedAtMs, remote.updatedAtMs),
                )
                if (merged != local) {
                    existing[remote.animeId] = merged
                    write(merged)
                    changed = true
                }
            } else if (freeSlots > 0) {
                val placeholder = EpisodeCacheEntry(
                    animeId = remote.animeId,
                    record = placeholderRecord(remote),
                    total = remote.totalEpisodes,
                    tabSize = EpisodeCachePolicy.DEFAULT_TAB_SIZE,
                    blocks = emptyList(),
                    contentUpdatedAtMs = remote.updatedAtMs,
                    lastAccessMs = 0L,
                )
                existing[remote.animeId] = placeholder
                write(placeholder)
                freeSlots--
                changed = true
            }
        }
        if (changed) evictIfNeeded()
    }

    @Synchronized
    fun clear() {
        for (file in cacheFiles()) file.delete()
    }

    // ------------------------------------------------------------------ //

    private fun placeholderRecord(e: EpisodeIndexEntry): AnimeRecord = AnimeRecord(
        id = e.animeId,
        slug = "",
        title = e.title,
        type = "",
        year = "",
        score = "",
        plot = "",
        genres = emptyList(),
        studios = emptyList(),
        posterUrl = e.posterUrl,
        bannerUrl = "",
        posterColor = "",
        languages = emptyList(),
        statuses = emptyList(),
        episodeCount = e.totalEpisodes,
        anilistId = null,
        malId = null,
    )

    private fun write(entry: EpisodeCacheEntry) {
        if (!dir.exists()) dir.mkdirs()
        val file = fileFor(entry.animeId)
        val tmp = File(dir, file.name + ".tmp")
        tmp.writeText(encode(entry).toString(), Charsets.UTF_8)
        if (file.exists()) file.delete()
        if (!tmp.renameTo(file)) {
            tmp.copyTo(file, overwrite = true)
            tmp.delete()
        }
    }

    private fun evictIfNeeded() {
        val files = cacheFiles()
        if (files.size <= maxEntries) return
        val ranked = files.map { file ->
            val accessed = try {
                JSONObject(file.readText(Charsets.UTF_8)).optLong("lastAccessMs", 0L)
            } catch (e: Exception) {
                0L
            }
            file to accessed
        }.sortedWith(compareBy<Pair<File, Long>> { it.second }.thenBy { it.first.name })
        val toDelete = files.size - maxEntries
        for (i in 0 until toDelete) ranked[i].first.delete()
    }

    private fun cacheFiles(): List<File> =
        dir.listFiles { f -> f.isFile && f.name.startsWith(PREFIX) && f.name.endsWith(SUFFIX) }
            ?.toList()
            .orEmpty()

    private fun fileFor(animeId: Long): File = File(dir, "$PREFIX$animeId$SUFFIX")

    private fun animeIdFromName(name: String): Long? =
        name.removePrefix(PREFIX).removeSuffix(SUFFIX).toLongOrNull()

    private fun encode(entry: EpisodeCacheEntry): JSONObject = JSONObject().apply {
        put("version", 1)
        put("animeId", entry.animeId)
        put("record", entry.record?.let { JSONObject(it.toJson()) } ?: JSONObject.NULL)
        put("total", entry.total)
        put("tabSize", entry.tabSize)
        put("contentUpdatedAtMs", entry.contentUpdatedAtMs)
        put("lastAccessMs", entry.lastAccessMs)
        put("blocks", JSONArray().apply {
            for (block in entry.blocks) {
                put(JSONObject().apply {
                    put("start", block.start)
                    put("episodes", JSONArray().apply {
                        for (episode in block.episodes) put(episode.toJson())
                    })
                })
            }
        })
    }

    private fun decodeEntry(o: JSONObject, fallbackAnimeId: Long): EpisodeCacheEntry? {
        val animeId = o.optLong("animeId", fallbackAnimeId)
        if (animeId <= 0) return null
        val record = o.optJSONObject("record")?.let {
            runCatching { AnimeRecord.fromJson(it.toString()) }.getOrNull()
        }
        val blocksArr = o.optJSONArray("blocks") ?: JSONArray()
        val blocks = ArrayList<EpisodeBlock>(blocksArr.length())
        for (i in 0 until blocksArr.length()) {
            val b = blocksArr.optJSONObject(i) ?: continue
            val start = b.optInt("start", 0)
            if (start <= 0) continue
            val epsArr = b.optJSONArray("episodes") ?: JSONArray()
            val eps = ArrayList<Episode>(epsArr.length())
            for (j in 0 until epsArr.length()) {
                epsArr.optJSONObject(j)?.let { Episode.fromJson(it) }?.let { eps.add(it) }
            }
            blocks.add(EpisodeBlock(start, eps))
        }
        return EpisodeCacheEntry(
            animeId = animeId,
            record = record,
            total = o.optInt("total", 0),
            tabSize = o.optInt("tabSize", EpisodeCachePolicy.DEFAULT_TAB_SIZE),
            blocks = blocks.sortedBy { it.start },
            contentUpdatedAtMs = o.optLong("contentUpdatedAtMs", 0L),
            lastAccessMs = o.optLong("lastAccessMs", 0L),
        )
    }

    private companion object {
        const val PREFIX = "anime_"
        const val SUFFIX = ".json"
    }
}

/** Android singleton wiring the store to `filesDir/episode-cache`. */
object EpisodeCache {

    @Volatile
    private var store: EpisodeCacheStore? = null

    fun init(context: Context) {
        if (store != null) return
        synchronized(this) {
            if (store == null) {
                store = EpisodeCacheStore(File(context.applicationContext.filesDir, "episode-cache"))
            }
        }
    }

    fun store(): EpisodeCacheStore? = store

    fun load(animeId: Long): EpisodeCacheEntry? = store?.load(animeId)

    fun save(entry: EpisodeCacheEntry) {
        val s = store ?: return
        s.save(entry)
        SyncManager.markDirty()
    }

    fun indexEntries(limit: Int = 200): List<EpisodeIndexEntry> = store?.indexEntries(limit).orEmpty()

    fun mergeIndex(entries: List<EpisodeIndexEntry>) {
        store?.mergeIndex(entries)
    }

    @VisibleForTesting
    fun initForTests(store: EpisodeCacheStore) {
        this.store = store
    }

    @VisibleForTesting
    fun resetForTests() {
        store = null
    }
}
