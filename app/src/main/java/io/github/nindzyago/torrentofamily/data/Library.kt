package io.github.nindzyago.torrentofamily.data

import android.content.Context
import io.github.nindzyago.torrentofamily.core.FamilyCore
import io.github.nindzyago.torrentofamily.core.NasException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/**
 * The archive as the screens see it, and the only owner of the native core. Lives as long as the app: a screen that
 * goes away does not stop the walk over the NAS.
 *
 * A refused password is tried once and never again on its own: DSM blocks the address of a box that keeps trying.
 * Until the first answer of the NAS (and after a refusal) nothing else may knock on it either, see [net].
 */
class Library(context: Context, private val settings: Settings, private val hidden: Hidden, private val scope: CoroutineScope) {
    private val accounts = Accounts(context)
    private val cores = File(context.noBackupFilesDir, "nas")

    private val _state = MutableStateFlow(LibraryState(signedIn = accounts.saved))
    val state: StateFlow<LibraryState> = _state

    private val current = MutableStateFlow<Core?>(null)
    private var core: Core?
        get() = current.value
        set(value) { current.value = value }

    /** After a cold start a screen is there a moment before the core. */
    private suspend fun opened() {
        if (core == null && _state.value.signedIn) withTimeoutOrNull(OPEN_MS) { current.first { it != null } }
    }

    /** Guards [core] and [session]; never held during a request to the NAS. */
    private val lock = Mutex()
    private var session: Job? = null
    /** Only one walk at a time: the core lets a second one return at once, and its work would be lost. */
    private val walking = Mutex()
    /** The connection broke while somebody was using it. */
    private val trouble = Channel<Unit>(Channel.CONFLATED)
    /** The NAS refused the password on some connection: no more checks until a person acts. */
    @Volatile private var denied = false

    /** How many cores are open on each folder of [cores]: two when a login that is in use is checked once more. */
    private val inUse = HashMap<File, Int>()

    private var watching = false

    /** The last whole album: the viewer opens the one the grid has just shown. */
    @Volatile private var lastAlbum: Album? = null

    /** An album goes into [lastAlbum] only while it belongs to the edition it was read in. */
    private val albumLock = Any()

    private class Album(val core: Core, val path: String, val at: Long, val page: AlbumPage)

    /**
     * Shows what was known last time and looks for news on the NAS. Call it on every start of the screen: a box is
     * never switched off, and the app may stay in memory for weeks. Costs nothing when there is nothing to do.
     */
    fun start() {
        scope.launch {
            lock.withLock {
                if (!watching) {
                    watching = true
                    scope.launch { followSettings() }
                }
                val now = _state.value.connection
                when {
                    session?.isActive == true && now !is Connection.Offline -> wake.trySend(Unit)
                    !refused(now) -> begin(checked = false)
                }
            }
        }
    }

    /** Tries to connect again, also after a refused password: the user asked for it. A good connection is only checked. */
    fun retry() {
        scope.launch {
            lock.withLock {
                val now = _state.value
                when {
                    session?.isActive != true || now.connection is Connection.Offline -> begin(checked = false)
                    now.connection == Connection.Online -> {
                        // nothing was found last time: look again, not only knock
                        if (now.films.isEmpty()) force = true
                        trouble.trySend(Unit)
                    }
                }
            }
        }
    }

    /** Checks a login and, when it is good, saves it and starts reading. Throws [NasException]; nothing changes then. */
    suspend fun connect(nas: Nas) {
        var made: Core? = null
        try {
            withContext(Dispatchers.IO) {
                val fresh = openCore(nas).also { made = it }
                fresh.call { FamilyCore.check(it) }
                // a good password is not enough: is the folder there, and may this user read it?
                fresh.call { FamilyCore.folder(it, fresh.root, true) }
            }
        } catch (e: Throwable) {
            made?.let(::discard)
            throw e
        }
        // from here to the end even if the sign-in screen is closed now: a login is taken as a whole or not at all
        withContext(NonCancellable) {
            lock.withLock {
                try {
                    withContext(Dispatchers.IO) { accounts.save(nas) }
                } catch (e: Throwable) {
                    made?.let(::discard)
                    throw e
                }
                session?.cancel()
                val old = core
                core = made
                lastAlbum = null
                _state.value = LibraryState(connection = Connection.Online, signedIn = true)
                if (old != null) if (old.dir == made?.dir) close(old) else discard(old)
                begin(checked = true)
            }
        }
    }

