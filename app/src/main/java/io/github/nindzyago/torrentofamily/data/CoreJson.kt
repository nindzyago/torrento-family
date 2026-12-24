package io.github.nindzyago.torrentofamily.data

import io.github.nindzyago.torrentofamily.core.NasException
import org.json.JSONArray
import org.json.JSONObject

/**
 * Reads JSON front to back without building a tree of objects: an album may hold 20 000 pictures, and org.json would
 * need tens of megabytes for it on a box that has little to spare.
 */
internal class JsonPull(private val text: String) {
    private var at = 0

    private fun bad(): Nothing = throw NasException("bad", "unexpected answer of the core at $at of ${text.length}")

    /** The next character that means something; it is not consumed. */
    private fun next(): Char {
        while (at < text.length && text[at] <= ' ') at++
        if (at >= text.length) bad()
        return text[at]
    }

    /** Steps into an object `{` or an array `[`. */
    fun open(bracket: Char) {
        if (next() != bracket) bad()
        at++
    }

    /** The next key of the object, null after the last one. */
    fun key(): String? {
        if (next() == ',') at++
        if (next() == '}') {
            at++
            return null
        }
        val key = string()
        if (next() != ':') bad()
        at++
        return key
    }

    /** True while the array has another element. */
    fun more(): Boolean {
        if (next() == ',') at++
        if (next() != ']') return true
        at++
        return false
    }

    fun string(): String {
        if (next() != '"') bad()
        val start = ++at
        while (at < text.length) {
            when (text[at]) {
                '"' -> return text.substring(start, at++)
                '\\' -> return escaped(start)
                else -> at++
            }
        }
        bad()
    }

    private fun escaped(start: Int): String {
        val out = StringBuilder(text.length.coerceAtMost(at - start + 64)).append(text, start, at)
        while (at < text.length) {
            val c = text[at++]
            if (c == '"') return out.toString()
            if (c != '\\') {
                out.append(c)
                continue
            }
            if (at >= text.length) bad()
            when (val e = text[at++]) {
                'n' -> out.append('\n')
                't' -> out.append('\t')
                'r' -> out.append('\r')
                'b' -> out.append('\b')
                'f' -> out.append('\u000C')
                'u' -> {
                    val code = if (at + 4 <= text.length) text.substring(at, at + 4).toIntOrNull(16) else null
                    out.append((code ?: bad()).toChar())
                    at += 4
                }
                else -> out.append(e)
            }
        }
        bad()
    }

    /** A string or null. */
    fun text(): String? {
        if (next() == '"') return string()
        skip()
        return null
    }

    /** A whole number; [none] for null. */
    fun long(none: Long = 0): Long {
        next()
        val start = at
        while (at < text.length && text[at] !in ",]} \n\r\t") at++
        val token = text.substring(start, at)
        return when {
            token == "null" -> none
            else -> token.toLongOrNull() ?: token.toDoubleOrNull()?.toLong() ?: bad()
        }
    }

    fun int(none: Int = 0): Int = long(none.toLong()).coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong()).toInt()

    fun bool(): Boolean {
        val yes = next() == 't'
        skip()
        return yes
    }

    /** Steps over a value of any kind, so that a newer core may add keys. */
    fun skip() {
        when (next()) {
            '{' -> {
                open('{')
                while (key() != null) skip()
            }
            '[' -> {
                open('[')
                while (more()) skip()
            }
            '"' -> string()
            else -> {
                val start = at
                while (at < text.length && text[at] !in ",]} \n\r\t") at++
                if (at == start) bad()
            }
        }
    }
}

/** What `library()` of the core says. [scanned] is unix time of the last complete walk, 0 before the first one. */
internal class LibraryPage(val films: List<Node>, val sections: List<Node>, val scanned: Long)

/** [hidden]: what the user has put out of sight, not among the [items]. */
internal data class AlbumPage(val node: Node?, val items: List<MediaItem>, val hidden: List<MediaItem> = emptyList())

/** The answers of the core (design: "JSON between Rust and Kotlin") as objects, and items back as JSON. */
internal object CoreJson {
    fun library(text: String): LibraryPage {
        var films = emptyList<Node>()
        var sections = emptyList<Node>()
        var scanned = 0L
        val p = JsonPull(text)
        p.open('{')
        while (true) when (p.key() ?: break) {
            "films" -> films = nodes(p)
            "sections" -> sections = nodes(p)
            "scanned" -> scanned = p.long()
            else -> p.skip()
        }
        return LibraryPage(films, sections, scanned)
    }

