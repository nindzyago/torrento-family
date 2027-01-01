package io.github.nindzyago.torrentofamily.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DontMemoize
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import io.github.nindzyago.torrentofamily.R
import io.github.nindzyago.torrentofamily.data.Connection
import io.github.nindzyago.torrentofamily.data.Ideas
import io.github.nindzyago.torrentofamily.data.LibraryState
import io.github.nindzyago.torrentofamily.data.MediaItem
import io.github.nindzyago.torrentofamily.data.Node
import io.github.nindzyago.torrentofamily.data.Show
import io.github.nindzyago.torrentofamily.data.Split
import io.github.nindzyago.torrentofamily.data.only
import io.github.nindzyago.torrentofamily.ui.viewer.Dissolve
import io.github.nindzyago.torrentofamily.ui.viewer.RemoteKey
import io.github.nindzyago.torrentofamily.ui.viewer.Still
import io.github.nindzyago.torrentofamily.ui.viewer.StillPicture
import io.github.nindzyago.torrentofamily.ui.viewer.quiet
import io.github.nindzyago.torrentofamily.ui.viewer.still
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.NumberFormat

/** What the main screen looked like when it was left. */
internal open class CinemaState : ReturnTo {
    var spot by mutableStateOf(CinemaSpot())
    /** The full-screen picture: at once on the screen after Back, without loading. */
    var scene by mutableStateOf(Scene(null))
    /** The pictures on the screen when the viewer was opened. */
    var opened: List<MediaItem> = emptyList()
    /** The picture the viewer was left on; when it is not one of the film's seven, it stands in for one of them. */
    var guest by mutableStateOf<Guest?>(null)

    class Guest(val film: String?, val slot: Int, val item: MediaItem)

    override fun returned(item: MediaItem) {
        if (opened.isEmpty()) return
        // one of the seven keeps its place too: chosen as the cover it would jump to the front from under the highlight
        val at = opened.indexOfFirst { it.path == item.path }
        val slot = if (at >= 0) at else spot.frame.coerceIn(opened.indices)
        guest = Guest(spot.key, slot, item)
        spot = spot.copy(frame = slot)
    }
}

/** What a folder shown as films looked like when it was left. */
internal class InsideState : CinemaState() {
    val folder = OpenFolder()
}

/** A page: a film, or all folders when [film] is null. [loose]: the pictures that lie beside the folders are a film too. */
private class CinemaPage(val film: Node?, val loose: List<MediaItem>? = null) {
    val key get() = if (loose != null) LOOSE else film?.path ?: "all"

    fun source(film: Node): ViewSource = if (loose != null) ViewSource.Items(loose, LOOSE + film.path) else ViewSource.Album(film.path)
    fun grid(film: Node, show: Show) = Screen.Grid(if (loose != null) LOOSE + film.path else film.path, film.title, show)
}

/** What stands after the pictures of a film. */
private enum class FilmEnd(val show: Show) { All(Show.All), Photos(Show.Photos), Videos(Show.Videos), Folders(Show.All) }

/** [small]: only the icon, unless the highlight is on it. */
private enum class HeaderPill(val label: Int, val icon: Icon, val screen: Screen, val small: Boolean = false) {
    Folders(R.string.header_folders, Icon.Folder, Screen.Folders(ARCHIVE)),
    History(R.string.header_history, Icon.Clock, Screen.History),
    Favorites(R.string.header_favorites, Icon.Heart, Screen.FavoritesGrid),
    Voice(R.string.header_voice, Icon.Mic, Screen.Voice, small = true),
    Frame(R.string.header_frame, Icon.Frame, Screen.Frame, small = true),
    Idea(R.string.header_idea, Icon.Bulb, Screen.Idea, small = true),
    Settings(R.string.header_settings, Icon.Gear, Screen.Settings, small = true),
}

private sealed interface HeaderButton {
    data class Go(val pill: HeaderPill) : HeaderButton
    /** a part of the switch for the whole app */
    data class Only(val show: Show) : HeaderButton
    /** there is a new version of the app */
    data object Update : HeaderButton
}

private val WaysOut: List<HeaderButton> =
    HeaderPill.entries.filter { it != HeaderPill.Idea || Ideas.AVAILABLE }.map(HeaderButton::Go)

