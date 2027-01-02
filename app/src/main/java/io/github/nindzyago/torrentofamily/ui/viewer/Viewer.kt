package io.github.nindzyago.torrentofamily.ui.viewer

import android.os.SystemClock
import android.view.SurfaceView
import android.view.TextureView
import android.view.View
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import io.github.nindzyago.torrentofamily.core.NasException
import io.github.nindzyago.torrentofamily.data.MediaItem
import io.github.nindzyago.torrentofamily.data.Node
import io.github.nindzyago.torrentofamily.data.Show
import io.github.nindzyago.torrentofamily.media.FamilyPlayer
import io.github.nindzyago.torrentofamily.media.VideoError
import io.github.nindzyago.torrentofamily.media.VideoPhase
import io.github.nindzyago.torrentofamily.media.VideoState
import io.github.nindzyago.torrentofamily.ui.LOOSE
import io.github.nindzyago.torrentofamily.ui.Screen
import io.github.nindzyago.torrentofamily.ui.Services
import io.github.nindzyago.torrentofamily.ui.ViewSource
import io.github.nindzyago.torrentofamily.ui.byTrip
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.random.Random

internal enum class ViewerAction { Favorite, Turn, Folder, Cover, Copy, Restart }

/** How long a photo stays in the show. */
internal const val PHOTO_MS = 6_000L
/** Videos shorter than this start from the beginning anyway, see Progress. */
private const val LONG_VIDEO_MS = 3 * 60_000L

/**
 * State and rules of the viewer; [ViewerScreen] draws it and runs its suspend functions. Main thread only.
 *
 * What is on the screen changes only when the next picture is ready: the last frame of a video or the last photo stays until
 * the small picture of the next item covers it, and that one stays until the video has drawn its first frame. That is why
 * the item the viewer is on ([item]), the picture shown ([shown]) and the video in the player ([clip]) are three things.
 */
