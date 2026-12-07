package dev.hermeskotlin.ui.chat

import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals

class SharedBrowserPaneTest {
    @Test fun defaultsToHalfTheChatAreaWithRoomForBothPanes() {
        assertEquals(640.dp, sharedBrowserPaneWidth(1280.dp))
        assertEquals(440.dp, sharedBrowserPaneWidth(SharedBrowserDockMinimum))
        assertEquals(0.dp, sharedBrowserPaneWidth(0.dp))
    }

    @Test fun dividerCannotSqueezeTheBrowserOrTheComposer() {
        assertEquals(440.dp, sharedBrowserPaneWidth(1280.dp, 40.dp))
        assertEquals(920.dp, sharedBrowserPaneWidth(1280.dp, 1200.dp))
        assertEquals(720.dp, sharedBrowserPaneWidth(1280.dp, 720.dp))
    }
}