/** What is not always there comes last, so that the other buttons keep their numbers. */
private fun headerButtons(switch: Boolean, update: Boolean): List<HeaderButton> =
    WaysOut + (if (switch) Show.entries.map(HeaderButton::Only) else emptyList()) + if (update) listOf(HeaderButton.Update) else emptyList()

/** The main screen: one trip fills it. Left and right show its other pictures, up and down other trips. */
@Composable
internal fun CinemaScreen(state: CinemaState, nav: Nav) {
    val library by LocalServices.current.library.state.collectAsState()
    val show = LocalShow.current
    val switch = LocalSplit.current == Split.Switch
    val sections = remember(library.sections, show) { library.sections.only(show) }
    val pages = remember(library.films, sections, show) {
        library.films.only(show).map(::CinemaPage) + if (sections.isEmpty()) emptyList() else listOf(CinemaPage(null))
    }
    // nothing of the chosen kind in the whole archive: the switch must stay within reach
    if (pages.isEmpty()) return NoFilms(state, library, nav, if (library.films.isEmpty() && library.sections.isEmpty()) Show.All else show)
    val whole = { node: Node -> library.films.firstOrNull { it.path == node.path } ?: library.sections.firstOrNull { it.path == node.path } ?: node }
    val updates = LocalServices.current.updates
    val update by updates.state.collectAsState()
    val reminds by updates.automatic.collectAsState()
    val offered = reminds && update.release != null && !update.skipped
    val buttons = remember(switch, offered) { headerButtons(switch, offered) }
    // one source may be away while the others are there
    val connection = library.connection(state.spot.key.orEmpty())
    Films(state, connection, sections, pages, nav, buttons, whole, near = { k, kind -> library.films.near(k, kind) }) { Header(it, buttons, connection, if (switch) show else null) }
}

/** A folder in the same way: each folder in it fills the screen, up and down lead to its neighbours. */
@Composable
internal fun InsideScreen(path: String, state: InsideState, nav: Nav) {
    val source = LocalServices.current.library
    val library by source.state.collectAsState()
    val folder = state.folder
    folder.Read(path, library)
    val connection = library.connection(path.ifEmpty { state.spot.key.orEmpty() })
    val beside = stringResource(R.string.row_loose)
    val show = LocalShow.current
    val settings = LocalServices.current.settings
    val pages = remember(folder.page, beside, show) {
        filmsInside(folder.page?.only(show)).map { if (it.kind == FolderRow.Kind.Loose) CinemaPage(it.node.copy(title = beside, subtitle = null), it.items) else CinemaPage(it.node) }
    }
    val header: @Composable BoxScope.(Int) -> Unit = { page -> Trail(path, page, pages.size, connection, show) }
    val whole = { node: Node -> folder.page?.folders?.firstOrNull { it.path == node.path } ?: node }
    if (pages.isNotEmpty()) return Films(state, connection, emptyList(), pages, nav, buttons = emptyList(), whole, near = { k, kind -> folder.page?.folders?.near(k, kind) }) { header(it) }

    // still being read, refused, or nothing in it
    val reading = folder.page == null && folder.error == null
    // there is something, but not of the chosen kind
    val hidden = show != Show.All && folder.page?.let { it.folders.isNotEmpty() || it.items.isNotEmpty() } == true
    val button = if (reading) null else if (hidden) R.string.show_everything else if (folder.error == null) R.string.back else errorButton(folder.error)
    val title = stringResource(if (hidden) show.nothing else if (folder.error == null) R.string.album_empty else R.string.folder_failed)
    RemoteSurface(
        if (button == null) trail(path) else title + ". " + stringResource(button),
        onKey = @DontMemoize { key, _ ->
            when {
                key == RemoteKey.Back -> nav.back()
                key != RemoteKey.Ok || reading -> Unit
                hidden -> settings.show(Show.All)
                folder.error == null -> nav.back()
                // the same password again would only bring the NAS closer to blocking the box
                folder.error == "auth" -> nav.open(Screen.Setup(library.source(path)?.name))
                else -> {
                    source.retry(path)
                    folder.retry()
                }
            }
            true
        },
        Modifier.background(Palette.Bg),
    ) {
        header(-1)
        val hint = if (hidden) stringResource(R.string.no_kind_hint) else if (folder.error == null) stringResource(R.string.album_empty_hint) else errorHint(folder.error)
        if (button != null) Message(title, hint, stringResource(button), true)
    }
}

