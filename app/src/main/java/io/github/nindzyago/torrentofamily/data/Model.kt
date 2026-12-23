package io.github.nindzyago.torrentofamily.data

enum class Kind { Photo, Video }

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
) {
    val isVideo get() = kind == Kind.Video
}

/** A folder or a Final Cut library. */
data class Node(
    val path: String,
    val title: String,
    /** "апрель 2026" */
    val subtitle: String? = null,
    val year: Int? = null,
    /** -1 while not counted yet */
    val photos: Int = -1,
    val videos: Int = -1,
    val isLibrary: Boolean = false,
    val hasFolders: Boolean = false,
    /** up to 7 pictures that show what is inside; the first is the cover */
    val frames: List<MediaItem> = emptyList(),
) {
    val total get() = if (photos < 0 || videos < 0) -1 else photos + videos
}

data class FolderPage(val node: Node, val folders: List<Node>, val items: List<MediaItem>)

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
)
