package io.github.nindzyago.torrentofamily

import io.github.nindzyago.torrentofamily.ui.Style
import android.app.Application
import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.os.LocaleList
import io.github.nindzyago.torrentofamily.data.Favorites
import io.github.nindzyago.torrentofamily.data.Hidden
import io.github.nindzyago.torrentofamily.data.History
import io.github.nindzyago.torrentofamily.data.Ideas
import io.github.nindzyago.torrentofamily.data.Library
import io.github.nindzyago.torrentofamily.data.Progress
import io.github.nindzyago.torrentofamily.data.Settings
import io.github.nindzyago.torrentofamily.data.Updates
import io.github.nindzyago.torrentofamily.media.Images
import io.github.nindzyago.torrentofamily.ui.BackStack
import io.github.nindzyago.torrentofamily.ui.Screen
import io.github.nindzyago.torrentofamily.ui.Services
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import java.util.Locale

/** Owns what outlives the activity: the connection to the NAS, the pictures, and the place where the user is. */
class FamilyApp : Application() {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    val updates by lazy { Updates(this, scope) }
    val ideas by lazy { Ideas(this, scope) }

    /** Made on first use, by the activity or by the screensaver. */
    val services: Services by lazy {
        val settings = Settings(this)
        val hidden = Hidden(this)
        val library = Library(this, settings, hidden, scope)
        val favorites = Favorites(this)
        val history = History(this)
        library.onDeleted = {
            favorites.deleted(it)
            history.deleted(it)
        }
        Services(library, Images(this, library, scope), favorites, hidden, history, settings, Progress(this), updates, ideas, scope)
    }

    internal val stack by lazy { BackStack(if (services.library.state.value.signedIn) Screen.Cinema else Screen.Setup()) }

    override fun onCreate() {
        super.onCreate()
        Style.load(this)
    }

    override fun attachBaseContext(base: Context) = super.attachBaseContext(AppLanguage.wrap(base))
}

/** The language of the app: the one chosen in the settings, else the first of the system's that the app has, else English. */
object AppLanguage {
    enum class Language(val tag: String, val title: String) { Russian("ru", "Русский"), English("en", "English") }

    /** Null means automatic. */
    fun chosen(context: Context): Language? = prefs(context).getString(KEY, null)?.let { tag -> Language.entries.firstOrNull { it.tag == tag } }

    /** The activity has to be made anew to show it. */
    fun choose(context: Context, language: Language?) {
        prefs(context).edit().apply { if (language == null) remove(KEY) else putString(KEY, language.tag) }.apply()
    }

    /** What automatic means on this box. */
    fun auto(): Language {
        val system = Resources.getSystem().configuration.locales
        return (0 until system.size()).firstNotNullOfOrNull { i -> Language.entries.firstOrNull { it.tag == system[i].language } } ?: Language.English
    }

    /** A context that speaks the chosen language; numbers and speech recognition follow the default locale. */
    fun wrap(base: Context): Context {
        val locale = Locale.forLanguageTag((chosen(base) ?: auto()).tag)
        Locale.setDefault(locale)
        val config = Configuration(base.resources.configuration).apply { setLocales(LocaleList(locale)) }
        return base.createConfigurationContext(config)
    }

    private const val KEY = "tag"

    private fun prefs(context: Context) = context.getSharedPreferences("language", Context.MODE_PRIVATE)
}