    /** Forgets the login and everything read from the NAS. */
    fun signOut() {
        scope.launch {
            lock.withLock {
                session?.cancel()
                session = null
                val old = core
                core = null
                lastAlbum = null
                _state.value = LibraryState()
                withContext(Dispatchers.IO) {
                    accounts.clear()
                    if (old != null) discard(old) else cores.deleteRecursively()
                }
            }
        }
    }

    /**
     * What is known about a folder at once, then what the NAS says now. Throws only when there is nothing to show.
     * An empty [folder] is the whole archive.
     */
    fun folder(folder: String): Flow<FolderPage> = flow {
        opened()
        val path = folder.ifEmpty { core?.root ?: throw NasException("offline", "not signed in") }
        val cached = local { FamilyCore.folder(it, path, false) }?.let(CoreJson::folder)
        if (cached != null) emit(cached)
        val now = fresh(cached != null) { FamilyCore.folder(it, path, true) }?.let(CoreJson::folder)
        if (now != null) {
            if (now != cached) emit(now)
        } else if (cached == null) throw NasException("notfound", path)
    }.flowOn(Dispatchers.IO)

    /** Everything below a folder; like [folder], the known list first. */
    fun album(path: String): Flow<List<MediaItem>> = pages(path).map { it.items }.distinctUntilChanged()

    /** As [album], with what is hidden in it. */
    internal fun pages(path: String): Flow<AlbumPage> = flow {
        opened()
        val edition = _state.value.edition
        val owner = core
        val last = lastAlbum?.takeIf { it.core === owner && it.path == path }
        val cached = last?.page ?: local { FamilyCore.album(it, path, false) }?.let(CoreJson::album)
        if (cached != null) emit(cached)
        // the grid has asked the NAS a moment ago, no need for the viewer to do it again
        if (last != null && now() - last.at < FRESH_MS) return@flow
        val found = fresh(cached != null) { FamilyCore.album(it, path, true) }?.let(CoreJson::album)
        if (found != null) {
            // something was hidden meanwhile: this list is of no use to the next screen
            synchronized(albumLock) { if (owner != null && edition == _state.value.edition) lastAlbum = Album(owner, path, now(), found) }
            if (found.items != cached?.items || found.hidden != cached.hidden) emit(found)
        } else if (cached == null) throw NasException("notfound", path)
    }.flowOn(Dispatchers.IO)

    suspend fun search(query: String): List<Node> =
        withContext(Dispatchers.IO) {
            opened()
            CoreJson.hits(local { FamilyCore.search(it, query) })
        }

    /** Makes [item] the picture of [film]; the main screen changes at once. */
    fun setCover(film: Node, item: MediaItem) = settings.update { it.copy(covers = it.covers + (film.path to item.path)) }

    // ---- hiding and deleting ----

    /** Puts [items] out of sight everywhere; returns when the lists are without them. The files stay as they are. */
    suspend fun hide(items: List<MediaItem>) {
        withContext(Dispatchers.Default) { hidden.add(items) }
        tellCore()
    }

