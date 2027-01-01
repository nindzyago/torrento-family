package io.github.nindzyago.torrentofamily.media

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.Matrix
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Arithmetic of picture sizes, apart from Android so that it can be tested. */
internal object Fit {
    /** Size that covers a box completely; never larger than the picture itself. */
    fun cover(w: Int, h: Int, boxW: Int, boxH: Int): Pair<Int, Int> =
        scaled(w, h, max(boxW.toDouble() / w, boxH.toDouble() / h))

    /** Size that fits into a box; never larger than the picture itself. */
    fun inside(w: Int, h: Int, boxW: Int, boxH: Int): Pair<Int, Int> =
        scaled(w, h, min(boxW.toDouble() / w, boxH.toDouble() / h))

    private fun scaled(w: Int, h: Int, by: Double): Pair<Int, Int> {
        if (by >= 1) return w to h
        return (w * by).roundToInt().coerceAtLeast(1) to (h * by).roundToInt().coerceAtLeast(1)
    }

    /** How much a decoder may shrink by halves so that the picture stays at least [toW] wide and [toH] high. */
    fun sample(w: Int, h: Int, toW: Int, toH: Int): Int {
        var sample = 1
        while (w / (sample * 2) >= toW && h / (sample * 2) >= toH) sample *= 2
        return sample
    }

    /**
     * Cameras put a 3:2 or 16:9 picture into a 4:3 preview with black bars. The part without them: x, y, width, height.
     * [fullW] and [fullH] is the size of the real picture (any scale), 0 when unknown.
     */
    fun withoutBars(w: Int, h: Int, fullW: Int, fullH: Int): IntArray {
        val all = intArrayOf(0, 0, w, h)
        if (w <= 0 || h <= 0 || fullW <= 0 || fullH <= 0) return all
        // one lies, the other stands: the size belongs to the turned picture and says nothing about bars
        if ((fullW > fullH) != (w > h) && fullW != fullH && w != h) return all
        val real = fullW.toDouble() / fullH
        val shown = w.toDouble() / h
        // one more pixel on each side: the edge of a bar is blurred by the compression
        return when {
            real > shown * 1.02 -> {
                val inner = (w / real).toInt() - 2
                if (inner < 8) all else intArrayOf(0, (h - inner) / 2, w, inner)
            }
            real < shown / 1.02 -> {
                val inner = (h * real).toInt() - 2
                if (inner < 8) all else intArrayOf((w - inner) / 2, 0, inner, h)
            }
            else -> all
        }
    }

    /** EXIF orientations 5..8 lie on their side. */
    fun turned(orientation: Int) = orientation in 5..8
}

/** Decoding for a box with little memory: nothing is ever unpacked larger than it will be shown (by a factor of two). */
internal object Pictures {
    private const val JPEG_QUALITY = 82

    /**
     * Decodes [data] from [start]. [orientation] 1..8 is applied here and the picture's own tag is ignored; 0 leaves it
     * to the decoder. [size] gets width and height as seen by the viewer and returns the wanted ones.
     * Null when the data is not a picture; a broken file shows as far as it goes.
     */
    fun decode(data: ByteArray, start: Int, orientation: Int, hardware: Boolean, size: (Int, Int) -> Pair<Int, Int>): Bitmap? =
        if (orientation == 0) decodeWhole(data, start, hardware, size)
        else decodeTurned(data, start, orientation, 0, 0, size)?.let { if (hardware) hardware(it) else it }

    private fun decodeWhole(data: ByteArray, start: Int, hardware: Boolean, size: (Int, Int) -> Pair<Int, Int>): Bitmap? = runCatching {
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(data, start, data.size - start))) { decoder, info, _ ->
            val (w, h) = size(info.size.width, info.size.height)
            decoder.setTargetSize(w, h)
            decoder.allocator = if (hardware) ImageDecoder.ALLOCATOR_HARDWARE else ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.setOnPartialImageListener { true }
        }
    }.getOrNull()

    /** The small picture inside a photo, without black bars. [fullW] and [fullH] as in [Fit.withoutBars]. */
    fun decodePreview(data: ByteArray, start: Int, orientation: Int, fullW: Int, fullH: Int, size: (Int, Int) -> Pair<Int, Int>): Bitmap? =
        decodeTurned(data, start, orientation, fullW, fullH, size)

    private fun decodeTurned(data: ByteArray, start: Int, orientation: Int, fullW: Int, fullH: Int, size: (Int, Int) -> Pair<Int, Int>): Bitmap? {
        val length = data.size - start
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(data, start, length, options)
        if (options.outWidth <= 0 || options.outHeight <= 0) return null
        val turned = Fit.turned(orientation)
        // sizes of the picture as it is stored: the wish is turned back
        fun wanted(w: Int, h: Int): Pair<Int, Int> =
            if (turned) size(h, w).let { (a, b) -> b to a } else size(w, h)

        val (roughW, roughH) = wanted(options.outWidth, options.outHeight)
        options.inJustDecodeBounds = false
        options.inSampleSize = Fit.sample(options.outWidth, options.outHeight, roughW, roughH)
        val raw = BitmapFactory.decodeByteArray(data, start, length, options) ?: return null
        val (x, y, w, h) = Fit.withoutBars(raw.width, raw.height, fullW, fullH)
        val (toW, toH) = wanted(w, h)
        val matrix = Matrix().apply {
            setScale(toW.toFloat() / w, toH.toFloat() / h)
            postConcat(orient(orientation))
        }
        // raw may be the very same object when there was nothing to change
        return Bitmap.createBitmap(raw, x, y, w, h, matrix, true).also { if (it !== raw) raw.recycle() }
    }

    private fun orient(orientation: Int) = Matrix().apply {
        when (orientation) {
            2 -> setScale(-1f, 1f)
            3 -> setRotate(180f)
            4 -> setScale(1f, -1f)
            5 -> { setRotate(90f); postScale(-1f, 1f) }
            6 -> setRotate(90f)
            7 -> { setRotate(270f); postScale(-1f, 1f) }
            8 -> setRotate(270f)
        }
    }

    /** A copy turned by [quarters] clockwise; the picture itself when there is nothing to turn. */
    fun spin(bitmap: Bitmap, quarters: Int): Bitmap =
        if (quarters.mod(4) == 0) bitmap
        else Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, Matrix().apply { setRotate(90f * quarters.mod(4)) }, true)

    /**
     * Moves a picture into the memory of the graphics chip, where it is drawn without another copy; [bitmap] is of no
     * use afterwards. When that does not work, it comes back as it was.
     */
    fun hardware(bitmap: Bitmap): Bitmap {
        if (bitmap.config == Bitmap.Config.HARDWARE) return bitmap
        val moved = runCatching { bitmap.copy(Bitmap.Config.HARDWARE, false) }.getOrNull() ?: return bitmap
        bitmap.recycle()
        return moved
    }

    fun jpeg(bitmap: Bitmap): ByteArray =
        ByteArrayOutputStream(48 * 1024).also { bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, it) }.toByteArray()
}
