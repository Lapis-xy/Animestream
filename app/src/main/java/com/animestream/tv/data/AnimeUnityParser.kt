package com.animestream.tv.data

import org.json.JSONArray
import org.json.JSONObject
import java.net.URLDecoder

/**
 * Pure parsing of AnimeUnity's JSON payloads. Kept free of Android types so it can be
 * unit-tested on the JVM with real `org.json` and sample payloads shaped like the live API.
 */
object AnimeUnityParser {

    private val COLOR_RE = Regex("^#[0-9a-fA-F]{6}$")
    private val QUALITY_IN_PATH_RE = Regex("/(\\d+)p\\.mp4")

    fun parseArchive(json: String): ArchivePage {
        val root = JSONObject(json)
        val arr = root.optJSONArray("data") ?: JSONArray()
        val items = ArrayList<AnimeRecord>(arr.length())
        for (i in 0 until arr.length()) {
            arr.optJSONObject(i)?.let { items.add(parseRecord(it)) }
        }
        return ArchivePage(
            items = items,
            currentPage = root.optInt("current_page", 1),
            lastPage = root.optInt("last_page", 1),
            total = root.optInt("total", items.size),
        )
    }

    fun parseRecord(o: JSONObject): AnimeRecord {
        val images = o.optJSONObject("images") ?: JSONObject()
        val variantsObj = o.optJSONObject("image_variants") ?: JSONObject()
        val posterVariants = variantsObj.optJSONObject("poster") ?: JSONObject()
        val bannerVariants = variantsObj.optJSONObject("banner") ?: JSONObject()

        // Smallest poster first: old TV boxes decode and keep far fewer pixels in memory.
        val poster = firstNonBlank(
            text(posterVariants, "384"),
            text(posterVariants, "460"),
            text(images, "poster"),
            text(posterVariants, "240"),
            text(images, "cover"),
        )
        val banner = firstNonBlank(
            text(images, "banner"),
            text(bannerVariants, "1900"),
            text(bannerVariants, "640"),
            text(images, "cover"),
            poster,
        )

        val languages = LinkedHashSet<String>()
        val statuses = LinkedHashSet<String>()
        var maxVariantEpisodes = 0
        val variants = o.optJSONArray("variants") ?: JSONArray()
        for (i in 0 until variants.length()) {
            val v = variants.optJSONObject(i) ?: continue
            text(v, "language").lowercase().takeIf { it.isNotEmpty() }?.let { languages.add(it) }
            text(v, "status").lowercase()
                .takeIf { it.isNotEmpty() && it != "undefined" }
                ?.let { statuses.add(it) }
            v.optInt("episodes_count", 0).coerceAtLeast(0).let { if (it > maxVariantEpisodes) maxVariantEpisodes = it }
        }

        // `total_episodes` is 0 while a series is airing; then `next_episode_number - 1`
        // is what has aired, and the per-variant counters cover even that when missing.
        val total = o.optInt("total_episodes", 0)
        val next = intLenient(o, "next_episode_number")
        val episodeCount = when {
            total > 0 -> total
            next > 0 -> maxOf(next - 1, maxVariantEpisodes)
            else -> maxVariantEpisodes
        }

        val title = firstNonBlank(
            text(o, "title"),
            text(o, "title_it"),
            text(o, "title_ja"),
            text(o, "slug"),
            "Sconosciuto",
        )

        return AnimeRecord(
            id = o.optLong("id", 0),
            slug = text(o, "slug"),
            title = title,
            type = text(o, "type").lowercase(),
            year = text(o, "year"),
            score = text(o, "score"),
            plot = text(o, "plot"),
            genres = namesOf(o.optJSONArray("genres")),
            studios = namesOf(o.optJSONArray("studios")),
            posterUrl = poster,
            bannerUrl = banner,
            posterColor = text(o, "poster_color").takeIf { COLOR_RE.matches(it) } ?: "",
            languages = languages.toList(),
            statuses = statuses.toList(),
            episodeCount = episodeCount,
            anilistId = longOrNull(o, "anilist_id"),
            malId = longOrNull(o, "mal_id"),
        )
    }

