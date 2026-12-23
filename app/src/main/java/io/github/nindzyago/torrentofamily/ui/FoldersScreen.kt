package io.github.nindzyago.torrentofamily.ui

import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.animateScrollBy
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
import androidx.compose.foundation.shape.RoundedCornerShape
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
import io.github.nindzyago.torrentofamily.core.NasException
import io.github.nindzyago.torrentofamily.data.Connection
import io.github.nindzyago.torrentofamily.data.FolderPage
import io.github.nindzyago.torrentofamily.data.MediaItem
import io.github.nindzyago.torrentofamily.data.Node
import io.github.nindzyago.torrentofamily.ui.viewer.RemoteKey
import io.github.nindzyago.torrentofamily.ui.viewer.quiet
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.catch
import kotlin.math.abs

/** A line of the list: everything together, the pictures that lie in no folder, or a folder. */
internal data class FolderRow(val kind: Kind, val node: Node) {
    enum class Kind { All, Loose, Folder }

    val key get() = if (kind == Kind.Folder) node.path else kind.name
}

/** Before the first answer there is already "everything together", so the highlight has a place and OK works. */
internal fun folderRows(path: String, page: FolderPage?): List<FolderRow> {
    if (page == null) return listOf(FolderRow(FolderRow.Kind.All, Node(path, crumbs(path).lastOrNull().orEmpty())))
    val loose = page.items.takeIf { it.isNotEmpty() && page.folders.isNotEmpty() }?.let { items ->
        page.node.copy(photos = items.count { !it.isVideo }, videos = items.count { it.isVideo }, frames = items.take(PREVIEWS))
    }
    return listOf(FolderRow(FolderRow.Kind.All, page.node)) +
        listOfNotNull(loose?.let { FolderRow(FolderRow.Kind.Loose, it) }) +
        page.folders.map { FolderRow(FolderRow.Kind.Folder, it) }
}

internal class FoldersState {
    var page by mutableStateOf<FolderPage?>(null)
    var index by mutableIntStateOf(0)
    var key by mutableStateOf<String?>(null)
}

private const val PREVIEWS = 6
private const val ROW = 44f
/** Lines on the screen; the highlighted one stays in the middle, as in the prototype. */
private const val VISIBLE = 9

private val SignColor = Color(0xFF8E90A0)
private val AboutColor = Color(0xFFB9BDC8)

