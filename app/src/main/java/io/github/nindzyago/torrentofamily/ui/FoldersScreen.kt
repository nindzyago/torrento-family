package io.github.nindzyago.torrentofamily.ui

import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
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
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import io.github.nindzyago.torrentofamily.R
import io.github.nindzyago.torrentofamily.data.MediaItem
import io.github.nindzyago.torrentofamily.data.Show
import io.github.nindzyago.torrentofamily.ui.viewer.RemoteKey
import io.github.nindzyago.torrentofamily.ui.viewer.quiet
import kotlinx.coroutines.delay
import kotlin.math.abs

internal class FoldersState : WithHeader {
    override var header by mutableIntStateOf(-1)
    val folder = OpenFolder()
    var index by mutableIntStateOf(0)
    var key by mutableStateOf<String?>(null)
}

private const val PREVIEWS = 6
private const val ROW = 44f
/** Lines on the screen; the highlighted one stays in the middle, as in the prototype. */
private const val VISIBLE = 9

private val SignColor = Color(0xFF8E90A0)
private val AboutColor = Color(0xFFB9BDC8)

/**
 * The catalogue: folders on the left, what is inside the highlighted one on the right. Right and left go through the
 * levels, OK shows the highlighted folder as films (see [InsideScreen]) or, when there are no folders in it, its pictures.
 * The whole archive is one of the screens with the header, see [Tab].
 */
