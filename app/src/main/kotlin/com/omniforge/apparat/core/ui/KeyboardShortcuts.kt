package com.omniforge.apparat.core.ui

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.VisualTransformation
import kotlinx.coroutines.delay

/**
 * What the keyboard shortcuts (Ctrl+O, Ctrl+S, Ctrl+Shift+S, Ctrl+F) do on the screen that's
 * showing. Screens and shared controls register a handler while they're on screen. The shared
 * Android screens get theirs from sourcePatches in app/build.gradle.kts and from android-overrides/,
 * so the Android app itself never sees this.
 */
object KeyboardShortcuts {
    enum class Action { OPEN, SAVE, SAVE_AS, FIND }

    private class Entry(val action: Action, val handler: () -> Unit)

    private val entries = mutableListOf<Entry>()

    /** Set when Find was pressed away from Home; Home focuses its search box once shown. */
    @Volatile
    var pendingFind = false

    fun register(action: Action, handler: () -> Unit): Any = Entry(action, handler).also { synchronized(entries) { entries += it } }

    fun unregister(token: Any) { synchronized(entries) { entries.remove(token) } }

    /**
     * Runs the handler for [action]; false when the screen has none. Open goes to the first
     * picker on screen (the main input); Save to the newest result.
     */
    fun trigger(action: Action): Boolean {
        val entry = synchronized(entries) {
            val matching = entries.filter { it.action == action }
            if (action == Action.OPEN || action == Action.FIND) matching.firstOrNull() else matching.lastOrNull()
        } ?: return false
        entry.handler()
        return true
    }
}

/** Handles [action] while this is on screen and [enabled]. */
@Composable
fun ShortcutHandler(action: KeyboardShortcuts.Action, enabled: Boolean = true, handler: () -> Unit) {
    val current by rememberUpdatedState(handler)
    DisposableEffect(action, enabled) {
        val token = if (enabled) KeyboardShortcuts.register(action) { current() } else null
        onDispose { token?.let(KeyboardShortcuts::unregister) }
    }
}

/**
 * Home's search box on desktop: a BasicTextField that Ctrl+F focuses. HomeScreen.kt is pointed at
 * it by sourcePatches in app/build.gradle.kts.
 */
@Composable
fun FindableTextField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    readOnly: Boolean = false,
    textStyle: TextStyle = TextStyle.Default,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    singleLine: Boolean = false,
    maxLines: Int = if (singleLine) 1 else Int.MAX_VALUE,
    minLines: Int = 1,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    onTextLayout: (TextLayoutResult) -> Unit = {},
    interactionSource: MutableInteractionSource? = null,
    cursorBrush: Brush = SolidColor(Color.Black),
    decorationBox: @Composable (innerTextField: @Composable () -> Unit) -> Unit = { innerTextField -> innerTextField() }
) {
    val focus = remember { FocusRequester() }
    ShortcutHandler(KeyboardShortcuts.Action.FIND) { runCatching { focus.requestFocus() } }
    LaunchedEffect(Unit) {
        if (KeyboardShortcuts.pendingFind) {
            KeyboardShortcuts.pendingFind = false
            delay(50)
            runCatching { focus.requestFocus() }
        }
    }
    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier.focusRequester(focus),
        enabled = enabled,
        readOnly = readOnly,
        textStyle = textStyle,
        keyboardOptions = keyboardOptions,
        keyboardActions = keyboardActions,
        singleLine = singleLine,
        maxLines = maxLines,
        minLines = minLines,
        visualTransformation = visualTransformation,
        onTextLayout = onTextLayout,
        interactionSource = interactionSource,
        cursorBrush = cursorBrush,
        decorationBox = decorationBox
    )
}
