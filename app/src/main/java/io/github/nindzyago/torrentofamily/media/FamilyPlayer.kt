package io.github.nindzyago.torrentofamily.media

import android.content.Context
import android.graphics.SurfaceTexture
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.TextureView
import io.github.nindzyago.torrentofamily.data.Library
import io.github.nindzyago.torrentofamily.data.MediaItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** The decisions of the player, apart from Android so that they can be tested. */
internal object Choice {
    /** The cable gives about 94 Mbit/s, and the disk needs some of it for itself. */
    private const val HEAVY_BITS = 60_000_000L
    private const val HEAVY_BYTES = 150_000_000L
    /** Decoders of the box stop at 4096 pixels. */
    private const val MAX_SIDE = 4096

    /** Is the light copy of a camera the better choice than the original? */
    fun lightIsBetter(size: Long, type: VideoType?): Boolean = when {
        type == null -> size > HEAVY_BYTES
        type.unsupported || type.width > MAX_SIDE || type.height > MAX_SIDE -> true
        type.durationMs > 0 -> size * 8000.0 / type.durationMs > HEAVY_BITS
        else -> size > HEAVY_BYTES
    }

    /** Which engines to try, in this order; [worked] is what played the file last time. */
    fun engines(type: VideoType, worked: EngineKind?): List<EngineKind> {
        val order = when {
            type.unsupported -> emptyList()
            type.onlyBoxPlayer -> listOf(EngineKind.Box)
            type.needsBoxPlayer -> listOf(EngineKind.Box, EngineKind.Media3)
            else -> listOf(EngineKind.Media3, EngineKind.Box)
        }
        return if (worked in order) listOfNotNull(worked) + (order - listOfNotNull(worked).toSet()) else order
    }
}

internal enum class EngineKind { Media3, Box }

/**
 * Plays everything the archive has with two engines: Media3 for modern files and the box's own player for old ones. When one
 * fails, or gives sound without a picture, the other takes over from the same place; only then the video "cannot be shown".
 *
 * Exactly one decoder is alive at any time, see [Decoder].
 */
class FamilyPlayer(context: Context, private val library: Library) : VideoPlayer {
    private val app = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _state = MutableStateFlow(VideoState())
    override val state: StateFlow<VideoState> = _state

    private val _playsProxy = MutableStateFlow(false)
    /** The light copy of the camera is playing instead of the original. */
    val playsProxy: StateFlow<Boolean> = _playsProxy