/**
 * [buttons]: what is in the header; [header] gets the highlighted one, or without buttons the page.
 * [whole]: a folder with everything in it, also when only photos or only videos are shown.
 */
@Composable
private fun Films(
    state: CinemaState,
    connection: Connection,
    sections: List<Node>,
    pages: List<CinemaPage>,
    nav: Nav,
    buttons: List<HeaderButton>,
    whole: (Node) -> Node,
    /** the film to go to when the one that was highlighted is hidden now, see [near] in Moves.kt */
    near: (String?, Show) -> String? = { _, _ -> null },
    header: @Composable BoxScope.(Int) -> Unit,
) {
    val show = LocalShow.current
    val pills = buttons.size
    // the switch of the whole app is also in the albums: the film may be hidden when they are left
    val key = state.spot.key.let { k -> if (pages.any { it.key == k }) k else near(k, show) ?: k }
    val at = pages.whereIs(key, state.spot.page) { it.key }
    val page = pages[at]
    val inside = (state as? InsideState)?.folder
    val settings = LocalServices.current.settings
    val looked = inside?.looked(page.film?.path?.takeIf { page.loose == null })
    val film = looked?.only(show) ?: page.film
    val folders = film != null && film.opensFolders
    // two tiles only when there are both
    val split = LocalSplit.current == Split.Tiles && film != null && film.photos > 0 && film.videos > 0
    val ends = (if (split) listOf(FilmEnd.Photos, FilmEnd.Videos) else listOf(FilmEnd.All)) + if (folders) listOf(FilmEnd.Folders) else emptyList()
    val hidden by LocalServices.current.hidden.paths.collectAsState()
    val deleted by LocalServices.current.library.deleted.collectAsState()
    val guest = state.guest?.takeIf { it.film == page.key && show.has(it.item) && it.item.path !in hidden && it.item.path !in deleted }
    // each tile more takes the place of a picture
    val shown = FILM_FRAMES + 1 - ends.size
    val frames = remember(film, guest) { withGuest(film?.frames.orEmpty().take(shown), guest?.slot ?: -1, guest?.item) }
    val tiles = if (film == null) sections.size else frames.size + ends.size
    val header = state.spot.header.coerceAtMost(pills - 1)
    val spot = state.spot.copy(page = at, key = page.key, frame = state.spot.frame.coerceIn(0, tiles - 1), header = header)
    // from now on this film stays under the highlight, whatever the NAS adds above it
    LaunchedEffect(page.key, at) {
        // before the first films there is only "all folders": it must not keep the highlight when they come
        if (film == null && state.spot.key == null) return@LaunchedEffect
        if (state.spot.key != page.key || state.spot.page != at) state.spot = state.spot.copy(page = at, key = page.key)
    }

    fun press(s: CinemaSpot, play: Boolean) {
        if (film == null) {
            sections.getOrNull(s.frame)?.let { nav.open(screenOf(it)) }
            return
        }
        val picture = frames.getOrNull(s.frame)
        val end = if (picture != null) null else ends.getOrNull(s.frame - frames.size) ?: return
        when {
            end == null || play -> {
                state.opened = frames
                nav.open(Screen.Viewer(page.source(film), film.title, picture?.path, play = play, show = if (end == null || end.show == Show.All) show else end.show))
            }
            end == FilmEnd.Folders -> nav.open(Screen.Inside(film.path))
            else -> nav.open(page.grid(film, end.show))
        }
    }

    fun pressHeader(s: CinemaSpot) {
        when (val button = buttons[s.header]) {
            is HeaderButton.Go -> nav.open(button.pill.screen)
            is HeaderButton.Only -> {
                state.guest = null
                state.spot = s.copy(frame = 0)
                settings.show(button.show)
            }
            HeaderButton.Update -> nav.open(Screen.Update)
        }
    }

    fun onKey(key: RemoteKey, repeat: Int): Boolean {
        // two presses may come before the screen is drawn again: the second one must see the first
        val moved = state.spot.key != null && state.spot.key != page.key
        val s = if (moved) state.spot else spot.copy(frame = state.spot.frame.coerceIn(0, tiles - 1), header = state.spot.header.coerceAtMost(pills - 1))
        when (key) {
            RemoteKey.Back -> if (s.header >= 0 || pills == 0) {
                // next time the app opens on the film, not on its header
                state.spot = s.copy(header = -1)
                nav.back()
            } else {
                state.spot = s.copy(header = 0)
            }
            RemoteKey.Ok -> if (s.header >= 0) pressHeader(s) else if (!moved) press(s, play = false)
            RemoteKey.Play, RemoteKey.PlayPause -> if (s.header < 0 && !moved && repeat == 0) press(s, play = true)
            RemoteKey.Left, RemoteKey.Right, RemoteKey.Up, RemoteKey.Down -> {
                val next = moveInCinema(s, key, repeat, pages.size, if (moved) 1 else tiles, pills)
                if (next.page != s.page) state.guest = null
                state.spot = if (next.key == null) next.copy(key = pages[next.page].key) else next
            }
            else -> return false
        }
        return true
    }

    val hearts = LocalHearts.current
    fun onHold(): Boolean {
        val s = state.spot
        if (s.header >= 0 || (s.key != null && s.key != page.key)) return false
        val at = s.frame.coerceIn(0, tiles - 1)
        return when {
            film == null -> sections.getOrNull(at)?.let { hearts.toggle(whole(it)) } ?: false
            at < frames.size -> hearts.toggle(frames[at])
            // the pictures beside the folders are not a folder of their own
            page.loose == null -> hearts.toggle(looked ?: whole(film))
            else -> false
        }
    }

    val liked = LocalLiked.current
    val section = if (film == null) sections.getOrNull(spot.frame) else null
    val title = film?.title ?: stringResource(R.string.all_folders)
    val about = when {
        film != null -> listOfNotNull(
            film.dates(),
            countsText(film.photos, film.videos),
        ).joinToString(", ")
        section != null -> section.title + ", " + countsText(section.photos, section.videos)
        else -> ""
    }
    val label = when (val button = buttons.getOrNull(spot.header)) {
        is HeaderButton.Go -> stringResource(button.pill.label)
        is HeaderButton.Only -> stringResource(button.show.label)
        HeaderButton.Update -> stringResource(R.string.update_button)
        null -> "$title, $about"
    }
    // never "::onKey": references to a local function are equal even when what they captured has changed, and the screen would keep the first one
    RemoteSurface(label, @DontMemoize { key, repeat -> onKey(key, repeat) }, onHold = @DontMemoize { onHold() }) {
        Backdrop(
            if (film != null) frames.getOrNull(spot.frame.coerceAtMost(frames.lastIndex)) else section?.frames?.firstOrNull(),
            state, online = connection == Connection.Online,
        )
        Shade()
        header(if (pills > 0) spot.header else at)
        if (at > 0) Neighbour("↑", pages[at - 1], Modifier.offset(y = 236.dp))
        if (pages.size > 1) Neighbour("↓", pages[(at + 1) % pages.size], Modifier.offset(y = 270.dp))
        val long = title.length > 28
        Text(
            title,
            fontSize = if (long) Type.Display else Type.Hero, fontWeight = FontWeight.Bold, color = Palette.Text,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.offset(ScreenGutter, if (long) 312.dp else 298.dp).width(if (long) 864.dp else 700.dp),
        )
        val filmLiked = film != null && page.loose == null && film.path in liked
        Row(Modifier.offset(ScreenGutter, 362.dp).width(864.dp), verticalAlignment = Alignment.CenterVertically) {
            if (filmLiked) {
                TvIcon(Icon.HeartFilled, Palette.Accent, 18.dp)
                Spacer(Modifier.width(8.dp))
            }
            Text(about, fontSize = 18.sp, color = Color(0xFFE6E8EE), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        val lit = if (spot.header >= 0) -1 else spot.frame
        if (film != null) {
            frames.forEachIndexed { i, item -> PictureTile(item, i == lit, rowTile(i)) }
            ends.forEachIndexed { i, end ->
                val place = frames.size + i
                when (end) {
                    FilmEnd.All -> CountTile(stringResource(R.string.all_items), film.total, place == lit, rowTile(place))
                    FilmEnd.Photos -> CountTile(stringResource(R.string.show_photos), film.photos, place == lit, rowTile(place))
                    FilmEnd.Videos -> CountTile(stringResource(R.string.show_videos), film.videos, place == lit, rowTile(place))
                    FilmEnd.Folders -> FoldersTile(place == lit, rowTile(place))
                }
            }
        } else {
            // more sections than places: the row moves along
            val shift = (spot.frame - 7).coerceAtLeast(0)
            sections.forEachIndexed { i, s ->
                if (i - shift in 0..7) PictureTile(s.frames.firstOrNull(), i == lit, rowTile(i - shift), liked = s.path in liked, empty = Icon.Folder) {
                    Box(Modifier.fillMaxSize().background(TileShade))
                    TileText(s.title, Modifier.align(Alignment.BottomCenter).padding(bottom = 5.dp))
                }
            }
        }
    }
}

private fun rowTile(place: Int) = Modifier.offset((48f + place * 109.3f).dp, 414.dp).size(99.dp, 66.dp)

@Composable
private fun TileText(text: String, modifier: Modifier) =
    Text(
        text, modifier.fillMaxWidth().padding(horizontal = 4.dp), color = Color.White, fontSize = Type.Caption, fontWeight = FontWeight.Medium,
        textAlign = TextAlign.Center, maxLines = 1, overflow = TextOverflow.Ellipsis,
    )

/** The way to the album or to a part of it, after the pictures; [total] is -1 while the album is being counted. */
@Composable
private fun CountTile(text: String, total: Int, focused: Boolean, modifier: Modifier) {
    PictureTile(null, focused, modifier) {
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center) {
            TileText(text, Modifier)
            if (total >= 0) TileText(grouped(total), Modifier)
        }
    }
}

/** The way to the folders inside, each of them a film again. */
@Composable
private fun FoldersTile(focused: Boolean, modifier: Modifier) {
    PictureTile(null, focused, modifier) {
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
            TvIcon(Icon.Folder, Color.White, 20.dp)
            Spacer(Modifier.height(3.dp))
            TileText(stringResource(R.string.header_folders), Modifier)
        }
    }
}

