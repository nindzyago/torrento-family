package io.github.nindzyago.torrentofamily.ui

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

/** "/Media/Trips/Kenya" -> "Trips / Kenya". */
internal fun placeText(folder: String): String = crumbs(folder).joinToString(" / ").ifEmpty { folderName(folder) }
