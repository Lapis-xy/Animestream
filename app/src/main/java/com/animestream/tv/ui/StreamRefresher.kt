package com.animestream.tv.ui

import android.net.Uri
import com.animestream.tv.data.AnimeUnityApi
import com.animestream.tv.data.StreamExpiry
import com.animestream.tv.util.StreamMirrorPolicy
import com.animestream.tv.util.StreamUriPolicy
import kotlinx.coroutines.runBlocking
import java.net.URI
import java.util.ArrayDeque

/**
 * Holds the signed stream URL for the current playback. The CDN URL lives 24 hours; a
 * request that lands within the last two minutes triggers a fresh resolve, so a long
 * pause followed by a resume never hits an expired signature. Works for both progressive
 * MP4 (each range request matches the signed URL) and HLS (only the playlist request is
 * rewritten; segment URIs have a different path and pass through untouched).
 *
 * CDN failover: the signed path+token is valid on every au-d1-01..05.vix-content.net mirror
 * and a single host can intermittently return 503. After a playback error the refresher
 * rotates to another mirror (preferring a fresh token) before giving up.
 */
class StreamRefresher(private val req: PlayerRequest) {

    @Volatile
    private var url: String = req.url

    @Volatile
    private var expiresAtSec: Long = req.expiresAtSec

    private val mirrorQueue = ArrayDeque<String>()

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
            val currentHost = hostOf(url)
            val freshHost = hostOf(fresh.url)
            // Keep using the working mirror host even when a new token is issued.
            val target = if (StreamMirrorPolicy.isMirrorHost(currentHost) && !currentHost.equals(freshHost, ignoreCase = true)) {
                StreamMirrorPolicy.rotateTo(fresh.url, currentHost)
            } else {
                fresh.url
            }
            url = target
            expiresAtSec = fresh.expiresAtSec
            url
        } catch (e: Exception) {
            url
        }
    }

    /**
     * Called when the player fails on the current URL: tries the next CDN mirror with the
     * same signed path, then a fresh resolve, then mirrors of the fresh URL.
     */
    @Synchronized
    fun refreshAfterFailure(): String {
        val failedUrl = url
        val nextMirror = mirrorQueue.pollFirst()
        if (nextMirror != null) {
            url = nextMirror
            return url
        }
        val failedHost = hostOf(failedUrl)
        val fresh = try {
            runBlocking { AnimeUnityApi.resolve(req.videoId, req.quality) }
        } catch (e: Exception) {
            null
        }
        if (fresh != null) {
            expiresAtSec = fresh.expiresAtSec
            val freshHost = hostOf(fresh.url)
            val mirrors = StreamMirrorPolicy.mirrorUrls(fresh.url)
            if (mirrors.isNotEmpty() && failedHost != null && failedHost.equals(freshHost, ignoreCase = true)) {
                // The portal handed back the same unhealthy host: switch to a mirror at once.
                url = mirrors.first()
                for (i in 1 until mirrors.size) mirrorQueue.addLast(mirrors[i])
            } else {
                url = fresh.url
                mirrorQueue.clear()
                for (m in mirrors) mirrorQueue.addLast(m)
            }
            return url
        }
        // Resolve itself failed (offline/429): rotate the failed URL to its mirrors if possible.
        val mirrors = StreamMirrorPolicy.mirrorUrls(failedUrl)
        if (mirrors.isNotEmpty()) {
            url = mirrors.first()
            for (i in 1 until mirrors.size) mirrorQueue.addLast(mirrors[i])
        }
        return url
    }

    private fun hostOf(value: String): String? = try {
        URI(value).host
    } catch (e: Exception) {
        null
    }
}
