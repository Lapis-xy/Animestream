package com.animestream.tv.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.TimeUnit

enum class SkipIntervalType(val apiValue: String, val buttonLabel: String, val skippedPulse: String) {
    OP("op", "Salta intro", "⏭  Intro saltata"),
    ED("ed", "Salta ending", "⏭  Ending saltato"),
    RECAP("recap", "Salta recap", "⏭  Recap saltato");

    companion object {
        fun fromApiValue(raw: String): SkipIntervalType? =
            entries.firstOrNull { it.apiValue.equals(raw.trim(), ignoreCase = true) }
    }
}

data class SkipInterval(
    val type: SkipIntervalType,
    val startMs: Long,
    val endMs: Long,
) {
    fun contains(positionMs: Long): Boolean = positionMs in startMs until endMs
}

object SkipMode {
    const val OFF = "off"
    const val BUTTON = "button"
    const val AUTO = "auto"

    fun normalize(raw: String?): String = when (raw) {
        OFF, BUTTON, AUTO -> raw
        else -> BUTTON
    }
}

/** Pure JSON parser and episode-number helper for AniSkip v2 (unit-testable on JVM). */
object AniSkipParser {

    fun parseEpisodeNumber(raw: String): Int? {
        val cleaned = raw.trim()
        if (cleaned.isEmpty()) return null
        cleaned.toIntOrNull()?.let { return if (it > 0) it else null }
        val asDouble = cleaned.toDoubleOrNull() ?: return null
        if (asDouble <= 0.0 || asDouble % 1.0 != 0.0) return null
        return asDouble.toInt()
    }

    fun parse(body: String): List<SkipInterval> {
        if (body.isBlank()) return emptyList()
        return try {
            val root = JSONObject(body)
            if (!root.optBoolean("found", false)) return emptyList()
            val results = root.optJSONArray("results") ?: return emptyList()
            val out = ArrayList<SkipInterval>(results.length())
            for (i in 0 until results.length()) {
                val item = results.optJSONObject(i) ?: continue
                val type = SkipIntervalType.fromApiValue(item.optString("skipType")) ?: continue
                val interval = item.optJSONObject("interval") ?: continue
                val startSec = interval.optDouble("startTime", Double.NaN)
                val endSec = interval.optDouble("endTime", Double.NaN)
                if (!startSec.isFinite() || !endSec.isFinite()) continue
                val startMs = (startSec * 1000.0).toLong().coerceAtLeast(0L)
                val endMs = (endSec * 1000.0).toLong()
                if (endMs <= startMs + 1_000L) continue
                out.add(SkipInterval(type, startMs, endMs))
            }
            out.sortedBy { it.startMs }
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun findActiveInterval(
        intervals: List<SkipInterval>,
        positionMs: Long,
        includeEd: Boolean,
        includeRecap: Boolean,
    ): SkipInterval? = intervals.firstOrNull { interval ->
        when (interval.type) {
            SkipIntervalType.OP -> true
            SkipIntervalType.ED -> includeEd
            SkipIntervalType.RECAP -> includeRecap
        } && interval.contains(positionMs)
    }
}

/**
 * Lightweight, offline-safe client for AniSkip v2 (free, no API key).
 * Always returns an empty list on 404, missing data, timeouts, or network errors so
 * playback is never delayed or interrupted.
 */
object AniSkipApi {

    private const val BASE_URL = "https://api.aniskip.com/v2/skip-times"

    private val client: OkHttpClient by lazy {
        HttpClient.base.newBuilder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(6, TimeUnit.SECONDS)
            .callTimeout(8, TimeUnit.SECONDS)
            .build()
    }

    fun buildUrl(malId: Long, episodeNumber: Int, episodeLengthSec: Double): String = buildString {
        append(BASE_URL).append('/').append(malId).append('/').append(episodeNumber)
        append("?types=op&types=ed&types=recap")
        if (episodeLengthSec > 0.0 && episodeLengthSec.isFinite()) {
            append("&episodeLength=").append(String.format(Locale.US, "%.2f", episodeLengthSec))
        }
    }

    suspend fun fetchSkipTimes(
        malId: Long,
        episodeNumber: Int,
        episodeLengthSec: Double,
        httpClient: OkHttpClient = client,
        baseUrlOverride: String? = null,
    ): List<SkipInterval> = withContext(Dispatchers.IO) {
        if (malId <= 0L || episodeNumber <= 0) return@withContext emptyList()
        val url = if (baseUrlOverride == null) {
            buildUrl(malId, episodeNumber, episodeLengthSec)
        } else {
            buildString {
                append(baseUrlOverride.trimEnd('/')).append('/').append(malId).append('/').append(episodeNumber)
                append("?types=op&types=ed&types=recap")
                if (episodeLengthSec > 0.0 && episodeLengthSec.isFinite()) {
                    append("&episodeLength=").append(String.format(Locale.US, "%.2f", episodeLengthSec))
                }
            }
        }
        val request = Request.Builder()
            .url(url)
            .get()
            .header("Accept", "application/json")
            .header("User-Agent", AnimeUnityApi.USER_AGENT)
            .build()
        try {
            httpClient.newCall(request).awaitResponse().use { response ->
                if (!response.isSuccessful) return@use emptyList()
                AniSkipParser.parse(response.body?.string().orEmpty())
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            emptyList()
        }
    }
}
