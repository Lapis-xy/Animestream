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
