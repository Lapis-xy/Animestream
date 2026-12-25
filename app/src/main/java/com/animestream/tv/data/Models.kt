package com.animestream.tv.data

import org.json.JSONArray
import org.json.JSONObject

/**
 * One anime as AnimeUnity's public JSON API describes it. Every field we show is
 * already in `/api/archive`, so a card needs no second request.
 */
data class AnimeRecord(
    val id: Long,
    val slug: String,
    val title: String,
    val type: String,
    val year: String,
    val score: String,
    val plot: String,
    val genres: List<String>,
    val studios: List<String>,
    val posterUrl: String,
    val bannerUrl: String,
    val posterColor: String,
    val languages: List<String>,
    val statuses: List<String>,
    val episodeCount: Int,
    val anilistId: Long?,
    val malId: Long?,
) {
    val dubbed: Boolean get() = languages.any { it.equals("ita", ignoreCase = true) }

    fun typeLabel(): String = when (type.lowercase()) {
        "tv" -> "TV"
        "movie" -> "Film"
        "ova" -> "OVA"
        "special" -> "Special"
        "ona" -> "ONA"
        "" -> ""
        else -> type.uppercase()
    }

    fun metaLine(includeScore: Boolean = true): String {
        val parts = ArrayList<String>()
        typeLabel().takeIf { it.isNotEmpty() }?.let { parts.add(it) }
        when {
            statuses.any { it.equals("ongoing", ignoreCase = true) } -> parts.add("In corso")
            statuses.any { it.equals("completed", ignoreCase = true) } -> parts.add("Concluso")
        }
        year.takeIf { it.isNotBlank() }?.let { parts.add(it) }
        if (includeScore) {
            score.takeIf { it.isNotBlank() && it != "0" && it != "0.0" }?.let { parts.add("★ $it") }
        }
        if (episodeCount > 0) parts.add("$episodeCount ep")
        if (dubbed) parts.add("DUB")
        return parts.joinToString("  ·  ")
    }

    fun toJson(): String = JSONObject().apply {
        put("id", id)
        put("slug", slug)
        put("title", title)
        put("type", type)
        put("year", year)
        put("score", score)
        put("plot", plot)
        put("genres", JSONArray(genres))
        put("studios", JSONArray(studios))
        put("posterUrl", posterUrl)
        put("bannerUrl", bannerUrl)
        put("posterColor", posterColor)
        put("languages", JSONArray(languages))
        put("statuses", JSONArray(statuses))
        put("episodeCount", episodeCount)
        put("anilistId", anilistId ?: JSONObject.NULL)
        put("malId", malId ?: JSONObject.NULL)
    }.toString()

    companion object {
        fun fromJson(raw: String): AnimeRecord {
            val o = JSONObject(raw)
            return AnimeRecord(
                id = o.optLong("id"),
                slug = o.optString("slug"),
                title = o.optString("title"),
                type = o.optString("type"),
                year = o.optString("year"),
                score = o.optString("score"),
                plot = o.optString("plot"),
                genres = o.optJSONArray("genres").toStringList(),
                studios = o.optJSONArray("studios").toStringList(),
                posterUrl = o.optString("posterUrl"),
                bannerUrl = o.optString("bannerUrl"),
                posterColor = o.optString("posterColor"),
                languages = o.optJSONArray("languages").toStringList(),
                statuses = o.optJSONArray("statuses").toStringList(),
                episodeCount = o.optInt("episodeCount"),
                anilistId = if (o.isNull("anilistId")) null else o.optLong("anilistId"),
                malId = if (o.isNull("malId")) null else o.optLong("malId"),
            )
        }

        private fun JSONArray?.toStringList(): List<String> {
            if (this == null) return emptyList()
            val out = ArrayList<String>(length())
            for (i in 0 until length()) out.add(optString(i, ""))
            return out
        }
    }
}

data class VideoTrack(val id: Long, val language: String, val runtimeSec: Int)

data class Episode(val id: Long, val number: String, val videos: List<VideoTrack>) {
    /** The track for the edition the user picked (e.g. "ita" or "jpn"), or null if absent. */
    fun trackFor(edition: String?): VideoTrack? {
        if (edition != null) return videos.firstOrNull { it.language == edition }
        for (wanted in DEFAULT_LANGUAGES) videos.firstOrNull { it.language == wanted }?.let { return it }
        return videos.firstOrNull()
    }

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("number", number)
        put("videos", JSONArray().apply {
            for (v in videos) {
                put(JSONObject().apply {
                    put("id", v.id)
                    put("language", v.language)
                    put("runtime", v.runtimeSec)
                })
            }
        })
    }

    companion object {
        /** Same preference order as the reference desktop client: Italian first, then Japanese. */
        val DEFAULT_LANGUAGES = listOf("ita", "jpn")

        fun fromJson(o: JSONObject): Episode? {
            val id = o.optLong("id", 0)
            if (id <= 0) return null
            val videosArr = o.optJSONArray("videos") ?: JSONArray()
            val videos = ArrayList<VideoTrack>(videosArr.length())
            for (i in 0 until videosArr.length()) {
                val v = videosArr.optJSONObject(i) ?: continue
                val vid = v.optLong("id", 0)
                if (vid <= 0) continue
                videos.add(VideoTrack(vid, v.optString("language"), v.optInt("runtime", 0)))
            }
            return Episode(id, o.optString("number"), videos)
        }
    }
}

data class Rendition(val quality: Int, val sizeKb: Long)

data class ResolvedStream(val url: String, val quality: Int, val expiresAtSec: Long, val filename: String)

data class ArchivePage(val items: List<AnimeRecord>, val currentPage: Int, val lastPage: Int, val total: Int)

data class EpisodePage(val episodes: List<Episode>, val tabSize: Int, val total: Int)

/** One related season returned by AniList's `relations` edge. */
data class AnimeSeason(
    val id: Long,
    val malId: Long?,
    val title: String,
    val relationType: String,
    val seasonYear: Int,
    val format: String,
    val depth: Int = 0,
)

data class StreamProbeResult(
    val ok: Boolean,
    val status: Int,
    val contentType: String,
    val error: String = "",
)
