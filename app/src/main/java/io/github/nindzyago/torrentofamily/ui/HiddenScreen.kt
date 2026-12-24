package io.github.nindzyago.torrentofamily.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DontMemoize
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import io.github.nindzyago.torrentofamily.R
import io.github.nindzyago.torrentofamily.core.NasException
import io.github.nindzyago.torrentofamily.data.MediaItem
import io.github.nindzyago.torrentofamily.ui.viewer.RemoteKey
import kotlinx.coroutines.launch

internal class HiddenState(delete: Boolean) : ReturnTo {
    /** null until the folder is read */
    var items by mutableStateOf<List<MediaItem>?>(null)
    var index by mutableIntStateOf(0)
    /** the highlighted button above the pictures, -1 when the highlight is on a picture */
    var button by mutableIntStateOf(-1)
    /** the question before the deletion */
    var asking by mutableStateOf(delete)
    /** the highlighted button of the window; the safe one at first */
    var answer by mutableIntStateOf(1)

    override fun returned(item: MediaItem) {
        items?.indexOfFirst { it.path == item.path }?.takeIf { it >= 0 }?.let { index = it }
    }

    fun ask() {
        answer = 1
        asking = true
    }
}

private const val BRING_BACK = 0
private const val DELETE = 1

/** What is hidden, in one folder or everywhere: to look at, to bring back, or to delete from the NAS. */
@Composable
internal fun HiddenScreen(screen: Screen.HiddenGrid, state: HiddenState, nav: Nav) {
    val services = LocalServices.current
    val library = services.library
    val hearts = LocalHearts.current
    val everywhere = screen.path == ARCHIVE
    val archive by library.state.collectAsState()
    val deletion by library.deletion.collectAsState()
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(screen.path, if (everywhere) 0 else archive.edition) {
        try {
            if (everywhere) services.hidden.items.collect { state.items = it } else library.listed(screen.path).collect { state.items = it.hidden }
        } catch (e: NasException) {
            error = e.code
        }
    }
    val items = state.items.orEmpty()
    val index = state.index.coerceIn(0, (items.size - 1).coerceAtLeast(0))
    val button = if (items.isEmpty()) -1 else state.button

    val going = deletion
    val window = when {
        going != null -> deletionWindow(going, library::stopDeletion, nav::back) {
            library.deletionSeen()
            state.button = -1
        }
        state.asking && items.isNotEmpty() -> deletionQuestion(items.size, onDelete = {
            state.asking = false
            library.delete(items)
        }) { state.asking = false }
        else -> null
    }

    fun onKey(key: RemoteKey, repeat: Int): Boolean {
        if (window != null) {
            val to = window.press(key, repeat, state.answer)
            // the only button of the other window says nothing about the question that may come next
            if (going == null) state.answer = to
            return true
        }
        when (key) {
            RemoteKey.Back -> nav.back()
            RemoteKey.Ok -> when {
                items.isEmpty() -> nav.back()
                button == BRING_BACK -> services.scope.launch { library.unhide(items) }
                button == DELETE -> state.ask()
                else -> nav.open(Screen.Viewer(ViewSource.Items(items), screen.title, items[index].path))
            }
            RemoteKey.Left, RemoteKey.Right, RemoteKey.Up, RemoteKey.Down, RemoteKey.Next, RemoteKey.Previous -> when {
                items.isEmpty() -> Unit
                button < 0 -> moveInGrid(index, items.size, key, repeat).let { if (it == TO_BUTTONS) state.button = BRING_BACK else state.index = it }
                key == RemoteKey.Left -> state.button = BRING_BACK
                key == RemoteKey.Right -> state.button = DELETE
                key == RemoteKey.Down && repeat == 0 -> state.button = -1
            }
            else -> return false
        }
        return true
    }

    fun onHold(): Boolean {
        if (window != null || button >= 0) return false
        val item = items.getOrNull(index) ?: return false
        services.scope.launch { library.unhide(listOf(item)) }
        hearts.say(R.string.hidden_back, Icon.Eye)
        return true
    }

    val back = stringResource(R.string.unhide_all)
    val delete = stringResource(R.string.delete_all, grouped(items.size))
    val label = when {
        window != null -> window.label(state.answer)
        items.isEmpty() -> stringResource(R.string.hidden_none)
        button == BRING_BACK -> back
        button == DELETE -> delete
        else -> items[index].name
    }
    RemoteSurface(label, @DontMemoize { key, repeat -> onKey(key, repeat) }, Modifier.background(Palette.Bg), onHold = @DontMemoize { onHold() }) {
        when {
            state.items == null && error != null -> Message(stringResource(R.string.folder_failed), errorHint(error), stringResource(R.string.back), true)
            state.items == null -> EmptyPlaces()
            items.isEmpty() -> Message(stringResource(R.string.hidden_none), stringResource(R.string.hidden_none_hint), stringResource(R.string.back), true)
            else -> CursorGrid(
                items.size, { items[it].path }, { index }, { button < 0 }, Modifier.padding(top = 94.dp).fillMaxSize(), pictures = items,
            ) { i, focused, tile ->
                PictureTile(items[i], focused, tile) { if (everywhere) PlaceName(items[i]) }
            }
        }
        Text(
            if (everywhere) stringResource(R.string.hidden_title) else stringResource(R.string.hidden_title_in, screen.title),
            fontSize = Type.Headline, fontWeight = FontWeight.Bold, color = Palette.Text, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.offset(ScreenGutter, 20.dp).width(480.dp),
        )
        if (items.isNotEmpty()) {
            Text(
                connectionText(archive.connection(screen.path.removePrefix(LOOSE))) ?: stringResource(R.string.hidden_hint), fontSize = 15.sp, color = Color(0xFFB9BDC8), maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.offset(ScreenGutter, 60.dp).width(480.dp),
            )
            Row(Modifier.align(Alignment.TopEnd).padding(end = ScreenGutter, top = 30.dp), horizontalArrangement = Arrangement.spacedBy(ButtonGap)) {
                Pill(back, button == BRING_BACK, icon = Icon.Return, sides = 14.dp)
                Pill(delete, button == DELETE, icon = Icon.Trash, sides = 14.dp)
            }
        }
        LoadingBar()
        if (window != null) QuestionWindow(window, state.answer)
    }
}
