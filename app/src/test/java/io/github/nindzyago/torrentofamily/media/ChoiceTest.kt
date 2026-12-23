package io.github.nindzyago.torrentofamily.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChoiceTest {
    private val clip = VideoType(Container.Mp4, "hvc1", durationMs = 10_000, width = 3840, height = 2160)

    @Test
    fun `the light copy replaces only what the cable cannot carry`() {
        assertTrue("120 Mbit/s", Choice.lightIsBetter(150_000_000, clip))
        assertFalse("40 Mbit/s", Choice.lightIsBetter(50_000_000, clip))
        assertFalse("long, not heavy", Choice.lightIsBetter(400_000_000, clip.copy(durationMs = 600_000)))
        assertTrue("wider than the decoder", Choice.lightIsBetter(10_000_000, clip.copy(width = 5376)))
        assertTrue("ProRes", Choice.lightIsBetter(10_000_000, clip.copy(codec = "apcn")))
        assertTrue("length unknown", Choice.lightIsBetter(200_000_000, clip.copy(durationMs = 0)))
        assertFalse("nothing known", Choice.lightIsBetter(100_000_000, null))
    }

    @Test
    fun `engines go in the order of hope`() {
        assertEquals(listOf(EngineKind.Media3, EngineKind.Box), Choice.engines(clip, null))
        assertEquals(listOf(EngineKind.Box, EngineKind.Media3), Choice.engines(clip, EngineKind.Box))
        assertEquals(listOf(EngineKind.Box, EngineKind.Media3), Choice.engines(VideoType(Container.Ps), null))
        assertEquals("a camcorder: AC-3", listOf(EngineKind.Media3, EngineKind.Box), Choice.engines(VideoType(Container.Ts, bdav = true), null))
        assertEquals(listOf(EngineKind.Box), Choice.engines(VideoType(Container.Asf), EngineKind.Media3))
        assertEquals(emptyList<EngineKind>(), Choice.engines(VideoType(Container.Dv), EngineKind.Box))
    }
}