@Composable
private fun BoxScope.Neighbour(arrow: String, page: CinemaPage, modifier: Modifier) {
    Box(
        Modifier
            .align(Alignment.TopEnd)
            .then(modifier)
            .padding(end = ScreenGutter)
            .height(28.dp)
            .background(Color(0xB80B0C10), RoundedCornerShape(50))
            .padding(horizontal = 13.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            arrow + " " + (page.film?.title ?: stringResource(R.string.all_folders)),
            fontSize = 15.sp, color = Palette.Text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 300.dp),
        )
    }
}

/**
 * Logo on the left, buttons on the right, and under them what is wrong with the NAS, when something is. With the switch
 * for the whole app ([show] is what it stands on) all other buttons are icons, and the highlighted one says its name.
 */
@Composable
private fun BoxScope.Header(selected: Int, buttons: List<HeaderButton>, connection: Connection, show: Show?) {
    // a small button that says its name leaves no room for this one's
    val roomy = show == null && (buttons.getOrNull(selected) as? HeaderButton.Go)?.pill?.small != true
    // the button for updates and the switch fit when all of them move closer together
    val tight = HeaderButton.Update in buttons || show != null
    val sides = if (tight) 11.dp else 14.dp
    Row(
        Modifier.align(Alignment.TopStart).fillMaxWidth().padding(start = ScreenGutter, end = ScreenGutter, top = 22.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (tight) 8.dp else 10.dp),
    ) {
        Logo(32.dp)
        Spacer(Modifier.weight(1f))
        buttons.forEachIndexed { i, button ->
            val lit = i == selected
            when (button) {
                is HeaderButton.Go -> Pill(if (show == null && !button.pill.small || lit) stringResource(button.pill.label) else null, lit, icon = button.pill.icon, sides = sides)
                is HeaderButton.Only -> Pill(stringResource(button.show.label), lit, Modifier.padding(start = if (button.show.ordinal == 0) 14.dp else 0.dp), sides = sides, selected = button.show == show)
                HeaderButton.Update -> Pill(if (roomy || lit) stringResource(R.string.update_button) else null, lit, icon = Icon.Download, sides = sides, sign = Palette.Accent)
            }
        }
    }
    connectionText(connection)?.let { ConnectionNote(it, Modifier.align(Alignment.TopEnd).padding(end = ScreenGutter, top = 68.dp)) }
}

