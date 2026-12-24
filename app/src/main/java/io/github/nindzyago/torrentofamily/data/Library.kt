package io.github.nindzyago.torrentofamily.data

import android.content.Context
import io.github.nindzyago.torrentofamily.core.FamilyCore
import io.github.nindzyago.torrentofamily.core.NasException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/**
 * The archive as the screens see it: all sources together, each an [Archive] of its own. The first part of a path says
 * which one it belongs to. Lives as long as the app: a screen that goes away does not stop the walk over the NAS.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class Library(private val context: Context, private val settings: Settings, private val hidden: Hidden, private val scope: CoroutineScope) {
    private val accounts = Accounts(context)
    private val cores = File(context.noBackupFilesDir, "nas")
    private val small = File(context.noBackupFilesDir, "small")

    private val archives = MutableStateFlow(accounts.names().map { saved(it) })

    val state: StateFlow<LibraryState> = archives
        .flatMapLatest { all -> if (all.isEmpty()) flow { emit(LibraryState()) } else combine(all.map { it.state }) { together(all, it.asList()) } }
        .stateIn(scope, SharingStarted.Eagerly, together(archives.value, archives.value.map { it.state.value }))

    /** Changes of the list of sources, one after another. */
    private val changing = Mutex()

    /** How many cores are open on each folder of [cores]: two when a login that is in use is checked once more. */
    private val inUse = HashMap<File, Int>()

    private var watching = false

    private fun saved(nas: Nas, made: Core? = null) =
        Archive(nas, scope, { forCore(nas) }, { at, refused -> findNas(context, at, refused) }, accounts::moved, made) { accounts.load(nas.name)?.let(::openCore) }

    /** The source a file or a folder belongs to. */
    private fun archiveOf(path: String): Archive? {
        val all = archives.value
        // links of a NAS that is shown as it is may lead to its other shares
        return all.firstOrNull { path == it.root || path.startsWith(it.root + "/") } ?: all.firstOrNull { it.nas.open }
    }

    private fun archive(path: String): Archive = archiveOf(path) ?: throw NasException("offline", "no such source")

    /**
     * Shows what was known last time and looks for news in all sources. Call it on every start of the screen: a box is
     * never switched off, and the app may stay in memory for weeks. Costs nothing when there is nothing to do.
     */
    @Synchronized
    fun start() {
        if (!watching) {
            watching = true
            scope.launch { followSettings() }
        }
        archives.value.forEach { it.start() }
    }

    /** Tries to connect again the source of [path], or all of them. */
    fun retry(path: String = "") {
        if (path.isNotEmpty()) {
            archiveOf(path)?.retry()
            return
        }
        // a refused password only when there is nothing else to try: every refusal brings the NAS closer to blocking the box
        val all = archives.value
        all.filterNot { (it.state.value.connection as? Connection.Offline)?.code == "auth" }.ifEmpty { all }.forEach { it.retry() }
    }

    /** Signs in to the server of [nas] to look at its folders; nothing is saved. Close it afterwards. */
    fun look(nas: Nas): NetFolders = NetFolders(Core.open(nas.look(), "", cores))

    /**
     * Checks a source and, when it is good, saves it and starts reading. [instead]: the name of the source it replaces, null
     * for one more. Throws [NasException], "twice" when it is there already and
     * "library" for a part of a library of Final Cut or Photos; nothing changes then.
     */
    suspend fun connect(wanted: Nas, instead: String? = null) {
        var made: Core? = null
        var named = wanted
        try {
            withContext(Dispatchers.IO) {
                val others = archives.value.map { it.nas }.filter { it.name != instead }
                if (others.any { it.overlaps(wanted) }) throw NasException("twice", "this source is there already")
                val old = archives.value.firstOrNull { it.nas.name == instead }?.nas
                if (wanted.insideLibrary && old?.share != wanted.share) throw NasException("library", "a part of a Final Cut library")
                // up to 0.6 servers had no names here: with one the lists of this source would be read again
                val same = old != null && old.server == null && old.host == wanted.host && old.share == wanted.share && old.user == wanted.user
                named = wanted.copy(server = if (same) null else wanted.server).named(others, old)
                val fresh = openCore(named).also { made = it }
                fresh.call { FamilyCore.check(it) }
                // a good password is not enough: is the folder there, and may this user read it?
                fresh.call { FamilyCore.folder(it, fresh.root, true) }
            }
        } catch (e: Throwable) {
            made?.let(::discard)
            throw e
        }
        // from here to the end even if the sign-in screen is closed now: a login is taken as a whole or not at all
        val nas = named
        withContext(NonCancellable) {
            changing.withLock {
                try {
                    withContext(Dispatchers.IO) { accounts.save(nas, instead) }
                } catch (e: Throwable) {
                    made?.let(::discard)
                    throw e
                }
                val new = saved(nas.copy(password = ""), made)
                val old = archives.value.firstOrNull { it.nas.name == instead }
                archives.value = if (old == null) archives.value + new else archives.value.map { if (it === old) new else it }
                old?.close()?.let { if (it.dir == made?.dir) close(it) else discard(it) }
                new.begin()
                // whoever goes on from here finds the source in the state
                state.first { s -> s.sources.any { it.name == nas.name } }
            }
        }
    }

    /** Forgets the source [name], its login and everything read from it. */
    fun disconnect(name: String) {
        scope.launch {
            changing.withLock {
                val old = archives.value.firstOrNull { it.nas.name == name } ?: return@withLock
                archives.value -= old
                withContext(Dispatchers.IO) {
                    accounts.remove(name)
                    // nobody can tell whose the small pictures are
                    clearCache()
                    val core = old.close()
                    if (core != null) discard(core)
                    if (archives.value.isEmpty()) synchronized(inUse) { if (inUse.isEmpty()) cores.deleteRecursively() }
                }
            }
        }
    }

    /**
     * What is known about a folder at once, then what the NAS says now. Throws only when there is nothing to show.
     * An empty [folder] is the whole archive: the only source, or a list of them.
     */
    fun folder(folder: String): Flow<FolderPage> {
        if (folder.isNotEmpty()) return flow { emitAll(archive(folder).folder(folder)) }
        return archives.map { all -> all.singleOrNull() to all.isEmpty() }.distinctUntilChanged().flatMapLatest { (only, none) ->
            when {
                none -> throw NasException("offline", "no sources")
                only != null -> only.folder(only.root)
                else -> state.map(::sourcesPage).distinctUntilChanged()
            }
        }
    }

    /** Everything below a folder; like [folder], the known list first. */
    fun album(path: String): Flow<List<MediaItem>> = pages(path).map { it.items }.distinctUntilChanged()

    /** As [album], with what is hidden in it. */
    internal fun pages(path: String): Flow<AlbumPage> = flow { emitAll(archive(path).pages(path)) }

    /** The best of every source first. */
    suspend fun search(query: String): List<Node> = withContext(Dispatchers.IO) {
        val found = archives.value.map { a ->
            a.opened()
            runCatching { CoreJson.hits(a.local { FamilyCore.search(it, query) }) }.getOrDefault(emptyList())
        }
        inTurn(found)
    }

    /** Makes [item] the picture of [film]; the main screen changes at once. */
    fun setCover(film: Node, item: MediaItem) = settings.update { it.copy(covers = it.covers + (film.path to item.path)) }

    // ---- hiding and deleting ----

    /** Puts [items] out of sight everywhere; returns when the lists are without them. The files stay as they are. */
    suspend fun hide(items: List<MediaItem>) {
        withContext(Dispatchers.Default) { hidden.add(items) }
        archives.value.forEach { it.tellCore() }
    }

    suspend fun unhide(items: List<MediaItem>) {
        withContext(Dispatchers.Default) { hidden.remove(items.mapTo(HashSet()) { it.path }) }
        archives.value.forEach { it.tellCore() }
    }

    /** Paths that are not on the NAS any more; for the other lists of the user. */
    var onDeleted: (Set<String>) -> Unit = {}

    private val _deleted = MutableStateFlow(emptySet<String>())
    /** Deleted since the app was started; a screen may still have such a picture in its hands. */
    val deleted: StateFlow<Set<String>> = _deleted

    private val _deletion = MutableStateFlow<Deletion?>(null)
    /** Goes on when its screen is closed; the result stays until [deletionSeen]. */
    val deletion: StateFlow<Deletion?> = _deletion
    @Volatile private var stopDeleting = false

    /** Deletes [items] from the NAS for good. Only what is hidden is ever deleted. */
    @Synchronized
    fun delete(items: List<MediaItem>) {
        if (_deletion.value?.running == true) return
        val doomed = stillHidden(items)
        if (doomed.isEmpty()) return
        stopDeleting = false
        _deletion.value = Deletion(doomed.size)
        scope.launch {
            try {
                for ((archive, own) in doomed.groupBy { archiveOf(it.path) }) {
                    var rest = own.size
                    for (portion in if (archive == null) emptyList() else Deletion.portions(own)) {
                        if (stopDeleting) break
                        rest -= portion.size
                        // this source is gone: the rest of it was not even asked about, the others may be there
                        val away = deletePortion(archive!!, portion) ?: continue
                        _deletion.update { it?.plus(List(rest) { away }) }
                        break
                    }
                    if (archive == null) _deletion.update { it?.plus(List(rest) { "offline" }) }
                    if (stopDeleting) break
                }
            } finally {
                withContext(NonCancellable) {
                    hidden.save()
                    archives.value.forEach { it.tellCore() }
                }
                _deletion.update { it?.copy(running = false, stopped = stopDeleting && it.done < it.total) }
            }
        }
    }

    fun stopDeletion() {
        stopDeleting = true
    }

    fun deletionSeen() = _deletion.update { if (it?.running == true) it else null }

    /** Those of [items] the user has hidden, and not other files that stand under the same names now. */
    private fun stillHidden(items: List<MediaItem>): List<MediaItem> {
        val paths = items.mapTo(HashSet()) { it.path }
        val known = hidden.items.value.filter { it.path in paths }.associateBy { it.path }
        return items.filter { i -> known[i.path].let { it != null && it.size == i.size && it.mtime == i.mtime } }
    }

    /** Null, or why there is no use in asking about more files of [archive]. */
    private suspend fun deletePortion(archive: Archive, all: List<MediaItem>): String? {
        // it may only be waking up
        archive.online()
        if (stopDeleting) return null
        // brought back a moment ago: not to be touched
        val wanted = stillHidden(all)
        _deletion.update { it?.copy(total = it.total - (all.size - wanted.size)) }
        val needed = neededElsewhere(archive, wanted)
        val items = if (needed == null) emptyList() else wanted.filter { it.fileName !in needed }
        _deletion.update { it?.plus(List(wanted.size - items.size) { if (needed == null) "early" else "kept" }) }
        if (items.isEmpty()) return null
        val files = JSONArray(items.map { JSONObject().put("p", it.path).put("s", it.size).put("m", it.mtime) }).toString()
        val answers = try {
            withContext(Dispatchers.IO) { JSONArray(archive.net { FamilyCore.remove(it, files) }) }.let { a -> List(a.length()) { a.getString(it) } }
        } catch (e: NasException) {
            _deletion.update { it?.plus(List(items.size) { e.code }) }
            return e.code
        }
        val gone = items.zip(answers).filter { it.second == Deletion.OK }.mapTo(HashSet()) { it.first.path }
        _deleted.update { it + gone }
        hidden.remove(gone, save = false)
        onDeleted(gone)
        val away = answers.firstOrNull { it in Deletion.AWAY }
        _deletion.update { d -> d?.plus(answers + List((items.size - answers.size).coerceAtLeast(0)) { away ?: "offline" }) }
        if (away != null) archive.failed(NasException(away, "during a deletion"))
        return away
    }

    /** As it is on the disk; [MediaItem.name] is made for people. */
    private val MediaItem.fileName get() = path.substringAfterLast('/')

    /**
     * Names of [items] that a Final Cut library of another source may lead to: [archive] knows only its own ones. Null when
     * some source was not read to the end yet and nobody knows what it needs.
     */
    private suspend fun neededElsewhere(archive: Archive, items: List<MediaItem>): Set<String>? = withContext(Dispatchers.IO) {
        val names = JSONArray(items.map { it.fileName }).toString()
        archives.value.filter { it !== archive }.flatMapTo(HashSet()) { other ->
            other.opened()
            try {
                JSONArray(other.local { FamilyCore.needed(it, names) }).let { a -> List(a.length()) { a.getString(it) } }
            } catch (e: NasException) {
                return@withContext null
            }
        }
    }

    // ---- small pictures on the box ----

    private var smallCore: Core? = null
    private val smallLock = Any()

    /** One place for the small pictures of all sources, opened when it is needed first. Blocks. */
    private fun pictures(): Core = synchronized(smallLock) {
        smallCore?.let { return it }
        val own = File(small, "pictures")
        if (!own.exists()) {
            small.mkdirs()
            // up to 0.5 there was one source, and it had them in its folder
            cores.listFiles().orEmpty().map { File(it, "pictures") }.firstOrNull { it.isDirectory }?.renameTo(own)
        }
        val config = JSONObject().put("kind", "pictures").put("share", "none").put("cache", small.path).put("cacheMb", settings.choices.value.cacheMb)
        Core.open(config.toString(), "/none", small).also { smallCore = it }
    }

    /** Blocks. Null when it is not there. */
    internal fun smallPicture(key: String): ByteArray? = runCatching { pictures().call { FamilyCore.cacheGet(it, key) } }.getOrNull()

    /** Blocks. A failure costs only another read from the NAS later. */
    internal fun keepSmallPicture(key: String, data: ByteArray) {
        runCatching { pictures().call { FamilyCore.cachePut(it, key, data) } }
    }

    /** Bytes that are still free on the box. */
    suspend fun freeSpace(): Long = withContext(Dispatchers.IO) { cores.parentFile?.usableSpace ?: 0L }

    /** Bytes of pictures kept on the box. */
    suspend fun cacheSize(): Long = withContext(Dispatchers.IO) { runCatching { pictures().call { FamilyCore.cacheSize(it) } }.getOrDefault(0L) }

    suspend fun clearCache() {
        withContext(Dispatchers.IO) { runCatching { pictures().call { FamilyCore.cacheClear(it) } } }
    }

    // ---- for pictures and videos ----

    /** Waits while the source of [path] is being called or its disk wakes up; false when it does not answer. */
    internal suspend fun online(path: String): Boolean = archiveOf(path)?.online() == true

    /** Without waiting. */
    internal fun isOnline(path: String): Boolean = archiveOf(path)?.state?.value?.connection == Connection.Online

    /** Waits until the source of [path] is there, however long it takes; false when there is no such source. */
    internal suspend fun awaitOnline(path: String): Boolean {
        val archive = archiveOf(path) ?: return false
        return archive.awaitOnline()
    }

    /** A call that may go to the source of [path]. Blocks; fails at once while there is no connection. */
    internal fun <T> net(path: String, block: (Long) -> T): T = archive(path).net(block)

    /** Opens a file for reading by pieces. Blocks. */
    internal fun openFile(path: String): NasFile = archive(path).openFile(path)

    /** Tells that a read of an open file failed: the connection may be gone. */
    internal fun failed(path: String, e: NasException) {
        archiveOf(path)?.failed(e)
    }

    // ---- cores ----

    /** What the core of [nas] has to know of the choices: of what is hidden only its own. */
    private fun forCore(nas: Nas): String {
        val mine = "/${nas.name}/"
        // links may lead to other shares, and those may be sources of their own by now
        val paths = hidden.paths.value.filterTo(LinkedHashSet()) { p -> nas.open || p.startsWith(mine) }
        return Settings.forCore(settings.choices.value, paths)
    }

    private suspend fun followSettings() {
        var cinema = settings.choices.value.cinema
        var room = settings.choices.value.cacheMb
        settings.choices.collect { choices ->
            archives.value.forEach { it.tellCore() }
            if (choices.cacheMb != room) {
                room = choices.cacheMb
                withContext(Dispatchers.IO) { runCatching { pictures().call { FamilyCore.cacheLimit(it, room) } } }
            }
            if (choices.cinema != cinema) {
                val changed = (choices.cinema.entries - cinema.entries).map { it.key }
                cinema = choices.cinema
                archives.value.filter { a -> changed.any { it.startsWith(a.root + "/") } }.forEach { it.walkAgain() }
            }
        }
    }

    private fun openCore(nas: Nas): Core {
        val dir = File(cores, id(nas))
        // before the core can take it for something old
        if (!small.exists()) pictures()
        synchronized(inUse) {
            inUse[dir] = (inUse[dir] ?: 0) + 1
            dir.mkdirs()
        }
        val core = try {
            Core.open(nas.config(dir.path), "/" + nas.name, dir)
        } catch (e: Throwable) {
            left(dir, delete = false)
            throw e
        }
        core.onClosed = { left(dir, delete = false) }
        try {
            val text = forCore(nas)
            core.call { FamilyCore.configure(it, text) }
            core.told = text
        } catch (e: Throwable) {
            core.close()
            throw e
        }
        return core
    }

    /** Closing may wait for a request on its way; nobody has to wait for that. */
    private fun close(core: Core) {
        scope.launch(Dispatchers.IO) {
            runCatching { core.call { FamilyCore.cancelRefresh(it) } }
            core.close()
        }
    }

    /** Closes [core] and deletes what it kept on the box, unless another core works there by then. */
    private fun discard(core: Core) {
        core.onClosed = { left(core.dir, delete = true) }
        close(core)
    }

    /** Under the lock to the end: a core opened during the deletion would lose its files. */
    private fun left(dir: File, delete: Boolean) = synchronized(inUse) {
        val others = (inUse[dir] ?: 1) - 1
        if (others > 0) inUse[dir] = others else inUse.remove(dir)
        if (delete && others <= 0) dir.deleteRecursively()
        Unit
    }

    internal companion object {
        /** Every NAS has its own folder: another login must not show the pictures of this one. */
        fun id(nas: Nas): String =
            MessageDigest.getInstance("SHA-1").digest("${nas.kind}|${nas.server?.let { "@$it" } ?: nas.host.lowercase()}|${nas.share}|${nas.user}".toByteArray())
                .take(8).joinToString("") { "%02x".format(it) }

        private fun together(all: List<Archive>, states: List<LibraryState>): LibraryState =
            merged(all.mapIndexed { i, a -> Source(a.nas.name, a.nas.kind, a.nas.host, a.nas.user, states[i].connection, states[i].scan) }, states)

        /** What several sources look like as one. */
        fun merged(sources: List<Source>, states: List<LibraryState>): LibraryState {
            if (states.isEmpty()) return LibraryState()
            if (states.size == 1) return states[0].copy(sources = sources)
            val scans = states.mapNotNull { it.scan }
            return LibraryState(
                // a stable sort: within a month they stay in the order of their source
                films = states.flatMap { it.films }.sortedByDescending { (it.year ?: 0) * 100 + it.month },
                sections = states.flatMap { it.sections },
                // there is something to see while one of them answers
                connection = CONNECTIONS.firstNotNullOfOrNull { kind -> states.firstOrNull { kind(it.connection) } }?.connection ?: Connection.Unknown,
                scan = if (scans.isEmpty()) null else scans.sumOf { it.first } to scans.sumOf { it.second },
                known = states.any { it.known },
                signedIn = true,
                edition = states.sumOf { it.edition },
                sources = sources,
            )
        }

        private val CONNECTIONS = listOf<(Connection) -> Boolean>(
            { it == Connection.Online }, { it == Connection.Waking }, { it == Connection.Connecting }, { it is Connection.Offline },
        )

        /** The sources as folders. */
        fun sourcesPage(s: LibraryState): FolderPage {
            val folders = s.sources.map { source ->
                val root = "/" + source.name
                val films = s.films.filter { it.path == root || it.path.startsWith("$root/") }
                val sections = s.sections.filter { it.path.startsWith("$root/") }
                val parts = sections.ifEmpty { films }
                fun sum(of: (Node) -> Int) = if (parts.isEmpty() || parts.any { it.total < 0 }) -1 else parts.sumOf(of)
                Node(
                    root, source.name, photos = sum(Node::photos), videos = sum(Node::videos),
                    // a folder with nothing but pictures is a film itself
                    hasFolders = films.none { it.path == root },
                    frames = films.mapNotNull { it.frames.firstOrNull() }.take(Node.FRAMES),
                )
            }
            return FolderPage(Node("", "", hasFolders = true), folders, emptyList())
        }

        /** The first of every list, then the second ones, and so on. */
        fun <T> inTurn(lists: List<List<T>>): List<T> =
            if (lists.size == 1) lists[0] else (0 until (lists.maxOfOrNull { it.size } ?: 0)).flatMap { i -> lists.mapNotNull { it.getOrNull(i) } }
    }
}

/** A folder of a file server: [path] is spelled as the server spells it. */
class NetFolder(val path: String, val name: String)

/** The folders of a file server, for somebody who chooses one. */
class NetFolders internal constructor(private val core: Core) : AutoCloseable {
    /** The folders in [path]; the shares when it is empty, and none of them when the server keeps them to itself. Throws [NasException]. */
    suspend fun inside(path: String): List<NetFolder> = withContext(Dispatchers.IO) {
        val all = JSONArray(core.call { FamilyCore.folders(it, path) })
        List(all.length()) { i -> all.getJSONArray(i).let { NetFolder(path + "/" + it.getString(0), it.getString(1)) } }
    }

    override fun close() = core.close()
}