@Composable
internal fun FoldersScreen(path: String, state: FoldersState, nav: Nav) {
    val library = LocalServices.current.library
    val archive by library.state.collectAsState()
    val connection = archive.connection(path)
    val folder = state.folder
    folder.Read(path, archive)

    val show = LocalShow.current
    val settings = LocalServices.current.settings
    val rows = remember(path, folder.page, show) { folderRows(path, folder.page?.only(show)) }
    val at = rows.whereIs(state.key, state.index) { it.key }
    val row = rows.getOrNull(at)
    val failed = folder.failed
    val empty = folder.page != null && rows.isEmpty()
    val buttons = if (path == ARCHIVE) headerButtons() else emptyList()
    val header = state.header.coerceAtMost(buttons.lastIndex)
    // the highlight belongs to what is seen: a folder that comes in front of it later must not slip under it
    LaunchedEffect(row?.key, state.key) {
        if (row != null && rows.none { it.key == state.key }) {
            state.index = at
            state.key = row.key
        }
    }

    fun openRow(r: FolderRow, deeper: Boolean) = nav.open(
        when (r.kind) {
            FolderRow.Kind.All -> Screen.Grid(path, r.node.title)
            FolderRow.Kind.Loose -> Screen.Grid(LOOSE + r.node.path, r.node.title)
            FolderRow.Kind.Folder -> if (deeper && r.node.opensFolders) Screen.Folders(r.node.path) else screenOf(r.node)
        },
    )

    fun onKey(key: RemoteKey, repeat: Int): Boolean {
        val here = rows.whereIs(state.key, state.index) { it.key }
        val row = rows.getOrNull(here)
        fun go(to: Int) {
            if (rows.isEmpty()) return
            state.index = to.coerceIn(0, rows.lastIndex)
            state.key = rows[state.index].key
        }
        val lit = state.header.coerceAtMost(buttons.lastIndex)
        if (lit >= 0 && key != RemoteKey.Back) {
            pressInHeader(buttons, lit, key, repeat, Tab.Folders, nav, settings)?.let { state.header = it }
            return true
        }
        when (key) {
            RemoteKey.Up -> if (here > 0 && !failed) go(here - 1) else if (repeat == 0 && buttons.isNotEmpty()) state.header = Tab.Folders.ordinal
            RemoteKey.Down -> go(here + 1)
            RemoteKey.Next -> go(here + VISIBLE - 1)
            RemoteKey.Previous -> go(here - VISIBLE + 1)
            RemoteKey.Ok -> when {
                empty -> if (show == Show.All) nav.back() else settings.show(Show.All)
                !failed -> if (row != null) openRow(row, deeper = false)
                // the same password again would only bring the NAS closer to blocking the box
                folder.error == "auth" -> nav.open(Screen.Setup(archive.source(path)?.name))
                else -> {
                    library.retry(path)
                    folder.retry()
                }
            }
            // a held arrow must not run through all the levels
            RemoteKey.Right -> if (repeat == 0 && !failed && row != null) openRow(row, deeper = true)
            RemoteKey.Left -> if (repeat == 0) nav.back()
            RemoteKey.Back -> nav.back()
            RemoteKey.Play, RemoteKey.PlayPause -> if (repeat == 0 && !failed && row != null && row.kind != FolderRow.Kind.Loose && !row.wholeSource) {
                nav.open(Screen.Viewer(ViewSource.Album(row.node.path), row.node.title, null, play = true, show = show))
            }
            else -> return false
        }
        return true
    }

    /** The folder with everything in it, also when only a part is shown. */
    val whole = folder.looked(row?.node?.path?.takeIf { row.kind == FolderRow.Kind.Folder })
    val node = whole?.only(show) ?: row?.node
    val hearts = LocalHearts.current
    // before the first answer nothing is known but the path
    fun onHold(): Boolean =
        state.header < 0 && !failed && folder.page != null && node != null && row != null && row.kind != FolderRow.Kind.Loose && hearts.toggle(whole ?: folder.page?.node ?: node)

    val about = if (row == null || node == null) "" else listOfNotNull(
        if (row.kind == FolderRow.Kind.Folder) node.dates() else rowTitle(row),
        countsText(node.photos, node.videos),
    ).joinToString(", ")
    // the share has a name of its own, which says nothing here
    val title = if (path == ARCHIVE && row?.kind != FolderRow.Kind.Folder) stringResource(R.string.all_folders) else node?.title.orEmpty()
    // never "::onKey": references to a local function are equal even when what they captured has changed, and the screen would keep the first one
    val label = when {
        header >= 0 -> stringResource(buttons[header].label)
        failed -> stringResource(errorButton(folder.error))
        empty -> stringResource(if (show == Show.All) R.string.album_empty else show.nothing)
        else -> "$title, $about"
    }
    RemoteSurface(label, @DontMemoize { key, repeat -> onKey(key, repeat) }, Modifier.background(Palette.Bg), onHold = @DontMemoize { onHold() }) {
        val note = connectionText(connection)
        val only = onlyText(show)
        if (buttons.isEmpty()) Box(Modifier.offset(ScreenGutter, 24.dp)) { Logo(32.dp) }
        if (buttons.isNotEmpty()) Unit
        else if (note != null) ConnectionNote(note, Modifier.align(Alignment.TopEnd).padding(end = ScreenGutter, top = 31.dp))
        else if (only != null) Text(only, Modifier.align(Alignment.TopEnd).padding(end = ScreenGutter, top = 31.dp), fontSize = Type.Body, color = Palette.Accent, maxLines = 1)
        if (failed) {
            Message(stringResource(R.string.folder_failed), errorHint(folder.error), stringResource(errorButton(folder.error)), header < 0)
        } else if (empty) {
            if (show == Show.All) Message(stringResource(R.string.album_empty), stringResource(R.string.album_empty_hint), stringResource(R.string.back), header < 0)
            else Message(stringResource(show.nothing), stringResource(R.string.no_kind_hint), stringResource(R.string.show_everything), header < 0)
        } else {
            // under the header there is no other place for what is wrong with the NAS
            if (buttons.isNotEmpty() && note != null) ConnectionNote(note, Modifier.offset(60.dp, 82.dp).width(280.dp))
            else Text(
                trail(path),
                fontSize = Type.Caption, color = Palette.Muted, maxLines = 1, overflow = TextOverflow.StartEllipsis,
                modifier = Modifier.offset(60.dp, 82.dp).width(264.dp),
            )
            FolderList(rows, at, header < 0, Modifier.offset(ScreenGutter, 112.dp).width(276.dp).height((540 - 112).dp))
            if (row != null && node != null) {
                // while it is not known what is inside there are empty places; when it is, only as many as there are pictures
                val places = if (node.frames.isNotEmpty()) node.frames.size.coerceAtMost(PREVIEWS) else if (node.total == 0) 0 else PREVIEWS
                Inside(title, about, node.frames, places, Modifier.offset(356.dp, 78.dp).size(556.dp, 400.dp))
                Row(Modifier.offset(356.dp, 482.dp), horizontalArrangement = Arrangement.spacedBy(22.dp)) {
                    val folders = row.kind == FolderRow.Kind.Folder && node.opensFolders
                    KeyHint("OK", stringResource(if (folders) R.string.hint_as_films else R.string.hint_pictures))
                    if (folders) KeyHint("→", stringResource(R.string.hint_deeper))
                }
                if (row.kind != FolderRow.Kind.Loose) Box(Modifier.offset(356.dp, 509.dp)) {
                    KeyHint(stringResource(R.string.hint_hold), stringResource(if (node.path in LocalLiked.current) R.string.hint_unlike else R.string.hint_like))
                }
            }
        }
        // last: the name of an icon comes up over what is under it
        if (buttons.isNotEmpty()) Header(header, buttons, Tab.Folders)
    }
}

