package io.github.nindzyago.torrentofamily.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import io.github.nindzyago.torrentofamily.R
import io.github.nindzyago.torrentofamily.data.MediaItem
import io.github.nindzyago.torrentofamily.data.Node
import kotlinx.coroutines.delay

/** Holding OK puts a heart on what is highlighted, or takes it off, and says so in the middle of the screen. */
internal class Hearts(private val services: Services) {
    class Note(val text: Int, val icon: Icon, val color: Color = Palette.Heart) {
        constructor(text: Int, on: Boolean) : this(text, if (on) Icon.HeartFilled else Icon.Heart)
    }

    var note by mutableStateOf<Note?>(null)

    /** Both return true: something was done, see [RemoteSurface]. */
    fun toggle(item: MediaItem): Boolean {
        val on = services.like(item)
        note = Note(if (!on) R.string.heart_off else if (item.isVideo) R.string.heart_video else R.string.heart_photo, on)
        return true
    }

    fun toggle(folder: Node): Boolean {
        val on = services.favorites.toggle(folder)
        note = Note(if (on) R.string.heart_folder else R.string.heart_off, on)
        return true
    }

    fun say(text: Int, icon: Icon = Icon.HeartFilled) {
        note = Note(text, icon, if (icon == Icon.HeartFilled) Palette.Heart else Palette.Accent)
    }
}

internal val LocalHearts = staticCompositionLocalOf<Hearts> { error("no hearts") }

/** Paths of everything with a heart. */
internal val LocalLiked = compositionLocalOf<Set<String>> { emptySet() }

/** Over any screen, for a moment. */
@Composable
internal fun BoxScope.HeartNote(hearts: Hearts) {
    val now = hearts.note
    // what is said stays while it fades away
    var last by remember { mutableStateOf(now) }
    if (now != null) last = now
    LaunchedEffect(now) {
        if (now == null) return@LaunchedEffect
        delay(NOTE_MS)
        hearts.note = null
    }
    AnimatedVisibility(now != null, Modifier.align(Alignment.Center), enter = fadeIn(tween(100)) + scaleIn(tween(180), 0.7f), exit = fadeOut(tween(250))) {
        val note = last ?: return@AnimatedVisibility
        Column(
            Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                // lighter than the screens under it, which are nearly black
                .background(Color(0xF2262A36), RoundedCornerShape(24.dp)).border(1.dp, Color(0x33FFFFFF), RoundedCornerShape(24.dp)).padding(horizontal = 32.dp, vertical = 22.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            TvIcon(note.icon, note.color, 72.dp)
            Spacer(Modifier.height(10.dp))
            Text(stringResource(note.text), fontSize = Type.Title, fontWeight = FontWeight.Medium, color = Palette.Text, maxLines = 1)
        }
    }
}

/** The mark in the corner of a tile. */
@Composable
internal fun HeartMark(modifier: Modifier = Modifier) {
    Box(modifier.background(Color(0xD90B0C10), CircleShape).padding(4.dp)) { TvIcon(Icon.HeartFilled, Palette.Heart, 12.dp) }
}

private const val NOTE_MS = 1_600L