/** Folders of a section on the left, what is inside the highlighted one on the right. Left goes one level up. */
@Composable
internal fun FoldersScreen(path: String, state: FoldersState, nav: Nav) {
    val library = LocalServices.current.library
    val archive by library.state.collectAsState()
    val connection = archive.connection
    val counting = archive.scan != null
    var error by remember { mutableStateOf<String?>(null) }
    var attempt by remember { mutableIntStateOf(0) }
    // once more when the walk over the NAS ends: now the folders have their numbers
    LaunchedEffect(path, attempt, counting) {
        error = null
        if (attempt > 0) delay(RETRY_PAUSE)
        try {
            library.folder(path).collect { state.page = it }
        } catch (e: NasException) {
            error = e.code
        }
    }

    // the NAS came back by itself
    LaunchedEffect(connection == Connection.Online) { if (connection == Connection.Online && error != null) attempt++ }

    val rows = remember(path, state.page) { folderRows(path, state.page) }
    val at = rows.whereIs(state.key, state.index) { it.key }
    val row = rows[at]
    val failed = error != null && state.page == null

    fun openRow(r: FolderRow) = nav.open(
        when (r.kind) {
            FolderRow.Kind.All -> Screen.Grid(path, r.node.title)
            FolderRow.Kind.Loose -> Screen.Grid(LOOSE + path, r.node.title)
            FolderRow.Kind.Folder -> screenOf(r.node)
        },
    )

    fun onKey(key: RemoteKey, repeat: Int): Boolean {
        val here = rows.whereIs(state.key, state.index) { it.key }
        fun go(to: Int) {
            state.index = to.coerceIn(0, rows.lastIndex)
            state.key = rows[state.index].key
        }
        when (key) {
            RemoteKey.Up -> go(here - 1)
            RemoteKey.Down -> go(here + 1)
            RemoteKey.Next -> go(here + VISIBLE - 1)
            RemoteKey.Previous -> go(here - VISIBLE + 1)
            RemoteKey.Ok -> when {
                !failed -> openRow(rows[here])
                // the same password again would only bring the NAS closer to blocking the box
                error == "auth" -> nav.open(Screen.Setup)
                else -> {
                    library.retry()
                    attempt++
                }
            }
            // a held arrow must not run through all the levels
            RemoteKey.Right -> if (repeat == 0 && !failed) openRow(rows[here])
            RemoteKey.Left -> if (repeat == 0) nav.back()
            RemoteKey.Back -> nav.back()
            RemoteKey.Play, RemoteKey.PlayPause -> if (repeat == 0 && !failed && rows[here].kind != FolderRow.Kind.Loose) {
                nav.open(Screen.Viewer(ViewSource.Album(rows[here].node.path), rows[here].node.title, null, play = true))
            }
            else -> return false
        }
        return true
    }

    // a folder the walk has not reached yet has neither numbers nor pictures: look inside when the highlight stays on it
    var peek by remember(row.key) { mutableStateOf<FolderPage?>(null) }
    LaunchedEffect(row.key, row.node.frames.isEmpty()) {
        if (row.kind != FolderRow.Kind.Folder || row.node.frames.isNotEmpty()) return@LaunchedEffect
        delay(400)
        library.folder(row.node.path).catch { }.collect { seen ->
            peek = seen
            // now it is known whether there are folders inside: the arrow and OK depend on it
            state.page = state.page?.let { p ->
                p.copy(folders = p.folders.map { if (it.path == seen.node.path) it.copy(hasFolders = seen.node.hasFolders) else it })
            }
        }
    }
    val node = row.node
    val inside = peek
    val frames = node.frames.ifEmpty { if (inside == null) emptyList() else inside.node.frames.ifEmpty { inside.items } }.take(PREVIEWS)
    val counts = if (node.total < 0 && inside != null && inside.node.total >= 0) inside.node else node

    val about = listOfNotNull(
        if (row.kind == FolderRow.Kind.Folder) node.subtitle?.takeIf { !node.title.contains(it, ignoreCase = true) } else rowTitle(row),
        countsText(counts.photos, counts.videos),
    ).joinToString(", ")
    // never "::onKey": references to a local function are equal even when what they captured has changed, and the screen would keep the first one
    RemoteSurface(if (failed) stringResource(errorButton(error)) else node.title + ", " + about, @DontMemoize { key, repeat -> onKey(key, repeat) }, Modifier.background(Palette.Bg)) {
        Box(Modifier.offset(ScreenGutter, 24.dp)) { Logo(32.dp) }
        connectionText(connection)?.let { ConnectionNote(it, Modifier.align(Alignment.TopEnd).padding(end = ScreenGutter, top = 31.dp)) }
        if (failed) {
            Message(stringResource(R.string.folder_failed), errorHint(error), stringResource(errorButton(error)), true)
        } else {
            Text(
                (listOf(stringResource(R.string.all_folders)) + crumbs(path)).joinToString(" / "),
                fontSize = Type.Caption, color = Palette.Muted, maxLines = 1, overflow = TextOverflow.StartEllipsis,
                modifier = Modifier.offset(60.dp, 82.dp).width(264.dp),
            )
            FolderList(rows, at, Modifier.offset(ScreenGutter, 112.dp).width(276.dp).height((540 - 112).dp))
            // while it is not known what is inside there are empty places; when it is, only as many as there are pictures
            val places = if (frames.isNotEmpty()) frames.size else if (counts.total == 0) 0 else PREVIEWS
            Inside(node.title, about, frames, places, Modifier.offset(356.dp, 78.dp).size(556.dp, 462.dp))
        }
    }
}

@Composable
private fun Inside(title: String, about: String, frames: List<MediaItem>, places: Int, modifier: Modifier) {
    Box(modifier) {
        Text(
            title, fontSize = 30.sp, fontWeight = FontWeight.Bold, color = Palette.Text, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.fillMaxWidth(),
        )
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
private fun FolderList(rows: List<FolderRow>, selected: Int, modifier: Modifier) {
    val top = (selected - VISIBLE / 2).coerceIn(0, (rows.size - VISIBLE).coerceAtLeast(0))
    val list = rememberLazyListState(initialFirstVisibleItemIndex = top)
    val rowPx = with(LocalDensity.current) { ROW.dp.toPx() }
    LaunchedEffect(top, rows.size) {
        val by = (top - list.firstVisibleItemIndex) * rowPx - list.firstVisibleItemScrollOffset
        if (abs(by) > 3 * rowPx) list.scrollToItem(top) else if (abs(by) >= 1f) list.animateScrollBy(by, tween(120))
    }
    // the padding lets the last lines come up to their places
    LazyColumn(modifier, state = list, contentPadding = PaddingValues(bottom = 48.dp), userScrollEnabled = false) {
        itemsIndexed(rows, key = { _, r -> r.key }) { i, r ->
            val focused = i == selected
            val content = if (focused) Palette.OnAccent else Palette.Text
            val sign = if (focused) Palette.OnAccent else SignColor
            Row(
                Modifier
                    .fillMaxWidth()
                    .height(ROW.dp)
                    .then(if (focused) Modifier.background(Palette.Accent, RoundedCornerShape(10.dp)) else Modifier)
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
                if (r.kind == FolderRow.Kind.Folder && screenOf(r.node) is Screen.Folders) TvIcon(Icon.ChevronRight, sign, 16.dp)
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
    var full by remember(item?.path) { mutableStateOf<ImageBitmap?>(null) }
    if (sharp && item != null) LaunchedEffect(item.path) {
        delay(600)
        full = quiet { images.screen(item, keep = true) }?.asImageBitmap()
    }
    PictureTile(item, false, Modifier.offset(place.x, place.y).size(place.width, place.height)) {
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
        else -> R.string.error_offline_hint
    },
)

internal fun errorButton(code: String?): Int = if (code == "auth") R.string.enter_password else R.string.try_again
