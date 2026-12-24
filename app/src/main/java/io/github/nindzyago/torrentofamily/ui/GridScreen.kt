package io.github.nindzyago.torrentofamily.ui

import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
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
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DontMemoize
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import io.github.nindzyago.torrentofamily.R
import io.github.nindzyago.torrentofamily.core.NasException
import io.github.nindzyago.torrentofamily.data.Connection
import io.github.nindzyago.torrentofamily.data.MediaItem
import io.github.nindzyago.torrentofamily.data.Node
import io.github.nindzyago.torrentofamily.ui.viewer.RemoteKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs

/** Before the path of a [Screen.Grid]: only what lies in the folder itself, not in the folders inside. NAS paths start with "/". */
internal const val LOOSE = "loose:"

/** How long a folder of the favourites waits for its numbers. */
private const val FOLDER_MS = 5_000L

/** The pictures of a grid with their numbers, counted once and not on the main thread. */
internal class Listing private constructor(val items: List<MediaItem>, val photos: Int, val videos: Int) {
    companion object {
        /** A path that comes twice would crash the grid, which tells its tiles apart by it. */
        fun of(all: List<MediaItem>): Listing {
            val items = all.distinctBy { it.path }
            val videos = items.count { it.isVideo }
            return Listing(items, items.size - videos, videos)
        }
    }
}

internal class GridState : ReturnTo {
    var listing by mutableStateOf<Listing?>(null)
    var index by mutableIntStateOf(0)
    /** The highlighted button above the grid, or -1. */
    var button by mutableIntStateOf(-1)
    /** The highlighted one of the folders above the pictures, or -1; only favourites have them. */
    var folder by mutableIntStateOf(-1)
    /** Its path: a heart given or taken inside it moves the others. */
    private var folderKey by mutableStateOf<String?>(null)

    /** Where the highlight is with the [folders] there are now. */
    fun place(folders: List<Node>): GridPlace {
        val at = if (folder < 0) -1 else folders.whereIs(folderKey, folder) { it.path }
        return placeInGrid(button, at, folders.size, listing?.items?.size)
    }

    fun go(to: GridPlace, folders: List<Node>) {
        button = to.button
        folder = to.folder
        folderKey = folders.getOrNull(to.folder)?.path
    }

    /** Where the viewer was left while the list had not come yet. */
    private var wanted: String? = null

    /** Puts a new list in the place of the old one; the picture under the highlight stays there, if the highlight is on one. */
    suspend fun show(all: List<MediaItem>) {
        val fresh = withContext(Dispatchers.Default) { Listing.of(all) }
        val key = wanted ?: if (button < 0 && folder < 0) listing?.items?.getOrNull(index)?.path else null
        wanted = null
        index = fresh.items.whereIs(key, index) { it.path }.coerceAtLeast(0)
        listing = fresh
    }

    override fun returned(item: MediaItem) {
        // the viewer was started from a folder: the highlight stays on it
        if (folder >= 0) return
        button = -1
        val items = listing?.items
        if (items == null) wanted = item.path else index = items.whereIs(item.path, index) { it.path }.coerceAtLeast(0)
    }
}

/** All pictures of an album in six columns. */
@Composable
internal fun GridScreen(screen: Screen.Grid, state: GridState, nav: Nav) {
    val library = LocalServices.current.library
    val loose = screen.path.startsWith(LOOSE)
    val path = screen.path.removePrefix(LOOSE)
    var error by remember { mutableStateOf<String?>(null) }
    var attempt by remember { mutableIntStateOf(0) }
    val archive by library.state.collectAsState()
    val connection = archive.connection
    LaunchedEffect(path, attempt) {
        error = null
        if (attempt > 0) delay(RETRY_PAUSE)
        val items: Flow<List<MediaItem>> = if (loose) library.folder(path).map { it.items } else library.album(path)
        try {
            items.collect { state.show(it) }
        } catch (e: NasException) {
            error = e.code
        }
    }
    // the NAS came back by itself
    LaunchedEffect(connection == Connection.Online) { if (connection == Connection.Online && error != null) attempt++ }
    // the walk over the NAS has counted something else in this film than what is shown
    val counted = if (loose) -1 else archive.films.firstOrNull { it.path == path }?.total ?: -1
    LaunchedEffect(counted) {
        val shown = state.listing ?: return@LaunchedEffect
        if (counted >= 0 && counted != shown.items.size) attempt++
    }
    val source: () -> ViewSource = {
        val items = state.listing?.items
        if (loose && items != null) ViewSource.Items(items) else ViewSource.Album(path)
    }
    val trouble = if (error == null || state.listing != null) null else Trouble(stringResource(R.string.folder_failed), errorHint(error), stringResource(errorButton(error))) {
        // the same password again would only bring the NAS closer to blocking the box
        if (error == "auth") {
            nav.open(Screen.Setup)
        } else {
            library.retry()
            attempt++
        }
    }
    val nothing = Trouble(stringResource(R.string.album_empty), stringResource(R.string.album_empty_hint), stringResource(R.string.back), nav::back)
    Pictures(screen.title, connection, state, source, trouble, nothing, nav)
}