/** Inside a folder: where it is on the left, which of its films this is on the right; [page] is -1 while there are none. */
@Composable
private fun BoxScope.Trail(path: String, page: Int, pages: Int, connection: Connection, show: Show) {
    Row(
        Modifier.align(Alignment.TopStart).fillMaxWidth().height(80.dp).padding(horizontal = ScreenGutter),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TvIcon(Icon.Folder, Palette.Accent, 22.dp)
        Spacer(Modifier.width(10.dp))
        Text(
            trail(path), Modifier.weight(1f), fontSize = Type.Body, fontWeight = FontWeight.Medium, color = Palette.Text,
            maxLines = 1, overflow = TextOverflow.StartEllipsis,
        )
        onlyText(show)?.let {
            Spacer(Modifier.width(20.dp))
            Text(it, fontSize = Type.Body, fontWeight = FontWeight.Medium, color = Palette.Accent, maxLines = 1)
            Spacer(Modifier.width(20.dp))
        }
        if (page >= 0) Text(stringResource(R.string.place_of, grouped(page + 1), grouped(pages)), fontSize = Type.Body, color = Palette.Text, maxLines = 1)
    }
    connectionText(connection)?.let { ConnectionNote(it, Modifier.align(Alignment.TopEnd).padding(end = ScreenGutter, top = 68.dp)) }
}

