package io.github.nindzyago.torrentofamily.ui

import io.github.nindzyago.torrentofamily.data.MediaItem

/** Folders made by cameras and programs: their names say nothing about what is in them. */
private val NAMELESS = Regex(
    "raw|dcim|private|avchd|bdmv|stream|clip|m4root|mp_root|video_ts|original media|\\d{3}[a-z0-9_]{5}|photos?|videos?|фото|видео|jpe?g|mp4",
    RegexOption.IGNORE_CASE,
)

/**
 * The folder a file belongs to in the eyes of the family: "/Media/Trips/Kenya/DCIM/100MEDIA/a.jpg" -> "/Media/Trips/Kenya".
 * What lies in a Final Cut library belongs to the library.
 */
internal fun homeOf(file: String): String {
    val parts = file.split('/').dropLast(1)
    val library = parts.indexOfFirst { it.endsWith(".fcpbundle", ignoreCase = true) }
    if (library > 0) return parts.take(library + 1).joinToString("/")
    // "", the share and at least one folder in it
    var n = parts.size
    while (n > 3 && NAMELESS.matches(parts[n - 1])) n--
    return parts.take(n).joinToString("/")
}

/** The name of a folder as people see it. */
internal fun folderName(path: String): String = path.trimEnd('/').substringAfterLast('/').removeSuffix(".fcpbundle")

/**
 * The folder of the trip or the library a file belongs to: "/Media/Trips/Kenya" also for what lies in "Day 1" of it. A folder
 * like "Photos" has no name of its own, so the next one in it counts: "/Media/Children/Photos/2005".
 */
internal fun tripOf(file: String): String {
    val parts = homeOf(file).split('/')
    var n = 4
    while (n < parts.size && NAMELESS.matches(parts[n - 1])) n++
    return parts.take(n).joinToString("/")
}

/** Its name, to be seen in one line: "Kenya" and not "Day 1". */
internal fun tripName(file: String): String = folderName(tripOf(file))

/** Pictures of one trip next to each other: trips and the pictures in them stay in the order in which they come first. */
internal fun byTrip(items: List<MediaItem>): List<MediaItem> = items.groupBy { tripOf(it.path) }.values.flatten()

/** Pictures of one folder, as they stand in a grid that is parted by folders. */
internal class FolderPart(val folder: String, val size: Int)

/** The parts of a list that [byTrip] has put in order. */
internal fun partsOf(items: List<MediaItem>): List<FolderPart> = items.groupingBy { tripOf(it.path) }.eachCount().map { FolderPart(it.key, it.value) }

/** What to call each of [parts]: its name, and the whole way to it when two have the same one. */
internal fun partNames(parts: List<FolderPart>): List<String> {
    val names = parts.map { folderName(it.folder) }
    return parts.mapIndexed { i, p -> if (names.count { it == names[i] } > 1) placeText(p.folder) else names[i] }
}

/** [Screen.Grid] of the folder of [item], standing on it. For a file outside of all folders only what lies beside it. */
internal fun folderOf(item: MediaItem): Screen.Grid {
    val home = homeOf(item.path)
    return Screen.Grid(if (home.lastIndexOf('/') <= 0) LOOSE + home else home, folderName(home), start = item)
}

/** "/Media/Trips/Kenya" -> "Trips / Kenya". */
internal fun placeText(folder: String): String = crumbs(folder).joinToString(" / ").ifEmpty { folderName(folder) }
