package com.danieldk.splatevpn.ui.components

import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.unit.dp
import com.danieldk.splatevpn.ui.theme.LocalAppThemeColors

internal val LocalTvControls = staticCompositionLocalOf { false }

/** Draw inside the target so clipped cards and scrollers cannot hide the remote focus. */
@Composable
internal fun Modifier.tvFocusOutline(enabled: Boolean = true): Modifier {
    if (!LocalTvControls.current || !enabled) return this
    val colors = LocalAppThemeColors.current
    var focused by remember { mutableStateOf(false) }
    return this.onFocusChanged { focused = it.isFocused }.drawWithContent {
        drawContent()
        if (focused) {
            val width = 3.dp.toPx()
            val inset = width / 2
            drawRoundRect(colors.textPrimary, Offset(inset, inset),
                Size((size.width - width).coerceAtLeast(0f), (size.height - width).coerceAtLeast(0f)),
                CornerRadius(12.dp.toPx()), style = Stroke(width))
        }
    }
}

/**
 * Remember outside the lazy item. A frame delay cannot guarantee that the item is placed,
 * and scrolling an item back into view must not steal focus from the remote.
 */
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
internal fun rememberTvInitialFocus(enabled: Boolean = true, key: Any? = Unit): Modifier {
    if (!enabled) return Modifier
    val tvControls = LocalTvControls.current
    val inputMode = LocalInputModeManager.current
    val requester = remember(key) { FocusRequester() }
    var placed by remember(key) { mutableStateOf<LayoutCoordinates?>(null) }
    var finished by remember(key) { mutableStateOf(false) }
    LaunchedEffect(requester, placed) {
        val target = placed ?: return@LaunchedEffect
        // Placement callbacks run during layout. Wait for Compose to finish detaching the
        // previous focus tree before requesting focus on the new screen.
        repeat(3) {
            withFrameNanos { }
            if (finished || !target.isAttached) return@LaunchedEffect
            try {
                if (tvControls) inputMode.requestInputMode(InputMode.Keyboard)
                requester.requestFocus()
                finished = true
                return@LaunchedEffect
            } catch (error: IllegalStateException) {
                if (error.message?.contains("FocusRequester is not initialized") != true) throw error
            } catch (error: IllegalArgumentException) {
                if (error.message != "ActiveParent with no focused child") throw error
            }
        }
        // Leave focus to normal D-pad traversal if a transition outlives these attempts.
        finished = true
    }
    return Modifier.focusRequester(requester).onGloballyPositioned {
        if (!finished && it.isAttached) placed = it
    }
}
