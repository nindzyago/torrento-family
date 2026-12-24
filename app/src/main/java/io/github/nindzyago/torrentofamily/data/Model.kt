package io.github.nindzyago.torrentofamily.data

import java.time.Month
import java.time.format.TextStyle
import java.util.Locale

enum class Kind { Photo, Video }

/** What to show of a folder, in the order of the switch. */
enum class Show {
    Photos, Videos, All;

    fun has(item: MediaItem): Boolean = this == All || item.isVideo == (this == Videos)
}

/** A photo or a video on the NAS. */
data class MediaItem(
    val path: String,
    val name: String,
    val kind: Kind,
    val size: Long,
    /** unix time in seconds */
    val mtime: Long,
    /** light copy made by the camera (LRF) */
    val proxy: String? = null,
    /** small picture next to the file (THM) */
    val poster: String? = null,
    /** all files of a DVD title, in order; empty for ordinary files */
    val parts: List<String> = emptyList(),
    /** other files of the same album that are the same picture and are not shown; known only in an album */
    val copies: List<String> = emptyList(),
) {
    val isVideo get() = kind == Kind.Video
}

/** A folder or a Final Cut library. */
data class Node(
    val path: String,
    val title: String,
    /** "апрель 2026", as the core writes it; [dates] is for the screen */
    val subtitle: String? = null,
    val year: Int? = null,
    /** -1 while not counted yet */
    val photos: Int = -1,
    val videos: Int = -1,
    val isLibrary: Boolean = false,
    val hasFolders: Boolean = false,
    /** up to 7 pictures that show what is inside; the first is the cover */
    val frames: List<MediaItem> = emptyList(),
    /** with these there are up to 7 photos and up to 7 videos, for looking at one kind alone */
    val more: List<MediaItem> = emptyList(),
    /** 0 when it is not known; films only */
    val month: Int = 0,
) {
    /** [subtitle] in the language of the app; null when the title says it already. */
    fun dates(locale: Locale = Locale.getDefault()): String? {
        val text = subtitle?.takeIf { !title.contains(it, ignoreCase = true) } ?: return null
        val month = MONTHS.indexOf(text.substringBefore(' ')) + 1
        if (month == 0 || locale.language == "ru") return text
        val name = Month.of(month).getDisplayName(TextStyle.FULL, locale) + " " + text.substringAfter(' ')
        return name.takeIf { !title.contains(it, ignoreCase = true) }
    }

    val total get() = if (photos < 0 || videos < 0) -1 else photos + videos

    /** Whether there may be anything to [show] in it: what is not counted yet may have it. */
    fun has(show: Show): Boolean = total < 0 || show == Show.All || (if (show == Show.Photos) photos else videos) > 0

    /** The folder as if it had nothing else in it. */
    fun only(show: Show): Node {
        if (show == Show.All) return this
        val known = total >= 0
        return copy(
            photos = if (known && show == Show.Videos) 0 else photos,
            videos = if (known && show == Show.Photos) 0 else videos,
            frames = (frames + more).filter(show::has).take(FRAMES),
            more = emptyList(),
        )
    }

    companion object {
        const val FRAMES = 7

        /** The months as the core writes them. */
        private val MONTHS = listOf(
            "январь", "февраль", "март", "апрель", "май", "июнь", "июль", "август", "сентябрь", "октябрь", "ноябрь", "декабрь",
        )
    }
}

data class FolderPage(
    val node: Node,
    val folders: List<Node>,
    val items: List<MediaItem>,
    /** files of this folder that the user has put out of sight */
    val hidden: List<MediaItem> = emptyList(),
) {
    fun only(show: Show): FolderPage =
        if (show == Show.All) this else FolderPage(node.only(show), folders.only(show), items.filter(show::has), hidden)
}

/** Without the folders that have nothing to [show]. */
fun List<Node>.only(show: Show): List<Node> = if (show == Show.All) this else filter { it.has(show) }.map { it.only(show) }

sealed interface Connection {
    data object Unknown : Connection
    data object Connecting : Connection
    /** no answer for a few seconds: most likely the disk of the NAS is spinning up */
    data object Waking : Connection
    data object Online : Connection
    data class Offline(val code: String) : Connection
}

data class LibraryState(
    val films: List<Node> = emptyList(),
    val sections: List<Node> = emptyList(),
    val connection: Connection = Connection.Unknown,
    /** albums counted so far and in all; null when nothing is being counted */
    val scan: Pair<Int, Int>? = null,
    /** false until something was found at least once: show the first-start screen, not an empty list */
    val known: Boolean = false,
    val signedIn: Boolean = false,
    /** another number means that something was hidden, brought back or deleted: what is open has to be read again */
    val edition: Int = 0,
    val sources: List<Source> = emptyList(),
) {
    /** The source a file or a folder belongs to; null for the whole archive. */
    fun source(path: String): Source? {
        val own = if (path.isEmpty()) null else sources.firstOrNull { path == "/" + it.name || path.startsWith("/" + it.name + "/") }
        return own ?: sources.singleOrNull()
    }

    /** The connection to where [path] is, which may be away while others are there. */
    fun connection(path: String): Connection = source(path)?.connection ?: connection
}

/** A place the pictures come from. [name] is the first part of all its paths. */
data class Source(
    val name: String,
    /** as in [Nas.kind] */
    val kind: String,
    val host: String,
    val user: String,
    val connection: Connection,
    val scan: Pair<Int, Int>?,
)