/** What a key of the remote does here. */
@Composable
private fun KeyHint(key: String, text: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.background(Palette.SurfaceHi, Radius.S).padding(horizontal = 8.dp, vertical = 2.dp)) {
            Text(key, fontSize = Type.Caption, fontWeight = FontWeight.Medium, color = Palette.Text)
        }
        Spacer(Modifier.width(8.dp))
        Text(text, fontSize = Type.Caption, color = AboutColor, maxLines = 1)
    }
}

/** Everything of a source is not an album: nobody looks through it, and the NAS would be read for minutes. */
private val FolderRow.wholeSource get() = node.path.lastIndexOf('/') <= 0 && node.opensFolders

/** "All folders / Trips / Kenya"; with several sources the name of this one comes before the trips. */
@Composable
internal fun trail(path: String): String {
    val library = LocalServices.current.library.state.collectAsState().value
    val source = if (library.sources.size > 1 && path != ARCHIVE) listOfNotNull(library.source(path)?.name) else emptyList()
    return (listOf(stringResource(R.string.all_folders)) + source + crumbs(path)).joinToString(" / ")
}

@Composable
private fun Inside(title: String, about: String, frames: List<MediaItem>, places: Int, modifier: Modifier) {
    Box(modifier) {
        Heading(title, 30.sp, Modifier.fillMaxWidth())
        Text(
            about, fontSize = 16.sp, color = AboutColor, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.offset(y = 42.dp).fillMaxWidth(),
        )
        for (i in 0 until places) Preview(frames.getOrNull(i), PreviewPlaces[i], sharp = i == 0)
    }
}

@Composable
private fun rowTitle(row: FolderRow): String = when (row.kind) {
    FolderRow.Kind.All -> stringResource(R.string.row_all)
    FolderRow.Kind.Loose -> stringResource(R.string.row_loose)
    FolderRow.Kind.Folder -> row.node.title
}

