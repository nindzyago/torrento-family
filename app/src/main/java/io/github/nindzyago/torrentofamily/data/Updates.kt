package io.github.nindzyago.torrentofamily.data

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.os.SystemClock
import android.util.Log
import io.github.nindzyago.torrentofamily.FamilyApp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLConnection

/** A released version: [apk] is its address, [notes] what is new in it, in both languages (see .github/notes.sh). */
data class Release(val version: String, val apk: String, val notes: String)

data class UpdateState(
    /** newer than this app; null when there is none or nobody has looked yet */
    val release: Release? = null,
    /** the user does not want to be reminded of it */
    val skipped: Boolean = false,
    /** the part of the APK that is here already */
    val loading: Float? = null,
    /** Android is asking the user about it */
    val asking: Boolean = false,
    val failed: Boolean = false,
)

/**
 * Newer versions of the app: looks for them on GitHub, and downloads and installs one only when the user says so. Android
 * asks once more, and refuses an APK that is not signed with the key of this app. Trial builds have another id and another
 * key, so they never look, unless they are given an address for a test, see [io.github.nindzyago.torrentofamily.MainActivity].
 */
class Updates(private val context: Context, private val scope: CoroutineScope) {
    private val prefs = context.getSharedPreferences("updates", Context.MODE_PRIVATE)
    private val current = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull().orEmpty()

    @Volatile private var source: String? = if (context.packageName == RELEASED_ID) LATEST else null
    @Volatile private var looked = 0L
    @Volatile private var job: Job? = null
    /** Android's question about the APK, for as long as it has no answer. */
    private var question: Intent? = null
    private var session = -1
    private var onScreen = false

    /** Whether this build can be updated at all. */
    val possible get() = source != null

    private val _state = MutableStateFlow(UpdateState())
    val state: StateFlow<UpdateState> = _state

    private val _automatic = MutableStateFlow(prefs.getBoolean(AUTOMATIC, true))
    /** Look for new versions without being asked. */
    val automatic: StateFlow<Boolean> = _automatic

    fun automatic(on: Boolean) {
        _automatic.value = on
        prefs.edit().putBoolean(AUTOMATIC, on).apply()
        if (on) start()
    }

    /** The app is on the screen (again). */
    fun start() {
        val now = SystemClock.elapsedRealtime()
        if (!possible || !_automatic.value || (looked != 0L && now - looked < PAUSE_MS)) return
        looked = now
        // after a failure the next start of the app tries again
        scope.launch { if (check() == null) looked = 0 }
    }

    /** Android lets only an app on the screen ask: a question that came while it was not there is asked when it is back. Main thread. */
    fun onScreen(on: Boolean) {
        onScreen = on
        if (on && waiting) ask()
    }

    /** The question has come, and nobody has seen it yet. */
    private var waiting = false

    /** Shows the question of Android, also once more: some versions close it without telling us. Main thread. */
    fun ask() {
        val intent = question
        val there = intent != null && runCatching { context.packageManager.packageInstaller.getSessionInfo(session) }.getOrNull() != null
        waiting = false
        if (there && runCatching { context.startActivity(intent) }.isSuccess) return
        question = null
        _state.update { it.copy(asking = false, failed = there) }
    }

    fun test(address: String) {
        source = address
        scope.launch { check() }
    }

