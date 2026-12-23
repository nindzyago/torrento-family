package io.github.nindzyago.torrentofamily.data

import android.content.Context

/** Where long videos were stopped. Short clips always start from the beginning, so they are not remembered. */
class Progress(context: Context) {
    private val prefs = context.getSharedPreferences("progress", Context.MODE_PRIVATE)
    /** path -> position, the most recent last */
    private val all = decode(prefs.getString(KEY, null).orEmpty())

    /** Where to continue, 0 = from the start. */
    @Synchronized
    fun position(item: MediaItem): Long = all[item.path] ?: 0L

    @Synchronized
    fun save(item: MediaItem, positionMs: Long, durationMs: Long) {
        val before = all.remove(item.path)
        if (worthResuming(positionMs, durationMs)) all[item.path] = positionMs else if (before == null) return
        while (all.size > LIMIT) all.remove(all.keys.first())
        prefs.edit().putString(KEY, encode(all)).apply()
    }

    internal companion object {
        private const val KEY = "positions"
        private const val LIMIT = 300
        private const val LONG_MS = 3 * 60_000L

        /** Not the first seconds and not the last ones, and only when finding the place again by hand would take time. */
        fun worthResuming(positionMs: Long, durationMs: Long): Boolean =
            durationMs > LONG_MS && positionMs > 15_000 && durationMs - positionMs > maxOf(20_000L, durationMs / 50)

        /** One "position path" per line, in the order of use. */
        fun encode(all: Map<String, Long>): String =
            all.entries.filter { '\n' !in it.key }.joinToString("\n") { "${it.value} ${it.key}" }

        fun decode(text: String): LinkedHashMap<String, Long> {
            val out = LinkedHashMap<String, Long>()
            for (line in text.split('\n')) {
                val position = line.substringBefore(' ', "").toLongOrNull() ?: continue
                out[line.substringAfter(' ')] = position
            }
            return out
        }
    }
}
