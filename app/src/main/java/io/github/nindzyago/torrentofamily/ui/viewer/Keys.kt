package io.github.nindzyago.torrentofamily.ui.viewer

import android.view.KeyEvent

internal enum class RemoteKey { Left, Right, Up, Down, Ok, Back, Next, Previous, PlayPause, Play, Pause, Forward, Rewind }

internal fun remoteKey(code: Int): RemoteKey? = when (code) {
    KeyEvent.KEYCODE_DPAD_LEFT -> RemoteKey.Left
    KeyEvent.KEYCODE_DPAD_RIGHT -> RemoteKey.Right
    KeyEvent.KEYCODE_DPAD_UP -> RemoteKey.Up
    KeyEvent.KEYCODE_DPAD_DOWN -> RemoteKey.Down
    KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER,
    KeyEvent.KEYCODE_SPACE, KeyEvent.KEYCODE_BUTTON_A -> RemoteKey.Ok
    KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE, KeyEvent.KEYCODE_BUTTON_B -> RemoteKey.Back
    KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_PAGE_UP -> RemoteKey.Next
    KeyEvent.KEYCODE_MEDIA_PREVIOUS, KeyEvent.KEYCODE_CHANNEL_DOWN, KeyEvent.KEYCODE_PAGE_DOWN -> RemoteKey.Previous
    KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> RemoteKey.PlayPause
    KeyEvent.KEYCODE_MEDIA_PLAY -> RemoteKey.Play
    KeyEvent.KEYCODE_MEDIA_PAUSE, KeyEvent.KEYCODE_MEDIA_STOP -> RemoteKey.Pause
    KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> RemoteKey.Forward
    KeyEvent.KEYCODE_MEDIA_REWIND -> RemoteKey.Rewind
    else -> null
}

/** What the arrows act on: the picture itself, the filmstrip, or the buttons under it. */
internal enum class Panel { Hidden, Strip, Actions }

/** What the viewer looks like when a key is pressed. */
internal data class Moment(
    /** a video that was started and has not ended: the arrows seek in it instead of turning pages */
    val inVideo: Boolean = false,
    val playing: Boolean = false,
    /** a photo is on the screen */
    val photo: Boolean = false,
    val panel: Panel = Panel.Hidden,
    /** the chosen button and how many there are */
    val action: Int = 0,
    val actions: Int = 0,
    val positionMs: Long = 0,
    /** 0 while the player does not know it yet */
    val durationMs: Long = 0,
    /** how many times the held key has repeated */
    val repeat: Int = 0,
)

internal sealed interface Act {
    /** Only shows the captions. */
    data object Wake : Act
    data class Step(val by: Int) : Act
    data class Seek(val toMs: Long) : Act
    data object Toggle : Act
    /** Turns the photo by a quarter. */
    data object Turn : Act
    data class Open(val panel: Panel) : Act
    data class Choose(val action: Int) : Act
    data class Press(val action: Int) : Act
    data object Leave : Act
}

private const val SEEK_MS = 10_000L
private const val FAST_SEEK_MS = 30_000L
/** Left this close to the start of a video means "the previous one". */
private const val START_MS = 2_000L

/**
 * All the keys of the viewer in one place. Left and right turn pages, and inside a running video they seek; half of the
 * videos here last 5 to 30 seconds, so a press that would seek past either end turns the page too.
 */
internal fun decide(key: RemoteKey, m: Moment): Act = when (key) {
    RemoteKey.Back -> if (m.panel != Panel.Hidden) Act.Open(Panel.Hidden) else Act.Leave
    // a key still held from the screen before, or held by mistake, must not start and stop the show in turns
    RemoteKey.Ok -> when {
        m.repeat > 0 -> Act.Wake
        m.panel == Panel.Actions && m.actions > 0 -> Act.Press(m.action.coerceIn(0, m.actions - 1))
        else -> Act.Toggle
    }
    RemoteKey.Down -> when {
        m.panel == Panel.Hidden -> Act.Open(Panel.Strip)
        m.repeat > 0 || m.actions == 0 -> Act.Open(m.panel)
        else -> Act.Open(Panel.Actions)
    }
    RemoteKey.Up -> when (m.panel) {
        Panel.Actions -> Act.Open(Panel.Strip)
        Panel.Strip -> Act.Open(Panel.Hidden)
        // in a running show the key only wakes the captions, and a held one must not spin the photo
        Panel.Hidden -> if (m.photo && !m.playing && m.repeat == 0) Act.Turn else Act.Wake
    }
    RemoteKey.Left -> sideways(-1, m)
    RemoteKey.Right -> sideways(1, m)
    RemoteKey.Next -> Act.Step(1)
    RemoteKey.Previous -> Act.Step(-1)
    RemoteKey.Forward -> if (m.inVideo && m.durationMs > 0) seek(FAST_SEEK_MS, m) else Act.Step(1)
    RemoteKey.Rewind -> if (m.inVideo && m.durationMs > 0) seek(-FAST_SEEK_MS, m) else Act.Step(-1)
    RemoteKey.PlayPause -> if (m.repeat > 0) Act.Wake else Act.Toggle
    RemoteKey.Play -> if (m.playing || m.repeat > 0) Act.Wake else Act.Toggle
    RemoteKey.Pause -> if (m.playing && m.repeat == 0) Act.Toggle else Act.Wake
}

private fun sideways(by: Int, m: Moment): Act = when {
    m.panel == Panel.Actions -> Act.Choose((m.action + by).coerceIn(0, (m.actions - 1).coerceAtLeast(0)))
    m.panel == Panel.Strip || !m.inVideo || m.durationMs <= 0 -> Act.Step(by)
    // a held key seeks and stops at the end: running over into the next video would be a surprise
    m.repeat == 0 && by > 0 && m.positionMs + SEEK_MS >= m.durationMs -> Act.Step(1)
    m.repeat == 0 && by < 0 && m.positionMs < START_MS -> Act.Step(-1)
    else -> seek(by * SEEK_MS * (1 + m.repeat / 5).coerceAtMost(6), m)
}

private fun seek(byMs: Long, m: Moment): Act =
    Act.Seek((m.positionMs + byMs).coerceIn(0L, (m.durationMs - 1000).coerceAtLeast(0L)))
