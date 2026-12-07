package dev.hermeskotlin.ui.chat

import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.hermeskotlin.core.chat.ChatState

/** One desktop browser control and one optional right-hand rail. */
data class ChatBrowserPresentation(val open: () -> Unit, val panel: (@Composable () -> Unit)? = null)
// Preserve room for both panes; below this width the desktop presenter uses its pop-out.
val SharedBrowserDockMinimum = 800.dp
internal val SharedBrowserPaneMinimum = 440.dp
internal val SharedBrowserChatMinimum = 360.dp

internal fun sharedBrowserPaneWidth(available: Dp, requested: Dp? = null): Dp {
    val maximum = (available - SharedBrowserChatMinimum).coerceAtLeast(0.dp)
    return (requested ?: available * 0.50f).coerceIn(minOf(SharedBrowserPaneMinimum, maximum), maximum)
}

val LocalChatBrowser = compositionLocalOf<(@Composable (ChatTarget, ChatState, Dp, Boolean) -> ChatBrowserPresentation?)?> { null }
