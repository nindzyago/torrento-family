package io.github.nindzyago.torrentofamily.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileOutputStream

/** One list of the user in one file of the box. Changes are written one after another, in the order they were made. */
internal class Store(private val file: File) {
    private val writer = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))

    /** What was written last time; an empty list when there is nothing or it is damaged. */
    fun <T> read(decode: (String) -> List<T>): List<T> = runCatching { decode(file.readText()) }.getOrElse {
        // the next change would write over it: put it aside, somebody may still get it back
        if (file.length() > 0) file.renameTo(File(file.path + ".bad"))
        emptyList()
    }

    /** Through a second file: a box unplugged in the middle keeps the old list. */
    fun write(text: String) {
        writer.launch {
            runCatching {
                val tmp = File(file.path + ".tmp")
                FileOutputStream(tmp).use {
                    it.write(text.toByteArray())
                    it.fd.sync()
                }
                if (!tmp.renameTo(file)) {
                    file.delete()
                    tmp.renameTo(file)
                }
            }
        }
    }
}
