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
import androidx.compose.foundation.lazy.grid.LazyGridItemSpanScope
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
import io.github.nindzyago.torrentofamily.data.Show
import io.github.nindzyago.torrentofamily.data.Split
import io.github.nindzyago.torrentofamily.data.only
import io.github.nindzyago.torrentofamily.ui.viewer.RemoteKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs

/** Before the path of a [Screen.Grid]: only what lies in the folder itself, not in the folders inside. NAS paths start with "/". */
internal const val LOOSE = "loose:"

/** How long a folder of the favourites waits for its numbers. */
private const val FOLDER_MS = 5_000L

/** What a grid shows of its list: [shelves] is a row of videos above the photos. */
internal data class GridMode(val show: Show, val shelves: Boolean = false)

/** The pictures of a grid with their numbers, sorted out once and not on the main thread. */
internal class Listing private constructor(val items: List<MediaItem>, val photoItems: List<MediaItem>, val videoItems: List<MediaItem>) {
    val photos get() = photoItems.size
    val videos get() = videoItems.size
    val both get() = photos > 0 && videos > 0

    /** The pictures in the columns. */
    fun grid(mode: GridMode): List<MediaItem> = when {
        mode.shelves || mode.show == Show.Photos -> photoItems
        mode.show == Show.Videos -> videoItems
        else -> items
    }

    /** The videos in the row above them. */
    fun shelf(mode: GridMode): List<MediaItem> = if (mode.shelves) videoItems else emptyList()

    companion object {
        /** A path that comes twice would crash the grid, which tells its tiles apart by it. */
        fun of(all: List<MediaItem>): Listing {
            val items = all.distinctBy { it.path }
            val (videos, photos) = items.partition { it.isVideo }
            return Listing(items, photos, videos)
        }
    }
}

/** What to show of [listing] by the user's choice: [picked] is the switch of this album, [everywhere] the one of the whole app. */
internal fun gridMode(split: Split, picked: Show, everywhere: Show, listing: Listing?): GridMode = when (split) {
    // an album of one kind has no switch, so nothing may be hidden in it
    Split.Tiles -> GridMode(if (listing == null || listing.both) picked else Show.All)
    Split.Shelves -> GridMode(Show.All, shelves = listing != null && listing.both)
    Split.Switch -> GridMode(everywhere)
}

/** The buttons above the grid; the switch comes after them, so that they keep their numbers without it. */
private const val PLAY = 0
private const val SHUFFLE = 1
private const val SWITCH = 2

/** What the last button of a folder is for. */
internal enum class Corner { None, Clean, Hidden }

/** [start]: the picture to stand on at the start; [parted]: the pictures are parted by their folders, the list comes in the order of [byTrip]. */
internal class GridState(show: Show = Show.All, start: MediaItem? = null, private val parted: Boolean = false) : ReturnTo {
    var listing by mutableStateOf<Listing?>(null)
    /** How many pictures of the folder are hidden; not among those of [listing]. */
    var hidden by mutableIntStateOf(0)
        private set
    private var corner by mutableStateOf(Corner.None)
    var index by mutableIntStateOf(0)
    /** The highlight when it is not on a picture, see [GridPlace]. */
    private var above by mutableStateOf(GridPlace())
    /** The path of the highlighted folder: a heart given or taken inside it moves the others. */
    private var folderKey by mutableStateOf<String?>(null)
    /** The video of the row the highlight was on last. */
    var video by mutableIntStateOf(0)
        private set

    private var picked by mutableStateOf(show)
    private var split by mutableStateOf(Split.Tiles)
    private var everywhere by mutableStateOf(Show.All)
    val mode get() = gridMode(split, picked, everywhere, listing)

    val pictures: List<MediaItem>? get() = listing?.grid(mode)
    val shelf: List<MediaItem> get() = listing?.shelf(mode).orEmpty()
    /** The folders the pictures in the columns are from; empty when they are not parted. */
    val folderParts: List<FolderPart> by derivedStateOf { if (parted) partsOf(pictures.orEmpty()) else emptyList() }
    val rows: GridRows by derivedStateOf { GridRows(if (parted) folderParts.map { it.size } else listOf(pictures?.size ?: 0)) }
    /** Only folders and the switch are on the screen. */
    val nothingToPlay get() = pictures?.isEmpty() == true && shelf.isEmpty()
    val hasSwitch: Boolean
        get() {
            val all = listing ?: return false
            return split == Split.Tiles && all.both || split == Split.Switch && all.items.isNotEmpty()
        }