/** Folders with a heart in a row, pictures and videos with a heart below them. */
@Composable
internal fun FavoritesScreen(state: GridState, nav: Nav) {
    val services = LocalServices.current
    val items by services.favorites.items.collectAsState()
    val folders by services.favorites.folders.collectAsState()
    val connection = services.library.state.collectAsState().value.connection
    LaunchedEffect(items) { state.show(items) }
    LaunchedEffect(Unit) {
        if (state.listing == null && state.button < 0 && folders.isNotEmpty()) state.go(GridPlace(folder = 0), folders)
        // numbers and pictures of the folders as they are now; the first answer is the one kept on the box
        folders.forEach { f ->
            try {
                withTimeoutOrNull(FOLDER_MS) { services.library.folder(f.path).first() }?.let { services.favorites.refresh(it.node) }
            } catch (e: NasException) {
                // it stays as it was when it got its heart
            }
        }
    }
    val nothing = Trouble(stringResource(R.string.favorites_empty), stringResource(R.string.favorites_empty_hint), stringResource(R.string.back), nav::back)
    Pictures(stringResource(R.string.header_favorites), connection, state, { ViewSource.Favorites }, null, nothing, nav, folders)
}

/** Shown instead of the grid; [button] is the only thing to press. */
private class Trouble(val title: String, val text: String, val button: String, val press: () -> Unit)

private val Buttons = listOf(R.string.play_all, R.string.play_shuffled)

@Composable
private fun Pictures(
    title: String,
    connection: Connection,
    state: GridState,
    source: () -> ViewSource,
    trouble: Trouble?,
    nothing: Trouble,
    nav: Nav,
    folders: List<Node> = emptyList(),
) {
    val listing = state.listing
    val instead = trouble ?: nothing.takeIf { listing != null && listing.items.isEmpty() && folders.isEmpty() }
    // while the list is on its way the viewer can already be started: it waits for the same list
    val place = state.place(folders)
    val button = place.button
    val hearts = LocalHearts.current

    fun view(at: GridPlace, start: String?, play: Boolean, shuffle: Boolean = false) {
        // a folder that is gone must not hold the highlight when the viewer comes back
        state.go(at, folders)
        nav.open(Screen.Viewer(source(), title, start, play, shuffle))
    }

    fun onKey(key: RemoteKey, repeat: Int): Boolean {
        if (key == RemoteKey.Back) {
            nav.back()
            return true
        }
        if (instead != null) {
            if (key == RemoteKey.Ok) instead.press()
            return true
        }
        val items = state.listing?.items
        val at = state.place(folders)
        when (key) {
            RemoteKey.Play, RemoteKey.PlayPause -> when {
                repeat > 0 -> Unit
                at.folder >= 0 -> {
                    state.go(at, folders)
                    nav.open(Screen.Viewer(ViewSource.Album(folders[at.folder].path), folders[at.folder].title, null, play = true))
                }
                else -> view(at, if (at.button >= 0) null else items?.getOrNull(state.index)?.path, play = true)
            }
            RemoteKey.Ok -> when {
                at.folder >= 0 -> {
                    state.go(at, folders)
                    nav.open(screenOf(folders[at.folder]))
                }
                at.button >= 0 -> view(at, null, play = true, shuffle = at.button == 1)
                else -> view(at, items?.getOrNull(state.index)?.path, play = false)
            }
            RemoteKey.Left, RemoteKey.Right, RemoteKey.Up, RemoteKey.Down, RemoteKey.Next, RemoteKey.Previous ->
                if (at.button >= 0 || at.folder >= 0) {
                    state.go(moveAboveGrid(at, key, repeat, folders.size, items?.size ?: 0), folders)
                } else {
                    val to = moveInGrid(state.index, items?.size ?: 0, key, repeat)
                    if (to != TO_BUTTONS) state.index = to
                    else state.go(if (folders.isEmpty()) GridPlace(button = 0) else GridPlace(folder = 0), folders)
                }
            else -> return false
        }
        return true
    }

    fun onHold(): Boolean {
        val items = state.listing?.items ?: return false
        val at = state.place(folders)
        return when {
            instead != null || at.button >= 0 -> false
            at.folder >= 0 -> hearts.toggle(folders[at.folder])
            else -> items.getOrNull(state.index)?.let { hearts.toggle(it) } ?: false
        }
    }

    val label = when {
        instead != null -> instead.title + ". " + instead.button
        place.folder >= 0 -> folders[place.folder].title
        button >= 0 -> stringResource(Buttons[button])
        else -> stringResource(R.string.position, grouped(state.index + 1), grouped(listing?.items?.size ?: 0))
    }
    // never "::onKey": references to a local function are equal even when what they captured has changed, and the screen would keep the first one
    RemoteSurface(label, @DontMemoize { key, repeat -> onKey(key, repeat) }, Modifier.background(Palette.Bg), onHold = @DontMemoize { onHold() }) {
        if (instead != null) {
            Message(instead.title, instead.text, instead.button, true)
        } else {
            if (listing == null) EmptyPlaces() else Tiles(listing, state, folders, place)
            Rail(state)
        }
        Heading(title, connection, state, if (instead != null) null else button, onPicture = place.folder < 0 && button < 0)
    }
}

