package com.animestream.tv.util

import android.view.KeyEvent

/**
 * Pure mapping from TV remote keys to player actions. Kept free of ExoPlayer/Activity
 * state so every remote button (including the distinction between "skip intro" and
 * "next episode") can be unit-tested on the JVM.
 */
object PlayerKeyPolicy {

    enum class Action {
        TOGGLE_PLAY,
        SEEK_BACK,
        SEEK_FORWARD,
        /** Right/FF pressed: wait for key-up to tell a tap (+10 s) from a hold (+85 s). */
        RIGHT_PRESS,
        SKIP_INTRO,
        NEXT_EPISODE,
        OVERLAY_UP,
        FOCUS_SKIP_DOWN,
        MEDIA_PLAY,
        MEDIA_PAUSE,
    }

    /** OK/Enter/Play-Pause: keys that confirm or toggle playback. */
    fun isConfirmKey(keyCode: Int): Boolean = when (keyCode) {
        KeyEvent.KEYCODE_DPAD_CENTER,
        KeyEvent.KEYCODE_ENTER,
        KeyEvent.KEYCODE_NUMPAD_ENTER,
        KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
        -> true
        else -> false
    }

    fun actionFor(keyCode: Int): Action? = when (keyCode) {
        KeyEvent.KEYCODE_DPAD_CENTER,
        KeyEvent.KEYCODE_ENTER,
        KeyEvent.KEYCODE_NUMPAD_ENTER,
        KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
        -> Action.TOGGLE_PLAY
        KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_MEDIA_REWIND -> Action.SEEK_BACK
        KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> Action.RIGHT_PRESS
        KeyEvent.KEYCODE_MEDIA_SKIP_FORWARD -> Action.SKIP_INTRO
        KeyEvent.KEYCODE_MEDIA_NEXT -> Action.NEXT_EPISODE
        KeyEvent.KEYCODE_DPAD_UP -> Action.OVERLAY_UP
        KeyEvent.KEYCODE_DPAD_DOWN -> Action.FOCUS_SKIP_DOWN
        KeyEvent.KEYCODE_MEDIA_PLAY -> Action.MEDIA_PLAY
        KeyEvent.KEYCODE_MEDIA_PAUSE -> Action.MEDIA_PAUSE
        else -> null
    }

    /** Right/FF released after [holdMs]: a long press skips the intro (+85 s), a tap seeks +10 s. */
    fun rightKeyRelease(holdMs: Long): Action =
        if (PlaybackPolicy.isLongPress(holdMs)) Action.SKIP_INTRO else Action.SEEK_FORWARD
}
