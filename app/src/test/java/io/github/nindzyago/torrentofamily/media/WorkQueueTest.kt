package io.github.nindzyago.torrentofamily.media

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Test

class WorkQueueTest {
    /** One worker on the thread of the test: the order of events is always the same. */
    private fun test(block: suspend CoroutineScope.(WorkQueue<String, String>, MutableList<String>, CompletableDeferred<Unit>) -> Unit) = runBlocking {
        val scope = CoroutineScope(coroutineContext + kotlinx.coroutines.SupervisorJob())
        val done = mutableListOf<String>()
        val gate = CompletableDeferred<Unit>()
        val queue = WorkQueue<String, String>(scope, 1, Dispatchers.Unconfined) { key ->
            if (key == "first") gate.await()
            if (key == "bad") error("no")
            done += key
            key.uppercase()
        }
        try {
            withTimeout(5_000) { block(queue, done, gate) }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `the newest goes first and nothing is done twice`() = test { queue, done, gate ->
        val asked = listOf("first", "a", "b", "a", "c").map { key -> async { queue.get(key) }.also { yield() } }
        gate.complete(Unit)
        assertEquals(listOf("FIRST", "A", "B", "A", "C"), asked.map { it.await() })
        assertEquals(listOf("first", "c", "a", "b"), done)
    }

    @Test
    fun `what nobody waits for is dropped, what has started is finished`() = test { queue, done, gate ->
        val first = launch { queue.get("first") }
        yield()
        val gone = launch { queue.get("gone") }
        yield()
        gone.cancelAndJoin()
        first.cancelAndJoin()
        gate.complete(Unit)
        assertEquals("LAST", queue.get("last"))
        assertEquals(listOf("first", "last"), done)
    }

    @Test
    fun `a failure reaches the one who asked and does not stop the worker`() = test { queue, _, _ ->
        assertEquals("no", runCatching { queue.get("bad") }.exceptionOrNull()?.message)
        assertEquals("OK", queue.get("ok"))
    }
}