/**
 * The first start before anything is found, a NAS that does not answer, and an archive without a single picture, or
 * without one of the kind the user wants to see ([show]).
 */
@Composable
private fun NoFilms(state: CinemaState, library: LibraryState, nav: Nav, show: Show) {
    val settings = LocalServices.current.settings
    val hidden = show != Show.All
    val source = LocalServices.current.library
    // a password is what a person can do something about, so it comes first
    val refusal = library.sources.firstOrNull { (it.connection as? Connection.Offline)?.code == "auth" }.takeIf { !hidden }
    val refused = refusal != null
    val offline = ((refusal?.connection ?: library.connection) as? Connection.Offline)?.takeIf { !hidden }
    val empty = library.known && library.connection == Connection.Online && library.scan == null
    val title = if (hidden) stringResource(show.nothing) else connectionText(offline ?: library.connection) ?: stringResource(if (empty) R.string.empty_title else R.string.first_title)
    val text = if (hidden) stringResource(R.string.no_kind_hint) else if (offline != null) errorHint(offline.code) else stringResource(if (empty) R.string.empty_hint else R.string.first_hint)
    val button = when {
        hidden -> stringResource(R.string.show_everything)
        refused -> stringResource(R.string.enter_password)
        offline != null || empty -> stringResource(R.string.try_again)
        else -> null
    }
    // while there is nothing to press but the settings, they are what is highlighted
    fun header(): Int {
        // neither the switch nor the update is on this screen: the highlight that was on them goes to the button
        val at = state.spot.header.takeIf { it in WaysOut.indices } ?: -1
        return if (at < 0 && button == null) HeaderPill.Settings.ordinal else at
    }
    val selected = header()
    RemoteSurface(
        if (selected >= 0) stringResource(HeaderPill.entries[selected].label) else "$title. ${button ?: text}",
        onKey = @DontMemoize { key, repeat ->
            val at = header()
            when (key) {
                RemoteKey.Back -> {
                    state.spot = CinemaSpot()
                    nav.back()
                }
                RemoteKey.Ok -> when {
                    at >= 0 -> nav.open(HeaderPill.entries[at].screen)
                    hidden -> {
                        state.spot = state.spot.copy(header = -1)
                        settings.show(Show.All)
                    }
                    refused -> nav.open(Screen.Setup(refusal?.name))
                    else -> source.retry()
                }
                else -> state.spot = moveInCinema(CinemaSpot(header = at), key, repeat, pages = 1, tiles = 1, pills = HeaderPill.entries.size)
            }
            true
        },
    ) {
        Header(selected, WaysOut, Connection.Online, null)
        Message(title, text, button, selected < 0)
    }
}

/** A state of a whole screen in words, with at most one button. */
@Composable
internal fun BoxScope.Message(title: String, text: String, button: String?, focused: Boolean) {
    Column(Modifier.align(Alignment.CenterStart).padding(start = ScreenGutter, top = 40.dp).width(620.dp)) {
        Text(title, fontSize = Type.Display, fontWeight = FontWeight.Bold, color = Palette.Text, lineHeight = 40.sp)
        Spacer(Modifier.height(12.dp))
        Text(text, fontSize = Type.Body, color = Palette.Muted, lineHeight = 25.sp)
        if (button != null) {
            Spacer(Modifier.height(28.dp))
            Pill(button, focused)
        }
    }
}

