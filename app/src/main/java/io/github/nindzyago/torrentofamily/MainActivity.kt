package io.github.nindzyago.torrentofamily

import android.app.SearchManager
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.graphics.PixelFormat
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import io.github.nindzyago.torrentofamily.core.NasException
import io.github.nindzyago.torrentofamily.data.Nas
import io.github.nindzyago.torrentofamily.ui.App
import kotlinx.coroutines.launch

/** The only window. Everything worth keeping lives in [FamilyApp], so it can be made anew at any time. */
class MainActivity : ComponentActivity() {
    private val app get() = application as FamilyApp

    override fun attachBaseContext(newBase: Context) = super.attachBaseContext(AppLanguage.wrap(newBase))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // the first video would change the format of the window, and the whole screen would blink black
        window.setFormat(PixelFormat.TRANSLUCENT)
        // a window made anew (another language) gets the old intent again: its search is done already
        if (savedInstanceState == null) take(intent)
        // Back on the main screen puts the app aside and does not close it: the next start is instant
        setContent { App(app.services, app.stack, ::putAside) }
    }

    /** Also after the TV slept: the NAS may have been away or have got new pictures. */
    override fun onStart() {
        super.onStart()
        app.services.library.start()
        app.updates.start()
        app.ideas.start()
    }

    override fun onResume() {
        super.onResume()
        app.updates.onScreen(true)
    }

    override fun onPause() {
        app.updates.onScreen(false)
        super.onPause()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        take(intent)
    }

    /** The search key of a remote. */
    override fun onSearchRequested(): Boolean {
        search(null)
        return true
    }

    private fun putAside() {
        moveTaskToBack(true)
    }

    /**
     * System search (the microphone button of the remote), or adb: `am start ... --es query "..."`. SearchManager.QUERY is
     * also "query". Debug builds and the ones installed beside the usual app: `--es demo <folder>` shows a folder of the box instead of the NAS,
     * `--es updates <address>` looks for updates there; the address leads to a text like that of GitHub about the latest release.
     */
    private fun take(intent: Intent) {
        if (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0 || packageName != "io.github.nindzyago.torrentofamily") {
            intent.getStringExtra("updates")?.let(app.updates::test)
            intent.getStringExtra("demo")?.let { return openDemo(it) }
        }
        val query = intent.getStringExtra(SearchManager.QUERY)?.takeIf { it.isNotBlank() }
        if (query != null || intent.action in SEARCHES) search(query)
    }

    /** Before the sign-in there is nothing to search. */
    private fun search(query: String?) {
        if (app.services.library.state.value.signedIn) app.stack.search(query)
    }

    private fun openDemo(folder: String) {
        app.scope.launch {
            try {
                val library = app.services.library
                library.connect(Nas("dir", folder, "Media", "", ""), instead = library.state.value.sources.firstOrNull { it.kind == "dir" }?.name)
            } catch (e: NasException) {
                Log.w("TorrentoFamily", "demo: ${e.code}")
            }
        }
    }

    private companion object {
        val SEARCHES = setOf(Intent.ACTION_SEARCH, "com.google.android.gms.actions.SEARCH_ACTION")
    }
}
