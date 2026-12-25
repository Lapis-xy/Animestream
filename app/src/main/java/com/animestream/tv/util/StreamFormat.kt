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

/**
 * The portal's signed URLs always point at one au-d1-0X.vix-content.net host, but the same
 * path + token is valid on every mirror and a single host can intermittently answer 503.
 * These pure helpers rotate the host while keeping the signed path/query untouched.
 */
object StreamMirrorPolicy {
    private val MIRRORS = listOf(
        "au-d1-01.vix-content.net",
        "au-d1-02.vix-content.net",
        "au-d1-03.vix-content.net",
        "au-d1-04.vix-content.net",
        "au-d1-05.vix-content.net",
    )
    private val HOST_RE = Regex("^au-d1-0\\d\\.vix-content\\.net$", RegexOption.IGNORE_CASE)

    fun isMirrorHost(host: String?): Boolean = host != null && HOST_RE.matches(host)

    /** Mirror URLs (same path + query) starting after the current host; empty for non-mirror hosts. */
    fun mirrorUrls(url: String): List<String> {
        val host = hostOf(url) ?: return emptyList()
        if (!isMirrorHost(host)) return emptyList()
        val start = MIRRORS.indexOf(host.lowercase())
        val order = if (start >= 0) MIRRORS.drop(start + 1) + MIRRORS.take(start + 1) else MIRRORS
        return order.filter { !it.equals(host, ignoreCase = true) }.mapNotNull { replaceHost(url, host, it) }
    }

    /** Same URL with the host swapped to [targetHost] when both are known CDN mirrors. */
    fun rotateTo(url: String, targetHost: String?): String {
        val host = hostOf(url) ?: return url
        if (!isMirrorHost(host) || !isMirrorHost(targetHost)) return url
        return replaceHost(url, host, targetHost!!) ?: url
    }

    private fun hostOf(url: String): String? = try {
        java.net.URI(url).host
    } catch (e: Exception) {
        null
    }

    private fun replaceHost(url: String, currentHost: String, newHost: String): String? {
        val regex = Regex("//" + Regex.escape(currentHost) + "(?=[:/])", RegexOption.IGNORE_CASE)
        return regex.replaceFirst(url, "//$newHost")
    }
}

/** TV player shortcuts: skip-intro jump, long-press detection and next-episode prefetch. */
object PlaybackPolicy {
    const val SKIP_INTRO_MS = 85_000L
    const val LONG_PRESS_MS = 600L
    const val PREFETCH_REMAINING_MS = 30_000L
    const val PREFETCH_PROGRESS = 0.9

    /** Current position + 85 s (standard anime opening), clamped to the duration when known. */
    fun skipIntroTarget(positionMs: Long, durationMs: Long): Long {
        val target = positionMs.coerceAtLeast(0L) + SKIP_INTRO_MS
        return if (durationMs > 0L) target.coerceAtMost(durationMs) else target
    }

    fun isLongPress(holdMs: Long, thresholdMs: Long = LONG_PRESS_MS): Boolean =
        holdMs >= thresholdMs

    /**
     * True when the next episode should be resolved in background: inside the last 30 s or
     * the final 10% of a finite stream. Unknown/live durations and already-prefetched
     * episodes never trigger it.
     */
    fun shouldPrefetchNext(positionMs: Long, durationMs: Long, alreadyPrefetched: Boolean): Boolean {
        if (alreadyPrefetched) return false
        if (durationMs <= 0L || positionMs <= 0L) return false
        if (positionMs >= durationMs) return false
        val remaining = durationMs - positionMs
        return remaining <= PREFETCH_REMAINING_MS || positionMs >= (durationMs * PREFETCH_PROGRESS).toLong()
    }
}
