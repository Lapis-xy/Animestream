package com.animestream.tv.data

/**
 * Pure helpers around renditions and expiry, so the rules can be unit-tested without
 * a network or an Android device.
 */
object QualityPolicy {

    /** The quality to start without asking: the preferred one when available, else the highest. */
    fun pickPreferred(renditions: List<Rendition>, preference: String): Rendition? {
        if (renditions.isEmpty()) return null
        preferenceNumber(preference)?.let { wanted ->
            renditions.firstOrNull { it.quality == wanted }?.let { return it }
        }
        return renditions.maxByOrNull { it.quality }
    }

    /** Order shown in the quality dialog: the preferred one first, then the rest highest-first. */
    fun orderForDialog(renditions: List<Rendition>, preference: String): List<Rendition> {
        val sorted = renditions.sortedByDescending { it.quality }
        val wanted = preferenceNumber(preference) ?: return sorted
        val preferred = sorted.firstOrNull { it.quality == wanted } ?: return sorted
        return listOf(preferred) + sorted.filter { it.quality != preferred.quality }
    }

    private fun preferenceNumber(preference: String): Int? {
        val cleaned = preference.trim().lowercase().removeSuffix("p")
        if (cleaned.isEmpty() || cleaned == "auto") return null
        return cleaned.toIntOrNull()
    }
}

object StreamExpiry {
    /** Refresh the signed URL a little before it expires, never mid-request. */
    const val REFRESH_MARGIN_SEC = 120L

    fun needsRefresh(expiresAtSec: Long, nowSec: Long): Boolean {
        if (expiresAtSec <= 0L) return false
        return nowSec >= expiresAtSec - REFRESH_MARGIN_SEC
    }
}
