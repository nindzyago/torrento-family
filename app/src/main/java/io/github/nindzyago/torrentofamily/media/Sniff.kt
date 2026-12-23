package io.github.nindzyago.torrentofamily.media

import io.github.nindzyago.torrentofamily.data.Bytes
import io.github.nindzyago.torrentofamily.data.take

enum class Container { Mp4, Mkv, Avi, Ts, Ps, MpegVideo, Asf, Flv, Dv, Unknown }

/**
 * Media3 can play these, but its readers do not know the old names and drop the track without a word. So the header is read
 * with [patches] (place in the file to byte), and the reader's idea of the track, [read], is put right to [real].
 */
data class Disguise(val patches: Map<Long, Byte>, val read: String = "", val real: String = "")

/** What a video file really is. Extensions lie: an .mpg may be MPEG-1 or MPEG-2, an .avi may hold anything. */
data class VideoType(
    val container: Container,
    /** four letters of the video codec, null when the start of the file does not tell */
    val codec: String? = null,
    /** 192-byte packets of a camcorder */
    val bdav: Boolean = false,
    val mpeg1: Boolean = false,
    val durationMs: Long = 0,
    /** as stored, before the rotation */
    val width: Int = 0,
    val height: Int = 0,
    val rotation: Int = 0,
    /** of an AVI: the number of its sound format, 0 when unknown */
    val sound: Int = 0,
    val disguise: Disguise? = null,
) {
    /** Nothing on the box decodes these: Final Cut's ProRes, tapes in DV, DivX 3. */
    val unsupported: Boolean get() = container == Container.Dv || codec?.lowercase() in NO_DECODER

    /** Media3 cannot read it at all. */
    val onlyBoxPlayer: Boolean get() = container == Container.Asf || container == Container.MpegVideo || mpeg1

    /**
     * The player of the box goes first: it reads old formats that Media3 does not know or knows only in part. Not for a
     * camcorder: that has AC-3 sound, which the box plays silently and without a word, while Media3 has FFmpeg for it.
     */
    val needsBoxPlayer: Boolean
        get() = onlyBoxPlayer || when (container) {
            Container.Ps, Container.Flv -> true
            // the box refuses Motion JPEG whatever its sound is: its reader and its decoder call it by different names
            Container.Avi -> codec?.lowercase() != "mjpg" && (codec?.lowercase() !in MEDIA3_AVI || sound !in MEDIA3_SOUND)
            Container.Mp4 -> codec?.lowercase() in OLD_QUICKTIME
            else -> false
        }

    private companion object {
        val NO_DECODER = setOf(
            "apch", "apcn", "apcs", "apco", "ap4h", "ap4x", "aprn", "aprh",
            "dvsd", "dvhd", "dvsl", "dv25", "dv50", "dvc ", "dvcp", "dvpp", "dv5n", "dv5p", "dvhp", "dvhq", "dvh5", "dvh6", "cdvc",
            "div3", "div4", "div5", "div6",
        )
        val MEDIA3_AVI = setOf("xvid", "divx", "dx50", "fmp4", "mp4v", "h264", "avc1", "x264")
        /** unknown, PCM, A-law, mu-law, MP3, AAC, AC-3, DTS */
        val MEDIA3_SOUND = setOf(0, 1, 6, 7, 0x55, 0xFF, 0x2000, 0x2001)
        val OLD_QUICKTIME = setOf("mjpa", "mjpb", "svq1", "svq3", "cvid", "rle ", "mpeg", "mp1v", "m1v ")
    }
}

/** Recognises a video by its first bytes. */
object Sniff {
    const val HEAD = 4096
    /** cameras leave room in front of the description of the sound */
    private const val AVI_HEAD = 64 * 1024

    /** Reads a little from [file]; blocks. MP4 and MOV are followed to their index, which may lie at the end. */
    fun type(file: Bytes): VideoType {
        var type = head(file.take(0, HEAD))
        if (type.container == Container.Avi) type = head(file.take(0, AVI_HEAD))
        if (type.container == Container.Mp4) return runCatching { Mp4Index(file).read() }.getOrNull() ?: type
        // of an AVI over 2 GB Media3 would play only the first part
        if (type.container == Container.Avi && file.size > 2_000_000_000L && !type.unsupported) return type.copy(codec = null)
        return type
    }

