package com.animestream.tv.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

/**
 * Looks up an AniList YouTube trailer id for an anime. AnimeUnity records already carry
 * `anilist_id`, so one small GraphQL query is enough; failures are silent (the Trailer
 * button simply does not appear).
 */
object AniListApi {

    private const val ENDPOINT = "https://graphql.anilist.co"
    private const val QUERY = "query(\$id:Int){Media(id:\$id,type:ANIME){trailer{id site}}}"
    private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

    suspend fun trailer(anilistId: Long): String? = withContext(Dispatchers.IO) {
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
                if (!response.isSuccessful) return@withContext null
                val text = response.body?.string() ?: return@withContext null
                val trailer = JSONObject(text)
                    .optJSONObject("data")
                    ?.optJSONObject("Media")
                    ?.optJSONObject("trailer")
                    ?: return@withContext null
                if (!"youtube".equals(trailer.optString("site"), ignoreCase = true)) return@withContext null
                trailer.optString("id").takeIf { it.isNotBlank() && it != "null" }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
    }
}
