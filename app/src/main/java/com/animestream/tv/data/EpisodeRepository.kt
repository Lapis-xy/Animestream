package com.animestream.tv.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

data class PlayableEpisode(val episode: Episode, val track: VideoTrack)

/** Pure episode ordering rule for autoplay. Episodes arrive from the API in ascending order. */
object EpisodeSequence {

    /**
     * Next episode after [currentEpisodeId], using the requested edition when that episode
     * has it and falling back to the default language preference otherwise.
     */
    fun nextAfter(episodes: List<Episode>, currentEpisodeId: Long, language: String?): PlayableEpisode? {
        val index = episodes.indexOfFirst { it.id == currentEpisodeId }
        if (index < 0 || index >= episodes.lastIndex) return null
        val next = episodes[index + 1]
        val track = next.trackFor(language) ?: next.trackFor(null) ?: next.videos.firstOrNull() ?: return null
        return PlayableEpisode(next, track)
    }

    /**
     * Pairs every episode with its track for [edition]; when that edition is absent from
     * every episode, falls back to the default language preference (same rule as the grid).
     */
    fun playablePairs(episodes: List<Episode>, edition: String?): List<PlayableEpisode> {
        val selected = episodes.mapNotNull { ep -> ep.trackFor(edition)?.let { PlayableEpisode(ep, it) } }
        if (selected.isNotEmpty() || edition == null) return selected
        return episodes.mapNotNull { ep -> ep.trackFor(null)?.let { PlayableEpisode(ep, it) } }
    }

    /** First episode not in [watchedIds] that has a playable track for the current edition. */
    fun firstUnwatched(episodes: List<Episode>, edition: String?, watchedIds: Set<Long>): PlayableEpisode? =
        playablePairs(episodes, edition).firstOrNull { it.episode.id !in watchedIds }
}

/**
 * Coordinates cache + network for the detail grid:
 *  - [revalidate] implements stale-while-revalidate (first page only; tail only if the
 *    total grew, full rebuild only if it shrank or the page size changed);
 *  - [loadBlock] fetches the next missing block while scrolling;
 *  - [nextEpisode] finds the successor for autoplay, loading missing blocks if needed.
 */
object EpisodeRepository {

    data class RevalidateResult(
        val entry: EpisodeCacheEntry,
        val plan: EpisodeCachePolicy.RevalidatePlan,
        val tailFailed: Boolean,
    )

    private val cacheMutex = Mutex()

    suspend fun revalidate(record: AnimeRecord, cached: EpisodeCacheEntry?): RevalidateResult =
        withContext(Dispatchers.IO) {
            cacheMutex.withLock {
                val page = AnimeUnityApi.episodePage(record.id, 1)
                val now = System.currentTimeMillis()
                val plan = EpisodeCachePolicy.revalidatePlan(cached, page, record)
                if (plan is EpisodeCachePolicy.RevalidatePlan.Unchanged && cached != null && cached.record == record) {
                    return@withLock RevalidateResult(cached, plan, tailFailed = false)
                }
                if (plan is EpisodeCachePolicy.RevalidatePlan.FetchTail && cached != null) {
                    val tail = runCatching { AnimeUnityApi.episodePage(record.id, plan.start) }.getOrNull()
                    if (tail == null || tail.episodes.isEmpty()) {
                        // Keep the cached total untouched: the next open (or scroll) retries the tail.
                        return@withLock RevalidateResult(cached, plan, tailFailed = true)
                    }
                    var entry = EpisodeCachePolicy.withFirstPage(record.id, cached, record, page, now)
                    val total = EpisodeCachePolicy.effectiveTotal(page, entry.total)
                    entry = EpisodeCachePolicy.withBlock(entry, tail, plan.start, now, totalOverride = total)
                    EpisodeCache.save(entry)
                    return@withLock RevalidateResult(entry, plan, tailFailed = false)
                }
                val entry = if (plan is EpisodeCachePolicy.RevalidatePlan.Rebuild) {
                    EpisodeCachePolicy.withFirstPage(record.id, null, record, page, now)
                } else {
                    EpisodeCachePolicy.withFirstPage(record.id, cached, record, page, now)
                }
                EpisodeCache.save(entry)
                RevalidateResult(entry, plan, tailFailed = false)
            }
        }

    suspend fun loadBlock(animeId: Long, start: Int): EpisodeCacheEntry = withContext(Dispatchers.IO) {
        cacheMutex.withLock {
            val entry = EpisodeCache.load(animeId) ?: throw IllegalStateException("Cache episodi assente")
            val page = AnimeUnityApi.episodePage(animeId, start)
            if (page.episodes.isEmpty()) throw java.io.IOException("Blocco episodi vuoto")
            val updated = EpisodeCachePolicy.withBlock(entry, page, start, System.currentTimeMillis())
            EpisodeCache.save(updated)
            updated
        }
    }

    suspend fun nextEpisode(animeId: Long, currentEpisodeId: Long, language: String?): PlayableEpisode? =
        withContext(Dispatchers.IO) {
            cacheMutex.withLock {
                val cached = EpisodeCache.load(animeId)
                var entry: EpisodeCacheEntry = if (cached != null) {
                    cached
                } else {
                    val page = runCatching { AnimeUnityApi.episodePage(animeId, 1) }.getOrNull()
                        ?: return@withLock null
                    val created = EpisodeCachePolicy.withFirstPage(animeId, null, null, page, System.currentTimeMillis())
                    EpisodeCache.save(created)
                    created
                }
                var guard = 0
                while (guard++ < 200) {
                    val episodes = EpisodeCachePolicy.episodes(entry)
                    val index = episodes.indexOfFirst { it.id == currentEpisodeId }
                    if (index >= 0) {
                        EpisodeSequence.nextAfter(episodes, currentEpisodeId, language)?.let { return@withLock it }
                        // Following episodes are already known but none is playable: stop here.
                        if (index < episodes.lastIndex) return@withLock null
                    }
                    val nextStart = EpisodeCachePolicy.nextBlockStart(entry) ?: return@withLock null
                    val page = runCatching { AnimeUnityApi.episodePage(animeId, nextStart) }.getOrNull()
                        ?.takeIf { it.episodes.isNotEmpty() } ?: return@withLock null
                    entry = EpisodeCachePolicy.withBlock(entry, page, nextStart, System.currentTimeMillis())
                    EpisodeCache.save(entry)
                }
                null
            }
        }
}
