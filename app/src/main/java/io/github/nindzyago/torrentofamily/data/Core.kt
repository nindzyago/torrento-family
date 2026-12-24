package io.github.nindzyago.torrentofamily.data

import io.github.nindzyago.torrentofamily.core.FamilyCore
import io.github.nindzyago.torrentofamily.core.NasException
import java.io.File

/**
 * Closes something native exactly once and only when nobody is inside it: a blocked read may last half a minute while
 * the disk of the NAS wakes up, and a coroutine cancelled meanwhile does not stop it.
 */
internal class UseCount(private val free: () -> Unit) {
    private var users = 0
    private var closing = false
    private var freed = false

    /** False once [close] was called. */
    @Synchronized
    fun enter(): Boolean {
        if (closing) return false
        users++
        return true
    }

    fun leave() {
        val last = synchronized(this) {
            users--
            claim()
        }
        if (last) free()
    }

    /** May be called many times; frees now, or when the last user leaves. */
    fun close() {
        val last = synchronized(this) {
            closing = true
            claim()
        }
        if (last) free()
    }

    private fun claim(): Boolean {
        if (!closing || users > 0 || freed) return false
        freed = true
        return true
    }

    inline fun <T> use(block: () -> T): T {
        if (!enter()) throw NasException("cancelled", "already closed")
        try {
            return block()
        } finally {
            leave()
        }
    }
}

/** The native handle of the core for one NAS. */
internal class Core private constructor(
    val handle: Long,
    /** "/Media": the only share the app looks at */
    val root: String,
    /** pictures and lists kept on the box */
    val dir: File,
) {
    /** Called after the native side is gone. */
    @Volatile var onClosed: () -> Unit = {}
    /** What it was told last by FamilyCore.configure. */
    @Volatile var told: String? = null

    val users = UseCount {
        FamilyCore.close(handle)
        onClosed()
    }

    /** A blocking call of the core; not on the main thread. */
    inline fun <T> call(block: (Long) -> T): T = users.use { block(handle) }

    fun close() = users.close()

    companion object {
        fun open(config: String, root: String, dir: File): Core = Core(FamilyCore.open(config), root, dir)
    }
}

/** A file of the NAS open for reading. Reads may come from several threads; [close] waits for nobody. */
class NasFile private constructor(private val file: Long, override val size: Long, onClosed: () -> Unit) : Bytes {
    private val users = UseCount {
        try {
            FamilyCore.fclose(file)
        } finally {
            onClosed()
        }
    }

    override fun read(offset: Long, buffer: ByteArray, start: Int, length: Int): Int {
        if (length == 0) return 0
        if (offset >= size) return -1
        return users.use { FamilyCore.fread(file, offset, buffer, start, length) }
    }

    override fun close() = users.close()

    companion object {
        /** Blocks. The core stays open at least as long as the file. */
        internal fun open(core: Core, path: String): NasFile {
            if (!core.users.enter()) throw NasException("cancelled", "already closed")
            var file = 0L
            try {
                file = FamilyCore.fopen(core.handle, path)
                return NasFile(file, FamilyCore.fsize(file)) { core.users.leave() }
            } catch (e: Throwable) {
                if (file != 0L) FamilyCore.fclose(file)
                core.users.leave()
                throw e
            }
        }
    }
}

/** Something that can be read from any place. */
interface Bytes : AutoCloseable {
    val size: Long
    /** Blocks. The number of bytes put into [buffer] from [start], at least 1 unless [length] is 0; -1 at the end. */
    fun read(offset: Long, buffer: ByteArray, start: Int, length: Int): Int
    override fun close()
}

/** Up to [length] bytes from [offset]; shorter only at the end. */
internal fun Bytes.take(offset: Long, length: Int): ByteArray {
    val out = ByteArray(minOf(length.toLong(), (size - offset).coerceAtLeast(0)).toInt())
    var done = 0
    while (done < out.size) {
        val n = read(offset + done, out, done, out.size - done)
        if (n <= 0) return out.copyOf(done)
        done += n
    }
    return out
}
