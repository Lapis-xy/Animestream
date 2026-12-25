package com.animestream.tv.data

import androidx.annotation.VisibleForTesting
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/**
 * AniList GraphQL client: YouTube trailers and related seasons (PREQUEL/SEQUEL edges).
 * Season lookup mirrors the desktop client and walks the relation graph breadth-first,
 * capped at 20 visited nodes, so long franchises do not explode into dozens of requests.
 */
object AniListApi {

    private const val ENDPOINT = "https://graphql.anilist.co"
    private const val QUERY = "query(\$id:Int){Media(id:\$id,type:ANIME){trailer{id site}}}"
    private const val RELATIONS_QUERY =
        "query(\$id:Int){Media(id:\$id,type:ANIME){relations{edges{relationType node{id idMal type format seasonYear title{english romaji native}}}}}}"
    private const val MAX_SEASONS_VISITED = 20
    private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

    /** Outcome of a trailer lookup: only [None] is safe to cache as "no trailer". */
    sealed class TrailerResult {
        data class Found(val youtubeId: String) : TrailerResult()
        object None : TrailerResult()
        object Unavailable : TrailerResult()
    }

    private val seasonCacheScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val seasonRequests = ConcurrentHashMap<Long, Deferred<List<AnimeSeason>>>()
    private val relationRequests = ConcurrentHashMap<Long, Deferred<List<AnimeSeason>>>()

    /** Best-effort helper kept for callers that only need the id or null. */
    suspend fun trailer(anilistId: Long): String? = when (val result = trailerResult(anilistId)) {
        is TrailerResult.Found -> result.youtubeId
        else -> null
    }

