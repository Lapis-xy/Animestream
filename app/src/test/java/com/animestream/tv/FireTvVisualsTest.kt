package com.animestream.tv

import android.app.Activity
import android.graphics.drawable.StateListDrawable
import android.os.Looper
import android.view.View
import android.widget.FrameLayout
import androidx.core.content.ContextCompat
import com.animestream.tv.util.tvFocus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Regression checks for Fire TV focus rendering and the player seek bar. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FireTvVisualsTest {

    @Test
    fun focusDoesNotZoomViewsSoBordersStayInsideTheirBounds() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val root = FrameLayout(activity)
        val tile = View(activity).apply {
            isFocusable = true
            isFocusableInTouchMode = true
        }
        root.addView(tile, FrameLayout.LayoutParams(120, 120))
        activity.setContentView(root)
        tile.tvFocus(1.08f, elevate = true)

        assertTrue(tile.requestFocus())
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(1f, tile.scaleX, 0.0001f)
        assertEquals(1f, tile.scaleY, 0.0001f)
        assertTrue(tile.elevation > 0f)
    }

    @Test
    fun seekBarThumbKeepsTheSameSizeWhenFocused() {
        val thumb = ContextCompat.getDrawable(
            RuntimeEnvironment.getApplication(),
            R.drawable.vlc_seekbar_thumb,
        )!!.mutate() as StateListDrawable

        thumb.state = intArrayOf()
        val normalWidth = thumb.intrinsicWidth
        val normalHeight = thumb.intrinsicHeight

        thumb.state = intArrayOf(android.R.attr.state_focused)
        val focusedWidth = thumb.intrinsicWidth
        val focusedHeight = thumb.intrinsicHeight

        assertTrue(normalWidth > 0)
        assertEquals(normalWidth, focusedWidth)
        assertEquals(normalHeight, focusedHeight)
    }
}
