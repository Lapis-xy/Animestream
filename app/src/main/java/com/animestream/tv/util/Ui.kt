package com.animestream.tv.util

import android.graphics.Color
import android.view.View

/**
 * TV focus feedback: a small scale-up and elevation while focused, back to normal when
 * focus leaves. The colour/border change itself comes from each view's background or
 * text-colour selector.
 */
fun View.tvFocus(scale: Float = 1.06f, elevate: Boolean = true) {
    setOnFocusChangeListener { v, hasFocus ->
        v.animate().cancel()
        v.animate()
            .scaleX(if (hasFocus) scale else 1f)
            .scaleY(if (hasFocus) scale else 1f)
            .setDuration(110)
            .start()
        if (elevate) {
            v.elevation = if (hasFocus) 10f * v.resources.displayMetrics.density else 0f
        }
    }
}

/** "#e49335" -> opaque colour, or null when the portal sent nothing usable. */
fun parseHexColor(hex: String): Int? =
    try {
        if (hex.isBlank()) null else Color.parseColor(hex)
    } catch (e: Exception) {
        null
    }
