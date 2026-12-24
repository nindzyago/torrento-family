package io.github.nindzyago.torrentofamily.media

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlin.coroutines.CoroutineContext

/**
 * Slow work asked for by tiles that come and go. The newest request goes first: that is what is on the screen now.
 * A request nobody waits for any more is dropped, unless it has started: then it is finished, because its result goes
 * to the cache. The same [K] asked for twice is done once. What is asked for ahead of time waits for all the others.
 */
internal class WorkQueue<K : Any, R>(
    scope: CoroutineScope,
    workers: Int,
    context: CoroutineContext = Dispatchers.IO,
    private val work: suspend (K) -> R,
) {
    private class Job<R> {
        val result = CompletableDeferred<R>()
        var waiting = 0
        var started = false
        /** somebody needs it now */
        var urgent = false
    }

    /** The newest last. */
    private val jobs = LinkedHashMap<K, Job<R>>()
    private val signal = Channel<Unit>(Channel.UNLIMITED)

    init {
        repeat(workers) {
            scope.launch(context) {
                while (true) {
                    signal.receive()
                    val (key, job) = next() ?: continue
                    val result = runCatching { work(key) }
                    synchronized(jobs) { jobs.remove(key) }
                    result.fold({ job.result.complete(it) }, { job.result.completeExceptionally(it) })
                    (result.exceptionOrNull() as? CancellationException)?.let { throw it }
                }
            }
        }
    }

    suspend fun get(key: K, ahead: Boolean = false): R {
        val job = synchronized(jobs) {
            val known = if (ahead) jobs[key] else jobs.remove(key)
            val job = known ?: Job<R>()
            if (known == null || !ahead) jobs[key] = job
            if (!ahead) job.urgent = true
            job.waiting++
            if (known == null) signal.trySend(Unit)
            job
        }
        try {
            return job.result.await()
        } finally {
            synchronized(jobs) {
                job.waiting--
                if (job.waiting == 0 && !job.started && jobs[key] === job) jobs.remove(key)
            }
        }
    }

    private fun next(): Pair<K, Job<R>>? = synchronized(jobs) {
        val (key, job) = jobs.entries.lastOrNull { !it.value.started && it.value.urgent }
            ?: jobs.entries.firstOrNull { !it.value.started } ?: return null
        job.started = true
        key to job
    }
}
