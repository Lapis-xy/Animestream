package com.animestream.tv.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.net.URLEncoder

/**
 * Client for AnimeUnity's public JSON API.
 *
 * Verified live against the portal:
 *  - catalogue/search: `GET /api/archive?page=&query=&sort_by=&language=&status=`
 *  - episodes:         `GET /api/anime/{id}/episodes?start=N` (start is an episode-number
 *                      range filter and `total` is the highest episode number, so pages
 *                      advance by `tab_size` until start passes total)
 *  - renditions:       `GET /api/episodes/{episodeId}/downloads` (must contain the video id)
 *  - file:             `GET /episode-videos/{videoId}/download?quality=N` -> 302 Location
 *                      pointing at a signed MP4/HLS URL valid 24h
 *
 * The portal accepts 60 requests/minute per IP. Requests go through an adaptive token
 * bucket (short bursts allowed, sustained rate ~57/min); HTTP 429 waits for Retry-After
 * or an exponential backoff. All traffic shares one OkHttp connection pool and TLS stack.
 */
object AnimeUnityApi {

    const val USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:121.0) Gecko/20100101 Firefox/121.0"

    private val DOMAINS = listOf(
        "https://animeunity.cv",
        "https://www.animeunity.co",
        "https://www.animeunity.to",
        "https://www.animeunity.it",
    )

    private const val REFILL_INTERVAL_MS = 1050L
    private const val BUCKET_CAPACITY = 8
    private const val MAX_429_RETRIES = 3
    private const val EPISODES_PAGE_SAFETY_LIMIT = 200
    private const val DEFAULT_TAB_SIZE = 120

    @Volatile
    private var domainIndex = 0

    private val rateLimiter = TokenBucketRateLimiter(
        capacity = BUCKET_CAPACITY,
        refillIntervalMs = REFILL_INTERVAL_MS,
    )

    val baseUrl: String get() = DOMAINS[domainIndex]

    private class HttpResult(
        val code: Int,
        val body: String,
        val location: String?,
        val retryAfterMs: Long,
    )

    suspend fun archive(
        query: String? = null,
        sortBy: String? = null,
        language: String? = null,
        status: String? = null,
        page: Int = 1,
    ): ArchivePage = withContext(Dispatchers.IO) {
        val params = linkedMapOf<String, String?>("page" to page.coerceAtLeast(1).toString())
        if (!query.isNullOrBlank()) params["query"] = query.trim()
        if (!sortBy.isNullOrBlank()) params["sort_by"] = sortBy
        if (!language.isNullOrBlank()) params["language"] = language
        if (!status.isNullOrBlank()) params["status"] = status
        AnimeUnityParser.parseArchive(apiGet("/api/archive", params))
    }

    /**
     * Fetches one episode block starting at [start] (1, 1 + tab_size, …). Used by the
     * detail screen to load episodes lazily and by the cache revalidation (first page only).
     */
    suspend fun episodePage(animeId: Long, start: Int): EpisodePage = withContext(Dispatchers.IO) {
        val safeStart = start.coerceAtLeast(1)
        AnimeUnityParser.parseEpisodes(
            apiGet("/api/anime/$animeId/episodes", mapOf("start" to safeStart.toString()))
        )
    }

    /**
     * Convenience full download kept for callers that need every episode at once (tests,
     * fallback). The detail screen uses [episodePage] plus [EpisodeCache] instead.
     */
    suspend fun episodes(animeId: Long, knownCount: Int = 0): List<Episode> = withContext(Dispatchers.IO) {
        val all = LinkedHashMap<Long, Episode>()
        var start = 1
        var tabSize = DEFAULT_TAB_SIZE
        var total: Int? = null
        for (i in 0 until EPISODES_PAGE_SAFETY_LIMIT) {
            val page = episodePage(animeId, start)
            if (page.tabSize > 0) tabSize = page.tabSize
            if (total == null) total = if (page.total > 0) page.total else knownCount
            for (ep in page.episodes) if (!all.containsKey(ep.id)) all[ep.id] = ep
            start += tabSize
            val ceiling = total ?: break
            if (start > ceiling) break
        }
        all.values.toList()
    }

    suspend fun renditions(episodeId: Long, videoId: Long): List<Rendition> = withContext(Dispatchers.IO) {
        val body = apiGet("/api/episodes/$episodeId/downloads")
        AnimeUnityParser.parseDownloads(body, videoId)
    }

    /** Resolves the signed stream URL, reading the redirect Location without following it. */
    suspend fun resolve(videoId: Long, quality: Int): ResolvedStream = withContext(Dispatchers.IO) {
        val result = request(
            path = "/episode-videos/$videoId/download",
            params = mapOf("quality" to quality.toString()),
            followRedirects = false,
        )
        val location = result.location
        if (result.code in 300..399 && !location.isNullOrBlank()) {
            val absolute = if (location.startsWith("/")) baseUrl + location else location
            AnimeUnityParser.parseResolvedLocation(absolute, quality)
                ?: throw IOException("Risposta di redirect non valida")
        } else {
            throw IOException("Risoluzione non riuscita (HTTP ${result.code})")
        }
    }

    // ------------------------------------------------------------------ //

    private suspend fun apiGet(path: String, params: Map<String, String?> = emptyMap()): String {
        val result = request(path, params, followRedirects = true)
        if (result.code !in 200..299) throw IOException("HTTP ${result.code}")
        return result.body
    }

    private suspend fun request(
        path: String,
        params: Map<String, String?>,
        followRedirects: Boolean,
    ): HttpResult {
        var attemptsLeft = DOMAINS.size
        var lastError: IOException? = null
        val client = if (followRedirects) HttpClient.base else HttpClient.noRedirects
        while (attemptsLeft > 0) {
            val base = DOMAINS[domainIndex]
            val url = buildUrl(base, path, params)
            var result: HttpResult? = null
            var rateLimited = false
            var attempt = 0
            while (true) {
                rateLimiter.acquire()
                val response = try {
                    http(client, url)
                } catch (e: IOException) {
                    lastError = e
                    null
                }
                if (response == null) break
                if (response.code == 429) {
                    if (attempt >= MAX_429_RETRIES) {
                        rateLimited = true
                        break
                    }
                    val waitMs = RetryPolicy.retryDelayMs(attempt, response.retryAfterMs)
                    rateLimiter.penalize(waitMs)
                    delay(waitMs)
                    attempt++
                    continue
                }
                result = response
                break
            }
            if (rateLimited) throw IOException("Troppe richieste (HTTP 429)")
            if (result == null) {
                // Network failure: try the next mirror.
                domainIndex = (domainIndex + 1) % DOMAINS.size
                attemptsLeft--
                continue
            }
            if (result.code >= 500) {
                lastError = IOException("HTTP ${result.code}")
                domainIndex = (domainIndex + 1) % DOMAINS.size
                attemptsLeft--
                continue
            }
            return result
        }
        throw IOException("Impossibile raggiungere AnimeUnity: ${lastError?.message ?: "rete non disponibile"}")
    }

    private suspend fun http(client: OkHttpClient, url: String): HttpResult {
        val request = Request.Builder()
            .url(url)
            .get()
            .header("User-Agent", USER_AGENT)
            .header("Accept", "application/json, text/plain, */*")
            .header("Accept-Language", "it-IT,it;q=0.9,en-US;q=0.8,en;q=0.7")
            .build()
        client.newCall(request).awaitResponse().use { response ->
            val retryAfterSec = response.header("Retry-After")?.trim()?.toLongOrNull()
            val retryAfterMs = if (retryAfterSec != null && retryAfterSec in 1..60) retryAfterSec * 1000 else 0L
            val body = response.body?.string().orEmpty()
            return HttpResult(
                code = response.code,
                body = body,
                location = response.header("Location"),
                retryAfterMs = retryAfterMs,
            )
        }
    }

    private fun buildUrl(base: String, path: String, params: Map<String, String?>): String {
        val sb = StringBuilder(base).append(path)
        var first = true
        for ((key, value) in params) {
            if (value == null) continue
            sb.append(if (first) '?' else '&')
            first = false
            sb.append(URLEncoder.encode(key, "UTF-8")).append('=').append(URLEncoder.encode(value, "UTF-8"))
        }
        return sb.toString()
    }
}
