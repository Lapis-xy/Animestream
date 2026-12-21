package com.animestream.tv.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Looks up an AniList YouTube trailer id for an anime. AnimeUnity records already carry
 * `anilist_id`, so one small GraphQL query is enough; failures are silent (the Trailer
 * button simply does not appear).
 */
object AniListApi {

    private const val ENDPOINT = "https://graphql.anilist.co"
    private const val QUERY = "query(\$id:Int){Media(id:\$id,type:ANIME){trailer{id site}}}"

    suspend fun trailer(anilistId: Long): String? = withContext(Dispatchers.IO) {
        try {
            val payload = JSONObject()
                .put("query", QUERY)
                .put("variables", JSONObject().put("id", anilistId))
                .toString()
            val conn = (URL(ENDPOINT).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 8_000
                readTimeout = 10_000
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("Accept", "application/json")
                setRequestProperty("User-Agent", AnimeUnityApi.USER_AGENT)
            }
            try {
                conn.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
                val code = conn.responseCode
                if (code !in 200..299) return@withContext null
                val text = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                val trailer = JSONObject(text)
                    .optJSONObject("data")
                    ?.optJSONObject("Media")
                    ?.optJSONObject("trailer")
                    ?: return@withContext null
                if (!"youtube".equals(trailer.optString("site"), ignoreCase = true)) return@withContext null
                trailer.optString("id").takeIf { it.isNotBlank() && it != "null" }
            } finally {
                conn.disconnect()
            }
        } catch (e: Exception) {
            null
        }
    }
}
