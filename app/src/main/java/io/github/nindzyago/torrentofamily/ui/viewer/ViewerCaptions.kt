package io.github.nindzyago.torrentofamily.ui.viewer

import android.text.format.Formatter
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import io.github.nindzyago.torrentofamily.ui.Radius
import io.github.nindzyago.torrentofamily.ui.Heading
import io.github.nindzyago.torrentofamily.R
import io.github.nindzyago.torrentofamily.data.Connection
import io.github.nindzyago.torrentofamily.data.MediaItem
import io.github.nindzyago.torrentofamily.media.VideoError
import io.github.nindzyago.torrentofamily.media.VideoPhase
import io.github.nindzyago.torrentofamily.ui.Icon
import io.github.nindzyago.torrentofamily.ui.LocalServices
import io.github.nindzyago.torrentofamily.ui.Palette
import io.github.nindzyago.torrentofamily.ui.PictureTile
import io.github.nindzyago.torrentofamily.ui.Pill
import io.github.nindzyago.torrentofamily.ui.ScreenGutter
import io.github.nindzyago.torrentofamily.ui.TvIcon
import io.github.nindzyago.torrentofamily.ui.Type
import io.github.nindzyago.torrentofamily.ui.connectionText
import io.github.nindzyago.torrentofamily.ui.grouped
import io.github.nindzyago.torrentofamily.ui.homeOf
import io.github.nindzyago.torrentofamily.ui.placeText
import kotlinx.coroutines.delay
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** Everything the viewer draws over the picture; sizes are those of the prototype, in dp on a 960x540 screen. */
@Composable
internal fun BoxScope.ViewerCaptions(v: Viewer, title: String, awake: Boolean, connection: Connection) {
    val item = v.item
    /** a video that waits for OK */
    val waiting = item != null && item.isVideo && !v.playing && !v.inVideo && v.error == null
    val open = v.panel != Panel.Hidden

    Fade(awake || open || waiting) {
        Box(Modifier.fillMaxWidth().height(162.dp).background(TopShade))
        Heading(title, Type.Title, Modifier.offset(ScreenGutter, 26.dp).widthIn(max = 640.dp))
        if (v.complete && v.items.isNotEmpty()) {
            Text(
                stringResource(R.string.viewer_counter, grouped(v.index + 1), grouped(v.items.size)),
                Modifier.align(Alignment.TopEnd).padding(end = ScreenGutter, top = 28.dp), color = Color.White, fontSize = Type.Body, maxLines = 1,
            )
        }
    }
    if (waiting || (v.inVideo && !v.playing && awake)) PlaySign(Modifier.align(Alignment.Center))

    Fade(open) { if (item != null) InfoPanel(v, item) }
    val turned = v.justTurned && !v.inVideo
    Fade(!open && awake && item != null && !turned && (v.inVideo || v.show)) { if (item != null) Playback(v, item) }
    Fade(!open && awake && turned) {
        Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(140.dp).background(BottomShade))
        Text(stringResource(R.string.viewer_turned), Modifier.offset(ScreenGutter, 470.dp), color = Color.White, fontSize = Type.Body, maxLines = 1)
    }

    val note = noteOf(v, connection)
    if (note != null) {
        Text(
            note,
            Modifier.align(Alignment.Center).widthIn(max = 640.dp).background(Color(0xD90B0C10), Radius.M).padding(horizontal = 24.dp, vertical = 14.dp),
            color = Palette.Text, fontSize = Type.Body, textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun Fade(visible: Boolean, content: @Composable BoxScope.() -> Unit) {
    AnimatedVisibility(visible, Modifier.fillMaxSize(), enter = fadeIn(tween(120)), exit = fadeOut(tween(250))) {
        Box(Modifier.fillMaxSize(), content = content)
    }
}

/** What is wrong or what everybody is waiting for; null when all is well. */
@Composable
private fun noteOf(v: Viewer, connection: Connection): String? {
    val away = connectionText(connection)
    val item = v.item
    val error = v.error
    // a pause of half a second is not worth a word
    val loading = (v.inVideo && v.video.phase == VideoPhase.Loading) || v.isLate || (item == null && !v.complete)
    var long by remember { mutableStateOf(false) }
    LaunchedEffect(loading, item?.path) {
        long = false
        if (loading) {
            delay(700)
            long = true
        }
    }
    val text = when {
        v.failure != null -> if (connection is Connection.Offline) R.string.viewer_offline_retry else R.string.viewer_failed
        item == null && v.complete -> R.string.viewer_empty
        error == VideoError.Unsupported -> R.string.viewer_video_unsupported
        error == VideoError.Missing -> R.string.viewer_video_missing
        error == VideoError.Offline -> R.string.viewer_offline_retry
        loading && long -> if (away != null) return away else R.string.viewer_loading
        // a video without a small picture has the play sign instead
        item != null && !item.isVideo && !loading && v.shown?.let { it.settled && it.picture == null && it.item.path == item.path } == true ->
            if (away != null) return away else R.string.viewer_no_picture
        else -> return null
    }
    return stringResource(text)
}

@Composable
private fun PlaySign(modifier: Modifier) {
    Box(modifier.size(84.dp).background(Color(0xB80B0C10), CircleShape), contentAlignment = Alignment.Center) {
        TvIcon(Icon.Play, Color.White, 40.dp)
    }
}

/** The line at the bottom: how far the video is, or that the show is on. */
@Composable
private fun BoxScope.Playback(v: Viewer, item: MediaItem) {
    Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(140.dp).background(BottomShade))
    val duration = v.video.durationMs
    Text(
        if (v.inVideo) item.name else stringResource(if (v.playing) R.string.viewer_show_on else R.string.viewer_show_off),
        Modifier.offset(ScreenGutter, 470.dp).widthIn(max = 600.dp), color = Color.White, fontSize = Type.Body, maxLines = 1, overflow = TextOverflow.Ellipsis,
    )
    if (!v.inVideo || duration <= 0) return
    Text(
        formatTime(v.positionMs) + " / " + formatTime(duration),
        Modifier.align(Alignment.TopEnd).padding(end = ScreenGutter, top = 470.dp), color = Color.White, fontSize = Type.Body, maxLines = 1,
    )
    Box(Modifier.offset(ScreenGutter, 504.dp).size(864.dp, 4.dp).background(Color(0x40FFFFFF), RoundedCornerShape(50))) {
        Box(
            Modifier.fillMaxHeight().fillMaxWidth((v.positionMs.toFloat() / duration).coerceIn(0f, 1f)).background(Palette.Accent, RoundedCornerShape(50)),
        )
    }
}

/** Down: what this is, the neighbours, and what can be done with it. */
@Composable
private fun BoxScope.InfoPanel(v: Viewer, item: MediaItem) {
    Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(300.dp).background(BottomShade))
    Text(
        // among pictures of many folders the folder says more than the name of the file
        if (v.place == null) placeText(homeOf(item.path)) + " · " + about(v, item) else about(v, item), Modifier.offset(ScreenGutter, 338.dp).widthIn(max = 864.dp), color = Color.White, fontSize = Type.Body,
        maxLines = 1, overflow = TextOverflow.Ellipsis,
    )
    val first = (v.index - 3).coerceIn(0, (v.items.size - STRIP).coerceAtLeast(0))
    for (place in 0 until STRIP) {
        val i = first + place
        val other = v.items.getOrNull(i) ?: break
        key(other.path) {
            PictureTile(other, i == v.index && v.panel == Panel.Strip, Modifier.offset((48 + place * 125).dp, 374.dp).size(114.dp, 76.dp)) {
                // the arrows are on the buttons now: still show which picture they are about
                if (i != v.index && v.panel == Panel.Actions) Box(Modifier.fillMaxSize().background(Color(0x990B0C10)))
            }
        }
    }
    val services = LocalServices.current
    val favorites by services.favorites.items.collectAsState()
    val choices by services.settings.choices.collectAsState()
    val liked = remember(favorites, item.path) { favorites.any { it.path == item.path } }
    val actions = v.actions
    val lit = if (v.panel == Panel.Actions) v.action.coerceAtMost(actions.lastIndex) else -1
    Row(Modifier.offset(ScreenGutter, 472.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        actions.forEachIndexed { i, action ->
            when (action) {
                ViewerAction.Favorite ->
                    Pill(stringResource(if (liked) R.string.viewer_favorite_remove else R.string.viewer_favorite_add), i == lit, icon = if (liked) Icon.HeartFilled else Icon.Heart)
                ViewerAction.Turn -> Pill(stringResource(R.string.viewer_turn), i == lit, icon = Icon.Turn)
                ViewerAction.Cover -> {
                    val film = v.film
                    val chosen = film != null && (choices.covers[film.path] ?: film.frames.firstOrNull()?.path) == item.path
                    Pill(stringResource(if (chosen) R.string.viewer_cover_is else R.string.viewer_cover_set), i == lit, icon = if (chosen) Icon.Check else Icon.Picture)
                }
                ViewerAction.Folder -> Pill(stringResource(R.string.open_folder), i == lit, icon = Icon.Folder)
                ViewerAction.Copy -> Pill(stringResource(if (v.light) R.string.viewer_original else R.string.viewer_light), i == lit)
                ViewerAction.Restart -> Pill(stringResource(R.string.viewer_restart), i == lit, icon = Icon.Prev)
            }
        }
    }
    Text(stringResource(R.string.viewer_delete_hint), Modifier.offset(ScreenGutter, 513.dp), color = Color(0xFFB9BDC8), fontSize = Type.Caption, maxLines = 1)
}

/** "IMG_0001.MOV · 14 апреля 2026 г. · 85 МБ · 0:27" */
@Composable
private fun about(v: Viewer, item: MediaItem): String {
    val context = LocalContext.current
    val copy = stringResource(R.string.viewer_light_playing)
    val known = remember(item) {
        val date = if (item.mtime <= 0) null else
            DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG).format(Instant.ofEpochSecond(item.mtime).atZone(ZoneId.systemDefault()))
        listOfNotNull(item.name, date, if (item.size > 0) Formatter.formatShortFileSize(context, item.size) else null)
    }
    val duration = v.video.durationMs.takeIf { v.inVideo && it > 0 }?.let(::formatTime)
    return (known + listOfNotNull(duration, copy.takeIf { v.inVideo && v.light })).joinToString(" · ")
}

private const val STRIP = 7
private val TopShade = Brush.verticalGradient(listOf(Color(0xD00B0C10), Color(0x000B0C10)))
private val BottomShade = Brush.verticalGradient(listOf(Color(0x000B0C10), Color(0xF20B0C10)))

internal fun formatTime(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}
