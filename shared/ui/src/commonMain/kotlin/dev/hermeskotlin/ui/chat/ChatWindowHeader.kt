package dev.hermeskotlin.ui.chat

import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import dev.hermeskotlin.core.chat.ChatState

/** Optional desktop-only controls for the chat currently shown in this window. */
val LocalChatWindowHeader = compositionLocalOf<(@Composable (ChatTarget, ChatState) -> Unit)?> { null }
