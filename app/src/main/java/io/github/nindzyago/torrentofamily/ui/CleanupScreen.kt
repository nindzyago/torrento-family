package io.github.nindzyago.torrentofamily.ui

import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import io.github.nindzyago.torrentofamily.R
import io.github.nindzyago.torrentofamily.core.NasException
import io.github.nindzyago.torrentofamily.data.CleanupLook
import io.github.nindzyago.torrentofamily.data.MediaItem
import io.github.nindzyago.torrentofamily.data.Show
import io.github.nindzyago.torrentofamily.ui.viewer.RemoteKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Which pictures the grid with marks shows. */
private enum class Part(val label: Int) { All(R.string.clean_all), Keep(R.string.clean_keep), Drop(R.string.clean_drop) }

internal class CleanupState : ReturnTo {
    enum class Step { Choose, Ask, Working, Done }

    class Pictures(val items: List<MediaItem>, val hidden: Int, val hasFolders: Boolean)

    var pictures by mutableStateOf<Pictures?>(null)
    var step by mutableStateOf(Step.Choose)
    /** the highlighted button of the window */
    var answer by mutableIntStateOf(0)
    /** the highlighted button above the pictures, -1 when the highlight is on a picture */
    var button by mutableIntStateOf(-1)
    /** what the question is about, then what has just been hidden */
    var moved: List<MediaItem> = emptyList()
    /** the deletion that goes on is the one of this screen */
    var deleting = false
    /** when OK moved a picture last */
    var movedAt = 0L

    /** with marks: which part is shown, and the picture in it */
    var part by mutableIntStateOf(0)
    var index by mutableIntStateOf(0)
    /** in halves */
    var spot by mutableStateOf(HalfSpot())

    /** The picture the viewer was left on, until the highlight is there. */
    var last by mutableStateOf<MediaItem?>(null)

    override fun returned(item: MediaItem) {
        last = item
    }

    fun ask(what: List<MediaItem>, first: Int) {
        moved = what
        answer = first
        step = Step.Ask
    }
}

/**
 * Everything of a folder that has no heart goes out of sight, after a question. OK gives a heart or takes it off. There are
 * two looks to choose from in the settings, see [CleanupLook].
 */
