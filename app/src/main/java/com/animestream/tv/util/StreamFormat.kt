package com.animestream.tv.util

import java.net.URI

/** Pure stream-format helpers (MP4 progressive vs HLS playlist). */
object StreamFormat {
    const val MIME_HLS = "application/x-mpegURL"

    /** True when the URL path (ignoring query/fragment) ends with `.m3u8`. */
    fun isHls(url: String): Boolean {
        val path = url.substringBefore('?').substringBefore('#').lowercase()
        return path.endsWith(".m3u8")
    }

    /** Explicit MIME type for ExoPlayer; null lets the player infer it from the URI. */
    fun mimeTypeFor(url: String): String? = if (isHls(url)) MIME_HLS else null
}

/** Decides whether a request URI is the signed stream that can be refreshed. */
object StreamUriPolicy {
    /**
     * Compares host + path, ignoring the query string (where the signature lives). HLS
     * segment requests have a different path, so they are never rewritten to the playlist.
     */
    fun sameResource(requested: String, current: String): Boolean = try {
        val a = URI(requested)
        val b = URI(current)
        val sameHost = (a.host ?: "").equals(b.host ?: "", ignoreCase = true)
        sameHost && (a.path ?: "") == (b.path ?: "")
    } catch (e: Exception) {
        requested.substringBefore('?') == current.substringBefore('?')
    }
}

/** TV player shortcuts: skip-intro jump and long-press detection. */
object PlaybackPolicy {
    const val SKIP_INTRO_MS = 85_000L
    const val LONG_PRESS_MS = 600L

    /** Current position + 85 s (standard anime opening), clamped to the duration when known. */
    fun skipIntroTarget(positionMs: Long, durationMs: Long): Long {
        val target = positionMs.coerceAtLeast(0L) + SKIP_INTRO_MS
        return if (durationMs > 0L) target.coerceAtMost(durationMs) else target
    }

    fun isLongPress(holdMs: Long, thresholdMs: Long = LONG_PRESS_MS): Boolean =
        holdMs >= thresholdMs
}
