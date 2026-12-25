package com.animestream.tv.ui

import android.content.Context
import android.content.Intent
import com.animestream.tv.data.AnimeRecord

/**
 * Everything PlayerActivity needs to stream one episode. The signed URL has a 24h life;
 * videoId + quality let the player ask for a fresh one if it ever expires mid-playback.
 * [recordJson] carries the anime metadata (type, statuses, episodeCount, anilistId) so the
 * player can mirror the desktop's ending/movie completion and sibling-season cleanup.
 */
data class PlayerRequest(
    val url: String,
    val episodeId: Long,
    val videoId: Long,
    val quality: Int,
    val expiresAtSec: Long,
    val animeId: Long,
    val slug: String,
    val animeTitle: String,
    val posterUrl: String,
    val episodeNumber: String,
    val language: String,
    val positionMs: Long,
    val malId: Long = 0L,
    val recordJson: String = "",
) {
    fun record(): AnimeRecord? =
        if (recordJson.isBlank()) null else runCatching { AnimeRecord.fromJson(recordJson) }.getOrNull()

    fun toIntent(context: Context): Intent =
        Intent(context, PlayerActivity::class.java).apply {
            putExtra(KEY_URL, url)
            putExtra(KEY_EPISODE_ID, episodeId)
            putExtra(KEY_VIDEO_ID, videoId)
            putExtra(KEY_QUALITY, quality)
            putExtra(KEY_EXPIRES, expiresAtSec)
            putExtra(KEY_ANIME_ID, animeId)
            putExtra(KEY_SLUG, slug)
            putExtra(KEY_ANIME_TITLE, animeTitle)
            putExtra(KEY_POSTER, posterUrl)
            putExtra(KEY_EPISODE_NUMBER, episodeNumber)
            putExtra(KEY_LANGUAGE, language)
            putExtra(KEY_POSITION, positionMs)
            putExtra(KEY_MAL_ID, malId)
            putExtra(KEY_RECORD, recordJson)
        }

    companion object {
        const val KEY_URL = "url"
        const val KEY_EPISODE_ID = "episodeId"
        const val KEY_VIDEO_ID = "videoId"
        const val KEY_QUALITY = "quality"
        const val KEY_EXPIRES = "expiresAtSec"
        const val KEY_ANIME_ID = "animeId"
        const val KEY_SLUG = "slug"
        const val KEY_ANIME_TITLE = "animeTitle"
        const val KEY_POSTER = "posterUrl"
        const val KEY_EPISODE_NUMBER = "episodeNumber"
        const val KEY_LANGUAGE = "language"
        const val KEY_POSITION = "positionMs"
        const val KEY_MAL_ID = "malId"
        const val KEY_RECORD = "recordJson"

        fun fromIntent(intent: Intent?): PlayerRequest? {
            val url = intent?.getStringExtra(KEY_URL) ?: return null
            return PlayerRequest(
                url = url,
                episodeId = intent.getLongExtra(KEY_EPISODE_ID, 0L),
                videoId = intent.getLongExtra(KEY_VIDEO_ID, 0L),
                quality = intent.getIntExtra(KEY_QUALITY, 0),
                expiresAtSec = intent.getLongExtra(KEY_EXPIRES, 0L),
                animeId = intent.getLongExtra(KEY_ANIME_ID, 0L),
                slug = intent.getStringExtra(KEY_SLUG) ?: "",
                animeTitle = intent.getStringExtra(KEY_ANIME_TITLE) ?: "",
                posterUrl = intent.getStringExtra(KEY_POSTER) ?: "",
                episodeNumber = intent.getStringExtra(KEY_EPISODE_NUMBER) ?: "",
                language = intent.getStringExtra(KEY_LANGUAGE) ?: "",
                positionMs = intent.getLongExtra(KEY_POSITION, 0L),
                malId = intent.getLongExtra(KEY_MAL_ID, 0L),
                recordJson = intent.getStringExtra(KEY_RECORD) ?: "",
            )
        }
    }
}
