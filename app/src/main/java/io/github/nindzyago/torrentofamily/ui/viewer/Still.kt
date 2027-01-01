package io.github.nindzyago.torrentofamily.ui.viewer

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import io.github.nindzyago.torrentofamily.data.MediaItem
import io.github.nindzyago.torrentofamily.media.Images
import io.github.nindzyago.torrentofamily.media.Pictures
import io.github.nindzyago.torrentofamily.ui.Palette
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * A picture ready to be drawn over the whole screen. [backdrop] is its tiny blurred copy for the sides that it leaves empty.
 * [full]: this is the picture for the whole screen, not the small one of the grid. [settled]: nothing better will come.
 * [turn]: how far the user had turned the photo when this was made, see Turns.
 */
internal class Still(val item: MediaItem, val picture: ImageBitmap?, val backdrop: ImageBitmap?, val full: Boolean, val settled: Boolean = full, val turn: Int = 0) {
    /** Tall enough for two of them to stand side by side on a TV. */
    val isPortrait get() = picture != null && picture.height * 100 >= picture.width * 115
}

/**
 * Loads [item] for the whole screen: [early] gets the small picture of the grid as soon as it is there, the result is the
 * full one. Call it from the main thread; the work itself is done by [Images].
 */
internal suspend fun loadStill(images: Images, item: MediaItem, early: (Still) -> Unit = {}): Still = coroutineScope {
    val turn = images.turns.of(item)
    var small: Still? = null
    val first = launch {
        val tile = quiet { images.tile(item) } ?: return@launch
        val still = still(item, tile, full = false, turn)
        small = still
        early(still)
    }
    val full = quiet { images.screen(item) }
    if (full == null) {
        first.join()
        Still(item, small?.picture, small?.backdrop, full = false, settled = true, turn = turn)
    } else {
        first.cancel()
        // the blur of the small picture is as good, and its pixels are cheaper to get
        val blur = small?.backdrop
        if (blur != null) Still(item, full.asImageBitmap(), blur, full = true, turn = turn) else still(item, full, full = true, turn)
    }
}

internal suspend fun still(item: MediaItem, bitmap: Bitmap, full: Boolean, turn: Int): Still =
    Still(item, bitmap.asImageBitmap(), if (fillsScreen(bitmap.width, bitmap.height)) null else backdropOf(bitmap), full, turn = turn)

/** The same picture turned to [turn] without asking the NAS; a little soft when it stood and lies now. */
internal suspend fun Still.turnedTo(images: Images, turn: Int): Still? {
    val from = picture?.asAndroidBitmap() ?: return null
    val spun = quiet { images.spin(from, turn - this.turn) } ?: return null
    return still(item, Pictures.hardware(spun), full, turn)
}

/** A failure is "no picture"; being cancelled is not a failure. */
internal suspend fun <T : Any> quiet(block: suspend () -> T?): T? = try {
    block()
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    null
}

/** Close enough to 16:9 for the bars at the sides not to be seen. */
internal fun fillsScreen(width: Int, height: Int): Boolean = height > 0 && width * 100 / height in 174..182

private const val BLUR_WIDTH = 48
private const val BLUR_HEIGHT = 27

/**
 * The picture shrunk to 48x27, blurred and darkened there; stretched over the screen it looks like a costly blur, and the
 * graphics chip of the box only draws one more small bitmap.
 */
private suspend fun backdropOf(source: Bitmap): ImageBitmap? = withContext(Dispatchers.Default) {
    val soft = (if (source.config == Bitmap.Config.HARDWARE) source.copy(Bitmap.Config.ARGB_8888, false) else source) ?: return@withContext null
    val tiny = Bitmap.createBitmap(BLUR_WIDTH, BLUR_HEIGHT, Bitmap.Config.ARGB_8888)
    // the middle of the picture, cut to the shape of the screen
    val height = minOf(soft.height, soft.width * 9 / 16).coerceAtLeast(1)
    val width = minOf(soft.width, soft.height * 16 / 9).coerceAtLeast(1)
    val left = (soft.width - width) / 2
    val top = (soft.height - height) / 2
    Canvas(tiny).drawBitmap(soft, Rect(left, top, left + width, top + height), Rect(0, 0, BLUR_WIDTH, BLUR_HEIGHT), Paint(Paint.FILTER_BITMAP_FLAG))
    val pixels = IntArray(BLUR_WIDTH * BLUR_HEIGHT)
    tiny.getPixels(pixels, 0, BLUR_WIDTH, 0, 0, BLUR_WIDTH, BLUR_HEIGHT)
    tiny.setPixels(soften(pixels, BLUR_WIDTH, BLUR_HEIGHT), 0, BLUR_WIDTH, 0, 0, BLUR_WIDTH, BLUR_HEIGHT)
    tiny.asImageBitmap()
}

