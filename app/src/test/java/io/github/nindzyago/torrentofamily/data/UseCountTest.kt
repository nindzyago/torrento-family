package io.github.nindzyago.torrentofamily.data

import io.github.nindzyago.torrentofamily.core.NasException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class UseCountTest {
    @Test
    fun `frees once, after the last user`() {
        var freed = 0
        val count = UseCount { freed++ }
        val inside = CountDownLatch(1)
        val go = CountDownLatch(1)
        val reader = thread {
            count.use {
                inside.countDown()
                go.await(5, TimeUnit.SECONDS)
                assertEquals("freed under a reader", 0, freed)
            }
        }
        inside.await(5, TimeUnit.SECONDS)
        count.close()
        count.close()
        assertEquals(0, freed)
        assertEquals("cancelled", assertThrows(NasException::class.java) { count.use { } }.code)
        go.countDown()
        reader.join()
        assertEquals(1, freed)
        count.close()
        assertEquals(1, freed)
    }

    @Test
    fun `leaves when the block fails`() {
        var freed = 0
        val count = UseCount { freed++ }
        assertThrows(IllegalStateException::class.java) { count.use { error("x") } }
        count.close()
        assertEquals(1, freed)
    }
}
