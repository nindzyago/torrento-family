package io.github.nindzyago.torrentofamily.ui.frame

import android.text.format.DateFormat
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.tv.material3.Text
import io.github.nindzyago.torrentofamily.ui.Fonts
import io.github.nindzyago.torrentofamily.R
import io.github.nindzyago.torrentofamily.data.Connection
import io.github.nindzyago.torrentofamily.ui.LocalServices
import io.github.nindzyago.torrentofamily.ui.Nav
import io.github.nindzyago.torrentofamily.ui.Palette
import io.github.nindzyago.torrentofamily.ui.RemoteSurface
import io.github.nindzyago.torrentofamily.ui.Screen
import io.github.nindzyago.torrentofamily.ui.Tab
import io.github.nindzyago.torrentofamily.ui.Type
import io.github.nindzyago.torrentofamily.ui.connectionText
import io.github.nindzyago.torrentofamily.ui.viewer.Dissolve
import io.github.nindzyago.torrentofamily.ui.viewer.RemoteKey
import io.github.nindzyago.torrentofamily.ui.viewer.StillPicture
import io.github.nindzyago.torrentofamily.ui.viewer.ViewerScreen
import kotlinx.coroutines.delay
import java.util.Date

private const val DISSOLVE_MS = 1_500

/**
 * The TV as a photo frame. Left and right turn the page, OK opens the photo in the viewer (which lives inside this screen,
 * so that Back returns to the same slide), Back leaves.
 */
@Composable
fun FrameScreen(onExit: () -> Unit) {
    val show = rememberFrameShow()
    var opened by remember { mutableStateOf<Screen.Viewer?>(null) }
    val viewer = opened
    if (viewer != null) {
        val inside = remember {
            object : Nav {
                override fun tab(tab: Tab) = Unit
                // the viewer opens nothing itself
                override fun open(screen: Screen) = Unit
                override fun back() { opened = null }
            }
        }
        ViewerScreen(viewer, inside, onLeft = {})
        return
    }

    val view = LocalView.current
    DisposableEffect(view) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }
    BackHandler { onExit() }
    RemoteSurface(
        label = stringResource(R.string.frame_label),
        onKey = { key, repeat ->
            when (key) {
                RemoteKey.Back -> onExit()
                RemoteKey.Ok -> show.now?.picks?.firstOrNull()?.let { opened = Screen.Viewer(it.from.source, it.from.title, it.item.path) }
                RemoteKey.Left, RemoteKey.Previous, RemoteKey.Rewind -> if (repeat == 0) show.step(-1)
                RemoteKey.Right, RemoteKey.Next, RemoteKey.Forward -> if (repeat == 0) show.step(1)
                else -> Unit
            }
            true
        },
    ) { FramePicture(show) }
}

@Composable
internal fun rememberFrameShow(): FrameShow {
    val services = LocalServices.current
    val app = LocalContext.current.applicationContext
    val choices by services.settings.choices.collectAsState()
    val source = choices.frame.source
    val favorites = stringResource(R.string.frame_favorites)
    return remember(source) { FrameShow(app, services, source, favorites) }
}

/** What the frame looks like; also in the screensaver, which has no keys. */
@Composable
internal fun FramePicture(show: FrameShow) {
    val services = LocalServices.current
    val view = LocalView.current
    LaunchedEffect(show) {
        // on a screen that was put aside Compose stops only the drawing, not this
        view.findViewTreeLifecycleOwner()?.lifecycle?.repeatOnLifecycle(Lifecycle.State.STARTED) { show.run() }
    }
    Box(Modifier.fillMaxSize().background(Palette.Bg)) {
        val slide = show.now
        if (slide != null) {
            Dissolve(slide, key = { s -> s.picks.joinToString("|") { it.item.path } }, millis = DISSOLVE_MS) { StillPicture(it.pictures) }
        } else {
            Waiting(show, Modifier.align(Alignment.Center))
        }
        val choices by services.settings.choices.collectAsState()
        if (choices.frame.clock && slide != null) Clock(Modifier.align(Alignment.BottomEnd).padding(end = 48.dp, bottom = 28.dp))
    }
}

/** Before the first photo; after it the frame always has something to show. */
@Composable
private fun Waiting(show: FrameShow, modifier: Modifier) {
    val library by LocalServices.current.library.state.collectAsState()
    val slow by produceState(false) {
        delay(1_000)
        value = true
    }
    val connection = library.connection
    val text = when {
        show.empty && library.scan == null && connection == Connection.Online -> R.string.frame_empty
        slow -> R.string.frame_loading
        else -> return
    }
    val away = connectionText(connection)
    Text(away ?: stringResource(text), modifier.widthIn(max = 640.dp), color = Palette.Muted, fontSize = Type.Title, textAlign = TextAlign.Center)
}

@Composable
private fun Clock(modifier: Modifier) {
    val context = LocalContext.current
    val format = remember(context) { DateFormat.getTimeFormat(context) }
    val time by produceState(format.format(Date())) {
        while (true) {
            value = format.format(Date())
            delay(60_000 - System.currentTimeMillis() % 60_000 + 50)
        }
    }
    Text(
        time, modifier, color = Palette.Text, fontSize = 40.sp, fontFamily = Fonts.Heading, fontWeight = FontWeight.SemiBold,
        style = TextStyle(shadow = Shadow(Color(0xCC000000), Offset(0f, 2f), 10f)),
    )
}
