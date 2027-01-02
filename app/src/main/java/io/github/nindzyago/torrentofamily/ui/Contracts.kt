package io.github.nindzyago.torrentofamily.ui

import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.staticCompositionLocalOf
import io.github.nindzyago.torrentofamily.data.Favorites
import io.github.nindzyago.torrentofamily.data.Hidden
import io.github.nindzyago.torrentofamily.data.History
import io.github.nindzyago.torrentofamily.data.Ideas
import io.github.nindzyago.torrentofamily.data.Library
import io.github.nindzyago.torrentofamily.data.MediaItem
import io.github.nindzyago.torrentofamily.data.Progress
import io.github.nindzyago.torrentofamily.data.Settings
import io.github.nindzyago.torrentofamily.data.Show
import io.github.nindzyago.torrentofamily.data.Split
import io.github.nindzyago.torrentofamily.data.Updates
import io.github.nindzyago.torrentofamily.media.Images
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** Everything the screens need; made once in [io.github.nindzyago.torrentofamily.FamilyApp]. */
class Services(
    val library: Library,
    val images: Images,
    val favorites: Favorites,
    val hidden: Hidden,
    val history: History,
    val settings: Settings,
    val progress: Progress,
    val updates: Updates,
    val ideas: Ideas,
    /** for what must be finished when its screen is closed */
    val scope: CoroutineScope,
) {
    /** Puts a heart on or takes it off; true when it is on now. What the family likes is never hidden. */
    fun like(item: MediaItem): Boolean {
        val on = favorites.toggle(item)
        if (on && item.path in hidden.paths.value) scope.launch { library.unhide(listOf(item)) }
        return on
    }
}

val LocalServices = staticCompositionLocalOf<Services> { error("no services") }

/** How the user wants photos and videos kept apart. */
internal val LocalSplit = compositionLocalOf { Split.Tiles }

/** What the whole app shows; everything unless the user chose one switch for the whole app and moved it. */
internal val LocalShow = compositionLocalOf { Show.All }

/** What a viewer walks through. */
sealed interface ViewSource {
    /** Everything below a folder, in the order of the grid. */
    data class Album(val path: String) : ViewSource
    data object Favorites : ViewSource
    /** [place]: the folder they are from, as in Screen.Grid; null when they are not from one, like the hidden ones. */
    data class Items(val items: List<MediaItem>, val place: String? = null) : ViewSource
}

sealed interface Screen {
    /** The login of a NAS: of the source with this name, or of one more. */
    data class Setup(val source: String? = null) : Screen
    /** Chooses a folder of the box or of a stick as one more source. */
    data object PickFolder : Screen
    data object Cinema : Screen
    /** The catalogue at a folder; an empty path is the whole archive. */
    data class Folders(val path: String) : Screen
    /** The folders inside a folder, each of them as a film of the main screen. */
    data class Inside(val path: String) : Screen
    /** [show]: what is chosen in its switch at the start, see Split.Tiles; [start]: the picture to stand on. */
    data class Grid(val path: String, val title: String, val show: Show = Show.All, val start: MediaItem? = null) : Screen
    data object FavoritesGrid : Screen
    data object History : Screen
    /** Sorts the pictures of a folder ([path] as in [Grid]) into those that stay and those that go. */
    data class Cleanup(val path: String, val title: String, val show: Show) : Screen
    /** What is hidden in a folder ([path] as in [Grid]), or everywhere when it is empty; [delete]: ask about deleting it at once. */
    data class HiddenGrid(val path: String, val title: String, val delete: Boolean = false) : Screen
    data object Settings : Screen
    /** A new version of the app. */
    data object Update : Screen
    data object Voice : Screen
    /** Says an idea for the app to its author. */
    data object Idea : Screen
    data object Frame : Screen
    /** Opens on the item with the path [start] (null: the first one); [play] starts the show at once. */
    data class Viewer(
        val source: ViewSource,
        val title: String,
        val start: String?,
        val play: Boolean = false,
        val shuffle: Boolean = false,
        /** only these of the source */
        val show: Show = Show.All,
    ) : Screen
}

interface Nav {
    fun open(screen: Screen)
    /** To one of the screens beside each other, with the highlight on its name. */
    fun tab(tab: Tab)
    /** To the previous screen, which gets its focus back. */
    fun back()
}