@Composable
private fun BoxScope.Heading(title: String, connection: Connection, state: GridState, button: Int?, onPicture: Boolean) {
    val listing = state.listing
    Text(
        title, fontSize = 28.sp, fontWeight = FontWeight.Bold, color = Palette.Text, maxLines = 1, overflow = TextOverflow.Ellipsis,
        modifier = Modifier.offset(ScreenGutter, 20.dp).width(500.dp),
    )
    val note = connectionText(connection)
    val below = Modifier.offset(ScreenGutter, 58.dp)
    when {
        note != null -> ConnectionNote(note, below)
        button != null -> {
            val counts = if (listing == null) stringResource(R.string.opening) else countsText(listing.photos, listing.videos)
            val position = if (listing == null || !onPicture) null else stringResource(R.string.position, grouped(state.index + 1), grouped(listing.items.size))
            Text(
                listOfNotNull(counts, position).joinToString(", "),
                fontSize = 16.sp, color = Color(0xFFB9BDC8), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = below.width(520.dp),
            )
        }
    }
    if (button != null && listing?.items?.isEmpty() != true) Row(Modifier.align(Alignment.TopEnd).padding(end = ScreenGutter, top = 30.dp), horizontalArrangement = Arrangement.spacedBy(ButtonGap)) {
        Buttons.forEachIndexed { i, text -> Pill(stringResource(text), i == button, icon = if (i == 0) Icon.Play else Icon.Shuffle) }
    }
}

private const val ROW = 101f

/**
 * The grid itself. It is moved by hand: the highlight is a number, and the row it is in is brought to the second place on
 * the screen. So 21 000 pictures cost as much as the thirty that are drawn.
 */