    /** Where the viewer was left while the list had not come yet. */
    private var wanted: MediaItem? = start

    /** The choice of the user as it is now; for the composition, before anything is read from here. */
    fun rules(split: Split, everywhere: Show) {
        if (this.split != split) this.split = split
        if (this.everywhere != everywhere) this.everywhere = everywhere
    }

    fun corner(use: Corner) {
        if (corner != use) corner = use
    }

    /** The switch of this album; true when it is the one of the whole app that has to be moved. */
    fun pick(show: Show): Boolean {
        index = 0
        if (split != Split.Switch) picked = show
        return split == Split.Switch
    }

    val toClean get() = corner == Corner.Clean

    /** The number of the button for the clean-up or the hidden pictures, -1 without it. */
    val cornerAt: Int get() = if (corner == Corner.None) -1 else if (hasSwitch) SWITCH + Show.entries.size else SWITCH

    fun parts(folders: List<Node>): GridParts {
        val usual = if (hasSwitch) SWITCH + Show.entries.size else if (listing == null || listing?.items?.isNotEmpty() == true) SWITCH else 0
        val buttons = if (corner != Corner.None && usual > 0) usual + 1 else usual
        return GridParts(pictures?.size, folders.size, shelf.size, buttons, firstButton = if (hasSwitch && nothingToPlay) SWITCH else PLAY, home = if (hasSwitch) SWITCH + mode.show.ordinal else PLAY, lastVideo = video)
    }

    /** Where the highlight is with the [folders] there are now. */
    fun place(folders: List<Node>): GridPlace {
        val at = above
        return placeInGrid(if (at.folder < 0) at else GridPlace(folder = folders.whereIs(folderKey, at.folder) { it.path }), parts(folders))
    }

    fun go(to: GridPlace, folders: List<Node>) {
        above = to
        folderKey = folders.getOrNull(to.folder)?.path
        if (to.video >= 0) video = to.video
    }

    /** The picture or the video under the highlight. */
    fun lit(place: GridPlace): MediaItem? =
        if (place.video >= 0) shelf.getOrNull(place.video) else if (place.onPicture) pictures?.getOrNull(index) else null

    /** Puts a new list in the place of the old one; the picture under the highlight stays there, if the highlight is on one. */
    suspend fun show(all: List<MediaItem>, hidden: Int = 0) {
        val fresh = withContext(Dispatchers.Default) { Listing.of(all) }
        val back = wanted
        // the list kept on the box may lack it, then the one of the NAS will have it
        wanted = back?.takeIf { w -> fresh.items.none { it.path == w.path } }
        val picture = if (above.onPicture) pictures?.getOrNull(index)?.path else null
        val clip = shelf.getOrNull(video)?.path
        listing = fresh
        this.hidden = hidden
        index = pictures.orEmpty().whereIs(picture, index) { it.path }.coerceAtLeast(0)
        video = shelf.whereIs(clip, video) { it.path }.coerceAtLeast(0)
        // the row of videos has just appeared or gone: the highlight stays on the same video
        val inShelf = if (picture == null) -1 else shelf.indexOfFirst { it.path == picture }
        if (inShelf >= 0) {
            video = inShelf
            above = GridPlace(video = inShelf)
        } else if (above.video >= 0 && shelf.isEmpty()) {
            index = pictures.orEmpty().whereIs(clip, index) { it.path }.coerceAtLeast(0)
            above = GridPlace()
        }
        if (back != null && wanted == null) returned(back)
    }

    /** The user moves the highlight now. */
    fun touched() {
        wanted = null
    }

