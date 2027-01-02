package io.github.nindzyago.torrentofamily.ui

import android.text.format.DateUtils
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DontMemoize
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
import io.github.nindzyago.torrentofamily.data.Visit
import io.github.nindzyago.torrentofamily.ui.viewer.RemoteKey

internal class HistoryState : WithHeader {
    override var header by mutableIntStateOf(-1)
    var index by mutableIntStateOf(0)
    /** The folder under the highlight: when it is opened it becomes the first one, and the highlight goes with it. */
    var key by mutableStateOf<String?>(null)
    /** the highlight is on "clear" */
    var onClear by mutableStateOf(false)
}

private const val COLUMNS = 4
private const val ROWS = 3

/** Folders looked at lately. OK opens one at the picture that was seen last. */
@Composable
internal fun HistoryScreen(state: HistoryState, nav: Nav) {
    val services = LocalServices.current
    val visits by services.history.visits.collectAsState()
    val hidden by services.hidden.paths.collectAsState()
    val archive by services.library.state.collectAsState()
    val at = visits.whereIs(state.key, state.index) { it.path }.coerceAtLeast(0)
    val buttons = headerButtons()
    val header = state.header.coerceAtMost(buttons.lastIndex)
    val onClear = state.onClear && visits.isNotEmpty() && header < 0

    fun onKey(key: RemoteKey, repeat: Int): Boolean {
        val lit = state.header.coerceAtMost(buttons.lastIndex)
        if (lit >= 0 && key != RemoteKey.Back) {
            pressInHeader(buttons, lit, key, repeat, Tab.Recent, nav, services.settings)?.let {
                state.header = it
                state.onClear = false
            }
            return true
        }
        when (key) {
            RemoteKey.Back -> nav.back()
            RemoteKey.Ok -> when {
                visits.isEmpty() -> nav.back()
                onClear -> {
                    state.onClear = false
                    services.history.clear()
                }
                else -> visits[at].let { v ->
                    state.key = v.path
                    nav.open(Screen.Grid(v.place, v.title, start = v.last?.takeIf { it.path !in hidden }))
                }
            }
            RemoteKey.Left, RemoteKey.Right, RemoteKey.Up, RemoteKey.Down, RemoteKey.Next, RemoteKey.Previous -> when {
                visits.isEmpty() -> if (key == RemoteKey.Up && repeat == 0) state.header = Tab.Recent.ordinal
                onClear -> if (repeat == 0) {
                    if (key == RemoteKey.Down) state.onClear = false
                    if (key == RemoteKey.Up) state.header = Tab.Recent.ordinal
                }
                else -> {
                    val to = moveInGrid(at, visits.size, key, repeat, COLUMNS)
                    if (to == TO_BUTTONS) state.onClear = true else {
                        state.index = to
                        state.key = visits[to].path
                    }
                }
            }
            else -> return false
        }
        return true
    }

    fun onHold(): Boolean {
        if (onClear || state.header >= 0) return false
        val visit = visits.getOrNull(at) ?: return false
        // the next one comes under the highlight
        state.index = at
        state.key = null
        services.history.forget(visit)
        return true
    }

    val clear = stringResource(R.string.history_clear)
    val label = if (header >= 0) stringResource(buttons[header].label) else if (visits.isEmpty()) stringResource(R.string.history_empty) else if (onClear) clear else visits[at].title
    RemoteSurface(label, @DontMemoize { key, repeat -> onKey(key, repeat) }, Modifier.background(Palette.Bg), onHold = @DontMemoize { onHold() }) {
        if (visits.isEmpty()) {
            Message(stringResource(R.string.history_empty), stringResource(R.string.history_empty_hint), stringResource(R.string.back), header < 0)
        } else {
            CursorGrid(visits.size, { visits[it].path }, { at }, { !onClear && header < 0 }, Modifier.padding(top = 106.dp).fillMaxSize(), COLUMNS, ROWS, 124.dp) { i, focused, tile ->
                val visit = visits[i]
                val picture = visit.last?.takeIf { it.path !in hidden } ?: visit.cover?.takeIf { it.path !in hidden }
                PictureTile(picture, focused, tile, liked = visit.path in LocalLiked.current, empty = Icon.Folder) {
                    Box(Modifier.fillMaxSize().background(TileShade))
                    Column(Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(start = 10.dp, end = 30.dp, bottom = 7.dp)) {
                        Text(visit.title, fontSize = 15.sp, fontWeight = FontWeight.Medium, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(whenText(visit), fontSize = Type.Caption, color = Color(0xFFD5D8DF), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
        if (visits.isNotEmpty()) {
            // on the left: under the icons on the right their names come up
            Row(Modifier.offset(ScreenGutter, 68.dp), verticalAlignment = Alignment.CenterVertically) {
                Pill(clear, onClear, icon = Icon.Trash, sides = 14.dp)
                Spacer(Modifier.width(18.dp))
                Text(
                    connectionText(archive.connection(visits[at].path.removePrefix(LOOSE))) ?: if (onClear) "" else placeText(visits[at].path.removePrefix(LOOSE)) + " · " + stringResource(R.string.history_hint),
                    fontSize = 15.sp, color = Color(0xFFB9BDC8), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.width(420.dp),
                )
            }
        }
        LoadingBar()
        // last: the name of an icon comes up over what is under it
        Header(header, buttons, Tab.Recent)
    }
}

/** Up to 0.5 what lay outside of all folders was kept without its share, which says nothing when there are several sources. */
private val Visit.place get() = if (path == LOOSE) LOOSE + (last ?: cover)?.path.orEmpty().substringBeforeLast('/', "") else path

/** "yesterday, 120 photos and 3 videos" */
@Composable
private fun whenText(visit: Visit): String {
    val day = remember(visit.at) {
        DateUtils.getRelativeTimeSpanString(visit.at * 1000, System.currentTimeMillis(), DateUtils.DAY_IN_MILLIS).toString().lowercase()
    }
    return if (visit.photos < 0 || visit.videos < 0) day else day + ", " + countsText(visit.photos, visit.videos)
}