@Composable
internal fun CleanupScreen(screen: Screen.Cleanup, state: CleanupState, nav: Nav) {
    val services = LocalServices.current
    val library = services.library
    val hearts = LocalHearts.current
    val archive by library.state.collectAsState()
    val choices by services.settings.choices.collectAsState()
    val deletion by library.deletion.collectAsState()
    val folders by services.favorites.folders.collectAsState()
    val liked = LocalLiked.current
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(screen.path, archive.edition) {
        try {
            library.listed(screen.path).collect { page ->
                state.pictures = withContext(Dispatchers.Default) {
                    CleanupState.Pictures(page.items.filter { screen.show.has(it) && it.liesIn(screen.path) }.distinctBy { it.path }, page.hidden.size, page.node?.hasFolders == true)
                }
            }
        } catch (e: NasException) {
            error = e.code
        }
    }
    val delete = choices.deleteAtOnce
    val halves = choices.cleanup == CleanupLook.Halves
    val pictures = state.pictures
    val sorting = remember(pictures, liked, folders) { sortOut(pictures?.items.orEmpty(), liked, folders, screen.path) }
    val inside = remember(folders, screen.path) { likedInside(folders, screen.path) }
    val part = Part.entries[state.part]
    val shown = when (part) {
        Part.All -> sorting.all
        Part.Keep -> sorting.keep
        Part.Drop -> sorting.drop
    }
    // the viewer was left on another picture than the one it was opened from
    LaunchedEffect(state.last, sorting) {
        val last = state.last ?: return@LaunchedEffect
        shown.indexOfFirst { it.path == last.path }.takeIf { it >= 0 }?.let { state.index = it }
        val keep = sorting.keep.indexOfFirst { it.path == last.path }
        val drop = sorting.drop.indexOfFirst { it.path == last.path }
        if (keep >= 0) state.spot = state.spot.copy(drop = false, keepAt = keep) else if (drop >= 0) state.spot = state.spot.copy(drop = true, dropAt = drop)
        state.last = null
    }

    fun work() {
        // the list may have grown while the question was open, and a heart may have come: only what both agree on
        val now = sorting.drop.mapTo(HashSet()) { it.path }
        val doomed = state.moved.filter { it.path in now }
        state.moved = doomed
        state.deleting = delete
        state.step = CleanupState.Step.Working
        // to the end, also when this screen is closed meanwhile
        services.scope.launch(Dispatchers.Main) {
            library.hide(doomed)
            if (delete) library.delete(doomed)
            state.answer = 0
            state.step = if (delete) CleanupState.Step.Choose else CleanupState.Step.Done
        }
    }

    fun bringBack() {
        state.step = CleanupState.Step.Working
        services.scope.launch(Dispatchers.Main) {
            library.unhide(state.moved)
            state.step = CleanupState.Step.Choose
        }
    }

    val going = deletion
    val window = when {
        going != null -> deletionWindow(going, library::stopDeletion, nav::back) {
            library.deletionSeen()
            if (state.deleting) nav.back()
        }
        state.step == CleanupState.Step.Ask && delete -> deletionQuestion(state.moved.size, onDelete = ::work) { state.step = CleanupState.Step.Choose }
        state.step == CleanupState.Step.Ask -> Question(
            stringResource(R.string.hide_title, filesText(state.moved.size)),
            listOfNotNull(
                stringResource(R.string.hide_stays, grouped(sorting.keep.size)),
                if (pictures?.hasFolders == true) stringResource(R.string.hide_with_folders) else null,
                stringResource(R.string.hide_text),
            ).joinToString(" "),
            listOf(Question.Answer(stringResource(R.string.hide), Icon.EyeOff, ::work), Question.Answer(stringResource(R.string.cancel)) { state.step = CleanupState.Step.Choose }),
        ) { state.step = CleanupState.Step.Choose }
        state.step == CleanupState.Step.Working -> Question(stringResource(R.string.working), "", emptyList()) { }
        state.step == CleanupState.Step.Done -> Question(
            stringResource(R.string.hidden_done, filesText(state.moved.size)), stringResource(R.string.hidden_done_text),
            listOf(
                Question.Answer(stringResource(R.string.done), Icon.Check, nav::back),
                Question.Answer(stringResource(R.string.hidden_see), Icon.Eye) { nav.open(Screen.HiddenGrid(screen.path, screen.title)) },
                Question.Answer(stringResource(R.string.unhide_all), Icon.Return, ::bringBack),
            ),
            back = nav::back,
        )
        else -> null
    }

    val hidden = pictures?.hidden ?: 0
    val buttons = (if (halves) emptyList() else Part.entries.toList()) + listOfNotNull(CLEAN, if (hidden > 0) SEE_HIDDEN else null)
    val spot = state.spot.within(sorting.keep.size, sorting.drop.size)
    val empty = if (halves) sorting.all.isEmpty() else shown.isEmpty()
    val index = state.index.coerceIn(0, (shown.size - 1).coerceAtLeast(0))
    val home = if (halves) 0 else state.part
    val button = if (state.button >= 0) state.button.coerceIn(buttons.indices) else if (empty) home else -1
    fun lit(): MediaItem? = when {
        button >= 0 -> null
        halves -> (if (spot.drop) sorting.drop else sorting.keep).getOrNull(spot.at)
        else -> shown.getOrNull(index)
    }

    fun onKey(key: RemoteKey, repeat: Int): Boolean {
        if (window != null) {
            state.answer = window.press(key, repeat, state.answer)
            return true
        }
        when (key) {
            RemoteKey.Back -> nav.back()
            RemoteKey.Ok -> if (button >= 0) when (val b = buttons[button]) {
                is Part -> {
                    state.part = b.ordinal
                    state.index = 0
                }
                CLEAN -> if (sorting.drop.isNotEmpty()) state.ask(sorting.drop, if (delete) 1 else 0)
                else -> nav.open(Screen.HiddenGrid(screen.path, screen.title))
            } else lit()?.let { item ->
                if (item.path !in liked && stays(item, liked, inside)) return true.also { hearts.say(R.string.clean_folder_liked) }
                // the next one has slid under the highlight: a second press in a hurry is not meant for it
                val now = SystemClock.uptimeMillis()
                if (now - state.movedAt < 300) return true
                state.movedAt = now
                // it comes into view on the other side
                val there = sorting.placeOnOtherSide(item)
                services.like(item)
                state.spot = if (spot.drop) spot.copy(keepAt = there) else spot.copy(dropAt = there)
            }
            RemoteKey.Left, RemoteKey.Right -> when {
                button >= 0 -> state.button = (button + if (key == RemoteKey.Left) -1 else 1).coerceIn(buttons.indices)
                halves -> moveInHalves(spot, key, repeat, sorting.keep.size, sorting.drop.size)?.let { state.spot = it }
                else -> state.index = moveInGrid(index, shown.size, key, repeat)
            }
            RemoteKey.Up, RemoteKey.Down, RemoteKey.Next, RemoteKey.Previous -> when {
                button >= 0 -> if (key == RemoteKey.Down && repeat == 0 && !empty) state.button = -1
                halves -> moveInHalves(spot, key, repeat, sorting.keep.size, sorting.drop.size).let { if (it == null) state.button = home else state.spot = it }
                else -> moveInGrid(index, shown.size, key, repeat).let { if (it == TO_BUTTONS) state.button = home else state.index = it }
            }
            else -> return false
        }
        return true
    }

    fun onHold(): Boolean {
        if (window != null) return false
        val item = lit() ?: return false
        val from = if (!halves) shown else if (spot.drop) sorting.drop else sorting.keep
        nav.open(Screen.Viewer(ViewSource.Items(from, screen.path), screen.title, item.path))
        return true
    }

    val goText = stringResource(if (delete) R.string.clean_delete else R.string.clean_hide, grouped(sorting.drop.size))
    val hiddenText = stringResource(R.string.hidden_count, grouped(hidden))
    val partTexts = Part.entries.map { stringResource(it.label, grouped(listOf(sorting.all, sorting.keep, sorting.drop)[it.ordinal].size)) }
    val label = when {
        window != null -> window.label(state.answer)
        button < 0 -> lit()?.name.orEmpty()
        else -> when (val b = buttons[button]) {
            is Part -> partTexts[b.ordinal]
            CLEAN -> goText
            else -> hiddenText
        }
    }
    RemoteSurface(label, @DontMemoize { key, repeat -> onKey(key, repeat) }, Modifier.background(Palette.Bg), onHold = @DontMemoize { onHold() }) {
        val mark = if (delete) Icon.Trash else Icon.EyeOff
        when {
            pictures == null && error != null -> Message(stringResource(R.string.folder_failed), errorHint(error), null, false)
            pictures == null -> EmptyPlaces()
            sorting.all.isEmpty() -> Message(stringResource(R.string.clean_nothing), "", null, false)
            halves -> {
                HalfTitle(stringResource(R.string.clean_keep, grouped(sorting.keep.size)), Icon.HeartFilled, Palette.Heart, ScreenGutter)
                HalfTitle(stringResource(if (delete) R.string.clean_drop_delete else R.string.clean_drop, grouped(sorting.drop.size)), mark, Palette.Muted, 492.dp)
                Box(Modifier.offset(480.dp, 100.dp).width(1.dp).fillMaxHeight().background(Palette.Glass))
                Half(sorting.keep, spot.keepAt, button < 0 && !spot.drop, Modifier.offset(38.dp, 128.dp).width(440.dp).fillMaxHeight(), null)
                Half(sorting.drop, spot.dropAt, button < 0 && spot.drop, Modifier.offset(482.dp, 128.dp).width(440.dp).fillMaxHeight(), mark)
            }
            else -> CursorGrid(
                shown.size, { shown[it].path }, { index }, { button < 0 }, Modifier.padding(top = 94.dp).fillMaxSize(), pictures = shown,
            ) { i, focused, tile ->
                val item = shown[i]
                val stays = stays(item, liked, inside)
                SortedTile(item, focused, tile, stays, if (stays) null else mark)
            }
        }
        // the heading covers what scrolls under it
        Text(
            stringResource(R.string.clean_title, screen.title), fontSize = Type.Headline, fontWeight = FontWeight.Bold, color = Palette.Text, maxLines = 1,
            overflow = TextOverflow.Ellipsis, modifier = Modifier.offset(ScreenGutter, 20.dp).width(if (halves) 520.dp else 270.dp),
        )
        Text(
            connectionText(archive.connection(screen.path.removePrefix(LOOSE))) ?: stringResource(R.string.clean_hint), fontSize = 15.sp, color = Color(0xFFB9BDC8), maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.offset(ScreenGutter, 60.dp).width(if (halves) 520.dp else 270.dp),
        )
        if (pictures != null) Row(Modifier.align(Alignment.TopEnd).padding(end = ScreenGutter, top = 26.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            buttons.forEachIndexed { i, b ->
                when (b) {
                    is Part -> Pill(partTexts[b.ordinal], i == button, sides = 11.dp, selected = b == part)
                    CLEAN -> {
                        Pill(goText, i == button, icon = mark, sides = 12.dp)
                    }
                    else -> Pill(if (i == button || halves) hiddenText else null, i == button, icon = Icon.Eye, sides = 11.dp)
                }
            }
        }
        LoadingBar()
        if (window != null) QuestionWindow(window, state.answer)
    }
}

/** Buttons that are not a [Part]. */
private const val CLEAN = "clean"
private const val SEE_HIDDEN = "hidden"

@Composable
private fun HalfTitle(text: String, icon: Icon, color: Color, x: Dp) {
    Row(Modifier.offset(x, 98.dp), verticalAlignment = Alignment.CenterVertically) {
        TvIcon(icon, color, 16.dp)
        Spacer(Modifier.width(8.dp))
        Text(text, fontSize = Type.Body, fontWeight = FontWeight.Medium, color = Palette.Text, maxLines = 1)
    }
}

/** [mark] is on the pictures that go away. */
@Composable
private fun Half(items: List<MediaItem>, at: Int, lit: Boolean, modifier: Modifier, mark: Icon?) {
    if (items.isEmpty()) {
        Box(modifier) { Text(stringResource(R.string.clean_half_empty), Modifier.offset(10.dp, 16.dp), fontSize = Type.Body, color = Palette.Muted) }
        return
    }
    CursorGrid(
        items.size, { items[it].path }, { at }, { lit }, modifier, HALF_COLUMNS, padding = PaddingValues(start = 10.dp, end = 10.dp, top = 8.dp, bottom = 48.dp), pictures = items,
    ) { i, focused, tile -> SortedTile(items[i], focused, tile, stays = mark == null, mark) }
}

/** What stays is bright and has a heart; what goes is dimmed and says how. */
@Composable
private fun SortedTile(item: MediaItem, focused: Boolean, modifier: Modifier, stays: Boolean, mark: Icon?) {
    PictureTile(item, focused, modifier, liked = stays) {
        if (mark != null) {
            Box(Modifier.fillMaxSize().background(Color(if (focused) 0x660B0C10 else 0xA60B0C10)))
            Mark(mark, Modifier.align(Alignment.TopEnd))
        }
    }
}

/** A sign in the corner of a tile. */
@Composable
internal fun Mark(icon: Icon, modifier: Modifier) =
    Box(modifier.padding(5.dp).background(Color(0xD90B0C10), CircleShape).padding(4.dp)) { TvIcon(icon, Palette.Text, 12.dp) }

/** "345 files". */
@Composable
internal fun filesText(count: Int): String = pluralStringResource(R.plurals.files_count, count, grouped(count))
