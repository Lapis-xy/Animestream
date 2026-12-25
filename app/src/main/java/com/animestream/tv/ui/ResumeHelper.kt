package com.animestream.tv.ui

import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import com.animestream.tv.data.AnimeUnityApi
import com.animestream.tv.data.ContinueEntry
import kotlinx.coroutines.launch

/** Resolves a fresh signed URL for a "continue watching" entry and opens the player. */
object ResumeHelper {

    fun resume(activity: ComponentActivity, entry: ContinueEntry) {
        Toast.makeText(activity, "Avvio Ep ${entry.episodeNumber}…", Toast.LENGTH_SHORT).show()
        activity.lifecycleScope.launch {
            val result = runCatching { AnimeUnityApi.resolve(entry.videoId, entry.quality) }
            result.onSuccess { stream ->
                val savedRecord = com.animestream.tv.data.WatchStore.savedAnimeEntries()
                    .firstOrNull { it.animeId == entry.animeId }
                    ?.toRecord()
                val request = PlayerRequest(
                    url = stream.url,
                    episodeId = entry.episodeId,
                    videoId = entry.videoId,
                    quality = stream.quality,
                    expiresAtSec = stream.expiresAtSec,
                    animeId = entry.animeId,
                    slug = entry.slug,
                    animeTitle = entry.title,
                    posterUrl = entry.posterUrl,
                    episodeNumber = entry.episodeNumber,
                    language = entry.language,
                    positionMs = entry.positionMs,
                    malId = entry.malId,
                    recordJson = savedRecord?.toJson() ?: "",
                )
                activity.startActivity(request.toIntent(activity))
            }.onFailure { e ->
                Toast.makeText(
                    activity,
                    "Impossibile riprendere: ${e.message ?: "errore di rete"}",
                    Toast.LENGTH_LONG,
                ).show()
            }
        }
    }
}
