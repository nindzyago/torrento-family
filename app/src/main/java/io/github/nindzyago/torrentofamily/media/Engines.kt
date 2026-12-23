package io.github.nindzyago.torrentofamily.media

import android.content.Context
import android.media.MediaPlayer
import android.os.Handler
import android.view.Surface
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.MediaItem as PlayerItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.ffmpeg.FfmpegAudioRenderer
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory
import io.github.nindzyago.torrentofamily.data.Bytes

/** What an engine tells while it lives; always on the main thread, never after [Engine.close]. */
internal interface EngineEvents {
    /** The file is open and can be started. */
    fun onReady(durationMs: Long)
    /** Size as it must be shown. */
    fun onSize(width: Int, height: Int)
    /** The first picture is on the surface. */
    fun onPicture()
    fun onWaiting(waiting: Boolean)
    fun onEnded()
    /** This engine cannot go on: the format, the decoder or the network. */
    fun onFailed()
    /** The picture plays, but the box has no decoder for the sound. */
    fun onMute()
}

/** One open video in one player. Main thread only. */
internal interface Engine {
    val positionMs: Long
    fun surface(surface: Surface?)
    fun play()
    fun pause()
    fun seekTo(ms: Long)
    /**
     * Lets the player go. The returned work, if any, may take long (the system's player waits for its last read) and has
     * to be done on another thread before the next video opens.
     */
    fun close(): (() -> Unit)?
}

/**
 * Renderers with FFmpeg in front for sound only, as in Torrento Drive: this box plays AC-3 of camcorders and DVDs
 * silently with its own decoder. Pictures stay with the hardware.
 */
@OptIn(UnstableApi::class)
private class FfmpegAudioFirst(context: Context) : DefaultRenderersFactory(context) {
    override fun buildAudioRenderers(
        context: Context,
        extensionRendererMode: Int,
        mediaCodecSelector: MediaCodecSelector,
        enableDecoderFallback: Boolean,
        audioSink: AudioSink,
        eventHandler: Handler,
        eventListener: AudioRendererEventListener,
        out: ArrayList<Renderer>,
    ) {
        out.add(FfmpegAudioRenderer(eventHandler, eventListener, audioSink))
        super.buildAudioRenderers(context, EXTENSION_RENDERER_MODE_OFF, mediaCodecSelector, enableDecoderFallback, audioSink, eventHandler, eventListener, out)
    }
}

/** The box registers its Motion JPEG decoder under another name than the one Media3 asks for. */
@OptIn(UnstableApi::class)
private val withMotionJpeg = MediaCodecSelector { mimeType, secure, tunneling ->
    val found = MediaCodecSelector.DEFAULT.getDecoderInfos(mimeType, secure, tunneling)
    if (found.isNotEmpty() || mimeType != MimeTypes.VIDEO_MJPEG) found
    else MediaCodecSelector.DEFAULT.getDecoderInfos("video/x-motion-jpeg", secure, tunneling).map {
        MediaCodecInfo.newInstance(
            it.name, MimeTypes.VIDEO_MJPEG, it.codecMimeType, it.capabilities,
            it.hardwareAccelerated, it.softwareOnly, it.vendor,
            /* forceDisableAdaptive = */ true, /* forceSecure = */ false,
        )
    }
}

/** The other half of a [Disguise]: tells the decoders what the track really is. */
@OptIn(UnstableApi::class)
private fun ExtractorsFactory.behind(disguise: Disguise) = ExtractorsFactory {
    createExtractors().map { reader ->
        object : Extractor by reader {
            override fun init(output: ExtractorOutput) = reader.init(object : ExtractorOutput by output {
                override fun track(id: Int, type: Int): TrackOutput = Unmasked(output.track(id, type), disguise)
            })
        }
    }.toTypedArray<Extractor>()
}

