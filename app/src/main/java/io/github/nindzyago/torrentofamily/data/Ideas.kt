package io.github.nindzyago.torrentofamily.data

import android.content.Context
import android.util.Log
import io.github.nindzyago.torrentofamily.BuildConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID

/** One idea. [id] is made up for each, so that sending it again does not store it twice; it says nothing about the box. */
internal data class Idea(val id: String, val text: String, val lang: String, val version: String) {
    fun json(): JSONObject = JSONObject().put("id", id).put("text", text).put("lang", lang).put("version", version)

    companion object {
        /** As much as the server takes. */
        const val MAX_TEXT = 500

        fun of(text: String, lang: String, version: String) = Idea(UUID.randomUUID().toString(), text.take(MAX_TEXT).trim(), lang, version)

        /** What was said before and what was added, as separate sentences. */
        fun join(before: String, added: String): String {
            val more = added.trim().replaceFirstChar(Char::uppercase)
            val start = before.trim()
            return when {
                start.isEmpty() -> more
                more.isEmpty() -> start
                start.last() in ".!?…" -> "$start $more"
                else -> "$start. $more"
            }.take(MAX_TEXT)
        }

        fun text(ideas: List<Idea>): String = JSONArray(ideas.map(Idea::json)).toString()

        fun list(text: String?): List<Idea> = runCatching {
            val all = JSONArray(text ?: "[]")
            List(all.length()) { i -> all.getJSONObject(i).run { Idea(getString("id"), getString("text"), getString("lang"), getString("version")) } }
        }.getOrDefault(emptyList())
    }
}

/** What became of an idea. */
enum class Sent {
    ToAuthor,
    /** Kept on the box and sent on a later start. */
    Later,
    /** The server will never take it. */
    Refused;

    companion object {
        /** Only "this is not an idea" is final; a limit, a server that is not there yet or no connection are tried again later. */
        internal fun of(status: Int) = when (status) {
            201 -> ToAuthor
            400 -> Refused
            else -> Later
        }
    }
}

/**
 * Ideas for the app, said into the remote; the other end is ideas/src/index.js. Sent only when the user presses Send: the
 * text, its language and the version of the app. A build without an address (`ideasUrl` in app/build.gradle.kts) has none of this.
 */
class Ideas(context: Context, private val scope: CoroutineScope) {
    private val prefs = context.getSharedPreferences("ideas", Context.MODE_PRIVATE)
    private val sending = Mutex()

    suspend fun send(text: String, language: String): Sent = withContext(Dispatchers.IO) {
        sending.withLock {
            val idea = Idea.of(text, language, BuildConfig.VERSION_NAME)
            // stored first: a power cut while sending does not lose it
            store((waiting() + idea).takeLast(MAX_WAITING))
            deliver(idea)
        }
    }

    /** The app is on the screen (again): sends what could not be sent before. */
    fun start() {
        if (!AVAILABLE) return
        scope.launch(Dispatchers.IO) {
            sending.withLock {
                // the first failure ends it: the rest would fail in the same way
                for (idea in waiting()) if (deliver(idea) == Sent.Later) break
            }
        }
    }

    private fun deliver(idea: Idea): Sent {
        val sent = Sent.of(runCatching { post(idea.json().toString()) }.onFailure { Log.w(TAG, "idea: $it") }.getOrDefault(0))
        if (sent != Sent.Later) store(waiting().filter { it.id != idea.id })
        return sent
    }

    private fun post(body: String): Int {
        val to = URL(BuildConfig.IDEAS_URL + "/idea").openConnection() as HttpURLConnection
        try {
            to.connectTimeout = 15_000
            to.readTimeout = 15_000
            to.requestMethod = "POST"
            to.doOutput = true
            to.setRequestProperty("Content-Type", "application/json")
            // the usual one would tell the model of the box
            to.setRequestProperty("User-Agent", "torrento-family")
            to.outputStream.use { it.write(body.encodeToByteArray()) }
            return to.responseCode
        } finally {
            to.disconnect()
        }
    }

    private fun waiting(): List<Idea> = Idea.list(prefs.getString(WAITING, null))

    private fun store(ideas: List<Idea>) {
        prefs.edit().putString(WAITING, Idea.text(ideas)).commit()
    }

    companion object {
        val AVAILABLE = BuildConfig.IDEAS_URL.isNotEmpty()
        private const val TAG = "TorrentoFamily"
        private const val WAITING = "waiting"
        private const val MAX_WAITING = 20
    }
}