    fun folder(text: String): FolderPage {
        var node: Node? = null
        var kids = emptyList<Node>()
        var items = emptyList<MediaItem>()
        var hidden = emptyList<MediaItem>()
        val p = JsonPull(text)
        p.open('{')
        while (true) when (p.key() ?: break) {
            "node" -> node = node(p)
            "kids" -> kids = nodes(p)
            "items" -> items = items(p)
            "hidden" -> hidden = items(p)
            else -> p.skip()
        }
        return FolderPage(node ?: throw NasException("bad", "a folder without a node"), kids, items, hidden)
    }

    fun album(text: String): AlbumPage {
        var node: Node? = null
        var items = emptyList<MediaItem>()
        var hidden = emptyList<MediaItem>()
        val p = JsonPull(text)
        p.open('{')
        while (true) when (p.key() ?: break) {
            "node" -> node = node(p)
            "items" -> items = items(p)
            "hidden" -> hidden = items(p)
            else -> p.skip()
        }
        return AlbumPage(node, items, hidden)
    }

    fun hits(text: String): List<Node> {
        var hits = emptyList<Node>()
        val p = JsonPull(text)
        p.open('{')
        while (true) when (p.key() ?: break) {
            "hits" -> hits = nodes(p)
            else -> p.skip()
        }
        return hits
    }

    fun nodes(p: JsonPull): List<Node> {
        val out = ArrayList<Node>()
        p.open('[')
        while (p.more()) out += node(p)
        return out
    }

    fun items(p: JsonPull): List<MediaItem> {
        val out = ArrayList<MediaItem>()
        p.open('[')
        while (p.more()) out += item(p)
        out.trimToSize()
        return out
    }

    private fun strings(p: JsonPull): List<String> {
        val out = ArrayList<String>()
        p.open('[')
        while (p.more()) out += p.string()
        return out
    }

    private fun node(p: JsonPull): Node {
        var path = ""
        var title = ""
        var subtitle: String? = null
        var year = 0
        var month = 0
        var photos = -1
        var videos = -1
        var library = false
        var folders = false
        var frames = emptyList<MediaItem>()
        var more = emptyList<MediaItem>()
        p.open('{')
        while (true) when (p.key() ?: break) {
            "p" -> path = p.string()
            "n" -> title = p.string()
            "d" -> subtitle = p.text()
            "y" -> year = p.int()
            "mo" -> month = p.int()
            "ph" -> photos = p.int(-1)
            "vi" -> videos = p.int(-1)
            "lib" -> library = p.bool()
            "kids" -> folders = p.bool()
            "f" -> frames = items(p)
            "o" -> more = items(p)
            else -> p.skip()
        }
        return Node(path, title.ifEmpty { path.substringAfterLast('/') }, subtitle?.ifEmpty { null }, year.takeIf { it > 0 }, photos, videos, library, folders, frames, more, month)
    }

    fun item(p: JsonPull): MediaItem {
        var path = ""
        var name = ""
        var kind = Kind.Photo
        var size = 0L
        var mtime = 0L
        var proxy: String? = null
        var poster: String? = null
        var parts = emptyList<String>()
        var copies = emptyList<String>()
        p.open('{')
        while (true) when (p.key() ?: break) {
            "p" -> path = p.string()
            "n" -> name = p.string()
            "k" -> kind = if (p.string() == "v") Kind.Video else Kind.Photo
            "s" -> size = p.long()
            "m" -> mtime = p.long()
            "x" -> proxy = p.text()
            "t" -> poster = p.text()
            "v" -> parts = strings(p)
            "c" -> copies = strings(p)
            else -> p.skip()
        }
        if (path.isEmpty()) throw NasException("bad", "an item without a path")
        return MediaItem(path, name.ifEmpty { path.substringAfterLast('/') }, kind, size, mtime, proxy, poster, parts, copies)
    }

    fun write(item: MediaItem): JSONObject = JSONObject()
        .put("p", item.path)
        .put("n", item.name)
        .put("k", if (item.isVideo) "v" else "p")
        .put("s", item.size)
        .put("m", item.mtime)
        // put() with null leaves the key out
        .put("x", item.proxy)
        .put("t", item.poster)
        .apply { if (item.parts.isNotEmpty()) put("v", JSONArray(item.parts)) }

    fun write(node: Node): JSONObject = JSONObject()
        .put("p", node.path)
        .put("n", node.title)
        .put("d", node.subtitle)
        .put("y", node.year)
        .put("ph", node.photos)
        .put("vi", node.videos)
        .put("lib", node.isLibrary)
        .put("kids", node.hasFolders)
        .put("f", JSONArray(node.frames.map(::write)))
        .put("o", JSONArray(node.more.map(::write)))
}
