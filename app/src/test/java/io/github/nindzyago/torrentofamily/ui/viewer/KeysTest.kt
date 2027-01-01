package io.github.nindzyago.torrentofamily.ui.viewer

import org.junit.Assert.assertEquals
import org.junit.Test

class KeysTest {
    private val photo = Moment(actions = 2)
    private val video = Moment(inVideo = true, playing = true, actions = 3, positionMs = 60_000, durationMs = 600_000)
    private val clip = Moment(inVideo = true, playing = true, actions = 1, positionMs = 3_000, durationMs = 8_000)

    @Test fun arrowsTurnPagesOfPhotos() {
        assertEquals(Act.Step(1), decide(RemoteKey.Right, photo))
        assertEquals(Act.Step(-1), decide(RemoteKey.Left, photo.copy(repeat = 9)))
    }

    @Test fun arrowsSeekInsideAVideo() {
        assertEquals(Act.Seek(70_000), decide(RemoteKey.Right, video))
        assertEquals(Act.Seek(50_000), decide(RemoteKey.Left, video.copy(playing = false)))
        assertEquals(Act.Seek(80_000), decide(RemoteKey.Right, video.copy(repeat = 5)))
        assertEquals(Act.Seek(120_000), decide(RemoteKey.Right, video.copy(repeat = 500)))
        assertEquals(Act.Seek(0), decide(RemoteKey.Left, video.copy(positionMs = 5_000)))
    }

    @Test fun pastTheEndIsTheNextOne() {
        assertEquals(Act.Step(1), decide(RemoteKey.Right, clip))
        assertEquals(Act.Seek(0), decide(RemoteKey.Left, clip))
        assertEquals(Act.Step(-1), decide(RemoteKey.Left, clip.copy(positionMs = 1_000)))
    }

    @Test fun aHeldKeyStopsAtTheEndOfTheVideo() {
        assertEquals(Act.Seek(599_000), decide(RemoteKey.Right, video.copy(positionMs = 598_000, repeat = 3)))
        assertEquals(Act.Seek(0), decide(RemoteKey.Left, video.copy(positionMs = 500, repeat = 3)))
    }

    @Test fun aVideoThatHasNotOpenedYetDoesNotHoldTheArrows() {
        assertEquals(Act.Step(1), decide(RemoteKey.Right, Moment(inVideo = true, playing = true)))
        assertEquals(Act.Step(1), decide(RemoteKey.Forward, Moment(inVideo = true, playing = true)))
    }

    @Test fun channelAndMediaKeysAlwaysTurnPages() {
        assertEquals(Act.Step(1), decide(RemoteKey.Next, video))
        assertEquals(Act.Step(-1), decide(RemoteKey.Previous, video.copy(panel = Panel.Actions)))
        assertEquals(Act.Seek(90_000), decide(RemoteKey.Forward, video))
    }

    @Test fun panelOpensStepByStepAndCloses() {
        assertEquals(Act.Open(Panel.Strip), decide(RemoteKey.Down, photo))
        assertEquals(Act.Open(Panel.Actions), decide(RemoteKey.Down, photo.copy(panel = Panel.Strip)))
        assertEquals(Act.Open(Panel.Strip), decide(RemoteKey.Down, photo.copy(panel = Panel.Strip, repeat = 2)))
        assertEquals(Act.Open(Panel.Strip), decide(RemoteKey.Up, photo.copy(panel = Panel.Actions)))
        assertEquals(Act.Open(Panel.Hidden), decide(RemoteKey.Up, photo.copy(panel = Panel.Strip)))
        assertEquals(Act.Wake, decide(RemoteKey.Up, photo))
    }

    @Test fun upTurnsAPhotoThatStands() {
        val still = photo.copy(photo = true)
        assertEquals(Act.Turn, decide(RemoteKey.Up, still))
        assertEquals(Act.Wake, decide(RemoteKey.Up, still.copy(repeat = 1)))
        assertEquals(Act.Wake, decide(RemoteKey.Up, still.copy(playing = true)))
        assertEquals(Act.Open(Panel.Hidden), decide(RemoteKey.Up, still.copy(panel = Panel.Strip)))
        assertEquals(Act.Wake, decide(RemoteKey.Up, video))
    }

    @Test fun insideThePanel() {
        // on the filmstrip the arrows turn pages even while a video plays
        assertEquals(Act.Step(1), decide(RemoteKey.Right, video.copy(panel = Panel.Strip)))
        assertEquals(Act.Choose(1), decide(RemoteKey.Right, photo.copy(panel = Panel.Actions)))
        assertEquals(Act.Choose(1), decide(RemoteKey.Right, photo.copy(panel = Panel.Actions, action = 1)))
        assertEquals(Act.Press(1), decide(RemoteKey.Ok, photo.copy(panel = Panel.Actions, action = 1)))
        assertEquals(Act.Press(1), decide(RemoteKey.Ok, photo.copy(panel = Panel.Actions, action = 7)))
    }

    @Test fun backClosesThePanelFirst() {
        assertEquals(Act.Open(Panel.Hidden), decide(RemoteKey.Back, video.copy(panel = Panel.Actions)))
        assertEquals(Act.Leave, decide(RemoteKey.Back, video))
    }

    @Test fun okStartsAndPauses() {
        assertEquals(Act.Toggle, decide(RemoteKey.Ok, photo))
        assertEquals(Act.Toggle, decide(RemoteKey.Ok, video.copy(panel = Panel.Strip)))
        assertEquals(Act.Wake, decide(RemoteKey.Ok, photo.copy(repeat = 1)))
        assertEquals(Act.Wake, decide(RemoteKey.Play, video))
        assertEquals(Act.Toggle, decide(RemoteKey.Pause, video))
        assertEquals(Act.Wake, decide(RemoteKey.Pause, photo))
    }
}
