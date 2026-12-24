package io.github.nindzyago.torrentofamily.media

import android.graphics.Bitmap
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Build
import java.nio.ByteBuffer

/** One whole picture of a video, still packed, as the core has cut it out (rust/src/keyframe.rs). */
internal class KeyFrame(
    val mime: String,
    /** clockwise, in quarters */
    val turns: Int,
    val width: Int,
    val height: Int,
    /** as shown, before the turn */
    val shownWidth: Int,
    val shownHeight: Int,
    /** headers of the stream at the start of [data], the picture behind them */
    val configSize: Int,
    val start: Int,
    val data: ByteArray,
) {
    /** Size of the small picture, before the turn, that fits into a box once turned. */
    fun fitted(boxW: Int, boxH: Int): Pair<Int, Int> =
        if (turns % 2 == 0) Fit.inside(shownWidth, shownHeight, boxW, boxH) else Fit.inside(shownWidth, shownHeight, boxH, boxW)

    companion object {
        private const val HEAD = 14

        fun of(b: ByteArray): KeyFrame? {
            fun short(i: Int) = (b[i].toInt() and 0xFF shl 8) or (b[i + 1].toInt() and 0xFF)
            if (b.size <= HEAD) return null
            val config = (short(10) shl 16) or short(12)
            val mime = when (b[0].toInt()) {
                1 -> "video/avc"
                2 -> "video/hevc"
                else -> return null
            }
            if (config <= 0 || config >= b.size - HEAD) return null
            return KeyFrame(mime, b[1].toInt() and 3, short(2), short(4), short(6), short(8), config, HEAD, b)
        }

        /** Whether the core can look for one: it knows only this family of files. */
        fun possible(path: String) = path.substringAfterLast('.', "").lowercase() in setOf("mp4", "mov", "m4v", "lrf", "3gp")
    }
}

/**
 * Unpacks a [KeyFrame] with the video chip. MediaMetadataRetriever does it with the slow processor, and paints all eight
 * million pixels of a 4K picture before it makes it small. Only under [Decoder.still].
 */
internal object StillDecoder {
    private const val WAIT_US = 10_000L
    private const val LIMIT_NS = 2_500_000_000L

    private val codecs by lazy { MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter { !it.isEncoder } }

    /** Null when this box cannot do it: take another way then. [stop] is asked all the time. */
    fun decode(frame: KeyFrame, boxW: Int, boxH: Int, chip: Boolean = true, stop: () -> Boolean): Bitmap? {
        val name = codecs.firstOrNull { it.knows(frame) && it.isChip() == chip }?.name ?: return null
        val codec = MediaCodec.createByCodecName(name)
        try {
            val format = MediaFormat.createVideoFormat(frame.mime, frame.width, frame.height)
            format.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            format.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, frame.data.size)
            // an array of its own: the system overlooks that a slice starts further inside
            format.setByteBuffer("csd-0", ByteBuffer.wrap(frame.data.copyOfRange(frame.start, frame.start + frame.configSize)))
            codec.configure(format, null, null, 0)
            codec.start()
            return run(codec, frame, boxW, boxH, stop)
        } finally {
            runCatching { codec.stop() }
            codec.release()
        }
    }

    private fun run(codec: MediaCodec, frame: KeyFrame, boxW: Int, boxH: Int, stop: () -> Boolean): Bitmap? {
        val until = System.nanoTime() + LIMIT_NS
        val from = frame.start + frame.configSize
        val size = frame.data.size - from
        // the picture, then the end: without it a decoder waits for the pictures that follow
        var sent = 0
        val info = MediaCodec.BufferInfo()
        while (System.nanoTime() < until && !stop()) {
            if (sent < 2) {
                val i = codec.dequeueInputBuffer(if (sent == 0) WAIT_US else 0)
                if (i >= 0) {
                    if (sent == 0) {
                        val input = codec.getInputBuffer(i) ?: return null
                        if (input.capacity() < size) return null
                        input.clear()
                        input.put(frame.data, from, size)
                        codec.queueInputBuffer(i, 0, size, 0, MediaCodec.BUFFER_FLAG_KEY_FRAME)
                    } else {
                        codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                    }
                    sent++
                }
            }
            val out = codec.dequeueOutputBuffer(info, WAIT_US)
            if (out < 0) continue
            if (info.size > 0) {
                val image = codec.getOutputImage(out) ?: return null
                return image.use { Shrink.bitmap(it, codec.getOutputFormat(out), frame, boxW, boxH) }
            }
            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return null
            codec.releaseOutputBuffer(out, false)
        }
        return null
    }

    private fun MediaCodecInfo.knows(frame: KeyFrame): Boolean {
        if (name.endsWith(".secure") || supportedTypes.none { it.equals(frame.mime, ignoreCase = true) }) return false
        return getCapabilitiesForType(frame.mime).videoCapabilities?.isSizeSupported(frame.width, frame.height) == true
    }

    private fun MediaCodecInfo.isChip() =
        if (Build.VERSION.SDK_INT >= 29) isHardwareAccelerated else !name.startsWith("OMX.google.") && !name.startsWith("c2.android.")
}