@Composable
private fun FolderList(rows: List<FolderRow>, selected: Int, lit: Boolean, modifier: Modifier) {
    val top = (selected - VISIBLE / 2).coerceIn(0, (rows.size - VISIBLE).coerceAtLeast(0))
    val list = rememberLazyListState(initialFirstVisibleItemIndex = top)
    val rowPx = with(LocalDensity.current) { ROW.dp.toPx() }
    val liked = LocalLiked.current
    LaunchedEffect(top, rows.size) {
        val by = (top - list.firstVisibleItemIndex) * rowPx - list.firstVisibleItemScrollOffset
        if (abs(by) > 3 * rowPx) list.scrollToItem(top) else if (abs(by) >= 1f) list.animateScrollBy(by, tween(120))
    }
    // the padding lets the last lines come up to their places
    LazyColumn(modifier, state = list, contentPadding = PaddingValues(bottom = 48.dp), userScrollEnabled = false) {
        itemsIndexed(rows, key = { _, r -> r.key }) { i, r ->
            val focused = lit && i == selected
            val content = if (focused) Palette.OnAccent else Palette.Text
            val sign = if (focused) Palette.OnAccent else SignColor
            Row(
                Modifier
                    .fillMaxWidth()
                    .height(ROW.dp)
                    .then(if (focused) Modifier.background(Palette.Accent, Radius.Row) else Modifier)
                    .padding(start = 13.dp, end = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val icon = when {
                    r.kind == FolderRow.Kind.All -> Icon.All
                    r.kind == FolderRow.Kind.Loose -> Icon.Picture
                    r.node.isLibrary -> Icon.Library
                    else -> Icon.Folder
                }
                TvIcon(icon, sign, 20.dp)
                Spacer(Modifier.width(11.dp))
                Text(
                    rowTitle(r), modifier = Modifier.weight(1f), fontSize = Type.Body, color = content,
                    fontWeight = if (focused) FontWeight.Medium else FontWeight.Normal, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                if (r.kind == FolderRow.Kind.Folder && r.node.path in liked) {
                    TvIcon(Icon.HeartFilled, if (focused) Palette.OnAccent else Palette.Accent, 14.dp)
                    Spacer(Modifier.width(6.dp))
                }
                if (r.kind == FolderRow.Kind.Folder && r.node.opensFolders) TvIcon(Icon.ChevronRight, sign, 16.dp)
            }
        }
    }
}

private class PreviewPlace(val x: Dp, val y: Dp, val width: Dp, val height: Dp)

/** One big picture, two beside it, three below. */
private val PreviewPlaces = listOf(
    PreviewPlace(0.dp, 78.dp, 368.dp, 207.dp), PreviewPlace(376.dp, 78.dp, 180.dp, 99.5.dp), PreviewPlace(376.dp, 185.5.dp, 180.dp, 99.5.dp),
    PreviewPlace(0.dp, 293.dp, 180.dp, 101.dp), PreviewPlace(188.dp, 293.dp, 180.dp, 101.dp), PreviewPlace(376.dp, 293.dp, 180.dp, 101.dp),
)

/** [sharp]: the small picture is too coarse for the big place, so the full one is loaded when the highlight stays. */
@Composable
private fun Preview(item: MediaItem?, place: PreviewPlace, sharp: Boolean) {
    val images = LocalServices.current.images
    val turn = if (item == null) 0 else images.turns.of(item)
    var full by remember(item?.path, turn) { mutableStateOf<ImageBitmap?>(null) }
    if (sharp && item != null) LaunchedEffect(item.path, turn) {
        delay(600)
        full = quiet { images.screen(item, keep = true) }?.asImageBitmap()
    }
    PictureTile(item, false, Modifier.offset(place.x, place.y).size(place.width, place.height), empty = Icon.Picture) {
        full?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
    }
}

/** Library.retry needs a moment to forget the last failure; asking sooner would get the same answer. */
internal const val RETRY_PAUSE = 300L

/** What to do about an error [code] of the NAS. */
@Composable
internal fun errorHint(code: String?): String = stringResource(
    when (code) {
        "auth" -> R.string.error_auth_hint
        "denied" -> R.string.error_denied_hint
        "notfound" -> R.string.error_notfound_hint
        "unplugged" -> R.string.error_unplugged_hint
        "permission" -> R.string.pick_permission
        else -> R.string.error_offline_hint
    },
)

internal fun errorButton(code: String?): Int = if (code == "auth") R.string.enter_password else R.string.try_again