    internal fun head(b: ByteArray): VideoType {
        fun byte(i: Int) = if (i < b.size) b[i].toInt() and 0xFF else -1
        fun word(i: Int) = if (i + 4 <= b.size) String(b, i, 4, Charsets.ISO_8859_1) else ""
        fun packets(first: Int, step: Int) = (0 until 4).all { byte(first + it * step) == 0x47 }
        val start = if (byte(0) == 0 && byte(1) == 0 && byte(2) == 1) byte(3) else -1
        return when {
            word(4) in MP4_BOXES -> VideoType(Container.Mp4)
            byte(0) == 0x1A && byte(1) == 0x45 && byte(2) == 0xDF && byte(3) == 0xA3 -> VideoType(Container.Mkv)
            word(0) == "RIFF" && word(8).startsWith("AVI") -> avi(b)
            // a Video CD file: MPEG-1 in a wrapper
            word(0) == "RIFF" && word(8) == "CDXA" -> VideoType(Container.Ps, mpeg1 = true)
            start == 0xBA -> VideoType(Container.Ps, mpeg1 = byte(4) and 0xF0 == 0x20)
            start == 0xB3 -> VideoType(Container.MpegVideo)
            byte(0) == 0x30 && byte(1) == 0x26 && byte(2) == 0xB2 && byte(3) == 0x75 -> VideoType(Container.Asf)
            word(0).startsWith("FLV") -> VideoType(Container.Flv)
            byte(0) == 0x1F && byte(1) == 0x07 && byte(2) == 0 -> VideoType(Container.Dv)
            packets(0, 188) -> VideoType(Container.Ts)
            packets(4, 192) -> VideoType(Container.Ts, bdav = true)
            else -> VideoType(Container.Unknown)
        }
    }

    /** The first picture and the first sound stream: "strh" says what kind of stream it is, "strf" names the codec. */
    private fun avi(b: ByteArray): VideoType {
        var at = 12
        var kind = ""
        var header = 0
        var found = VideoType(Container.Avi)
        while (at + 8 <= b.size) {
            val name = String(b, at, 4, Charsets.ISO_8859_1)
            val size = int32le(b, at + 4)
            val body = at + 8
            when (name) {
                "LIST" -> {
                    if (body + 4 <= b.size && String(b, body, 4, Charsets.ISO_8859_1) == "movi") break
                    // step inside
                    at = body + 4
                    continue
                }
                "strh" -> if (body + 8 <= b.size) {
                    kind = String(b, body, 4, Charsets.ISO_8859_1)
                    header = body
                    // sound and picture of a tape in one stream: always DV
                    if (kind == "iavs") return VideoType(Container.Avi, "dvsd")
                }
                "strf" -> if (kind == "vids" && found.codec == null && body + 20 <= b.size) {
                    found = found.copy(
                        codec = String(b, body + 16, 4, Charsets.ISO_8859_1),
                        width = int32le(b, body + 4).coerceAtLeast(0),
                        height = kotlin.math.abs(int32le(b, body + 8)),
                    )
                } else if (kind == "auds" && found.sound == 0 && body + 2 <= b.size) {
                    val sound = (b[body].toInt() and 0xFF) or (b[body + 1].toInt() and 0xFF shl 8)
                    found = found.copy(sound = sound, disguise = plainSound(b, sound, header, body))
                }
            }
            if (size < 0) break
            at = body + size + (size and 1)
        }
        return found
    }

    /** Telephone sound of old Sony cameras: the reader takes it for plain PCM of 8 bits, which has the same size. */
    private fun plainSound(b: ByteArray, sound: Int, header: Int, format: Int): Disguise? {
        val patches = HashMap<Long, Byte>()
        val real = when (sound) {
            1 -> ""
            6 -> "audio/g711-alaw"
            7 -> "audio/g711-mlaw"
            else -> return null
        }
        if (sound != 1) {
            patches[format.toLong()] = 1
            patches[format + 1L] = 0
        }
        // no size of a sample: the length would be taken for a number of chunks, and the sound would run away from the picture
        val size = header + 44
        if (size + 4 <= b.size && int32le(b, size) == 0) patches[size.toLong()] = 1
        return if (patches.isEmpty()) null else Disguise(patches, if (real.isEmpty()) "" else "audio/raw", real)
    }

    /**
     * The first picture of a Motion JPEG video inside its first bytes, as start and end; null when it is not there whole.
     * Old cameras made hundreds of such clips, and this needs no video decoder at all.
     */
    internal fun firstJpeg(b: ByteArray): IntRange? {
        var at = 12
        while (at + 10 < b.size) {
            // "00dc" and "00db" are pictures of stream 0
            if (b[at] == '0'.code.toByte() && b[at + 1] == '0'.code.toByte() && b[at + 2] == 'd'.code.toByte() &&
                (b[at + 3] == 'c'.code.toByte() || b[at + 3] == 'b'.code.toByte()) &&
                b[at + 8] == 0xFF.toByte() && b[at + 9] == 0xD8.toByte()
            ) {
                val size = int32le(b, at + 4)
                return if (size in 100..b.size - at - 8) at + 8 until at + 8 + size else null
            }
            at++
        }
        return null
    }

    /** Where the first JPEG of a MOV starts: cameras put the pictures right behind the first header. Its end does not matter. */
    internal fun anyJpeg(b: ByteArray): Int =
        (0 until b.size - 3).firstOrNull { b[it] == 0xFF.toByte() && b[it + 1] == 0xD8.toByte() && b[it + 2] == 0xFF.toByte() } ?: -1