@OptIn(UnstableApi::class)
private class Unmasked(private val track: TrackOutput, private val disguise: Disguise) : TrackOutput {
    override fun format(format: Format) = track.format(
        if (disguise.read.isEmpty() || format.sampleMimeType != disguise.read) format
        else format.buildUpon().setSampleMimeType(disguise.real).setPcmEncoding(Format.NO_VALUE).build(),
    )

    override fun durationUs(durationUs: Long) = track.durationUs(durationUs)

    override fun sampleData(input: DataReader, length: Int, allowEndOfInput: Boolean, sampleDataPart: Int): Int =
        track.sampleData(input, length, allowEndOfInput, sampleDataPart)

    override fun sampleData(data: ParsableByteArray, length: Int, sampleDataPart: Int) = track.sampleData(data, length, sampleDataPart)

    override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) =
        track.sampleMetadata(timeUs, flags, size, offset, cryptoData)
}

@OptIn(UnstableApi::class)
internal class Media3Engine(
    context: Context,
    path: String,
    source: () -> Bytes,
    disguise: Disguise?,
    startMs: Long,
    private val events: EngineEvents,
) : Engine {
    private val player: ExoPlayer = build(context)
    private var ready = false

    private val listener = object : Player.Listener {
        override fun onPlaybackStateChanged(playbackState: Int) {
            when (playbackState) {
                Player.STATE_BUFFERING -> if (ready) events.onWaiting(true)
                Player.STATE_READY -> {
                    if (!ready) {
                        ready = true
                        events.onReady(player.duration.takeIf { it != C.TIME_UNSET } ?: 0L)
                    }
                    events.onWaiting(false)
                }
                Player.STATE_ENDED -> events.onEnded()
            }
        }

        override fun onTracksChanged(tracks: Tracks) {
            // an unknown picture codec is dropped without an error, and only the sound would play
            if (!tracks.isEmpty && !tracks.isTypeSelected(C.TRACK_TYPE_VIDEO)) events.onFailed()
        }

        override fun onVideoSizeChanged(videoSize: VideoSize) {
            if (videoSize.width > 0 && videoSize.height > 0) {
                events.onSize((videoSize.width * videoSize.pixelWidthHeightRatio).toInt(), videoSize.height)
            }
        }

        override fun onRenderedFirstFrame() = events.onPicture()

        override fun onPlayerError(error: PlaybackException) = events.onFailed()
    }

    init {
        player.addListener(listener)
        // camcorders start their groups of pictures without the mark that Media3 waits for
        val extractors = DefaultExtractorsFactory()
            .setTsExtractorFlags(DefaultTsPayloadReaderFactory.FLAG_ALLOW_NON_IDR_KEYFRAMES or DefaultTsPayloadReaderFactory.FLAG_ENABLE_HDMV_DTS_AUDIO_STREAMS)
        val item = PlayerItem.fromUri(NasDataSource.uri(path))
        player.setMediaSource(ProgressiveMediaSource.Factory(NasDataSource.Factory(source), if (disguise == null) extractors else extractors.behind(disguise)).createMediaSource(item), startMs)
        player.prepare()
    }

    override val positionMs: Long get() = player.currentPosition

    override fun surface(surface: Surface?) = player.setVideoSurface(surface)

    override fun play() = player.play()

    override fun pause() = player.pause()

    override fun seekTo(ms: Long) = player.seekTo(ms)

    override fun close(): (() -> Unit)? {
        player.removeListener(listener)
        player.release()
        return null
    }

    private companion object {
        fun build(context: Context): ExoPlayer {
            // the default would take up to 137 MB of a box that has 380 MB free
            val load = DefaultLoadControl.Builder()
                .setBufferDurationsMs(10_000, 20_000, 1_000, 2_000)
                .setTargetBufferBytes(32 * 1024 * 1024)
                .build()
            val renderers = FfmpegAudioFirst(context).setEnableDecoderFallback(true).setMediaCodecSelector(withMotionJpeg)
            return ExoPlayer.Builder(context, renderers)
                .setLoadControl(load)
                // a jump may land up to 2 s away on a whole picture: much faster than decoding everything before the exact place
                .setSeekParameters(SeekParameters(2_000_000, 2_000_000))
                .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
                .build()
        }
    }
}

