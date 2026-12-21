package com.animestream.tv.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Client for AnimeUnity's public JSON API.
 *
 * Verified live against the portal:
 *  - catalogue/search: `GET /api/archive?page=&query=&sort_by=&language=&status=`
 *  - episodes:         `GET /api/anime/{id}/episodes?start=N` (start is an episode-number
 *                      range filter and `total` is the highest episode number, so the loop
 *                      advances by `tab_size` until start passes total)
 *  - renditions:       `GET /api/episodes/{episodeId}/downloads` (must contain the video id)
 *  - file:             `GET /episode-videos/{videoId}/download?quality=N` -> 302 Location
 *                      pointing at a signed MP4 URL valid 24h
 *
 * The portal accepts 60 requests/minute per IP, so every call goes through [pace].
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

    private const val MIN_INTERVAL_MS = 1050L
    private const val CONNECT_TIMEOUT_MS = 12_000
    private const val READ_TIMEOUT_MS = 25_000

    @Volatile
    private var domainIndex = 0

    private val paceLock = Mutex()
    private var lastRequestAtMs = 0L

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

    suspend fun episodes(animeId: Long, knownCount: Int = 0): List<Episode> = withContext(Dispatchers.IO) {
        val all = LinkedHashMap<Long, Episode>()
        var start = 1
        var tabSize = 120
        var total: Int? = null
        for (i in 0 until 200) { // no series is longer than 24000 episodes
            val page = AnimeUnityParser.parseEpisodes(
                apiGet("/api/anime/$animeId/episodes", mapOf("start" to start.toString()))
            )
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

    /** Resolves the signed MP4 URL, reading the redirect Location without following it. */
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
        while (attemptsLeft > 0) {
            val base = DOMAINS[domainIndex]
            val url = buildUrl(base, path, params)
            pace()
            val result = try {
                http(url, followRedirects)
            } catch (e: IOException) {
                lastError = e
                domainIndex = (domainIndex + 1) % DOMAINS.size
                attemptsLeft--
                continue
            }
            if (result.code == 429) {
                // "Wait", not a failure: honour Retry-After once on the same URL.
                delay(if (result.retryAfterMs in 1..60_000) result.retryAfterMs else 5_000L)
                pace()
                val retry = try {
                    http(url, followRedirects)
                } catch (e: IOException) {
                    lastError = e
                    domainIndex = (domainIndex + 1) % DOMAINS.size
                    attemptsLeft--
                    continue
                }
                if (retry.code == 429) throw IOException("Troppe richieste (HTTP 429)")
                return retry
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

    private suspend fun pace() = paceLock.withLock {
        val now = System.nanoTime() / 1_000_000
        val wait = lastRequestAtMs + MIN_INTERVAL_MS - now
        if (wait > 0) delay(wait)
        lastRequestAtMs = System.nanoTime() / 1_000_000
    }

    private fun http(url: String, followRedirects: Boolean): HttpResult {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            instanceFollowRedirects = followRedirects
            setRequestProperty("User-Agent", USER_AGENT)
            setRequestProperty("Accept", "application/json, text/plain, */*")
            setRequestProperty("Accept-Language", "it-IT,it;q=0.9,en-US;q=0.8,en;q=0.7")
        }
        return try {
            val code = conn.responseCode
            val location = conn.getHeaderField("Location")
            val retryAfterSec = conn.getHeaderField("Retry-After")?.trim()?.toLongOrNull()
            val retryAfterMs = if (retryAfterSec != null && retryAfterSec in 1..60) retryAfterSec * 1000 else 0L
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            HttpResult(code, body, location, retryAfterMs)
        } finally {
            conn.disconnect()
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
