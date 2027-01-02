package io.github.nindzyago.torrentofamily.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.darkColorScheme
import io.github.nindzyago.torrentofamily.data.MediaItem
import io.github.nindzyago.torrentofamily.data.Show
import io.github.nindzyago.torrentofamily.data.Split
import io.github.nindzyago.torrentofamily.ui.frame.FrameScreen
import io.github.nindzyago.torrentofamily.ui.viewer.ViewerScreen
import io.github.nindzyago.torrentofamily.ui.voice.IdeaScreen
import io.github.nindzyago.torrentofamily.ui.voice.VoiceScreen
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/** A screen that puts its highlight on the item at which the viewer was left. */
internal interface ReturnTo {
    fun returned(item: MediaItem)
}

/**
 * The open screens, the last one on top. It belongs to the application, not to the activity: a TV that slept or an app
 * that was put aside comes back to the same picture. Main thread only.
 */
internal class BackStack(root: Screen) : Nav {
    /** An open screen with what it has to remember while others are above it. */
    class Place(val id: Int, val screen: Screen, val query: String? = null) {
        val state: Any? = when (screen) {
            Screen.Cinema -> CinemaState()
            Screen.Settings -> SettingsState()
            is Screen.Folders -> FoldersState()
            is Screen.Inside -> InsideState()
            is Screen.Grid -> GridState(screen.show, screen.start)
            Screen.FavoritesGrid -> GridState(parted = true)
            Screen.History -> HistoryState()
            is Screen.Cleanup -> CleanupState()
            is Screen.HiddenGrid -> HiddenState(screen.delete)
            else -> null
        }
    }

    private var count = 0
    private var places by mutableStateOf(listOf(place(root)))
    val top: Place get() = places.last()

    /** Back on the first screen. */
    var leave: () -> Unit = {}

    private fun place(screen: Screen, query: String? = null) = Place(count++, screen, query)

    /** Without a finished search on top, see [open]. */
    private fun rest() = if (places.size > 1 && top.screen == Screen.Voice) places.dropLast(1) else places

    /** Back from what was found by voice leads to where the search began, not to a microphone that listens again. */
    override fun open(screen: Screen) {
        push(place(screen))
    }

    private fun push(place: Place) {
        places = rest() + place
        // a full picture is 8 MB; a screen deep below loads it again when it is back on top
        places.drop(1).dropLast(2).forEach { (it.state as? CinemaState)?.scene = Scene(null) }
    }

    /** The microphone button of the system: [query] is what it has heard, null when it only asks us to listen. */
    fun search(query: String?) {
        push(place(Screen.Voice, query))
    }

    /** The main screen stays below the others, and Back leads to it: to its pictures, not to its header. */
    override fun tab(tab: Tab) {
        val home = places.first()
        (home.state as? CinemaState)?.let { it.spot = it.spot.copy(header = if (tab == Tab.Home) tab.ordinal else -1) }
        places = if (home.screen == tab.screen) listOf(home) else listOf(home, place(tab.screen).also { (it.state as? WithHeader)?.header = tab.ordinal })
    }

    override fun back() {
        if (places.size > 1) places = places.dropLast(1) else leave()
    }

    fun below(place: Place): Place? = places.getOrNull(places.indexOf(place) - 1)

    fun reset(screen: Screen) {
        if (places.size > 1 || top.screen != screen) places = listOf(place(screen))
    }
}

/** Screens that work without a source. */
private val Screen.signsIn get() = this is Screen.Setup || this == Screen.PickFolder

@Composable
internal fun App(services: Services, stack: BackStack, leave: () -> Unit) {
    DisposableEffect(stack, leave) {
        stack.leave = leave
        onDispose { stack.leave = {} }
    }
    val signedIn by remember(services) { services.library.state.map { it.signedIn }.distinctUntilChanged() }
        .collectAsState(services.library.state.value.signedIn)
    LaunchedEffect(signedIn) {
        if (!signedIn) stack.reset(Screen.Setup()) else if (stack.top.screen.signsIn) stack.reset(Screen.Cinema)
    }
    val hearts = remember(services) { Hearts(services) }
    val liked by services.favorites.paths.collectAsState()
    val split = services.settings.choices.collectAsState().value.split
    val chosen by services.settings.show.collectAsState()
    CompositionLocalProvider(
        LocalServices provides services, LocalHearts provides hearts, LocalLiked provides liked,
        LocalSplit provides split, LocalShow provides if (split == Split.Switch) chosen else Show.All,
    ) {
        MaterialTheme(colorScheme = darkColorScheme(primary = Palette.Accent, background = Palette.Bg, surface = Palette.Surface), typography = AppTypography) {
            // screens handle Back as a key; this is for boxes and remotes that send it in another way
            BackHandler { stack.back() }
            Box(Modifier.fillMaxSize().background(Palette.Bg)) {
                val place = stack.top
                if (signedIn || place.screen.signsIn) key(place.id) { OpenScreen(place, stack) }
                HeartNote(hearts)
            }
        }
    }
}

@Composable
private fun OpenScreen(place: BackStack.Place, stack: BackStack) {
    when (val screen = place.screen) {
        is Screen.Setup -> SetupScreen(screen.source, onDone = { stack.reset(Screen.Cinema) }, onFolder = { stack.open(Screen.PickFolder) }, onCancel = stack::back)
        Screen.PickFolder -> PickFolderScreen(onDone = { stack.reset(Screen.Cinema) }, onCancel = stack::back)
        Screen.Cinema -> CinemaScreen(place.state as CinemaState, stack)
        is Screen.Folders -> FoldersScreen(screen.path, place.state as FoldersState, stack)
        is Screen.Inside -> InsideScreen(screen.path, place.state as InsideState, stack)
        is Screen.Grid -> GridScreen(screen, place.state as GridState, stack)
        Screen.FavoritesGrid -> FavoritesScreen(place.state as GridState, stack)
        Screen.History -> HistoryScreen(place.state as HistoryState, stack)
        is Screen.Cleanup -> CleanupScreen(screen, place.state as CleanupState, stack)
        is Screen.HiddenGrid -> HiddenScreen(screen, place.state as HiddenState, stack)
        Screen.Settings -> SettingsScreen(place.state as SettingsState, stack)
        Screen.Update -> UpdateScreen(stack)
        Screen.Voice -> VoiceScreen(stack, place.query)
        Screen.Idea -> IdeaScreen(stack)
        Screen.Frame -> FrameScreen(onExit = stack::back)
        is Screen.Viewer -> {
            val below = remember { stack.below(place) }
            ViewerScreen(screen, stack, onLeft = { (below?.state as? ReturnTo)?.returned(it) })
        }
    }
}