/** Makes a picture of a decoder small while it takes it over: only the pixels that count are ever looked at. */
internal object Shrink {
    fun bitmap(image: Image, format: MediaFormat, frame: KeyFrame, boxW: Int, boxH: Int): Bitmap? {
        val wide = when (image.format) {
            ImageFormat.YUV_420_888 -> 1
            ImageFormat.YCBCR_P010 -> 2
            else -> return null
        }
        val transfer = format.getInteger(MediaFormat.KEY_COLOR_TRANSFER, 0)
        if (transfer == MediaFormat.COLOR_TRANSFER_HLG || transfer == MediaFormat.COLOR_TRANSFER_ST2084) return null
        val crop = image.cropRect
        val (w, h) = frame.fitted(boxW, boxH)
        val planes = image.planes.map { Plane(it.buffer, it.rowStride, it.pixelStride, wide - 1) }
        val full = format.getInteger(MediaFormat.KEY_COLOR_RANGE, 0) == MediaFormat.COLOR_RANGE_FULL
        val standard = format.getInteger(MediaFormat.KEY_COLOR_STANDARD, 0)
        val old = standard == MediaFormat.COLOR_STANDARD_BT601_PAL || standard == MediaFormat.COLOR_STANDARD_BT601_NTSC ||
            (standard == 0 && frame.height < 720 && frame.width < 1280)
        val pixels = pixels(planes, crop.left, crop.top, crop.width(), crop.height(), w, h, full, old)
        val lying = Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888)
        if (frame.turns == 0) return lying
        return Bitmap.createBitmap(lying, 0, 0, w, h, Matrix().apply { setRotate(90f * frame.turns) }, true).also { if (it !== lying) lying.recycle() }
    }

    /** [skip]: the lower byte of a value that comes first, with more than 8 bits. */
    class Plane(val data: ByteBuffer, val row: Int, val step: Int, val skip: Int)

    /**
     * The average of up to 16 points for every pixel of the small picture; of the colour, which has half the size, one point.
     * [full]: the values use all 256 steps, [old]: the colours of pictures before HD.
     */
    fun pixels(planes: List<Plane>, left: Int, top: Int, srcW: Int, srcH: Int, w: Int, h: Int, full: Boolean, old: Boolean): IntArray {
        val out = IntArray(w * h)
        val (luma, blue, red) = planes
        val across = (srcW / w).coerceIn(1, 4)
        val down = (srcH / h).coerceIn(1, 4)
        val xs = IntArray(w * across) { (left + ((it + 0.5) * srcW / (w * across)).toInt().coerceAtMost(srcW - 1)) * luma.step + luma.skip }
        val colour = IntArray(w) { (left + ((it + 0.5) * srcW / w).toInt().coerceAtMost(srcW - 1)) / 2 }
        val line = ByteArray((left + srcW) * luma.step)
        val blues = ByteArray(((left + srcW + 1) / 2) * blue.step)
        val reds = ByteArray(((left + srcW + 1) / 2) * red.step)
        val sums = IntArray(w)
        // in 1/1024
        val gain = if (full) 1024 else 1192
        val black = if (full) 0 else 16
        val wide = if (full) 1.0 else 255.0 / 224
        val rv = ((if (old) 1.402 else 1.5748) * wide * 1024).toInt()
        val gu = ((if (old) 0.3441 else 0.1873) * wide * 1024).toInt()
        val gv = ((if (old) 0.7141 else 0.4681) * wide * 1024).toInt()
        val bu = ((if (old) 1.772 else 1.8556) * wide * 1024).toInt()
        val points = across * down
        for (y in 0 until h) {
            sums.fill(0)
            for (d in 0 until down) {
                val sy = top + ((y * down + d + 0.5) * srcH / (h * down)).toInt().coerceAtMost(srcH - 1)
                read(luma, sy, line)
                var i = 0
                for (x in 0 until w) {
                    var sum = 0
                    for (a in 0 until across) sum += line[xs[i++]].toInt() and 0xFF
                    sums[x] += sum
                }
            }
            val cy = (top + ((y + 0.5) * srcH / h).toInt().coerceAtMost(srcH - 1)) / 2
            read(blue, cy, blues)
            read(red, cy, reds)
            for (x in 0 until w) {
                val l = (sums[x] / points - black) * gain
                val u = (blues[colour[x] * blue.step + blue.skip].toInt() and 0xFF) - 128
                val v = (reds[colour[x] * red.step + red.skip].toInt() and 0xFF) - 128
                val r = (l + rv * v + 512 shr 10).coerceIn(0, 255)
                val g = (l - gu * u - gv * v + 512 shr 10).coerceIn(0, 255)
                val b = (l + bu * u + 512 shr 10).coerceIn(0, 255)
                out[y * w + x] = -0x1000000 or (r shl 16) or (g shl 8) or b
            }
        }
        return out
    }

    private fun read(plane: Plane, row: Int, into: ByteArray) {
        val at = row * plane.row
        // the last row may end with its last value
        val n = minOf(into.size, plane.data.limit() - at)
        if (n <= 0) return
        plane.data.position(at)
        plane.data.get(into, 0, n)
    }
}