    suspend fun unhide(items: List<MediaItem>) {
        withContext(Dispatchers.Default) { hidden.remove(items.mapTo(HashSet()) { it.path }) }
        tellCore()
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
                for (portion in Deletion.portions(doomed)) {
                    if (stopDeleting) break
                    if (!deletePortion(portion)) break
                }
            } finally {
                withContext(NonCancellable) {
                    hidden.save()
                    tellCore()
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

    /** False when the NAS is gone. */
    private suspend fun deletePortion(all: List<MediaItem>): Boolean {
        // it may only be waking up
        online()
        if (stopDeleting) return false
        // brought back a moment ago: not to be touched
        val items = stillHidden(all)
        _deletion.update { it?.copy(total = it.total - (all.size - items.size)) }
        if (items.isEmpty()) return true
        val files = JSONArray(items.map { JSONObject().put("p", it.path).put("s", it.size).put("m", it.mtime) }).toString()
        val answers = try {
            withContext(Dispatchers.IO) { JSONArray(net { FamilyCore.remove(it, files) }) }.let { a -> List(a.length()) { a.getString(it) } }
        } catch (e: NasException) {
            _deletion.update { it?.broken(e.code) }
            return false
        }
        val gone = items.zip(answers).filter { it.second == Deletion.OK }.mapTo(HashSet()) { it.first.path }
        _deleted.update { it + gone }
        hidden.remove(gone, save = false)
        onDeleted(gone)
        val away = answers.firstOrNull { it in Deletion.AWAY }
        _deletion.update { d -> d?.plus(answers)?.let { if (away == null) it else it.broken(away) } }
        if (away != null) failed(NasException(away, "during a deletion"))
        return away == null
    }

    /** Bytes that are still free on the box. */
    suspend fun freeSpace(): Long = withContext(Dispatchers.IO) { cores.parentFile?.usableSpace ?: 0L }

    /** Bytes of pictures kept on the box. */
    suspend fun cacheSize(): Long = withContext(Dispatchers.IO) { runCatching { local { FamilyCore.cacheSize(it) } }.getOrDefault(0L) }

    suspend fun clearCache() {
        withContext(Dispatchers.IO) { runCatching { local { FamilyCore.cacheClear(it) } } }
    }

    // ---- for pictures and videos ----

    /** Waits while the NAS is being called or its disk wakes up; false when it does not answer. */
    internal suspend fun online(): Boolean =
        state.first { it.connection == Connection.Online || it.connection is Connection.Offline || !it.signedIn }.connection == Connection.Online

    /** Waits until the NAS is there, however long it takes. */
    internal suspend fun awaitOnline() {
        state.first { it.connection == Connection.Online }
    }

    /** A call that stays on the box. Blocks. */
    internal fun <T> local(block: (Long) -> T): T =
        (core ?: throw NasException("offline", "not signed in")).call(block)

    /** A call that may go to the NAS. Blocks; fails at once while there is no connection. */
    internal fun <T> net(block: (Long) -> T): T {
        val core = reachable()
        return watched(core) { core.call(block) }
    }

    /** Opens a file for reading by pieces. Blocks. */
    internal fun openFile(path: String): NasFile {
        val core = reachable()
        return watched(core) { NasFile.open(core, path) }
    }

    /** Tells that a read of an open file failed: the connection may be gone. */
    internal fun failed(e: NasException) {
        if (e.code == "auth") {
            // another connection may still be signed in: a check would pass, and the refused password would be tried again
            denied = true
            core?.let { connection(it, Connection.Offline("auth")) }
        }
        // a NAS whose plug was pulled does not say goodbye: all that is seen of it is a timeout
        if (e.code == "offline" || e.code == "timeout" || e.code == "auth") trouble.trySend(Unit)
    }

    private fun reachable(): Core {
        val connection = _state.value.connection
        if (connection != Connection.Online) throw NasException((connection as? Connection.Offline)?.code ?: "offline", "no connection")
        return core ?: throw NasException("offline", "not signed in")
    }

    private inline fun <T> watched(core: Core, block: () -> T): T = try {
        block()
    } catch (e: NasException) {
        if (core === this.core) failed(e)
        throw e
    }

    // ---- the session: connect, walk, wait ----

    /** A new start of the screen: maybe it is time for another walk. */
    private val wake = Channel<Unit>(Channel.CONFLATED)

    private fun begin(checked: Boolean) {
        session?.cancel()
        denied = false
        session = scope.launch { live(checked) }
    }

    private suspend fun live(checked: Boolean) {
        val core = lock.withLock {
            // stored inside the block: a cancelled withContext drops its result, and the handle would leak
            val opened = this@Library.core ?: withContext(Dispatchers.IO) {
                accounts.load()?.let { runCatching { openCore(it) }.getOrNull() }.also { this@Library.core = it }
            }
            // the saved login cannot be read: ask for it again
            if (opened == null) _state.value = LibraryState()
            opened
        } ?: return
        publish(core)
        var tries = 0
        // walks in a row that broke off, and when the next one may start
        var broken = 0
        var walkAt = now()
        var good = checked
        while (true) {
            if (!good && denied) {
                connection(core, Connection.Offline("auth"))
                return
            }
            if (!good && !check(core, again = tries > 0)) {
                if (refused(_state.value.connection)) return
                delay(RETRY_MS[tries.coerceAtMost(RETRY_MS.lastIndex)])
                tries++
                continue
            }
            tries = 0
            while (trouble.tryReceive().isSuccess) Unit
            if (now() >= walkAt) {
                broken = if (!due(core)) {
                    // the check has read the listings again, and may know more about the films than the saved list
                    publish(core)
                    0
                } else if (walk(core)) 0 else broken + 1
                // later and later: a walk that always breaks off must not turn into a fast loop
                if (broken > 0) walkAt = now() + RETRY_MS[(broken - 1).coerceAtMost(RETRY_MS.lastIndex)]
            }
            // a new start of the screen only looks at the clock, a broken connection has to be checked
            good = if (broken == 0) {
                select {
                    trouble.onReceive { false }
                    wake.onReceive { true }
                }
            } else {
                withTimeoutOrNull((walkAt - now()).coerceAtLeast(1)) {
                    trouble.receive()
                    false
                } ?: true
            }
        }
    }

    private suspend fun check(core: Core, again: Boolean): Boolean = coroutineScope {
        // a retry on its own keeps saying that the NAS is away until it answers
        if (!again) connection(core, Connection.Connecting)
        val waking = launch {
            delay(WAKING_MS)
            _state.update { if (it.connection == Connection.Connecting) it.copy(connection = Connection.Waking) else it }
        }
        val result = try {
            withContext(Dispatchers.IO) {
                core.call { FamilyCore.check(it) }
                // signing in does not touch the disk, a listing does: this is where a sleeping one makes us wait
                core.call { FamilyCore.folder(it, core.root, true) }
            }
            Connection.Online
        } catch (e: NasException) {
            Connection.Offline(e.code)
        } finally {
            waking.cancel()
        }
        connection(core, result)
        result == Connection.Online
    }

    private fun connection(core: Core, value: Connection) {
        if (core === this.core) _state.update { it.copy(connection = value) }
    }

    /** Walks when films are not counted yet or the last walk was some time ago. */
    private suspend fun due(core: Core): Boolean = withContext(Dispatchers.IO) {
        val page = runCatching { CoreJson.library(core.call { FamilyCore.library(it) }) }.getOrNull() ?: return@withContext true
        force || page.films.any { it.total < 0 } || System.currentTimeMillis() / 1000 - page.scanned !in 0..WALK_S
    }

    @Volatile private var force = false

    private suspend fun walk(core: Core): Boolean = walking.withLock {
        force = false
        var whole = true
        val dirty = Channel<Unit>(Channel.CONFLATED)
        try {
            coroutineScope {
                val publisher = launch {
                    while (true) {
                        dirty.receive()
                        publish(core)
                        delay(PUBLISH_MS)
                    }
                }
                var done = false
                // a blocking call does not feel that its coroutine is cancelled: tell the core
                val stopper = launch {
                    try {
                        awaitCancellation()
                    } finally {
                        if (!done) withContext(NonCancellable + Dispatchers.IO) { runCatching { core.call { FamilyCore.cancelRefresh(it) } } }
                    }
                }
                try {
                    withContext(Dispatchers.IO) {
                        core.call { handle ->
                            FamilyCore.refresh(handle) { counted, total ->
                                if (total > 0 && core === this@Library.core) _state.update { it.copy(scan = counted to total) }
                                dirty.trySend(Unit)
                            }
                        }
                    }
                } finally {
                    done = true
                    stopper.cancel()
                    publisher.cancel()
                }
            }
        } catch (e: NasException) {
            whole = false
            force = true
            failed(e)
        } finally {
            if (core === this.core) _state.update { it.copy(scan = null) }
        }
        publish(core)
        whole
    }

    private suspend fun publish(core: Core) {
        val page = withContext(Dispatchers.IO) { runCatching { CoreJson.library(core.call { FamilyCore.library(it) }) }.getOrNull() } ?: return
        if (core !== this.core) return
        // an album may have got new pictures, or links whose files were found only now
        if (page.films != _state.value.films) lastAlbum = null
        _state.update {
            it.copy(films = page.films, sections = page.sections, known = it.known || page.scanned > 0 || page.films.isNotEmpty() || page.sections.isNotEmpty())
        }
    }

    private suspend fun followSettings() {
        var cinema = settings.choices.value.cinema
        var room = settings.choices.value.cacheMb
        settings.choices.collect { choices ->
            if (core == null) return@collect
            tellCore()
            if (choices.cacheMb != room) {
                room = choices.cacheMb
                withContext(Dispatchers.IO) { runCatching { local { FamilyCore.cacheLimit(it, room) } } }
            }
            if (choices.cinema != cinema) {
                cinema = choices.cinema
                // other sections became films: count them now, not in half an hour
                force = true
                lock.withLock { if (_state.value.connection == Connection.Online) begin(checked = true) }
            }
        }
    }

    private val telling = Mutex()

    /** Gives the core the choices and the hidden files as they are now, if it does not know them yet. */
    private suspend fun tellCore() = telling.withLock {
        val core = core ?: return@withLock
        withContext(Dispatchers.IO) {
            val text = Settings.forCore(settings.choices.value, hidden.paths.value)
            if (text == core.told) return@withContext
            runCatching { core.call { FamilyCore.configure(it, text) } }.onSuccess { core.told = text }
        }
        lastAlbum = null
        publish(core)
        synchronized(albumLock) {
            lastAlbum = null
            _state.update { it.copy(edition = it.edition + 1) }
        }
    }

    /**
     * A fresh answer. With something on the screen already ([patient]) it waits for the NAS as long as the screen is
     * open and keeps quiet about errors; otherwise it tells what is wrong.
     */
    private suspend fun fresh(patient: Boolean, block: (Long) -> String?): String? {
        if (patient) {
            awaitOnline()
            return try {
                net(block)
            } catch (e: NasException) {
                null
            }
        }
        online()
        return net(block)
    }

    private fun openCore(nas: Nas): Core {
        val dir = File(cores, id(nas))
        synchronized(inUse) {
            inUse[dir] = (inUse[dir] ?: 0) + 1
            dir.mkdirs()
        }
        val core = try {
            Core.open(nas.config(dir.path, settings.choices.value.cacheMb), "/" + nas.share.trim('/'), dir)
        } catch (e: Throwable) {
            left(dir, delete = false)
            throw e
        }
        core.onClosed = { left(dir, delete = false) }
        try {
            val text = Settings.forCore(settings.choices.value, hidden.paths.value)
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

    companion object {
        private const val WAKING_MS = 3_000L
        private const val OPEN_MS = 10_000L
        /** Parsing the whole library on every counted album would keep a slow core busy. */
        private const val PUBLISH_MS = 1_500L
        private const val WALK_S = 30 * 60L
        private const val FRESH_MS = 5 * 60 * 1000L
        private val RETRY_MS = longArrayOf(5_000, 10_000, 20_000, 60_000)

        private fun now() = System.nanoTime() / 1_000_000

        private fun refused(c: Connection) = c is Connection.Offline && c.code == "auth"

        /** Every NAS has its own cache: another login must not show the pictures of this one. */
        internal fun id(nas: Nas): String =
            MessageDigest.getInstance("SHA-1").digest("${nas.kind}|${nas.host.lowercase()}|${nas.share}|${nas.user}".toByteArray())
                .take(8).joinToString("") { "%02x".format(it) }
    }
}