    suspend fun trailerResult(anilistId: Long): TrailerResult = withContext(Dispatchers.IO) {
        try {
            val payload = JSONObject()
                .put("query", QUERY)
                .put("variables", JSONObject().put("id", anilistId))
                .toString()
            val request = Request.Builder()
                .url(ENDPOINT)
                .post(payload.toRequestBody(JSON_MEDIA_TYPE))
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .header("User-Agent", AnimeUnityApi.USER_AGENT)
                .build()
            HttpClient.base.newCall(request).awaitResponse().use { response ->
                if (!response.isSuccessful) return@withContext TrailerResult.Unavailable
                val text = response.body?.string() ?: return@withContext TrailerResult.Unavailable
                val media = JSONObject(text)
                    .optJSONObject("data")
                    ?.optJSONObject("Media")
                    ?: return@withContext TrailerResult.None
                val trailer = media.optJSONObject("trailer")
                if (trailer == null || !"youtube".equals(trailer.optString("site"), ignoreCase = true)) {
                    return@withContext TrailerResult.None
                }
                val id = trailer.optString("id")
                if (id.isBlank() || id == "null") TrailerResult.None else TrailerResult.Found(id)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            TrailerResult.Unavailable
        }
    }

    /** Pure parser for the AniList relations GraphQL response; useful for unit tests. */
    fun parseAnimeSeasons(json: String): List<AnimeSeason> {
        val root = JSONObject(json)
        val edges = root.optJSONObject("data")
            ?.optJSONObject("Media")
            ?.optJSONObject("relations")
            ?.optJSONArray("edges")
            ?: return emptyList()
        val seasons = ArrayList<AnimeSeason>()
        val seen = HashSet<Long>()
        for (i in 0 until edges.length()) {
            val edge = edges.optJSONObject(i) ?: continue
            val node = edge.optJSONObject("node") ?: continue
            val relationType = edge.optString("relationType", "").uppercase()
            if (!node.optString("type", "").equals("ANIME", ignoreCase = true)) continue
            if (relationType != "PREQUEL" && relationType != "SEQUEL") continue
            val id = node.optLong("id", 0L)
            if (id <= 0L || !seen.add(id)) continue
            val titles = node.optJSONObject("title") ?: JSONObject()
            val title = firstNonBlank(
                titles.optString("english", ""),
                titles.optString("romaji", ""),
                titles.optString("native", ""),
            )
            if (title.isEmpty()) continue
            val malId = node.optLong("idMal", 0L).takeIf { it > 0L }
            seasons.add(
                AnimeSeason(
                    id = id,
                    malId = malId,
                    title = title,
                    relationType = relationType,
                    seasonYear = node.optInt("seasonYear", 0),
                    format = node.optString("format", ""),
                )
            )
        }
        return seasons
    }

    /**
     * Returns all connected PREQUEL/SEQUEL seasons for [anilistId], with a breadth-first
     * `depth` (1 = direct relation). Failed lookups are evicted from the cache.
     */
    suspend fun animeSeasons(anilistId: Long): List<AnimeSeason> {
        if (anilistId <= 0L) return emptyList()
        val deferred = synchronized(seasonRequests) {
            seasonRequests[anilistId] ?: seasonCacheScope.async { fetchAnimeSeasons(anilistId) }
                .also { seasonRequests[anilistId] = it }
        }
        return try {
            deferred.await()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            synchronized(seasonRequests) {
                if (seasonRequests[anilistId] === deferred) seasonRequests.remove(anilistId)
            }
            throw e
        }
    }

    private suspend fun fetchAnimeSeasons(rootId: Long): List<AnimeSeason> {
        data class QueueItem(val id: Long, val depth: Int)
        val queue = ArrayDeque<QueueItem>()
        queue.add(QueueItem(rootId, 0))
        val visited = LinkedHashSet<Long>()
        visited.add(rootId)
        val seasons = LinkedHashMap<Long, AnimeSeason>()
        while (queue.isNotEmpty() && visited.size < MAX_SEASONS_VISITED) {
            val current = queue.removeFirst()
            val related = relations(current.id)
            for (season in related) {
                if (visited.contains(season.id)) continue
                visited.add(season.id)
                seasons[season.id] = season.copy(depth = current.depth + 1)
                queue.add(QueueItem(season.id, current.depth + 1))
                if (visited.size >= MAX_SEASONS_VISITED) break
            }
        }
        return seasons.values.toList()
    }

    private suspend fun relations(id: Long): List<AnimeSeason> {
        if (id <= 0L) return emptyList()
        val deferred = synchronized(relationRequests) {
            relationRequests[id] ?: seasonCacheScope.async { fetchRelations(id) }
                .also { relationRequests[id] = it }
        }
        return try {
            deferred.await()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            synchronized(relationRequests) {
                if (relationRequests[id] === deferred) relationRequests.remove(id)
            }
            throw e
        }
    }

    private suspend fun fetchRelations(id: Long): List<AnimeSeason> = withContext(Dispatchers.IO) {
        val payload = JSONObject()
            .put("query", RELATIONS_QUERY)
            .put("variables", JSONObject().put("id", id))
            .toString()
        val request = Request.Builder()
            .url(ENDPOINT)
            .post(payload.toRequestBody(JSON_MEDIA_TYPE))
            .header("Content-Type", "application/json")
            .header("Accept", "application/json")
            .header("User-Agent", AnimeUnityApi.USER_AGENT)
            .build()
        HttpClient.base.newCall(request).awaitResponse().use { response ->
            if (!response.isSuccessful) throw IOException("AniList non disponibile (HTTP ${response.code})")
            val text = response.body?.string().orEmpty()
            try {
                parseAnimeSeasons(text)
            } catch (e: Exception) {
                throw IOException("Risposta AniList non valida", e)
            }
        }
    }

    @VisibleForTesting
    fun clearCachesForTests() {
        seasonRequests.clear()
        relationRequests.clear()
    }

    private fun firstNonBlank(vararg values: String?): String {
        for (value in values) {
            val cleaned = value?.trim().orEmpty()
            if (cleaned.isNotEmpty() && cleaned != "null") return cleaned
        }
        return ""
    }
}