    /**
     * false: play the light copy when the original is too heavy for the cable or the decoder. Changing it goes on with the
     * other file from the same place. Another item starts with false again.
     */
    var original: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            val now = item ?: return
            if (now.proxy != null) begin(now, _state.value.positionMs, wanted)
        }

    private var item: MediaItem? = null
    /** play was asked for, whether or not the video is ready for it */
    private var wanted = false
    /** play was asked for at least once: a stop is now "paused", not "ready" */
    private var begun = false
    private var signals: Signals? = null
    private var engine: Engine? = null
    private var files: NasFiles? = null
    /** opening of the video, then the clock that reports the position */
    private var work: Job? = null
    /** the video now open, for [Decoder] */
    private var claim: Any? = null
    /** guards against late events of an engine that was replaced */
    private var generation = 0

    // ---- surface ----

    private var surface: Surface? = null
    private var detach: () -> Unit = {}

    override fun attach(surface: SurfaceView) {
        detach()
        val holder = surface.holder
        val callback = object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) = draw(holder.surface)
            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = Unit
            // after this call nobody may draw there any more
            override fun surfaceDestroyed(holder: SurfaceHolder) = draw(null)
        }
        holder.addCallback(callback)
        detach = {
            holder.removeCallback(callback)
            draw(null)
        }
        holder.surface?.takeIf { it.isValid }?.let(::draw)
    }

    override fun attach(texture: TextureView) {
        detach()
        var own: Surface? = null
        fun drop() {
            draw(null)
            own?.release()
            own = null
        }
        val listener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
                drop()
                own = Surface(texture).also(::draw)
            }
            override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) = Unit
            override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
                drop()
                return true
            }
            override fun onSurfaceTextureUpdated(texture: SurfaceTexture) = Unit
        }
        texture.surfaceTextureListener = listener
        detach = {
            if (texture.surfaceTextureListener === listener) texture.surfaceTextureListener = null
            drop()
        }
        texture.surfaceTexture?.let { listener.onSurfaceTextureAvailable(it, texture.width, texture.height) }
    }

    private fun draw(target: Surface?) {
        if (surface === target) return
        surface = target
        engine?.surface(target)
    }

    // ---- commands ----

    override fun open(item: MediaItem, startMs: Long, play: Boolean) {
        if (item.path != this.item?.path) {
            this.item = null
            original = false
        }
        begin(item, startMs, play)
    }

    override fun play() {
        wanted = true
        begun = true
        val phase = _state.value.phase
        if (phase == VideoPhase.Ended) seekTo(0)
        engine?.play()
        if (phase == VideoPhase.Ready || phase == VideoPhase.Paused || phase == VideoPhase.Ended) _state.update { it.copy(phase = VideoPhase.Playing) }
    }

    override fun pause() {
        wanted = false
        engine?.pause()
        if (_state.value.phase == VideoPhase.Playing) _state.update { it.copy(phase = VideoPhase.Paused) }
    }

    override fun seekTo(ms: Long) {
        val now = _state.value
        val to = ms.coerceIn(0L, if (now.durationMs > 0) (now.durationMs - 500).coerceAtLeast(0L) else Long.MAX_VALUE)
        startAt = to
        signals?.ended = false
        engine?.seekTo(to)
        // the bar moves at once, the picture follows
        _state.update {
            val phase = if (it.phase == VideoPhase.Ended) (if (wanted) VideoPhase.Playing else VideoPhase.Paused) else it.phase
            it.copy(positionMs = to, phase = phase)
        }
    }

    override fun release() {
        stop()
        detach()
        detach = {}
        item = null
        original = false
        wanted = false
        _playsProxy.value = false
        _state.value = VideoState()
        letGo()
    }

    // ---- opening ----

    /** the box's player had a picture but no sound for the current file */
    private var mute = false

    /** Where the next engine starts: moves with jumps made before the video is ready. */
    private var startAt = 0L

    private fun begin(item: MediaItem, startMs: Long, play: Boolean) {
        stop()
        this.item = item
        mute = false
        wanted = play
        begun = play
        startAt = startMs.coerceAtLeast(0)
        _playsProxy.value = false
        _state.value = VideoState(VideoPhase.Loading, positionMs = startAt)
        Any().let {
            claim = it
            Decoder.claim(it)
        }
        val files = NasFiles(library).also { this.files = it }
        work = scope.launch {
            withTimeoutOrNull(CLOSE_MS) { Decoder.closing?.join() }
            // a still picture stops at its next read
            withTimeoutOrNull(CLOSE_MS) { Decoder.still.withLock { } }
            if (!library.online(item.path)) return@launch fail(VideoError.Offline)
            run(item, files)
        }
    }

    /** Closes the engine and the files; what takes long happens elsewhere. */
    private fun stop() {
        generation++
        work?.cancel()
        work = null
        val slow = engine?.close()
        engine = null
        signals = null
        val old = files
        files = null
        // a player of the system may sit in a read: this ends it
        old?.abort()
        if (slow != null || old != null) finish {
            slow?.invoke()
            old?.close()
        }
    }

    /** Slow closing goes on even when the video that waits for it is closed too: a player that is not released stays for ever. */
    private fun finish(slow: () -> Unit) {
        val before = Decoder.closing
        Decoder.closing = scope.launch(Dispatchers.IO) {
            before?.join()
            runCatching(slow)
        }
    }

    /** Tries files and engines one after another until something plays, then reports the position until it is cancelled. */
    private suspend fun run(item: MediaItem, files: NasFiles) {
        val whole = item.parts.ifEmpty { listOf(item.path) }
        val type = sniff(files, whole)
        if (type == null && files.trouble != null) return fail(reason(files))
        val light = item.proxy?.let(::listOf)
        val lightFirst = light != null && !original && Choice.lightIsBetter(item.size, type)
        val order = if (lightFirst) listOfNotNull(light, whole) else listOfNotNull(whole, light)
        for (paths in order) {
            val found = if (paths === whole) type else sniff(files, paths)
            if (paths === light && files.missing) {
                // the light copy was deleted: the original may still be there
                files.forgive()
                continue
            }
            val kind = found ?: VideoType(Container.Unknown)
            for (engine in Choice.engines(kind, worked[paths[0]])) {
                _playsProxy.value = paths === light
                _state.update {
                    it.copy(phase = VideoPhase.Loading, rotation = kind.rotation, hasPicture = false, durationMs = kind.durationMs, error = null)
                        .let { s -> if (kind.width > 0) s.shaped(kind.width, kind.height, kind.rotation) else s }
                }
                if (play(engine, paths, kind, files, fussy = true)) return
                if (files.trouble != null) return fail(reason(files))
                worked.remove(paths[0])
            }
            // better without sound than not at all
            if (mute) {
                mute = false
                if (play(EngineKind.Box, paths, kind, files, fussy = false)) return
                if (files.trouble != null) return fail(reason(files))
            }
        }
        fail(VideoError.Unsupported)
    }

    private suspend fun sniff(files: NasFiles, paths: List<String>): VideoType? =
        withContext(Dispatchers.IO) { runCatching { Sniff.type(files.bytes(paths, bdav = false)) }.getOrNull() }

    private class Signals : EngineEvents {
        var ready = false
        var waiting = false
        var picture = false
        var ended = false
        var failed = false
        var mute = false
        var duration = 0L
        var width = 0
        var height = 0

        override fun onReady(durationMs: Long) { ready = true; duration = durationMs }
        override fun onSize(width: Int, height: Int) { this.width = width; this.height = height }
        override fun onPicture() { picture = true }
        override fun onWaiting(waiting: Boolean) { this.waiting = waiting }
        override fun onEnded() { ended = true }
        override fun onFailed() { failed = true }
        override fun onMute() { mute = true }
    }

    /**
     * Plays with one engine until it fails: then false, and the next one goes on from the same place. Stays here as long as
     * the video is open. [fussy]: a video without its sound counts as a failure.
     */
    private suspend fun play(kind: EngineKind, paths: List<String>, type: VideoType, files: NasFiles, fussy: Boolean): Boolean {
        val mine = generation
        val signals = Signals()
        val made = runCatching {
            when (kind) {
                EngineKind.Media3 -> Media3Engine(app, paths[0], { files.readable(paths, type) }, type.disguise, startAt, signals)
                EngineKind.Box -> BoxEngine(withContext(Dispatchers.IO) { files.bytes(paths, bdav = false) }, startAt, signals)
            }
        }
        val engine = made.getOrNull()
        if (mine != generation) {
            // replaced while the file was opening
            engine?.close()?.let(::finish)
            return true
        }
        if (engine == null) return false
        this.engine = engine
        this.signals = signals
        engine.surface(surface)
        if (wanted) engine.play()
        var blind = 0L
        while (true) {
            delay(TICK_MS)
            if (signals.failed) break
            // the box's reader takes a failed read for the end of the file
            if (kind == EngineKind.Box && signals.ended && files.trouble != null) break
            if (signals.mute && fussy) {
                mute = true
                break
            }
            // it runs but shows nothing: some decoders fail without a word
            blind = if (!signals.picture && surface != null && _state.value.phase == VideoPhase.Playing) blind + TICK_MS else 0
            if (blind > BLIND_MS) break
            // not every firmware tells about the first picture; the size is known, and nobody has complained
            if (kind == EngineKind.Box && signals.width > 0 && blind > QUIET_MS) signals.picture = true
            if (signals.picture) worked[paths[0]] = kind
            report(signals, engine)
        }
        startAt = engine.positionMs.takeIf { it > 0 } ?: startAt
        this.engine = null
        this.signals = null
        engine.close()?.let(::finish)
        withTimeoutOrNull(CLOSE_MS) { Decoder.closing?.join() }
        return false
    }

    private fun report(signals: Signals, engine: Engine) {
        val ended = signals.ended
        _state.update {
            val phase = when {
                ended -> VideoPhase.Ended
                !signals.ready || signals.waiting -> VideoPhase.Loading
                wanted -> VideoPhase.Playing
                begun -> VideoPhase.Paused
                else -> VideoPhase.Ready
            }
            val duration = if (signals.duration > 0) signals.duration else it.durationMs
            it.copy(
                phase = phase,
                positionMs = if (ended && duration > 0) duration else engine.positionMs,
                durationMs = duration,
                width = if (signals.width > 0) signals.width else it.width,
                height = if (signals.height > 0) signals.height else it.height,
                hasPicture = signals.picture,
            )
        }
    }

    private fun VideoState.shaped(width: Int, height: Int, rotation: Int): VideoState =
        if (rotation % 180 == 0) copy(width = width, height = height) else copy(width = height, height = width)

    private fun reason(files: NasFiles): VideoError = when (files.trouble?.code) {
        "notfound", "denied" -> VideoError.Missing
        else -> VideoError.Offline
    }

    private fun fail(error: VideoError) {
        _state.update { it.copy(phase = VideoPhase.Failed, error = error) }
        letGo()
    }

    /** Still pictures of videos may be taken again, once the box's player has really given its decoder back. */
    private fun letGo() {
        val mine = claim ?: return
        claim = null
        val last = Decoder.closing
        scope.launch {
            last?.join()
            Decoder.release(mine)
        }
    }

    private companion object {
        const val TICK_MS = 200L
        const val CLOSE_MS = 3_000L
        const val BLIND_MS = 6_000L
        const val QUIET_MS = 1_500L

        /** What played a file last time, for as long as the app runs. */
        val worked = HashMap<String, EngineKind>()
    }
}
