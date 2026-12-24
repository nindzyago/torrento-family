package io.github.nindzyago.torrentofamily.ui

import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.staticCompositionLocalOf
import io.github.nindzyago.torrentofamily.data.Favorites
import io.github.nindzyago.torrentofamily.data.Library
import io.github.nindzyago.torrentofamily.data.MediaItem
import io.github.nindzyago.torrentofamily.data.Progress
import io.github.nindzyago.torrentofamily.data.Settings
import io.github.nindzyago.torrentofamily.data.Show
import io.github.nindzyago.torrentofamily.data.Split
import io.github.nindzyago.torrentofamily.media.Images

/** Everything the screens need; made once in [io.github.nindzyago.torrentofamily.FamilyApp]. */
class Services(
    val library: Library,
    val images: Images,
    val favorites: Favorites,
    val settings: Settings,
    val progress: Progress,
)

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
    data class Items(val items: List<MediaItem>) : ViewSource
}

sealed interface Screen {
    data object Setup : Screen
    data object Cinema : Screen
    /** The catalogue at a folder; an empty path is the whole archive. */
    data class Folders(val path: String) : Screen
    /** The folders inside a folder, each of them as a film of the main screen. */
    data class Inside(val path: String) : Screen
    /** [show]: what is chosen in its switch at the start, see Split.Tiles. */
    data class Grid(val path: String, val title: String, val show: Show = Show.All) : Screen
    data object FavoritesGrid : Screen
    data object Settings : Screen
    data object Voice : Screen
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
    /** To the previous screen, which gets its focus back. */
    fun back()
}
