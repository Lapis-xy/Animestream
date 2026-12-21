package com.animestream.tv.ui

import android.net.Uri
import com.animestream.tv.data.AnimeUnityApi
import com.animestream.tv.data.StreamExpiry
import com.animestream.tv.util.StreamUriPolicy
import kotlinx.coroutines.runBlocking

/**
 * Holds the signed stream URL for the current playback. The CDN URL lives 24 hours; a
 * request that lands within the last two minutes triggers a fresh resolve, so a long
 * pause followed by a resume never hits an expired signature. Works for both progressive
 * MP4 (each range request matches the signed URL) and HLS (only the playlist request is
 * rewritten; segment URIs have a different path and pass through untouched).
 */
class StreamRefresher(private val req: PlayerRequest) {

    @Volatile
    private var url: String = req.url

    @Volatile
    private var expiresAtSec: Long = req.expiresAtSec

    /** Called on the loader thread before each request. Returns the URL to use. */
    fun ensureFresh(): String {
        val nowSec = System.currentTimeMillis() / 1000
        if (StreamExpiry.needsRefresh(expiresAtSec, nowSec)) refreshNow()
        return url
    }

    /** Resolves the URI for one request, refreshing only the signed media resource itself. */
    fun resolveUri(uri: Uri): Uri {
        val current = ensureFresh()
        return if (StreamUriPolicy.sameResource(uri.toString(), current)) Uri.parse(current) else uri
    }

    /** Asks AnimeUnity for a new signed URL; returns the current URL if that fails. */
    @Synchronized
    fun refreshNow(): String {
        return try {
            val fresh = runBlocking { AnimeUnityApi.resolve(req.videoId, req.quality) }
            url = fresh.url
            expiresAtSec = fresh.expiresAtSec
            url
        } catch (e: Exception) {
            url
        }
    }
}