/** Blurs opaque [pixels] with three box passes (close to a Gaussian) and darkens them to [shade] of 256. */
internal fun soften(pixels: IntArray, width: Int, height: Int, radius: Int = 2, shade: Int = 110): IntArray {
    var from = pixels.copyOf()
    var to = IntArray(pixels.size)
    fun pass(horizontal: Boolean) {
        for (y in 0 until height) for (x in 0 until width) {
            var r = 0
            var g = 0
            var b = 0
            for (d in -radius..radius) {
                val sx = if (horizontal) (x + d).coerceIn(0, width - 1) else x
                val sy = if (horizontal) y else (y + d).coerceIn(0, height - 1)
                val c = from[sy * width + sx]
                r += c shr 16 and 0xFF
                g += c shr 8 and 0xFF
                b += c and 0xFF
            }
            val n = 2 * radius + 1
            to[y * width + x] = (0xFF shl 24) or (r / n shl 16) or (g / n shl 8) or (b / n)
        }
        val done = to
        to = from
        from = done
    }
    repeat(3) { pass(true); pass(false) }
    for (i in from.indices) {
        val c = from[i]
        from[i] = (0xFF shl 24) or ((c shr 16 and 0xFF) * shade shr 8 shl 16) or ((c shr 8 and 0xFF) * shade shr 8 shl 8) or ((c and 0xFF) * shade shr 8)
    }
    return from
}

/** One still, or two portrait ones side by side; always covers everything below it. */
@Composable
internal fun StillPicture(stills: List<Still>, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxSize().background(Palette.Bg), contentAlignment = Alignment.Center) {
        stills.firstOrNull()?.backdrop?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds) }
        val one = stills.singleOrNull()?.picture
        if (one != null) {
            // almost the shape of the screen: better to lose a few pixels than to show a dark line at the edge
            Image(one, null, Modifier.fillMaxSize(), contentScale = if (fillsScreen(one.width, one.height)) ContentScale.Crop else ContentScale.Fit)
        } else {
            Row(Modifier.fillMaxHeight(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                stills.forEach { still ->
                    still.picture?.let { p ->
                        Image(p, null, Modifier.fillMaxHeight().aspectRatio(p.width.toFloat() / p.height, matchHeightConstraintsFirst = true), contentScale = ContentScale.Fit)
                    }
                }
            }
        }
    }
}

/**
 * Shows [value] and dissolves to the next one in [millis] (0: at once). The old one stays below until the new one covers
 * it, so nothing dark shows through. A new value with the same [key] (the full picture after the small one) just replaces it.
 */
@Composable
internal fun <T : Any> Dissolve(value: T, key: (T) -> Any, millis: Int, content: @Composable (T) -> Unit) {
    var top by remember { mutableStateOf(value) }
    var below by remember { mutableStateOf<T?>(null) }
    val alpha = remember { Animatable(1f) }
    LaunchedEffect(value) {
        when {
            key(value) == key(top) -> {
                top = value
                if (alpha.value < 1f) alpha.animateTo(1f, tween(millis / 2))
            }
            millis > 0 -> {
                below = top
                alpha.snapTo(0f)
                top = value
                alpha.animateTo(1f, tween(millis))
            }
            else -> {
                top = value
                alpha.snapTo(1f)
            }
        }
        below = null
    }
    Box(Modifier.fillMaxSize()) {
        below?.let { content(it) }
        Box(Modifier.fillMaxSize().graphicsLayer { this.alpha = alpha.value }) { content(top) }
    }
}
