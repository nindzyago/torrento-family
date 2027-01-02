package io.github.nindzyago.torrentofamily.ui

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.nativeKeyCode
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import io.github.nindzyago.torrentofamily.ui.viewer.RemoteKey
import io.github.nindzyago.torrentofamily.ui.viewer.remoteKey
import kotlinx.coroutines.delay

/**
 * The one focusable thing of a screen that moves its highlight itself (see Moves.kt): the focus can neither get lost with
 * a tile nor go where geometry sends it. [label] is what the highlight is on, for screen readers.
 *
 * [onKey] gets arrows when they go down, with the number of repeats while held. OK and Back come when they are released,
 * and only if they were pressed here: otherwise the end of a press would act on the screen that this press has just opened.
 * OK held for half a second is [onHold], and Back held is [onHoldBack], while the key is still down; when that has nothing to do
 * and returns false, it stays a press.
 */
@Composable
internal fun RemoteSurface(
    label: String,
    onKey: (key: RemoteKey, repeat: Int) -> Boolean,
    modifier: Modifier = Modifier,
    onHold: () -> Boolean = { false },
    onHoldBack: () -> Boolean = { false },
    content: @Composable BoxScope.() -> Unit,
) {
    val focus = remember { FocusRequester() }
    val pressed = remember { mutableSetOf<RemoteKey>() }
    val handler by rememberUpdatedState(onKey)
    val hold by rememberUpdatedState(onHold)
    val holdBack by rememberUpdatedState(onHoldBack)
    KeepFocus(focus) { onFocus ->
        Box(
            modifier
                .fillMaxSize()
                .semantics {
                    contentDescription = label
                    liveRegion = LiveRegionMode.Polite
                }
                .focusRequester(focus)
                .onFocusChanged { onFocus(it.isFocused) }
                .onKeyEvent { ev ->
                    val key = remoteKey(ev.key.nativeKeyCode) ?: return@onKeyEvent false
                    val onRelease = key == RemoteKey.Ok || key == RemoteKey.Back
                    when (ev.type) {
                        KeyEventType.KeyDown -> {
                            val repeat = ev.nativeKeyEvent.repeatCount
                            if (!onRelease) return@onKeyEvent handler(key, repeat)
                            if (repeat == 0) pressed += key
                            // the system marks the first repeat, which comes after the time it takes for a long press
                            else if (ev.nativeKeyEvent.isLongPress && key in pressed && (if (key == RemoteKey.Ok) hold() else holdBack())) pressed -= key
                            true
                        }
                        KeyEventType.KeyUp -> {
                            if (onRelease && pressed.remove(key)) handler(key, 0)
                            onRelease
                        }
                        else -> false
                    }
                }
                .focusable(),
            content = content,
        )
    }
}

/** Gives [focus] the focus at the start, after the TV slept or a system window was on top, and whenever it is lost. */
@Composable
private fun KeepFocus(focus: FocusRequester, content: @Composable (onFocus: (Boolean) -> Unit) -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val window = LocalWindowInfo.current.isWindowFocused
    content { focused = it }
    LaunchedEffect(focused, window) {
        if (focused) return@LaunchedEffect
        runCatching { focus.requestFocus() }
        // the first request may come before the window is ready
        delay(100)
        if (!focused) runCatching { focus.requestFocus() }
    }
}

/**
 * Back for screens with ordinary buttons. With one of them focused, Compose spends Back on moving the focus, so it is
 * caught on the way down; as in [RemoteSurface], only a press that began here counts.
 */
@Composable
internal fun Modifier.onBack(back: () -> Unit): Modifier {
    val pressed = remember { mutableSetOf<RemoteKey>() }
    val action by rememberUpdatedState(back)
    return onPreviewKeyEvent { ev ->
        if (remoteKey(ev.key.nativeKeyCode) != RemoteKey.Back) return@onPreviewKeyEvent false
        if (ev.type == KeyEventType.KeyDown) pressed += RemoteKey.Back
        if (ev.type == KeyEventType.KeyUp && pressed.remove(RemoteKey.Back)) action()
        true
    }
}

/** Focuses [focus] once the screen it belongs to is there. */
@Composable
internal fun FocusAtStart(focus: FocusRequester, key: Any? = Unit) {
    LaunchedEffect(key) {
        delay(50)
        runCatching { focus.requestFocus() }
    }
}
