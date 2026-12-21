package com.animestream.tv.util

import java.util.Locale

/** Pure formatting helpers (no Android types, unit-testable on the JVM). */
object Format {

    /** `83_000` -> "1:23", `3_725_000` -> "1:02:05". */
    fun duration(ms: Long): String {
        if (ms <= 0) return "0:00"
        val total = ms / 1000
        val h = total / 3600
        val m = (total % 3600) / 60
        val s = total % 60
        return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, s)
        else String.format(Locale.US, "%d:%02d", m, s)
    }

    /** Formats resume position as time instead of percentage: "12:34 / 24:10" (or "12:34"). */
    fun continueTime(positionMs: Long, durationMs: Long): String {
        val elapsed = duration(positionMs.coerceAtLeast(0L))
        return if (durationMs > 0L) "$elapsed / ${duration(durationMs)}" else elapsed
    }

    /** Formats remaining time compactly: "11m rim.", "1h 05m rim.", "45s rim.", or "". */
    fun remainingLabel(positionMs: Long, durationMs: Long): String {
        if (durationMs <= 0L) return ""
        val remMs = durationMs - positionMs.coerceAtLeast(0L)
        if (remMs <= 0L) return ""
        val remSec = remMs / 1000L
        return when {
            remSec >= 3600L -> String.format(Locale.US, "%dh %02dm rim.", remSec / 3600L, (remSec % 3600L) / 60L)
            remSec >= 60L -> "${(remSec + 30L) / 60L}m rim."
            else -> "${remSec.coerceAtLeast(1L)}s rim."
        }
    }

    /** Rendition sizes arrive in kilobytes; prints "256 MB" (or "" when unknown). */
    fun sizeMb(sizeKb: Long): String = when {
        sizeKb <= 0 -> ""
        sizeKb >= 1024 -> String.format(Locale.US, "%d MB", Math.round(sizeKb / 1024.0))
        else -> "$sizeKb KB"
    }

    fun langLabel(lang: String): String = when (lang.lowercase()) {
        "ita" -> "ITA"
        "jpn" -> "JPN"
        "chn" -> "CHN"
        "" -> ""
        else -> lang.uppercase(Locale.US)
    }
}