    fun parseEpisodes(json: String): EpisodePage {
        val root = JSONObject(json)
        val arr = root.optJSONArray("episodes") ?: JSONArray()
        val list = ArrayList<Episode>(arr.length())
        for (i in 0 until arr.length()) {
            val e = arr.optJSONObject(i) ?: continue
            val id = e.optLong("id", 0)
            if (id <= 0) continue
            val videosArr = e.optJSONArray("videos") ?: JSONArray()
            val videos = ArrayList<VideoTrack>(videosArr.length())
            for (j in 0 until videosArr.length()) {
                val v = videosArr.optJSONObject(j) ?: continue
                val vid = v.optLong("id", 0)
                if (vid <= 0) continue
                videos.add(VideoTrack(vid, text(v, "language").lowercase(), v.optInt("runtime", 0)))
            }
            list.add(Episode(id, text(e, "number"), videos))
        }
        return EpisodePage(
            episodes = list,
            tabSize = root.optInt("tab_size", 0),
            total = intLenient(root, "total"),
        )
    }

    /**
     * Finds the requested video in `/api/episodes/{id}/downloads` and returns its
     * renditions, highest first. The endpoint answers 200 with another anime's payload
     * when given a video id instead of an episode id, so a missing match is an error.
     */
    fun parseDownloads(json: String, videoId: Long): List<Rendition> {
        val arr = JSONArray(json)
        for (i in 0 until arr.length()) {
            val entry = arr.optJSONObject(i) ?: continue
            if (entry.optLong("id", 0) != videoId) continue
            val byQuality = LinkedHashMap<Int, Long>()
            val rarr = entry.optJSONArray("renditions") ?: JSONArray()
            for (j in 0 until rarr.length()) {
                val r = rarr.optJSONObject(j) ?: continue
                val q = r.optInt("quality", 0)
                if (q <= 0) continue
                val size = longLenient(r, "size")
                if ((byQuality[q] ?: 0L) < size) byQuality[q] = size
            }
            return byQuality.entries
                .map { Rendition(it.key, it.value) }
                .sortedByDescending { it.quality }
        }
        throw IllegalStateException("Il video $videoId non compare fra quelli dell'episodio.")
    }

    /** Parses the signed CDN URL out of the redirect Location (quality, expiry, filename). */
    fun parseResolvedLocation(location: String, fallbackQuality: Int): ResolvedStream? {
        if (!location.startsWith("http://") && !location.startsWith("https://")) return null
        val params = queryParams(location)
        val expires = params["expires"]?.toLongOrNull() ?: 0L
        val filename = params["filename"] ?: ""
        val path = location.substringBefore('?')
        val quality = QUALITY_IN_PATH_RE.find(path)?.groupValues?.get(1)?.toIntOrNull() ?: fallbackQuality
        return ResolvedStream(location, quality, expires, filename)
    }

    /** Decodes `a=b&c=d` query parameters, URL-decoding the values. Pure Kotlin for tests. */
    fun queryParams(url: String): Map<String, String> {
        val query = url.substringAfter('?', "")
        if (query.isEmpty()) return emptyMap()
        val out = LinkedHashMap<String, String>()
        for (part in query.split('&')) {
            if (part.isEmpty()) continue
            val idx = part.indexOf('=')
            val rawKey = if (idx >= 0) part.substring(0, idx) else part
            val rawValue = if (idx >= 0) part.substring(idx + 1) else ""
            out[decode(rawKey)] = decode(rawValue)
        }
        return out
    }

    private fun decode(value: String): String =
        try {
            URLDecoder.decode(value, "UTF-8")
        } catch (e: Exception) {
            value
        }

    private fun namesOf(arr: JSONArray?): List<String> {
        if (arr == null) return emptyList()
        val out = ArrayList<String>(arr.length())
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            text(item, "name").takeIf { it.isNotEmpty() }?.let { out.add(it) }
        }
        return out
    }

    private fun text(o: JSONObject, key: String): String {
        if (!o.has(key) || o.isNull(key)) return ""
        val value = o.optString(key, "").trim()
        return if (value == "null") "" else value
    }

    private fun intLenient(o: JSONObject, key: String): Int =
        if (!o.has(key) || o.isNull(key)) 0 else o.optString(key, "").trim().toIntOrNull() ?: 0

    private fun longLenient(o: JSONObject, key: String): Long =
        if (!o.has(key) || o.isNull(key)) 0L else o.optString(key, "").trim().toLongOrNull() ?: 0L

    private fun longOrNull(o: JSONObject, key: String): Long? =
        longLenient(o, key).takeIf { it > 0 }

    private fun firstNonBlank(vararg values: String): String =
        values.firstOrNull { it.isNotBlank() } ?: ""
}