    /** True when there is a newer version, false when this is the newest one, null when that could not be found out. */
    suspend fun check(): Boolean? = withContext(Dispatchers.IO) {
        val address = source ?: return@withContext null
        try {
            val release = read(open(address).getInputStream().use { it.readBytes().decodeToString() })
            val newer = isNewer(release.version, current)
            // not under the feet of a download
            _state.update { if (it.loading != null || it.asking) it else UpdateState(release.takeIf { newer }, prefs.getString(SKIPPED, null) == release.version) }
            newer
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "check: $e")
            null
        }
    }

    /** No more reminders of this version; the next one is offered again. */
    fun skip() {
        val release = _state.value.release ?: return
        prefs.edit().putString(SKIPPED, release.version).apply()
        _state.update { it.copy(skipped = true) }
    }

    fun install() {
        val now = _state.value
        val release = now.release ?: return
        if (now.loading != null || now.asking) return
        _state.update { it.copy(loading = 0f, failed = false) }
        job = scope.launch(Dispatchers.IO) {
            try {
                download(release.apk)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // a stopped download may fail when the next one takes its session away
                currentCoroutineContext().ensureActive()
                Log.w(TAG, "install: $e")
                _state.update { it.copy(loading = null, asking = false, failed = true) }
            }
        }
    }

    fun stop() {
        job?.cancel()
        _state.update { it.copy(loading = null) }
    }

    private suspend fun download(address: String) {
        val installer = context.packageManager.packageInstaller
        // what is left of earlier attempts takes up room on the box
        installer.mySessions.forEach { runCatching { installer.abandonSession(it.sessionId) } }
        val from = open(address)
        val size = from.contentLengthLong
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(context.packageName)
        if (size > 0) params.setSize(size)
        val id = installer.createSession(params)
        try {
            installer.openSession(id).use { session ->
                session.openWrite("app.apk", 0, if (size > 0) size else -1).use { out ->
                    from.getInputStream().use { input ->
                        val buffer = ByteArray(1 shl 16)
                        var done = 0L
                        while (true) {
                            val n = input.read(buffer)
                            currentCoroutineContext().ensureActive()
                            if (n < 0) break
                            out.write(buffer, 0, n)
                            done += n
                            if (size > 0) _state.update { if (it.loading == null) it else it.copy(loading = done.toFloat() / size) }
                        }
                        if (size > 0 && done != size) throw IOException("$done of $size bytes")
                    }
                    session.fsync(out)
                }
                currentCoroutineContext().ensureActive()
                _state.update { it.copy(loading = null, asking = true) }
                val answer = Intent(context, InstallAnswer::class.java)
                // Android writes its answer into the intent, so it has to be a mutable one
                val flags = PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
                session.commit(PendingIntent.getBroadcast(context, id, answer, flags).intentSender)
            }
        } catch (e: Throwable) {
            runCatching { installer.abandonSession(id) }
            throw e
        }
    }

    /** What Android says about the APK it was given. After a success this process is gone. Main thread. */
    internal fun answered(answer: Intent) {
        val status = answer.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            @Suppress("DEPRECATION")
            val question = if (Build.VERSION.SDK_INT >= 33) answer.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java) else answer.getParcelableExtra(Intent.EXTRA_INTENT)
            this.question = question?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            session = answer.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1)
            if (onScreen) ask() else waiting = true
            return
        }
        question = null
        waiting = false
        Log.i(TAG, "installer: $status ${answer.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)}")
        // a "no" to Android is not a failure
        val refused = status == PackageInstaller.STATUS_SUCCESS || status == PackageInstaller.STATUS_FAILURE_ABORTED
        _state.update { it.copy(asking = false, failed = !refused) }
    }

    companion object {
        private const val TAG = "TorrentoFamily"
        private const val RELEASED_ID = "io.github.nindzyago.torrentofamily"
        private const val LATEST = "https://api.github.com/repos/nindzyago/torrento-family/releases/latest"
        private const val AUTOMATIC = "automatic"
        private const val SKIPPED = "skipped"
        /** The app may stay open for weeks. */
        private const val PAUSE_MS = 12 * 60 * 60 * 1000L

        private fun open(address: String): URLConnection = URL(address).openConnection().apply {
            connectTimeout = 15_000
            readTimeout = 30_000
            // GitHub wants a name; the usual one would tell the model of the box
            setRequestProperty("User-Agent", "torrento-family")
            if (this is HttpURLConnection && responseCode != HttpURLConnection.HTTP_OK) throw IOException("HTTP $responseCode")
        }

        /** The answer of GitHub about a release. */
        internal fun read(text: String): Release {
            val json = JSONObject(text)
            val files = json.getJSONArray("assets")
            val apk = (0 until files.length()).map { files.getJSONObject(it) }.first { it.getString("name").endsWith(".apk") }
            return Release(json.getString("tag_name").removePrefix("v"), apk.getString("browser_download_url"), json.optString("body"))
        }

        /** By numbers: 0.10.0 is newer than 0.9.1. */
        internal fun isNewer(version: String, than: String): Boolean {
            val a = version.split('.').map { it.toIntOrNull() ?: 0 }
            val b = than.split('.').map { it.toIntOrNull() ?: 0 }
            for (i in 0 until maxOf(a.size, b.size)) {
                val d = a.getOrElse(i) { 0 }.compareTo(b.getOrElse(i) { 0 })
                if (d != 0) return d > 0
            }
            return false
        }

        /** What is new, as plain text in one language: whole points of the list, as many as fit into [room] letters. */
        internal fun whatsNew(notes: String, russian: Boolean, room: Int = 420): String {
            val parts = notes.split("## По-русски")
            val points = mutableListOf<String>()
            for (line in (if (russian) parts.getOrNull(1) else parts[0]).orEmpty().lines().map { it.trim() }) when {
                line.isEmpty() || line.startsWith("#") -> Unit
                line.startsWith("- ") -> points += line.drop(2)
                points.isEmpty() -> points += line
                else -> points[points.lastIndex] += " $line"
            }
            val plain = points.map { "• " + it.replace(Regex("\\[([^]]*)]\\([^)]*\\)"), "$1").replace("**", "").replace("`", "") }
            var left = room
            val fit = plain.takeWhile { left -= it.length; left >= 0 }
            return if (fit.isEmpty()) plain.firstOrNull()?.let { it.take(room).trimEnd() + "…" }.orEmpty() else fit.joinToString("\n")
        }
    }
}

/** Gets the answers of Android's installer; not exported, so that no other app can send one. */
class InstallAnswer : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        (context.applicationContext as FamilyApp).updates.answered(intent)
    }
}
