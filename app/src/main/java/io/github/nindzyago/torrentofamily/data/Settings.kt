package io.github.nindzyago.torrentofamily.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONObject

/** What the photo frame shows. */
sealed interface FrameSource {
    data object Favorites : FrameSource
    data object Films : FrameSource
    data class Folder(val path: String) : FrameSource
}

data class FrameSettings(
    val source: FrameSource = FrameSource.Films,
    val seconds: Int = 12,
    val clock: Boolean = true,
)

data class UserChoices(
    /** section path -> shown on the main screen; a missing section is decided by the core */
    val cinema: Map<String, Boolean> = emptyMap(),
    /** film path -> path of the picture chosen as its cover */
    val covers: Map<String, String> = emptyMap(),
    val frame: FrameSettings = FrameSettings(),
)

/** The user's choices, kept in SharedPreferences as one JSON text. */
class Settings(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val _choices = MutableStateFlow(read(prefs.getString(KEY, null)))
    val choices: StateFlow<UserChoices> = _choices

    @Synchronized
    fun update(change: (UserChoices) -> UserChoices) {
        val next = change(_choices.value)
        if (next == _choices.value) return
        _choices.value = next
        prefs.edit().putString(KEY, write(next)).apply()
    }

    companion object {
        private const val KEY = "choices"
        val SECONDS = listOf(5, 8, 12, 20, 30)

        /** The part of the choices the core needs, see FamilyCore.configure. */
        fun forCore(c: UserChoices): String = JSONObject()
            .put("cinema", JSONObject(c.cinema))
            .put("covers", JSONObject(c.covers))
            .toString()

        internal fun write(c: UserChoices): String = JSONObject()
            .put("cinema", JSONObject(c.cinema))
            .put("covers", JSONObject(c.covers))
            .put("frame", JSONObject()
                .put("source", when (val s = c.frame.source) {
                    FrameSource.Favorites -> "favorites"
                    FrameSource.Films -> "films"
                    is FrameSource.Folder -> s.path
                })
                .put("seconds", c.frame.seconds)
                .put("clock", c.frame.clock))
            .toString()

        internal fun read(text: String?): UserChoices {
            val json = text?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return UserChoices()
            val frame = json.optJSONObject("frame") ?: JSONObject()
            val seconds = frame.optInt("seconds", 12)
            return UserChoices(
                cinema = json.optJSONObject("cinema")?.let { o -> o.keys().asSequence().associateWith { o.optBoolean(it) } }.orEmpty(),
                covers = json.optJSONObject("covers")?.let { o -> o.keys().asSequence().associateWith { o.optString(it) } }.orEmpty(),
                frame = FrameSettings(
                    source = when (val s = frame.optString("source", "films")) {
                        "favorites" -> FrameSource.Favorites
                        "films", "" -> FrameSource.Films
                        else -> FrameSource.Folder(s)
                    },
                    seconds = if (seconds in SECONDS) seconds else 12,
                    clock = frame.optBoolean("clock", true),
                ),
            )
        }
    }
}
