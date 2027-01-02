package io.github.nindzyago.torrentofamily.ui.viewer

import android.view.SurfaceView
import android.view.TextureView
import android.view.View
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.findViewTreeLifecycleOwner
import io.github.nindzyago.torrentofamily.data.Connection
import io.github.nindzyago.torrentofamily.data.MediaItem
import io.github.nindzyago.torrentofamily.media.FamilyPlayer
import io.github.nindzyago.torrentofamily.ui.LocalHearts
import io.github.nindzyago.torrentofamily.ui.LocalServices
import io.github.nindzyago.torrentofamily.ui.Nav
import io.github.nindzyago.torrentofamily.ui.Palette
import io.github.nindzyago.torrentofamily.ui.QuestionWindow
import io.github.nindzyago.torrentofamily.ui.RemoteSurface
import io.github.nindzyago.torrentofamily.ui.Screen
import io.github.nindzyago.torrentofamily.ui.ViewSource
import io.github.nindzyago.torrentofamily.ui.folderOf
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

private const val CAPTIONS_MS = 3_000L
private const val SEEN_MS = 1_000L

/** Photos and videos of an album one by one on the whole screen; [onLeft] tells which one the viewer stopped at. */
@Composable
fun ViewerScreen(screen: Screen.Viewer, nav: Nav, onLeft: (MediaItem) -> Unit) {
    val services = LocalServices.current
    val hearts = LocalHearts.current
    val app = LocalContext.current.applicationContext
    val left by rememberUpdatedState(onLeft)
    val go by rememberUpdatedState(nav)
    val player = remember { FamilyPlayer(app, services.library) }
    val leaving = remember { arrayOfNulls<Viewer>(1) }
    val v = remember(screen) {
        Viewer(
            screen, services, player,
            leave = {
                leaving[0]?.item?.let { left(it) }
                go.back()
            },
            openFolder = { item -> go.open(folderOf(item)) },
        ).also { leaving[0] = it }
    }
    val removal = remember(v) { Removal(v, services) }
    DisposableEffect(removal) { onDispose { removal.closed = true } }
    val window = removal.window { v.press(RemoteKey.Back, 0) }
    val library by services.library.state.collectAsState()
    val connection = library.connection(v.item?.path.orEmpty())
    val online = connection == Connection.Online
    var captions by remember { mutableStateOf(true) }

    // ---- what keeps it going; every rule itself is in Viewer ----
    LaunchedEffect(v, v.attempt) { v.readItems() }
    LaunchedEffect(v) {
        val path = (screen.source as? ViewSource.Album)?.path
        services.library.state.map { s -> s.films.firstOrNull { it.path == path } }.distinctUntilChanged().collect { v.film = it }
    }
    LaunchedEffect(v, v.item?.path) {
        val item = v.item ?: return@LaunchedEffect
        // not what is only leafed past
        delay(SEEN_MS)
        v.place?.let { services.history.seen(it, screen.title, item) }
    }
    LaunchedEffect(v, v.item?.path, v.turn, online) { v.showItem() }
    LaunchedEffect(v, v.item?.path, v.playing) { v.drive() }
    LaunchedEffect(v, v.item?.path, v.playing, v.show, v.complete, v.panel == Panel.Hidden, v.error) { v.runShow() }
    LaunchedEffect(v) { player.state.collect { v.onVideo(it) } }
    LaunchedEffect(v) { player.playsProxy.collect { v.light = it } }
    LaunchedEffect(v, v.ended, v.panel == Panel.Hidden) { v.afterEnd() }
    LaunchedEffect(v, v.clip?.path, v.video.hasPicture) {
        if (v.video.hasPicture) {
            // the video layer gets its shape in the next frames; until then it stays covered
            repeat(3) { withFrameNanos { } }
            v.uncover()
        }
    }
    LaunchedEffect(v, v.clip?.path, v.item?.path, v.front, v.playing) { v.retire() }
    LaunchedEffect(v, v.touched) {
        captions = true
        delay(CAPTIONS_MS)
        captions = false
    }

    val view = LocalView.current
    DisposableEffect(view, v.playing) {
        view.keepScreenOn = v.playing
        onDispose { view.keepScreenOn = false }
    }
    DisposableEffect(view, v) {
        val lifecycle = view.findViewTreeLifecycleOwner()?.lifecycle
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) v.pauseAll() }
        lifecycle?.addObserver(observer)
        onDispose {
            lifecycle?.removeObserver(observer)
            v.pauseAll()
            player.release()
        }
    }

    // for boxes that do not send Back as a key
    BackHandler { if (window != null) window.back() else v.press(RemoteKey.Back, 0) }

    RemoteSurface(
        label = window?.label(removal.answer) ?: v.item?.name ?: screen.title,
        onKey = { key, repeat ->
            if (window != null) removal.answer = window.press(key, repeat, removal.answer) else v.press(key, repeat)
            true
        },
        modifier = Modifier.background(Palette.Bg),
        onHold = { if (window != null) false else v.item?.let { hearts.toggle(it) } ?: false },
        onHoldBack = removal::ask,
    ) {
        VideoLayer(v)
        if (!v.front) {
            v.shown?.let { still ->
                // turning pages by hand is instant, the show dissolves
                Dissolve(still, key = { it.item.path }, millis = if (v.show && v.playing) 500 else 0) { StillPicture(listOf(it)) }
            }
        }
        if (v.isLate) Box(Modifier.fillMaxSize().background(Color(0x8C0B0C10)))
        ViewerCaptions(v, screen.title, captions, connection)
        if (window != null) QuestionWindow(window, removal.answer)
    }
}

/**
 * The video at the bottom of the screen: a SurfaceView for the hardware layer (HDR, 4K) and a TextureView above it for
 * clips with a rotation. Both are always there: making one takes long enough to be seen as a black flash.
 */
@Composable
private fun BoxScope.VideoLayer(v: Viewer) {
    v.shown?.takeIf { it.item.path == v.clip?.path }?.backdrop?.let {
        Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds)
    }
    AndroidView(
        factory = { context ->
            SurfaceView(context).also {
                it.isFocusable = false
                v.flat = it
            }
        },
        modifier = Modifier.align(Alignment.Center).shaped(v.flatRatio),
    )
    val on = v.textureOn
    val seen = v.turned
    AndroidView(
        factory = { context ->
            TextureView(context).also {
                it.isFocusable = false
                v.texture = it
            }
        },
        modifier = Modifier.align(Alignment.Center).shaped(v.turnedRatio),
        update = {
            it.visibility = if (on) View.VISIBLE else View.INVISIBLE
            // not quite zero: a view that cannot be seen at all is not given any frames
            it.alpha = if (seen) 1f else 0.01f
        },
    )
}

/** The largest size of [ratio] that fits the screen; 1088 lines instead of 1080 are not worth bars at the sides. */
private fun Modifier.shaped(ratio: Float): Modifier = when {
    ratio <= 0f || ratio in 1.74f..1.82f -> fillMaxSize()
    ratio > 1.78f -> fillMaxWidth().aspectRatio(ratio)
    else -> fillMaxHeight().aspectRatio(ratio, matchHeightConstraintsFirst = true)
}
