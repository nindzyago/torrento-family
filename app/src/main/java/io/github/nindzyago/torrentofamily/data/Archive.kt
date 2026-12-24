package io.github.nindzyago.torrentofamily.data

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
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * One source of the [Library]: its core, its connection and what is known about it. Everything in it has a path that
 * begins with [root], a name no other source has.
 *
 * A refused password is tried once and never again on its own: DSM blocks the address of a box that keeps trying.
 * Until the first answer of the NAS (and after a refusal) nothing else may knock on it either, see [net].
 *
 * [choices] gives the text for FamilyCore.configure as it should be now, [make] opens the core from the saved login.
 * [find] looks for the server in the home network and gives its address, null when there is no reason to go there; it is told
 * whether the password was refused. [moved] remembers a new address.
 */
internal class Archive(
    nas: Nas,
    private val scope: CoroutineScope,
    private val choices: () -> String,
    private val find: suspend (Nas, Boolean) -> String?,
    private val moved: (Nas) -> Unit,
    made: Core? = null,
    private val make: () -> Core?,
) {
    /** Its address may change, see [follow]. */
    @Volatile var nas: Nas = nas
        private set
    val root = "/" + nas.name

    private val _state = MutableStateFlow(LibraryState(signedIn = true, connection = if (made == null) Connection.Unknown else Connection.Online))
    val state: StateFlow<LibraryState> = _state

    private val current = MutableStateFlow(made)
    private var core: Core?
        get() = current.value
        set(value) { current.value = value }

    /** After a cold start a screen is there a moment before the core. */
    suspend fun opened() {
        if (core == null) withTimeoutOrNull(OPEN_MS) { combine(current, state) { c, s -> c != null || s.connection is Connection.Offline }.first { it } }
    }

    /** Guards [core] and [session]; never held during a request to the NAS. */
    private val lock = Mutex()
    private var session: Job? = null
    private val ended = MutableStateFlow(false)
    private val closed get() = ended.value
    /** Only one walk at a time: the core lets a second one return at once, and its work would be lost. */
    private val walking = Mutex()
    /** The connection broke while somebody was using it. */
    private val trouble = Channel<Unit>(Channel.CONFLATED)
    /** The NAS refused the password on some connection: no more checks until a person acts. */
    @Volatile private var denied = false

    /** The last whole album: the viewer opens the one the grid has just shown. */
    @Volatile private var lastAlbum: Album? = null

    /** An album goes into [lastAlbum] only while it belongs to the edition it was read in. */
    private val albumLock = Any()

    private class Album(val core: Core, val path: String, val at: Long, val page: AlbumPage)

    /**
     * Shows what was known last time and looks for news on the NAS. See [Library.start].
     */
    fun start() {
        scope.launch {
            lock.withLock {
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

    /** The first start of a source that was just checked: no need to do it again. */
    fun begin() {
        scope.launch { lock.withLock { begin(checked = true) } }
    }

    /** Ends everything; returns the core, which is still open, for the caller to close. */
    suspend fun close(): Core? = lock.withLock {
        ended.value = true
        session?.cancel()
        session = null
        lastAlbum = null
        val last = core
        core = null
        // whoever waits for it must not wait for ever
        _state.update { it.copy(connection = Connection.Offline("offline"), scan = null) }
        last
    }

    /** Other sections became films: counts them now, not in half an hour. */
    suspend fun walkAgain() {
        force = true
        lock.withLock { if (_state.value.connection == Connection.Online) begin(checked = true) }
    }

    /**
     * What is known about a folder at once, then what the NAS says now. Throws only when there is nothing to show.
     */
    fun folder(path: String): Flow<FolderPage> = flow {
        opened()
        val cached = local { FamilyCore.folder(it, path, false) }?.let(CoreJson::folder)
        if (cached != null) emit(cached)
        val now = fresh(cached != null) { FamilyCore.folder(it, path, true) }?.let(CoreJson::folder)
        if (now != null) {
            if (now != cached) emit(now)
        } else if (cached == null) throw NasException("notfound", path)
    }.flowOn(Dispatchers.IO)

    /** Everything below a folder; like [folder], the known list first. With what is hidden in it. */
    fun pages(path: String): Flow<AlbumPage> = flow {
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

    // ---- for pictures and videos ----

    /** Waits while the NAS is being called or its disk wakes up; false when it does not answer. */
    suspend fun online(): Boolean =
        state.first { it.connection == Connection.Online || it.connection is Connection.Offline }.connection == Connection.Online

    /** Waits until the NAS is there, however long it takes; false when this source was disconnected. */
    suspend fun awaitOnline(): Boolean =
        combine(state, ended) { s, over -> if (over) false else if (s.connection == Connection.Online) true else null }.first { it != null } == true

    /** A call that stays on the box. Blocks. */
    fun <T> local(block: (Long) -> T): T =
        (core ?: throw NasException((state.value.connection as? Connection.Offline)?.code ?: "offline", "not signed in")).call(block)

    /** A call that may go to the NAS. Blocks; fails at once while there is no connection. */
    fun <T> net(block: (Long) -> T): T {
        val core = reachable()
        return watched(core) { core.call(block) }
    }

    /** Opens a file for reading by pieces. Blocks. */
    fun openFile(path: String): NasFile {
        val core = reachable()
        return watched(core) { NasFile.open(core, path) }
    }

    /** Tells that a read of an open file failed: the connection may be gone. */
    fun failed(e: NasException) {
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
        if (closed) return
        session?.cancel()
        denied = false
        session = scope.launch { live(checked) }
    }

    private suspend fun live(checked: Boolean) {
        val core = lock.withLock {
            // stored inside the block: a cancelled withContext drops its result, and the handle would leak
            val opened = this@Archive.core ?: withContext(Dispatchers.IO) { runCatching { make() }.getOrNull().also { this@Archive.core = it } }
            // the saved login cannot be read: ask for it again
            if (opened == null) _state.update { it.copy(connection = Connection.Offline("auth")) }
            opened
        } ?: return
        publish(core)
        var tries = 0
        // walks in a row that broke off, and when the next one may start
        var broken = 0
        var walkAt = now()
        var good = checked
        // once in a row: it may have several addresses, and none of them may answer
        var followed = false
        while (true) {
            if (!good && denied) {
                connection(core, Connection.Offline("auth"))
                return
            }
            if (!good && !check(core, again = tries > 0)) {
                // even after a refused password, when that was another computer, which has got this address
                if (!followed && follow(core)) {
                    followed = true
                    denied = false
                    continue
                }
                followed = false
                if (refused(_state.value.connection)) return
                delay(RETRY_MS[tries.coerceAtMost(RETRY_MS.lastIndex)])
                tries++
                continue
            }
            tries = 0
            followed = false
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
            Connection.Offline(if (nas.kind == "folder") away(e.code) else e.code)
        } finally {
            waking.cancel()
        }
        connection(core, result)
        result == Connection.Online
    }

    /** Looks where the server is now; true when it is somewhere else and the core knows it. */
    private suspend fun follow(core: Core): Boolean {
        if (nas.server == null) return false
        val host = find(nas, refused(_state.value.connection)) ?: return false
        if (host.equals(nas.host.trim(), ignoreCase = true)) return false
        val there = nas.copy(host = host)
        withContext(Dispatchers.IO) {
            val (address, port) = Nas.splitHost(host)
            runCatching { core.call { FamilyCore.moved(it, address, port) } }.onFailure { return@withContext }
            // disconnected meanwhile: it must not come back
            if (!closed) moved(there)
        }
        nas = there
        return true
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
                                if (total > 0 && core === this@Archive.core) _state.update { it.copy(scan = counted to total) }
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

    private val telling = Mutex()

    /** Gives the core the choices and the hidden files as they are now, if it does not know them yet. */
    suspend fun tellCore() = telling.withLock {
        val core = core ?: return@withLock
        val told = withContext(Dispatchers.IO) {
            val text = choices()
            if (text == core.told) return@withContext false
            runCatching { core.call { FamilyCore.configure(it, text) } }.onSuccess { core.told = text }
            true
        }
        if (!told) return@withLock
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

    private companion object {
        /** Why a folder of the box or of a stick cannot be read. */
        fun away(code: String) = if (code == "denied") "permission" else "unplugged"

        const val WAKING_MS = 3_000L
        const val OPEN_MS = 10_000L
        /** Parsing the whole library on every counted album would keep a slow core busy. */
        const val PUBLISH_MS = 1_500L
        const val WALK_S = 30 * 60L
        const val FRESH_MS = 5 * 60 * 1000L
        val RETRY_MS = longArrayOf(5_000, 10_000, 20_000, 60_000)

        fun now() = System.nanoTime() / 1_000_000

        fun refused(c: Connection) = c is Connection.Offline && c.code == "auth"
    }
}
