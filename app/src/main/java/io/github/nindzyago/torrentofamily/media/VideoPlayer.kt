package io.github.nindzyago.torrentofamily.media

import android.view.SurfaceView
import android.view.TextureView
import io.github.nindzyago.torrentofamily.data.MediaItem
import kotlinx.coroutines.flow.StateFlow

enum class VideoPhase {
    /** nothing is open */
    Idle,
    /** opening, or waiting for the NAS in the middle of the video */
    Loading,
    /** opened without starting */
    Ready,
    Playing,
    Paused,
    Ended,
    /** see [VideoState.error]; [VideoPlayer.open] tries again */
    Failed,
}

enum class VideoError {
    /** no player on this box can show it: a copy made on the Mac is needed */
    Unsupported,
    /** the NAS does not answer */
    Offline,
    /** the file is gone or may not be read */
    Missing,
}

data class VideoState(
    val phase: VideoPhase = VideoPhase.Idle,
    val positionMs: Long = 0,
    /** 0 while unknown */
    val durationMs: Long = 0,
    /** size of the picture as it must be shown, rotation already counted in; 0 while unknown */
    val width: Int = 0,
    val height: Int = 0,
    /**
     * 0, 90, 180 or 270: how the camera was held. Known before the first picture for MP4 and MOV. The video layer of
     * some TV boxes ignores it, so give clips with a rotation a TextureView instead of the SurfaceView.
     */
    val rotation: Int = 0,
    /** the first picture is on the surface: the still picture above it may go */
    val hasPicture: Boolean = false,
    val error: VideoError? = null,
)

/** Plays one video at a time. Every call comes from the main thread and returns at once. */
interface VideoPlayer {
    val state: StateFlow<VideoState>
    /** Where to draw. May be called before or after [open]; the last call wins. */
    fun attach(surface: SurfaceView)
    fun attach(texture: TextureView)
    /** Closes the previous video and opens [item]; without [play] it stops at [startMs] in [VideoPhase.Ready]. */
    fun open(item: MediaItem, startMs: Long, play: Boolean)
    fun play()
    fun pause()
    fun seekTo(ms: Long)
    /** Lets go of the decoder, the file and the surface. The player may be used again with [attach] and [open]. */
    fun release()
}