/** [still] is null while there is nothing to show. */
internal class Scene(val still: Still?)

/**
 * The picture behind everything. It follows the highlight a moment later, so that a run through the films does not load
 * each of them, and dissolves. The small picture comes first, the sharp one takes its place.
 */
@Composable
private fun Backdrop(item: MediaItem?, state: CinemaState, online: Boolean) {
    val images = LocalServices.current.images
    val turn = if (item == null) 0 else images.turns.of(item)
    LaunchedEffect(item?.path, turn, online) {
        val now = state.scene.still
        if (item == null) {
            state.scene = Scene(null)
            return@LaunchedEffect
        }
        if (now != null && now.settled && now.picture != null && now.item.path == item.path && now.turn == turn) return@LaunchedEffect
        delay(150)
        coroutineScope {
            // the disk may be asleep: the picture of one film must not stay under the name of another
            val curtain = launch {
                delay(500)
                if (state.scene.still?.item?.path != item.path) state.scene = Scene(null)
            }
            val small = launch { quiet { images.tile(item) }?.let { state.scene = Scene(sceneStill(item, it, turn, settled = false)) } }
            val full = quiet { images.screen(item, keep = true) }
            if (full == null) small.join() else small.cancelAndJoin()
            curtain.cancel()
            if (full != null) state.scene = Scene(sceneStill(item, full, turn, settled = true))
            else if (state.scene.still?.item?.path != item.path) state.scene = Scene(null)
        }
    }
    Dissolve(state.scene, key = { it.still?.item?.path.orEmpty() }, millis = 300) { scene ->
        val still = scene.still
        val picture = still?.picture
        when {
            still == null || picture == null -> Box(Modifier.fillMaxSize().background(Palette.Bg))
            still.isPortrait -> StillPicture(listOf(still))
            else -> Image(picture, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        }
    }
}

/** Lying pictures fill the screen, so only the standing ones need a blurred copy for the sides. */
private suspend fun sceneStill(item: MediaItem, bitmap: Bitmap, turn: Int, settled: Boolean): Still =
    if (bitmap.height > bitmap.width) still(item, bitmap, settled, turn) else Still(item, bitmap.asImageBitmap(), null, settled, turn = turn)

internal val TileShade = Brush.verticalGradient(0.2f to Color.Transparent, 1f to Color(0xF20B0C10))

private val ScreenShade = Brush.verticalGradient(
    0f to Color(0xD00B0C10), 0.3f to Color(0x000B0C10), 0.36f to Color(0x000B0C10), 1f to Color(0xF20B0C10),
)

/** Darkens the top and the bottom in one pass: each extra layer over the whole screen costs this box frames. */
@Composable
private fun Shade() = Box(Modifier.fillMaxSize().background(ScreenShade))

// ---- words shared by the screens ----

/** 21000 -> "21 000", in the way of the language. */
internal fun grouped(n: Int): String = NumberFormat.getIntegerInstance().format(n)

/** "105 фото и 813 видео"; negative numbers mean that the album is not counted yet. */
@Composable
internal fun countsText(photos: Int, videos: Int): String {
    if (photos < 0 || videos < 0) return stringResource(R.string.counting)
    val p = if (photos > 0) pluralStringResource(R.plurals.photos_count, photos, grouped(photos)) else null
    val v = if (videos > 0) pluralStringResource(R.plurals.videos_count, videos, grouped(videos)) else null
    return if (p != null && v != null) stringResource(R.string.counts_both, p, v) else p ?: v ?: stringResource(R.string.counts_none)
}

/** What is wrong with the NAS right now; null when nothing is, or when it is too early to say. */
@Composable
internal fun connectionText(connection: Connection): String? = when (connection) {
    Connection.Waking -> stringResource(R.string.note_waking)
    is Connection.Offline -> stringResource(
        when (connection.code) {
            "auth" -> R.string.error_auth_title
            "denied" -> R.string.note_denied
            "notfound" -> R.string.note_no_share
            "unplugged" -> R.string.note_unplugged
            "permission" -> R.string.note_permission
            else -> R.string.note_offline
        },
    )
    else -> null
}

@Composable
internal fun ConnectionNote(text: String, modifier: Modifier = Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(10.dp).background(Palette.Warn, CircleShape))
        Spacer(Modifier.width(8.dp))
        Text(text, fontSize = Type.Caption, color = Palette.Text, maxLines = 1)
    }
}