    private fun int32le(b: ByteArray, i: Int) =
        (b[i].toInt() and 0xFF) or (b[i + 1].toInt() and 0xFF shl 8) or (b[i + 2].toInt() and 0xFF shl 16) or (b[i + 3].toInt() shl 24)

    private val MP4_BOXES = setOf("ftyp", "moov", "mdat", "wide", "free", "skip", "pnot")
}

/**
 * Finds the picture track in the index of an MP4 or MOV: codec, length, size and rotation. Players would tell all this
 * later, but the choice of the player, of the light copy and of the surface has to be made before.
 */
internal class Mp4Index(private val file: Bytes) {
    private class Box(val type: String, val start: Long, val end: Long)

    private var durationMs = 0L
    private var codec: String? = null
    private var width = 0
    private var height = 0
    private var rotation = 0
    private var disguise: Disguise? = null

    /** Null when there is no index: not an MP4, or a recording that was cut off. */
    fun read(): VideoType? {
        val moov = find(0, file.size, "moov") ?: return null
        children(moov.start, moov.end) { box ->
            when (box.type) {
                "mvhd" -> length(box)
                "trak" -> if (codec == null) track(box)
            }
        }
        return VideoType(Container.Mp4, codec, durationMs = durationMs, width = width, height = height, rotation = rotation, disguise = disguise)
    }

    private fun length(box: Box) {
        val b = file.take(box.start, 32)
        val long = b[0].toInt() == 1
        val scale = int(b, if (long) 20 else 12).toLong() and 0xFFFFFFFFL
        val units = if (long) (int(b, 24).toLong() shl 32) or (int(b, 28).toLong() and 0xFFFFFFFFL) else int(b, 16).toLong() and 0xFFFFFFFFL
        if (scale > 0 && units > 0 && units != 0xFFFFFFFFL) durationMs = units * 1000 / scale
    }

    private fun track(trak: Box) {
        val mdia = find(trak.start, trak.end, "mdia") ?: return
        val hdlr = find(mdia.start, mdia.end, "hdlr") ?: return
        if (word(file.take(hdlr.start, 12), 8) != "vide") return
        val minf = find(mdia.start, mdia.end, "minf") ?: return
        val stbl = find(minf.start, minf.end, "stbl") ?: return
        val stsd = find(stbl.start, stbl.end, "stsd") ?: return
        val entry = file.take(stsd.start, 16)
        if (entry.size < 16) return
        codec = word(entry, 12)
        // Motion JPEG of old cameras: the reader takes it for H.263, which is described the same way
        if (codec == "jpeg") {
            disguise = Disguise("H263".withIndex().associate { (i, c) -> stsd.start + 12 + i to c.code.toByte() }, "video/3gpp", "video/mjpeg")
        }
        val tkhd = find(trak.start, trak.end, "tkhd") ?: return
        val b = file.take(tkhd.start, 96)
        val matrix = if (b[0].toInt() == 1) 52 else 40
        if (b.size < matrix + 44) return
        width = int(b, matrix + 36) ushr 16
        height = int(b, matrix + 40) ushr 16
        rotation = rotation(int(b, matrix), int(b, matrix + 4), int(b, matrix + 12), int(b, matrix + 16))
    }

    private fun rotation(a: Int, b: Int, c: Int, d: Int): Int = when {
        a == 0 && d == 0 && b > 0 && c < 0 -> 90
        a == 0 && d == 0 && b < 0 && c > 0 -> 270
        a < 0 && d < 0 && b == 0 && c == 0 -> 180
        else -> 0
    }

    private fun find(from: Long, to: Long, type: String): Box? {
        children(from, to) { if (it.type == type) return it }
        return null
    }

    /** Walks over the boxes between two places. A limit on their number keeps a damaged file from walking for ever. */
    private inline fun children(from: Long, to: Long, use: (Box) -> Unit) {
        var at = from
        var left = 1000
        while (at + 8 <= to && left-- > 0) {
            val head = file.take(at, 16)
            if (head.size < 8) return
            var size = int(head, 0).toLong() and 0xFFFFFFFFL
            var body = 8
            if (size == 1L) {
                if (head.size < 16) return
                size = (int(head, 8).toLong() shl 32) or (int(head, 12).toLong() and 0xFFFFFFFFL)
                body = 16
            } else if (size == 0L) {
                size = to - at
            }
            if (size < body) return
            use(Box(word(head, 4), at + body, minOf(at + size, to)))
            at += size
        }
    }

    private fun word(b: ByteArray, i: Int) = if (i + 4 <= b.size) String(b, i, 4, Charsets.ISO_8859_1) else ""

    private fun int(b: ByteArray, i: Int) =
        (b[i].toInt() shl 24) or (b[i + 1].toInt() and 0xFF shl 16) or (b[i + 2].toInt() and 0xFF shl 8) or (b[i + 3].toInt() and 0xFF)
}