@Stable
internal class Viewer(
    private val screen: Screen.Viewer,
    private val services: Services,
    private val player: FamilyPlayer,
    private val leave: () -> Unit,
    private val openFolder: (MediaItem) -> Unit,
) {
    private val images get() = services.images
    private val seed = Random.nextLong()

    var items by mutableStateOf(pressed())
        private set
    var index by mutableIntStateOf(0)
        private set
    val item: MediaItem? get() = items.getOrNull(index)
    /** false while only the picture the user pressed on is known */
    var complete by mutableStateOf(false)
        private set
    /** why there is nothing to show, see NasException */
    var failure by mutableStateOf<String?>(null)
        private set
    var attempt by mutableIntStateOf(0)
        private set
    private var moved = false
    private var direction = 1
    private var steppedAt = 0L

    /** go on to the next item by itself */
    var show by mutableStateOf(screen.play)
        private set
    var playing by mutableStateOf(screen.play)
        private set

    var panel by mutableStateOf(Panel.Hidden)
        private set
    var action by mutableIntStateOf(0)
        private set
    /** Changes with every key; the captions stay for 3 seconds after it. */
    var touched by mutableIntStateOf(0)
        private set

    /** The last key has turned the photo: say that it is kept. */
    var justTurned by mutableStateOf(false)
        private set
    /** How the user has turned the current photo. */
    val turn: Int get() = item?.let(images.turns::of) ?: 0

    var shown by mutableStateOf<Still?>(null)
        private set
    /** The new picture is taking long: dim the old one, so that the press is seen to have worked. */
    private var late by mutableStateOf(false)
    val isLate: Boolean get() = late && !(front && inVideo)
    /** Pictures of this item and its neighbours. */
    private val stills = mutableStateMapOf<String, Still>()

    /** The video in the player; [stale] when the viewer has already left it. */
    var clip by mutableStateOf<MediaItem?>(null)
        private set
    private var stale by mutableStateOf(false)
    var video by mutableStateOf(VideoState())
        private set
    var ended by mutableStateOf(false)
        private set
    var error by mutableStateOf<VideoError?>(null)
        private set
    /** Nothing covers the layer of the video. */
    var front by mutableStateOf(false)
        private set
    var light by mutableStateOf(false)
    private var original by mutableStateOf(player.original)
    private var sought by mutableStateOf<Long?>(null)
    private var soughtAt = 0L
    private var savedAt = 0L

    /** The video layer of the box ignores the rotation of phone videos, so those go to a TextureView lying above it. */
    var flat: SurfaceView? = null
    var texture: TextureView? = null
    /** Where the player draws now. */
    private var target: View? = null
    /** The TextureView is in use, and it is the one to be seen: until the first frame it may still hold an old one. */
    var textureOn by mutableStateOf(false)
        private set
    var turned by mutableStateOf(false)
        private set
    var flatRatio by mutableFloatStateOf(0f)
        private set
    var turnedRatio by mutableFloatStateOf(0f)
        private set

    /** The film whose album this is; only then its cover can be chosen. */
    var film by mutableStateOf<Node?>(null)

    /** The folder that is being looked through, as in Screen.Grid; null for pictures from many folders. */
    val place: String? = when (val s = screen.source) {
        is ViewSource.Album -> s.path
        is ViewSource.Items -> s.place
        ViewSource.Favorites -> null
    }

    /** Started and not over: playing, paused or loading. */
    val inVideo: Boolean get() = clip != null && !stale && clip?.path == item?.path && !ended && error == null
    val positionMs: Long get() = sought ?: video.positionMs

    val actions: List<ViewerAction>
        get() {
            val now = item ?: return emptyList()
            val album = film
            return buildList {
                add(ViewerAction.Favorite)
                if (!now.isVideo) add(ViewerAction.Turn)
                if (place == null) add(ViewerAction.Folder)
                if (album != null && (!now.isVideo || album.photos == 0)) add(ViewerAction.Cover)
                if (inVideo && now.proxy != null && (light || original)) add(ViewerAction.Copy)
                if (inVideo && video.durationMs >= LONG_VIDEO_MS) add(ViewerAction.Restart)
            }
        }

    // ---- keys ----

    fun press(key: RemoteKey, repeat: Int) {
        touched++
        justTurned = false
        val act = decide(key, Moment(inVideo, playing, item?.isVideo == false, panel, action, actions.size, positionMs, video.durationMs, repeat))
        when (act) {
            Act.Wake -> Unit
            is Act.Step -> {
                // a held key repeats faster than the eye can follow
                val now = SystemClock.uptimeMillis()
                if (repeat == 0 || now - steppedAt >= HELD_STEP_MS) {
                    steppedAt = now
                    step(act.by)
                }
            }
            is Act.Seek -> seek(act.toMs)
            Act.Toggle -> toggle()
            Act.Turn -> turnPhoto()
            is Act.Open -> {
                if (panel == Panel.Hidden) action = 0
                panel = act.panel
            }
            is Act.Choose -> action = act.action
            is Act.Press -> actions.getOrNull(act.action)?.let(::perform)
            Act.Leave -> {
                closeVideo()
                leave()
            }
        }
    }

    private fun toggle() {
        val now = item
        if (now == null) {
            if (failure != null) {
                services.library.retry(item?.path ?: place?.removePrefix(LOOSE).orEmpty())
                attempt++
            }
            return
        }
        if (now.isVideo && ended) {
            // here and not in drive(): until it is opened again it still counts as over
            panel = Panel.Hidden
            playing = true
            start(now, 0)
            return
        }
        if (playing) {
            playing = false
        } else {
            if (!now.isVideo) show = true
            panel = Panel.Hidden
            playing = true
        }
    }

    /** It is kept at once; [showItem] starts anew and shows it. */
    private fun turnPhoto() {
        images.turns.turn(item ?: return)
        justTurned = true
    }

    private fun perform(action: ViewerAction) {
        val now = item ?: return
        when (action) {
            ViewerAction.Favorite -> services.like(now)
            ViewerAction.Turn -> turnPhoto()
            ViewerAction.Folder -> {
                closeVideo()
                leave()
                openFolder(now)
            }
            ViewerAction.Cover -> film?.let { services.library.setCover(it, now) }
            ViewerAction.Copy -> {
                // the player goes on with the other file from the same place
                original = light
                player.original = original
                playing = true
                player.play()
            }
            ViewerAction.Restart -> seek(0)
        }
    }

    private fun seek(ms: Long) {
        sought = ms
        soughtAt = SystemClock.uptimeMillis()
        player.seekTo(ms)
    }

    /** To the neighbour; [round]: from the last one to the first, as the show does. */
    private fun step(by: Int, round: Boolean = false) {
        val n = items.size
        if (n == 0) return
        val to = if (round) (index + by).mod(n) else (index + by).coerceIn(0, n - 1)
        if (to == index) {
            // a show of one picture is over
            if (round) playing = false
            return
        }
        moved = true
        direction = if (by < 0) -1 else 1
        leaveItem()
        index = to
    }

    private fun leaveItem() {
        val old = clip
        if (old != null && !stale) {
            save()
            player.pause()
            stale = true
        }
        ended = false
        error = null
        if (!show) playing = false
        action = 0
    }

    // ---- deletion, see Removal ----

    /** Stands still while the user is asked about the picture on the screen. */
    fun pause() {
        playing = false
        panel = Panel.Hidden
        action = 0
    }

    /** Lets go of the file: the NAS does not delete one that is being read. */
    fun release() {
        pause()
        closeVideo()
        cover()
    }

    /** The file is gone: the next one takes its place, or the one before when it was the last. */
    fun removed(path: String) {
        val at = items.indexOfFirst { it.path == path }
        if (at < 0) return
        if (at == index) leaveItem()
        val left = items.filter { it.path != path }
        moved = true
        index = indexWithout(at, index, left.size)
        items = left
        stills.remove(path)
        if (left.isEmpty()) leave()
    }

    // ---- what there is to show ----

    /** The frame the user pressed on is known before the album is read: show it at once. */
    private fun pressed(): List<MediaItem> {
        val start = screen.start ?: return emptyList()
        val near = when (val s = screen.source) {
            is ViewSource.Album -> services.library.state.value.films.firstOrNull { it.path == s.path }?.let { it.frames + it.more }.orEmpty()
            ViewSource.Favorites -> services.favorites.items.value
            is ViewSource.Items -> s.items
        }
        return near.filter { it.path == start }.take(1)
    }

    suspend fun readItems() {
        failure = null
        // favourites as they are now: taking the heart off must not pull the picture from under the viewer
        val lists: Flow<List<MediaItem>> = when (val s = screen.source) {
            is ViewSource.Album -> services.library.album(s.path)
            // in the order of their screen
            ViewSource.Favorites -> flowOf(byTrip(services.favorites.items.value))
            is ViewSource.Items -> flowOf(s.items)
        }
        try {
            lists.collect { all ->
                val list = if (screen.show == Show.All) all else withContext(Dispatchers.Default) { all.filter(screen.show::has) }
                take(if (screen.shuffle) withContext(Dispatchers.Default) { shuffled(list, seed, screen.start) } else list)
            }
        } catch (e: NasException) {
            if (!complete) failure = e.code
        }
    }

    private fun take(list: List<MediaItem>) {
        val old = item?.path
        val to = placeIn(list, if (moved) old else screen.start ?: old, index)
        if (old != null && list.getOrNull(to)?.path != old) leaveItem()
        items = list
        index = to
        complete = true
    }

    // ---- pictures ----

    /** Shows the current item and then gets its neighbours ready. Started anew for every item and when it is turned. */
    suspend fun showItem() = coroutineScope {
        late = false
        val now = item ?: return@coroutineScope
        val turn = images.turns.of(now)
        val kept = stills[now.path]
        // turned a moment ago: what is there already, turned; always from the kept one, so that it does not get worse with every press
        val quick = if (kept == null || kept.turn == turn) null else kept.turnedTo(images, turn)
        val have = quick ?: kept?.takeIf { it.turn == turn }
        if (have != null) publish(have)
        val own = launch {
            if (have?.picture != null && quick == null) return@launch
            val slow = launch {
                // in the show nobody has pressed anything and waits for an answer
                delay(if (show && playing) SHOW_LATE_MS else LATE_MS)
                // getting a picture out of a video takes seconds, but it can be started without one
                when {
                    // the small picture is there already: only the sharpness is missing
                    shown?.let { it.item.path == now.path && it.picture != null } == true -> Unit
                    now.isVideo && !playing && shown?.item?.path != now.path -> publish(Still(now, null, null, full = false))
                    else -> late = true
                }
            }
            // the small picture is worse than the one that was turned here
            val loaded = loadStill(images, now) { if (quick == null) publish(it) }
            slow.cancel()
            late = false
            val best = if (quick != null && !loaded.full) quick else loaded
            keep(best)
            publish(best)
        }
        // it goes first, but a video that is being played gets its small picture only when it is closed
        withTimeoutOrNull(OWN_MS) { own.join() }
        val around = listOf(direction, -direction).mapNotNull(::neighbour).filter { it.path != now.path }
        stills.keys.toList().forEach { path -> if (path != now.path && around.none { it.path == path }) stills.remove(path) }
        images.prefetch(items.subList((index - 3).coerceAtLeast(0), (index + 9).coerceAtMost(items.size)))
        around.forEach { if (stills[it.path] == null) launch { keep(loadStill(images, it)) } }
    }

    private fun neighbour(by: Int): MediaItem? =
        if (items.isEmpty()) null else if (show) items[(index + by).mod(items.size)] else items.getOrNull(index + by)

    private fun keep(still: Still) {
        // while the NAS sleeps the full picture cannot be had; that is not to be remembered
        if (still.full || services.library.isOnline(still.item.path)) stills[still.item.path] = still
    }

    private fun publish(still: Still) {
        if (still.item.path != item?.path) return
        // a video about to start covers the old picture itself: an empty still in between would be a black flash
        if (still.picture == null && still.item.isVideo && playing && shown != null) return
        shown = still
        if (still.picture != null) late = false
        if (stale || clip?.path != still.item.path) front = false
    }

    /** Turns the page of the show when its time is up and the next picture is ready. Started anew for every item. */
    suspend fun runShow() {
        val now = item ?: return
        if (!show || !playing || !complete || panel != Panel.Hidden) return
        if (now.isVideo) {
            if (error == null) return
            delay(ERROR_MS)
        } else {
            withTimeoutOrNull(PATIENCE_MS) { snapshotFlow { shown }.first { it != null && it.settled && it.item.path == now.path } }
            delay(if (shown?.picture == null) ERROR_MS else PHOTO_MS)
            withTimeoutOrNull(PATIENCE_MS) { snapshotFlow { neighbour(1)?.let { stills[it.path] } }.first { it != null } }
        }
        step(1, round = true)
    }

    // ---- video ----

    /** Makes the player do what [playing] says about the current item. */
    suspend fun drive() {
        val now = item ?: return
        if (!now.isVideo) return
        if (clip?.path == now.path && !stale && error == null) {
            if (ended) return
            if (playing) player.play() else {
                player.pause()
                save()
            }
            return
        }
        if (!playing) return
        if (error == VideoError.Offline) {
            services.library.retry(item?.path ?: place?.removePrefix(LOOSE).orEmpty())
            delay(LATE_MS)
        }
        // first its small picture, which also covers the video before; and nothing opens while pages are leafed through
        withTimeoutOrNull(STILL_MS) { snapshotFlow { shown?.item?.path }.first { it == now.path } }
        if (show) delay(HELD_STEP_MS)
        start(now, services.progress.position(now))
    }

    private fun start(item: MediaItem, fromMs: Long) {
        clip = item
        stale = false
        ended = false
        error = null
        sought = null
        savedAt = fromMs
        video = VideoState(VideoPhase.Loading, positionMs = fromMs)
        // how it is turned becomes known only when it opens
        val surface = flat
        if (surface != null && target !== surface) {
            target = surface
            player.attach(surface)
        }
        player.open(item, fromMs, true)
        original = player.original
    }

    fun onVideo(state: VideoState) {
        if (clip == null || stale || state.phase == VideoPhase.Idle) return
        video = state
        if (sought != null && SystemClock.uptimeMillis() - soughtAt > SOUGHT_MS) sought = null
        val above = texture
        if (state.rotation != 0 && above != null && target !== above) {
            // it has no surface to give while it is hidden
            textureOn = true
            target = above
            player.attach(above)
        }
        // the last frame of the video before may still be on the same layer: not to be stretched
        val seen = front && turned == (state.rotation != 0)
        if (state.width > 0 && state.height > 0 && (state.hasPicture || !seen)) {
            val ratio = state.width.toFloat() / state.height
            if (state.rotation != 0) turnedRatio = ratio else flatRatio = ratio
        }
        when (state.phase) {
            VideoPhase.Playing -> if (state.positionMs - savedAt !in 0..SAVE_MS) save()
            VideoPhase.Ended -> if (!ended) {
                clip?.let { services.progress.save(it, state.durationMs, state.durationMs) }
                ended = true
            }
            VideoPhase.Failed -> if (error == null) {
                error = state.error ?: VideoError.Unsupported
                cover()
                if (!show) playing = false
            }
            else -> Unit
        }
    }

    /** The first frame is on the surface and the layout has had time to give it its shape. */
    fun uncover() {
        if (stale || clip == null || !player.state.value.hasPicture) return
        turned = target === texture
        textureOn = turned
        front = true
    }

    /** The end of a video: the next one in the show, otherwise its last frame stays. */
    fun afterEnd() {
        if (!ended || !playing) return
        if (!show) playing = false else if (panel == Panel.Hidden) step(1, round = true)
    }

    private fun save() {
        val now = clip ?: return
        if (stale || ended || video.durationMs <= 0) return
        savedAt = video.positionMs
        services.progress.save(now, video.positionMs, video.durationMs)
    }

    /** The decoder and its memory go soon after the viewer has moved on to photos. */
    suspend fun retire() {
        if (!stale || front) return
        val next = item?.isVideo == true
        // the next video of the show takes the player over
        if (next && playing) return
        // while a video is open no small pictures are taken from others, and this one needs its own
        if (!next) delay(RETIRE_MS)
        closeVideo()
    }

    /** The screen goes away or the box falls asleep. */
    fun pauseAll() {
        closeVideo()
        cover()
        ended = false
        playing = false
    }

    /** Takes the video from the screen, whatever small picture there is of it. */
    private fun cover() {
        val now = item
        if (now != null && shown?.item?.path != now.path) shown = stills[now.path] ?: Still(now, null, null, full = false, settled = true)
        front = false
    }

    private fun closeVideo() {
        if (clip == null) return
        save()
        player.release()
        target = null
        original = false
        clip = null
        stale = false
        video = VideoState()
    }

    private companion object {
        const val HELD_STEP_MS = 100L
        const val LATE_MS = 400L
        const val SHOW_LATE_MS = 1_500L
        const val STILL_MS = 300L
        const val OWN_MS = 1_000L
        const val SOUGHT_MS = 800L
        const val SAVE_MS = 5_000L
        const val RETIRE_MS = 1_500L
        const val ERROR_MS = 3_000L
        /** A sleeping disk of the NAS takes up to 30 s; the show waits for it instead of rushing through empty pages. */
        const val PATIENCE_MS = 35_000L
    }
}
