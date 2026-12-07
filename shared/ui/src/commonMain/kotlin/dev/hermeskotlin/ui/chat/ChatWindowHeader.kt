package dev.hermeskotlin.ui.chat

import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.unit.Dp
import dev.hermeskotlin.core.chat.ChatState

/** One desktop browser control and one optional right-hand rail. */
data class ChatBrowserPresentation(val open: () -> Unit, val panel: (@Composable () -> Unit)? = null)
val LocalChatBrowser = compositionLocalOf<(@Composable (ChatTarget, ChatState, Dp, Boolean) -> ChatBrowserPresentation?)?> { null }
