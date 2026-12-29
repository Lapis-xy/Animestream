package com.animestream.tv.util

import android.graphics.Color
import android.view.View

/**
 * TV focus feedback. Views intentionally do not zoom/scale on focus: on Fire TV a scaled
 * tile or button makes its focus border bleed outside the original bounds and get clipped
 * ("eaten") by the grid/row edges. Focus stays crisp and stable through each view's
 * background/text colour selector, with optional elevation for cards.
 *
 * The legacy [scale] parameter is kept so existing call sites stay source-compatible.
 */
@Suppress("UNUSED_PARAMETER")
fun View.tvFocus(scale: Float = 1.06f, elevate: Boolean = true) {
    setOnFocusChangeListener { v, hasFocus ->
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
