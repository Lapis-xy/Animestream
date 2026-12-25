package com.animestream.tv

import android.view.KeyEvent
import com.animestream.tv.util.PlayerKeyPolicy
import com.animestream.tv.util.PlayerKeyPolicy.Action
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerKeyPolicyTest {

    @Test
    fun nextEpisodeAndSkipForwardAreDistinctRemoteKeys() {
        assertEquals(Action.NEXT_EPISODE, PlayerKeyPolicy.actionFor(KeyEvent.KEYCODE_MEDIA_NEXT))
        assertEquals(Action.SKIP_INTRO, PlayerKeyPolicy.actionFor(KeyEvent.KEYCODE_MEDIA_SKIP_FORWARD))
    }

    @Test
    fun dpadAndMediaKeysMapToTheExpectedActions() {
        assertEquals(Action.TOGGLE_PLAY, PlayerKeyPolicy.actionFor(KeyEvent.KEYCODE_DPAD_CENTER))
        assertEquals(Action.TOGGLE_PLAY, PlayerKeyPolicy.actionFor(KeyEvent.KEYCODE_ENTER))
        assertEquals(Action.TOGGLE_PLAY, PlayerKeyPolicy.actionFor(KeyEvent.KEYCODE_NUMPAD_ENTER))
        assertEquals(Action.TOGGLE_PLAY, PlayerKeyPolicy.actionFor(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE))
        assertEquals(Action.SEEK_BACK, PlayerKeyPolicy.actionFor(KeyEvent.KEYCODE_DPAD_LEFT))
        assertEquals(Action.SEEK_BACK, PlayerKeyPolicy.actionFor(KeyEvent.KEYCODE_MEDIA_REWIND))
        assertEquals(Action.RIGHT_PRESS, PlayerKeyPolicy.actionFor(KeyEvent.KEYCODE_DPAD_RIGHT))
        assertEquals(Action.RIGHT_PRESS, PlayerKeyPolicy.actionFor(KeyEvent.KEYCODE_MEDIA_FAST_FORWARD))
        assertEquals(Action.OVERLAY_UP, PlayerKeyPolicy.actionFor(KeyEvent.KEYCODE_DPAD_UP))
        assertEquals(Action.FOCUS_SKIP_DOWN, PlayerKeyPolicy.actionFor(KeyEvent.KEYCODE_DPAD_DOWN))
        assertEquals(Action.MEDIA_PLAY, PlayerKeyPolicy.actionFor(KeyEvent.KEYCODE_MEDIA_PLAY))
        assertEquals(Action.MEDIA_PAUSE, PlayerKeyPolicy.actionFor(KeyEvent.KEYCODE_MEDIA_PAUSE))
        assertNull(PlayerKeyPolicy.actionFor(KeyEvent.KEYCODE_VOLUME_UP))
        assertNull(PlayerKeyPolicy.actionFor(KeyEvent.KEYCODE_VOLUME_DOWN))
    }

    @Test
    fun rightKeyReleaseDistinguishesTapFromLongPress() {
        assertEquals(Action.SEEK_FORWARD, PlayerKeyPolicy.rightKeyRelease(0L))
        assertEquals(Action.SEEK_FORWARD, PlayerKeyPolicy.rightKeyRelease(599L))
        assertEquals(Action.SKIP_INTRO, PlayerKeyPolicy.rightKeyRelease(600L))
        assertEquals(Action.SKIP_INTRO, PlayerKeyPolicy.rightKeyRelease(1_500L))
    }

    @Test
    fun confirmKeysAreOnlyOkEnterAndPlayPause() {
        assertTrue(PlayerKeyPolicy.isConfirmKey(KeyEvent.KEYCODE_DPAD_CENTER))
        assertTrue(PlayerKeyPolicy.isConfirmKey(KeyEvent.KEYCODE_ENTER))
        assertTrue(PlayerKeyPolicy.isConfirmKey(KeyEvent.KEYCODE_NUMPAD_ENTER))
        assertTrue(PlayerKeyPolicy.isConfirmKey(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE))
        assertFalse(PlayerKeyPolicy.isConfirmKey(KeyEvent.KEYCODE_MEDIA_NEXT))
        assertFalse(PlayerKeyPolicy.isConfirmKey(KeyEvent.KEYCODE_MEDIA_SKIP_FORWARD))
        assertFalse(PlayerKeyPolicy.isConfirmKey(KeyEvent.KEYCODE_VOLUME_UP))
    }
}
