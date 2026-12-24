package io.github.nindzyago.torrentofamily.data

/** How the deletion of hidden files goes, or how it went when it is not [running] any more. */
data class Deletion(
    val total: Int,
    val deleted: Int = 0,
    /** why files are still there -> how many: denied, changed, kept, early (see FamilyCore.remove) or an error of the NAS */
    val left: Map<String, Int> = emptyMap(),
    val running: Boolean = true,
    /** the user has stopped it */
    val stopped: Boolean = false,
) {
    val done get() = deleted + left.values.sum()

    /** [answers] of the core about the next files. */
    fun plus(answers: List<String>): Deletion {
        val counts = left.toMutableMap()
        answers.filter { it != OK }.forEach { counts[it] = (counts[it] ?: 0) + 1 }
        return copy(deleted = deleted + answers.count { it == OK }, left = counts)
    }

    /** The NAS is gone: the rest was not even asked about. */
    fun broken(code: String): Deletion = plus(List(total - done) { code })

    internal companion object {
        const val OK = "ok"
        /** After these there is no use in asking about the next file. */
        val AWAY = setOf("offline", "timeout", "auth", "cancelled")
        /** Files in one request: a few seconds, after which the user sees how far it is and can stop it. */
        const val PORTION = 20

        /** Files of one folder together: the core reads a folder anew after every request. */
        fun portions(items: List<MediaItem>): List<List<MediaItem>> =
            items.groupBy { it.path.substringBeforeLast('/') }.values.flatten().chunked(PORTION)
    }
}
