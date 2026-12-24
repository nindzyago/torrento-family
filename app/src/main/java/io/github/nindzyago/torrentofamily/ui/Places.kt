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

/** The trip or the library a file belongs to, a name to be seen in one line: "Kenya" and not "Day 1". */
internal fun tripName(file: String): String {
    val parts = homeOf(file).split('/')
    return folderName(parts.getOrNull(3) ?: parts.last())
}

/** [Screen.Grid] of the folder of [item], standing on it. For a file outside of all folders only what lies beside it. */
internal fun folderOf(item: MediaItem): Screen.Grid {
    val home = homeOf(item.path)
    return Screen.Grid(if (home.lastIndexOf('/') <= 0) LOOSE + home else home, folderName(home), start = item)
}

/** "/Media/Trips/Kenya" -> "Trips / Kenya". */
internal fun placeText(folder: String): String = crumbs(folder).joinToString(" / ").ifEmpty { folderName(folder) }