    override fun returned(item: MediaItem) {
        wanted = null
        // the viewer was started from a folder: the highlight stays on it
        if (above.folder >= 0) return
        if (listing == null) {
            wanted = item
            above = GridPlace()
            return
        }
        val inShelf = shelf.indexOfFirst { it.path == item.path }
        if (inShelf >= 0) {
            video = inShelf
            above = GridPlace(video = inShelf)
        } else {
            above = GridPlace()
            index = pictures.orEmpty().whereIs(item.path, index) { it.path }.coerceAtLeast(0)
        }
    }
}

/** All pictures of an album in six columns. */
@Composable
internal fun GridScreen(screen: Screen.Grid, state: GridState, nav: Nav) {
    val services = LocalServices.current
    val library = services.library
    val loose = screen.path.startsWith(LOOSE)
    val path = screen.path.removePrefix(LOOSE)
    var error by remember { mutableStateOf<String?>(null) }
    var attempt by remember { mutableIntStateOf(0) }
    val archive by library.state.collectAsState()
    val connection = archive.connection(path)
    LaunchedEffect(path, attempt, archive.edition) {
        error = null
        if (attempt > 0) delay(RETRY_PAUSE)
        try {
            library.listed(screen.path).collect { state.show(it.items, it.hidden.size) }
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
    // also after the viewer: the folder looked at last is the first one
    LaunchedEffect(state.listing) {
        val now = state.listing?.takeIf { it.items.isNotEmpty() } ?: return@LaunchedEffect
        services.history.opened(screen.path, screen.title, now.photos, now.videos, now.items.first())
    }
    val source: () -> ViewSource = {
        val items = state.listing?.items
        if (loose && items != null) ViewSource.Items(items, screen.path) else ViewSource.Album(path)
    }
    val trouble = if (error == null || state.listing != null) null else Trouble(stringResource(R.string.folder_failed), errorHint(error), stringResource(errorButton(error))) {
        // the same password again would only bring the NAS closer to blocking the box
        if (error == "auth") {
            nav.open(Screen.Setup(archive.source(path)?.name))
        } else {
            library.retry(path)
            attempt++
        }
    }
    val nothing = if (state.hidden > 0) {
        Trouble(stringResource(R.string.all_hidden), stringResource(R.string.all_hidden_hint, filesText(state.hidden)), stringResource(R.string.hidden_see)) {
            nav.open(Screen.HiddenGrid(screen.path, screen.title))
        }
    } else {
        Trouble(stringResource(R.string.album_empty), stringResource(R.string.album_empty_hint), stringResource(R.string.back), nav::back)
    }
    Pictures(screen.title, connection, state, source, trouble, nothing, nav, place = screen.path)
}

/** Folders with a heart in a row, pictures and videos with a heart below them. */
@Composable
internal fun FavoritesScreen(state: GridState, nav: Nav) {
    val services = LocalServices.current
    val items by services.favorites.items.collectAsState()
    val folders by services.favorites.folders.collectAsState()
    val connection = services.library.state.collectAsState().value.connection
    val show = LocalShow.current
    val seen = remember(folders, show) { folders.only(show) }
    LaunchedEffect(items) { state.show(withContext(Dispatchers.Default) { byTrip(items) }) }
    LaunchedEffect(Unit) {
        if (state.listing == null && seen.isNotEmpty()) state.go(GridPlace(folder = 0), seen)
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
    var chosen by remember { mutableStateOf<MediaItem?>(null) }
    var answer by remember { mutableIntStateOf(0) }
    val window = chosen?.let { item ->
        val home = homeOf(item.path)
        Question(
            folderName(home), placeText(home) + "\n" + item.name,
            listOf(
                Question.Answer(stringResource(R.string.open_folder), Icon.Folder) {
                    chosen = null
                    nav.open(folderOf(item))
                },
                Question.Answer(stringResource(R.string.viewer_favorite_remove), Icon.Heart) {
                    chosen = null
                    services.like(item)
                },
            ),
        ) { chosen = null }
    }
    Pictures(
        stringResource(R.string.header_favorites), connection, state, { ViewSource.Favorites }, null, nothing, nav, seen, hiddenFolders = seen.size < folders.size,
        window = window, answer = answer, onAnswer = { answer = it },
        onHoldItem = {
            answer = 0
            chosen = it
        },
    )
}

/** Shown instead of the grid; [button] is the only thing to press. */
private class Trouble(val title: String, val text: String, val button: String, val press: () -> Unit)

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
    /** there are more folders, without anything of the kind the whole app shows now */
    hiddenFolders: Boolean = false,
    /** the folder on the screen, as in [Screen.Grid]; without it nothing can be cleaned up, and each picture says where it is from */
    place: String? = null,
    /** a window over the pictures, and the highlighted button in it */
    window: Question? = null,
    answer: Int = 0,
    onAnswer: (Int) -> Unit = {},
    /** instead of taking off the heart */
    onHoldItem: ((MediaItem) -> Unit)? = null,
) {
    val everywhere = LocalShow.current
    state.rules(LocalSplit.current, everywhere)
    val services = LocalServices.current
    val settings = services.settings
    if (place != null) {
        val folders by services.favorites.folders.collectAsState()
        val liked = LocalLiked.current
        val mode = state.mode
        // with hearts on some of the pictures it is clear what may go
        val mixed = remember(state.listing, mode, liked, folders) {
            val shown = if (mode.shelves) state.listing?.items.orEmpty() else state.pictures.orEmpty()
            val inside = likedInside(folders, place)
            val here = shown.filter { it.liesIn(place) }
            val staying = here.count { stays(it, liked, inside) }
            staying in 1 until here.size
        }
        state.corner(if (mixed) Corner.Clean else if (state.hidden > 0) Corner.Hidden else Corner.None)
    }
    val listing = state.listing
    // there are pictures, but not of the kind the whole app shows now
    val hidden = Trouble(
        stringResource(if (everywhere == Show.All) R.string.album_empty else everywhere.nothing), stringResource(R.string.no_kind_hint), stringResource(R.string.show_everything),
    ) { settings.show(Show.All) }
    val instead = trouble ?: when {
        listing == null || folders.isNotEmpty() || state.pictures?.isNotEmpty() == true || state.shelf.isNotEmpty() -> null
        listing.items.isEmpty() && !hiddenFolders -> nothing
        else -> hidden
    }
    // while the list is on its way the viewer can already be started: it waits for the same list
    val spot = state.place(folders)
    val hearts = LocalHearts.current

    fun view(at: GridPlace, start: MediaItem?, show: Show, play: Boolean, shuffle: Boolean = false) {
        // a folder that is gone must not hold the highlight when the viewer comes back
        state.go(at, folders)
        nav.open(Screen.Viewer(source(), title, start?.path, play, shuffle, show))
    }

    fun onKey(key: RemoteKey, repeat: Int): Boolean {
        if (window != null) {
            onAnswer(window.press(key, repeat, answer))
            return true
        }
        if (state.pictures != null) state.touched()
        if (key == RemoteKey.Back) {
            nav.back()
            return true
        }
        if (instead != null) {
            if (key == RemoteKey.Ok) instead.press()
            return true
        }
        val at = state.place(folders)
        val lit = state.lit(at)
        val mode = state.mode
        // on two shelves the viewer goes through the one it was started from
        val show = if (!mode.shelves || lit == null) mode.show else if (lit.isVideo) Show.Videos else Show.Photos
        when (key) {
            RemoteKey.Play, RemoteKey.PlayPause -> when {
                repeat > 0 -> Unit
                at.folder >= 0 -> {
                    state.go(at, folders)
                    nav.open(Screen.Viewer(ViewSource.Album(folders[at.folder].path), folders[at.folder].title, null, play = true, show = everywhere))
                }
                state.nothingToPlay -> Unit
                else -> view(at, lit, show, play = true)
            }
            RemoteKey.Ok -> when {
                at.folder >= 0 -> {
                    state.go(at, folders)
                    nav.open(screenOf(folders[at.folder]))
                }
                at.button >= 0 && at.button == state.cornerAt && place != null -> {
                    state.go(at, folders)
                    nav.open(if (state.toClean) Screen.Cleanup(place, title, if (mode.shelves) Show.All else mode.show) else Screen.HiddenGrid(place, title))
                }
                at.button >= SWITCH -> {
                    state.go(at, folders)
                    val chosen = Show.entries[at.button - SWITCH]
                    if (state.pick(chosen)) settings.show(chosen)
                }
                state.nothingToPlay -> Unit
                at.button >= 0 -> view(at, null, show, play = true, shuffle = at.button == SHUFFLE)
                else -> view(at, lit, show, play = false)
            }
            RemoteKey.Left, RemoteKey.Right, RemoteKey.Up, RemoteKey.Down, RemoteKey.Next, RemoteKey.Previous -> {
                val parts = state.parts(folders)
                if (!at.onPicture) {
                    state.go(moveAboveGrid(at, key, repeat, parts), folders)
                } else {
                    val to = moveInGrid(state.index, parts.pictures ?: 0, key, repeat, grid = state.rows)
                    if (to != TO_BUTTONS) state.index = to else state.go(aboveGrid(parts), folders)
                }
            }
            else -> return false
        }
        return true
    }

    fun onHold(): Boolean {
        if (state.listing == null || instead != null || window != null) return false
        val at = state.place(folders)
        // of a folder only the path matters here: it has its heart, so it can only lose it
        return if (at.folder >= 0) hearts.toggle(folders[at.folder]) else state.lit(at)?.let {
            if (onHoldItem == null) hearts.toggle(it) else {
                state.go(at, folders)
                onHoldItem(it)
                true
            }
        } ?: false
    }

    val pictures = state.pictures
    val position = when {
        listing == null -> null
        spot.video >= 0 -> stringResource(R.string.position, grouped(spot.video + 1), grouped(state.shelf.size))
        spot.onPicture -> stringResource(R.string.position, grouped(state.index + 1), grouped(pictures?.size ?: 0))
        else -> null
    }
    val label = when {
        window != null -> window.label(answer)
        instead != null -> instead.title + ". " + instead.button
        spot.folder >= 0 -> folders[spot.folder].title
        spot.button >= 0 && spot.button == state.cornerAt ->
            if (state.toClean) stringResource(R.string.clean) else stringResource(R.string.hidden_count, grouped(state.hidden))
        spot.button >= SWITCH -> stringResource(Show.entries[spot.button - SWITCH].label)
        spot.button >= 0 -> stringResource(if (spot.button == PLAY) R.string.play_all else R.string.play_shuffled)
        else -> position.orEmpty()
    }
    // never "::onKey": references to a local function are equal even when what they captured has changed, and the screen would keep the first one
    RemoteSurface(label, @DontMemoize { key, repeat -> onKey(key, repeat) }, Modifier.background(Palette.Bg), onHold = @DontMemoize { onHold() }) {
        if (instead != null) {
            Message(instead.title, instead.text, instead.button, true)
        } else {
            if (pictures == null) EmptyPlaces() else Tiles(pictures, state.shelf, state, folders, spot, named = place == null)
            Rail(state.index, pictures?.size ?: 0, state.rows.rows)
            LoadingBar()
        }
        // the picture under the highlight says where it is from
        val from = if (place == null && instead == null) state.lit(spot)?.let { placeText(homeOf(it.path)) } else null
        GridHeading(title, connection, state, if (instead != null) null else spot.button, listOfNotNull(position, from).joinToString(" · ").ifEmpty { null }, alone = from != null)
        if (window != null) QuestionWindow(window, answer)
    }
}

/** [button]: the highlighted one, -1 for none; null when there is something else instead of the grid. [alone]: only [position] under the title. */
@Composable
private fun BoxScope.GridHeading(title: String, connection: Connection, state: GridState, button: Int?, position: String?, alone: Boolean) {
    val listing = state.listing
    val switch = button != null && state.hasSwitch
    val room = if (state.cornerAt >= 0) 284.dp else 330.dp
    Heading(
        title, 28.sp,
        Modifier.offset(ScreenGutter, 20.dp).width(if (switch) room else if (state.cornerAt >= 0) 310.dp else 500.dp),
    )
    val note = connectionText(connection)
    val below = Modifier.offset(ScreenGutter, 58.dp)
    when {
        note != null -> ConnectionNote(note, below)
        button != null -> {
            val show = state.mode.show
            val counts = if (listing == null) stringResource(R.string.opening)
            else countsText(if (show == Show.Videos) 0 else listing.photos, if (show == Show.Photos) 0 else listing.videos)
            Text(
                // beside the switch there is no room for both
                if ((switch || alone) && position != null) position else listOfNotNull(counts, position).joinToString(", "),
                fontSize = 16.sp, color = Color(0xFFB9BDC8), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = below.width(if (switch) room else if (state.cornerAt >= 0) 310.dp else 520.dp),
            )
        }
    }
    if (button != null && listing?.items?.isEmpty() != true) {
        val sides = if (switch) 14.dp else 18.dp
        Row(Modifier.align(Alignment.TopEnd).padding(end = ScreenGutter, top = 30.dp), horizontalArrangement = Arrangement.spacedBy(if (switch) 10.dp else ButtonGap)) {
            if (!state.nothingToPlay) {
                Pill(stringResource(if (switch) R.string.play_all_short else R.string.play_all), button == PLAY, icon = Icon.Play, sides = sides)
                // with both the switch and the last button there is no room for the long names
                val name = stringResource(R.string.play_shuffled)
                val small = switch && state.cornerAt >= 0
                Named(name.takeIf { small && button == SHUFFLE }) { Pill(name.takeIf { !small }, button == SHUFFLE, icon = Icon.Shuffle, sides = sides) }
            }
            if (switch) {
                Spacer(Modifier.width(4.dp))
                Show.entries.forEach { Pill(stringResource(it.label), button == SWITCH + it.ordinal, sides = sides, selected = it == state.mode.show) }
            }
            val corner = state.cornerAt
            if (corner >= 0) {
                val text = if (state.toClean) stringResource(R.string.clean) else stringResource(R.string.hidden_count, grouped(state.hidden))
                Named(text.takeIf { switch && button == corner }) { Pill(text.takeIf { !switch }, button == corner, icon = if (state.toClean) Icon.Broom else Icon.Eye, sides = sides) }
            }
        }
    }
}

private const val ROW = 101f

/** A row of the folders or of the videos with its name, and the space below it. */
private const val SHELF = 140
private const val SHELF_STEP = SHELF + 10f
/** The name of the pictures under such rows. */
private const val PART = 28
private const val PART_STEP = PART + 10f

/**
 * Where everything stands in the grid: [shelves] rows, then the pictures. Under shelves the pictures have a name above them;
 * when they are [parted] by folders, each folder has one. [rows]: see [GridRows].
 */
internal class Heads(val shelves: Int, private val rows: GridRows, private val parted: Boolean) {
    private val named = rows.groups > 0 && (parted || shelves > 0)

    /** The place in the grid of the name above a group of pictures, or of its first picture when it has no name. */
    private fun start(group: Int) = shelves + rows.firstOf(group) + (if (named) group else 0)

    val hasName get() = named && !parted

    /** The place of the picture [index] in the grid. */
    fun itemOf(index: Int): Int = start(rows.groupOf(index)) + (if (named) 1 else 0) + index - rows.firstOf(rows.groupOf(index))

    /** The picture at the place [item], or the next one after it. */
    fun pictureAt(item: Int): Int {
        if (item <= shelves || rows.groups == 0) return 0
        var g = 0
        while (g + 1 < rows.groups && start(g + 1) <= item) g++
        return (rows.firstOf(g) + item - start(g) - (if (named) 1 else 0)).coerceAtLeast(rows.firstOf(g))
    }

    /** From the top of the grid to the [item] of it, in dp. */
    fun offsetOf(item: Int): Float {
        if (item < shelves || rows.groups == 0) return item * SHELF_STEP
        val index = pictureAt(item)
        val group = rows.groupOf(index)
        val name = named && item == start(group)
        return shelves * SHELF_STEP + rows.rowOf(index) * ROW + (if (!named) 0 else if (name) group else group + 1) * PART_STEP
    }

    /** The item to stand at the top while the highlight is on the picture [index]. */
    fun topFor(index: Int): Int {
        val row = rows.rowInGroup(index)
        val group = rows.groupOf(index)
        return when {
            // a plain grid
            !named -> rows.at(topRow(rows.rowOf(index), rows.rows), 0)
            // under one row of tiles two rows of pictures fit; from the third one on it gives way
            group == 0 && row < 2 -> (shelves - 1).coerceAtLeast(0)
            // the name of a folder stays in sight as long as it can
            row < 2 -> start(group)
            else -> itemOf(rows.at(rows.rowOf(index) - 1, 0))
        }
    }
}

/**
 * The grid itself. It is moved by hand: the highlight is a number, and the row it is in is brought to the second place on
 * the screen. So 21 000 pictures cost as much as the thirty that are drawn. [videos] are the row above the pictures;
 * [named]: each picture says from which folder it is, unless the grid is parted by folders and their names stand above them.
 */
@Composable
private fun Tiles(pictures: List<MediaItem>, videos: List<MediaItem>, state: GridState, folders: List<Node>, place: GridPlace, named: Boolean) {
    val parts = state.folderParts
    val rows = state.rows
    val shelves = (if (folders.isEmpty()) 0 else 1) + (if (videos.isEmpty()) 0 else 1)
    val heads = remember(shelves, rows, parts) { Heads(shelves, rows, parts.isNotEmpty()) }
    val picturesLit = rememberUpdatedState(place.onPicture)
    val top by remember(state, heads) {
        // the highlight above the pictures: everything that is there fits on the screen
        derivedStateOf { if (picturesLit.value || heads.shelves == 0) heads.topFor(state.index) else 0 }
    }
    val names = remember(parts) { partNames(parts) }
    val grid = rememberLazyGridState(initialFirstVisibleItemIndex = top)
    val density = LocalDensity.current
    LaunchedEffect(top, pictures, heads) {
        val step = with(density) { ROW.dp.toPx() }
        val now = with(density) { heads.offsetOf(grid.firstVisibleItemIndex).dp.toPx() } + grid.firstVisibleItemScrollOffset
        val by = with(density) { heads.offsetOf(top).dp.toPx() } - now
        // each press turns the running movement towards a new place; when the key is held and it lags behind, it jumps
        if (abs(by) > 3.5f * step) grid.scrollToItem(top) else if (abs(by) >= 1f) grid.animateScrollBy(by, tween(120))
    }
    // when the highlight rests, the next screens are fetched, so that going on down shows pictures and not empty places
    val images = LocalServices.current.images
    LaunchedEffect(top, pictures, state.video, videos) {
        delay(400)
        val clip = (state.video + 1).coerceAtMost(videos.size)
        val from = (heads.pictureAt(top) + GRID_PAGE * GRID_COLUMNS).coerceAtMost(pictures.size)
        // in one call: a new one gives up what the last one has not fetched yet
        images.prefetch(
            videos.subList(clip, (clip + 2 * SHELF_TILES).coerceAtMost(videos.size)) +
                pictures.subList(from, (from + 3 * GRID_PAGE * GRID_COLUMNS).coerceAtMost(pictures.size)),
        )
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
        val wide: (LazyGridItemSpanScope.() -> GridItemSpan) = { GridItemSpan(maxLineSpan) }
        if (folders.isNotEmpty()) item(key = "folders", span = wide, contentType = 1) {
            Shelf(stringResource(R.string.part_folders, grouped(folders.size)), folders, place.folder.coerceAtLeast(0)) { i, folder, tile ->
                PictureTile(folder.frames.firstOrNull(), i == place.folder, tile, liked = false, empty = Icon.Folder) {
                    Box(Modifier.fillMaxSize().background(TileShade))
                    Row(Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(horizontal = 9.dp, vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
                        TvIcon(Icon.Folder, Color.White, 16.dp)
                        Spacer(Modifier.width(7.dp))
                        Text(folder.title, fontSize = 15.sp, fontWeight = FontWeight.Medium, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
        // the row stays where it was left while the highlight is on the photos
        if (videos.isNotEmpty()) item(key = "videos", span = wide, contentType = 1) {
            Shelf(stringResource(R.string.part_videos, grouped(videos.size)), videos, state.video) { i, video, tile -> PictureTile(video, i == place.video, tile) { if (named) PlaceName(video) } }
        }
        if (heads.hasName) item(key = "pictures", span = wide, contentType = 2) {
            val kind = if (pictures.none { it.isVideo }) R.string.part_photos else if (pictures.all { it.isVideo }) R.string.part_videos else R.string.part_items
            PartTitle(stringResource(kind, grouped(pictures.size)), Modifier.height(PART.dp).padding(top = 2.dp))
        }
        fun tiles(from: Int, count: Int) = items(count, key = { pictures[from + it].path }, contentType = { 0 }) { n ->
            val i = from + n
            // only the two tiles between which the highlight moves are drawn again
            val focused by remember(i, state) { derivedStateOf { state.index == i && picturesLit.value } }
            PictureTile(pictures[i], focused, Modifier.height(91.dp)) { if (named && parts.isEmpty()) PlaceName(pictures[i]) }
        }
        if (parts.isEmpty()) tiles(0, pictures.size)
        var from = 0
        parts.forEachIndexed { g, part ->
            item(key = "folder:" + part.folder, span = wide, contentType = 2) {
                PartTitle(stringResource(R.string.part_folder, names[g], grouped(part.size)), Modifier.height(PART.dp).padding(top = 2.dp))
            }
            tiles(from, part.size)
            from += part.size
        }
    }
}

/** A row of large tiles with its name; with more of them than places it moves along with [at]. */
@Composable
private fun <T> Shelf(name: String, all: List<T>, at: Int, tile: @Composable (Int, T, Modifier) -> Unit) {
    Box(Modifier.fillMaxWidth().height(SHELF.dp)) {
        PartTitle(name, Modifier)
        val shift = (at - (SHELF_TILES - 1)).coerceIn(0, (all.size - SHELF_TILES).coerceAtLeast(0))
        for (i in shift until (shift + SHELF_TILES).coerceAtMost(all.size)) {
            tile(i, all[i], Modifier.offset(((i - shift) * 218.6f).dp, 28.dp).size(208.dp, 112.dp))
        }
    }
}

@Composable
private fun PartTitle(text: String, modifier: Modifier) =
    Text(text, modifier, fontSize = Type.Body, fontWeight = FontWeight.Medium, color = Palette.Text, maxLines = 1)

/** The folder of a picture, for the grids with pictures of many folders. */
@Composable
internal fun BoxScope.PlaceName(item: MediaItem) {
    Box(Modifier.fillMaxSize().background(TileShade))
    Text(
        remember(item.path) { tripName(item.path) }, fontSize = Type.Caption, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis,
        modifier = Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(start = 7.dp, end = if (item.isVideo) 30.dp else 7.dp, bottom = 4.dp),
    )
}

/** What the grid looks like before its list has come. */
@Composable
internal fun EmptyPlaces() {
    for (i in 0 until GRID_COLUMNS * GRID_PAGE) {
        Box(
            Modifier
                .offset((48f + i % GRID_COLUMNS * 145.6f).dp, (106f + i / GRID_COLUMNS * ROW).dp)
                .size(136.dp, 91.dp)
                .background(Palette.SurfaceHi, Radius.S),
            contentAlignment = Alignment.Center,
        ) { PictureSign(video = false, missing = false) }
    }
}

/** How far into the album the highlight is. */
@Composable
private fun BoxScope.Rail(index: Int, count: Int, rows: Int) {
    if (rows <= GRID_PAGE || count < 2) return
    val length = 540 - 140 - 70
    Box(Modifier.align(Alignment.TopEnd).offset((-20).dp, 140.dp).size(3.dp, length.dp).background(Color(0x24FFFFFF), RoundedCornerShape(50)))
    val part = index / (count - 1f)
    Box(
        Modifier
            .align(Alignment.TopEnd)
            .offset((-17.5).dp, (140 + part * (length - 26)).dp)
            .size(8.dp, 26.dp)
            .background(Palette.Accent, RoundedCornerShape(50)),
    )
}