@Composable
private fun Tiles(listing: Listing, state: GridState, folders: List<Node>, place: GridPlace) {
    val pictures = listing.items
    val rows = (pictures.size - 1) / GRID_COLUMNS + 1
    /** The folders are one more item in front of the pictures, as wide as the grid. */
    val shelf = if (folders.isEmpty()) 0 else 1
    val picturesLit = rememberUpdatedState(place.folder < 0 && place.button < 0)
    val top by remember(rows, state, shelf) {
        derivedStateOf {
            val row = state.index / GRID_COLUMNS
            // under the folders two rows fit; from the third one on they give way
            if (shelf == 0) topRow(row, rows) else if (picturesLit.value) (row - 1).coerceAtLeast(0) else 0
        }
    }
    val grid = rememberLazyGridState(initialFirstVisibleItemIndex = if (top == 0) 0 else top * GRID_COLUMNS + shelf)
    val rowPx = with(LocalDensity.current) { ROW.dp.toPx() }
    val shelfPx = with(LocalDensity.current) { if (shelf == 0) 0f else (SHELF + 10).dp.toPx() }
    LaunchedEffect(top, listing, shelf) {
        val first = grid.firstVisibleItemIndex
        val now = (if (first < shelf) 0f else shelfPx + (first - shelf) / GRID_COLUMNS * rowPx) + grid.firstVisibleItemScrollOffset
        val by = (if (top == 0) 0f else shelfPx + top * rowPx) - now
        // each press turns the running movement towards a new place; when the key is held and it lags behind, it jumps
        if (abs(by) > 3.5f * rowPx) grid.scrollToItem(if (top == 0) 0 else top * GRID_COLUMNS + shelf) else if (abs(by) >= 1f) grid.animateScrollBy(by, tween(120))
    }
    // when the highlight rests, the next screens are fetched, so that going on down shows pictures and not empty places
    val images = LocalServices.current.images
    LaunchedEffect(top, listing) {
        delay(400)
        val from = (top + GRID_PAGE) * GRID_COLUMNS
        images.prefetch(pictures.subList(from.coerceAtMost(pictures.size), (from + 3 * GRID_PAGE * GRID_COLUMNS).coerceAtMost(pictures.size)))
    }
    LazyVerticalGrid(
        columns = GridCells.Fixed(GRID_COLUMNS),
        modifier = Modifier.padding(top = 94.dp).fillMaxSize(),
        state = grid,
        contentPadding = PaddingValues(start = ScreenGutter, end = ScreenGutter, top = 12.dp, bottom = 48.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        horizontalArrangement = Arrangement.spacedBy(9.6.dp),
        userScrollEnabled = false,
    ) {
        if (shelf > 0) item(key = "folders", span = { GridItemSpan(maxLineSpan) }, contentType = 1) { Shelf(folders, place.folder, pictures.size) }
        items(pictures.size, key = { pictures[it].path }, contentType = { 0 }) { i ->
            // only the two tiles between which the highlight moves are drawn again
            val focused by remember(i, state) { derivedStateOf { state.index == i && picturesLit.value } }
            PictureTile(pictures[i], focused, Modifier.height(91.dp))
        }
    }
}

private const val SHELF = 178

/** The folders of the favourites; the names of both parts stand above them. */
@Composable
private fun Shelf(folders: List<Node>, lit: Int, pictures: Int) {
    Box(Modifier.fillMaxWidth().height(SHELF.dp)) {
        PartTitle(stringResource(R.string.part_folders, grouped(folders.size)), Modifier)
        // more folders than places: the row moves along
        val shift = (lit - 3).coerceAtLeast(0)
        folders.drop(shift).take(4).forEachIndexed { i, folder ->
            PictureTile(folder.frames.firstOrNull(), i + shift == lit, Modifier.offset((i * 218.6f).dp, 28.dp).size(208.dp, 112.dp), liked = false) {
                Box(Modifier.fillMaxSize().background(TileShade))
                Row(Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(horizontal = 9.dp, vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
                    TvIcon(Icon.Folder, Color.White, 16.dp)
                    Spacer(Modifier.width(7.dp))
                    Text(folder.title, fontSize = 15.sp, fontWeight = FontWeight.Medium, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        if (pictures > 0) PartTitle(stringResource(R.string.part_items, grouped(pictures)), Modifier.offset(y = 152.dp))
    }
}

@Composable
private fun PartTitle(text: String, modifier: Modifier) =
    Text(text, modifier, fontSize = Type.Body, fontWeight = FontWeight.Medium, color = Palette.Text, maxLines = 1)

/** What the grid looks like before its list has come. */
@Composable
private fun EmptyPlaces() {
    for (i in 0 until GRID_COLUMNS * GRID_PAGE) {
        Box(
            Modifier
                .offset((48f + i % GRID_COLUMNS * 145.6f).dp, (106f + i / GRID_COLUMNS * ROW).dp)
                .size(136.dp, 91.dp)
                .background(Palette.SurfaceHi, Radius.S),
        )
    }
}

/** How far into the album the highlight is. */
@Composable
private fun BoxScope.Rail(state: GridState) {
    val count = state.listing?.items?.size ?: 0
    if (count <= GRID_COLUMNS * GRID_PAGE) return
    val length = 540 - 140 - 70
    Box(Modifier.align(Alignment.TopEnd).offset((-20).dp, 140.dp).size(3.dp, length.dp).background(Color(0x24FFFFFF), RoundedCornerShape(50)))
    val part = state.index / (count - 1f)
    Box(
        Modifier
            .align(Alignment.TopEnd)
            .offset((-17.5).dp, (140 + part * (length - 26)).dp)
            .size(8.dp, 26.dp)
            .background(Palette.Accent, RoundedCornerShape(50)),
    )
}