/**
 * The player of the box itself. Behind it is Amlogic's reader, which opens what Media3 does not: MPEG-1, WMV, FLV, old AVI
 * and MOV. DVDs with AC-3 play with sound here; seen on the ZTE B866V2.
 */
internal class BoxEngine(file: Bytes, private val startMs: Long, private val events: EngineEvents) : Engine {
    private val player = MediaPlayer()
    private var prepared = false
    private var closed = false
    private var wanted = false
    /** Jumps come faster than the player makes them: only the last one is kept while one is on its way. */
    private var seeking = false
    private var target = startMs
    private var next = -1L

    init {
        player.setAudioAttributes(
            android.media.AudioAttributes.Builder()
                .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MOVIE)
                .build(),
        )
        player.setOnPreparedListener {
            if (closed) return@setOnPreparedListener
            prepared = true
            events.onReady(it.duration.coerceAtLeast(0).toLong())
            // events may have closed this engine
            if (closed) return@setOnPreparedListener
            if (startMs > 0) jump(startMs)
            if (wanted) it.start()
        }
        player.setOnVideoSizeChangedListener { _, width, height -> if (!closed && width > 0 && height > 0) events.onSize(width, height) }
        player.setOnSeekCompleteListener {
            if (closed) return@setOnSeekCompleteListener
            seeking = false
            if (next >= 0) jump(next.also { next = -1 }) else events.onWaiting(false)
        }
        player.setOnInfoListener { _, what, _ ->
            if (!closed) when (what) {
                MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START -> events.onPicture()
                MediaPlayer.MEDIA_INFO_BUFFERING_START -> events.onWaiting(true)
                MediaPlayer.MEDIA_INFO_BUFFERING_END -> events.onWaiting(false)
                // without these two it would quietly go on with one half of the video
                MediaPlayer.MEDIA_INFO_VIDEO_NOT_PLAYING -> events.onFailed()
                MediaPlayer.MEDIA_INFO_AUDIO_NOT_PLAYING -> events.onMute()
            }
            true
        }
        player.setOnCompletionListener { if (!closed) events.onEnded() }
        player.setOnErrorListener { _, _, _ ->
            if (!closed) events.onFailed()
            true
        }
        try {
            player.setDataSource(NasMediaDataSource(file))
            player.prepareAsync()
        } catch (e: Exception) {
            // nobody would get this object to close it
            player.release()
            throw e
        }
    }

    override val positionMs: Long
        get() = if (!prepared || seeking || closed) target else safely(target) { player.currentPosition.toLong() }

    override fun surface(surface: Surface?) {
        if (!closed) safely(Unit) { player.setSurface(surface) }
    }

    override fun play() {
        wanted = true
        if (prepared && !closed) safely(Unit) { player.start() }
    }

    override fun pause() {
        wanted = false
        if (prepared && !closed) safely(Unit) { if (player.isPlaying) player.pause() }
    }

    override fun seekTo(ms: Long) {
        target = ms
        if (!prepared || closed) return
        if (seeking) next = ms else jump(ms)
    }

    private fun jump(ms: Long) {
        target = ms
        seeking = true
        events.onWaiting(true)
        safely(Unit) { player.seekTo(ms, MediaPlayer.SEEK_CLOSEST_SYNC) }
    }

    /** This player throws when it is asked at a wrong moment, for example after an error it has not told about yet. */
    private inline fun <T> safely(otherwise: T, block: () -> T): T = try {
        block()
    } catch (e: IllegalStateException) {
        otherwise
    }

    override fun close(): () -> Unit {
        closed = true
        return { player.release() }
    }
}
