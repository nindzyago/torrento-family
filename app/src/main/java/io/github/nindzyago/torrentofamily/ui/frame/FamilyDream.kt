package io.github.nindzyago.torrentofamily.ui.frame

import android.content.Context
import android.service.dreams.DreamService
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import io.github.nindzyago.torrentofamily.AppLanguage
import io.github.nindzyago.torrentofamily.FamilyApp
import io.github.nindzyago.torrentofamily.ui.LocalServices

/**
 * The photo frame as the screensaver of the TV. It is not interactive, so any key wakes the TV. Compose expects the owners
 * that an activity normally provides; a service has to be them itself.
 */
class FamilyDream : DreamService(), LifecycleOwner, SavedStateRegistryOwner {
    private val registry = LifecycleRegistry(this)
    private val saved = SavedStateRegistryController.create(this)
    override val lifecycle: Lifecycle get() = registry
    override val savedStateRegistry: SavedStateRegistry get() = saved.savedStateRegistry

    /** In the language of the app, as its window. */
    override fun attachBaseContext(base: Context) = super.attachBaseContext(AppLanguage.wrap(base))

    override fun onCreate() {
        super.onCreate()
        saved.performRestore(null)
        registry.currentState = Lifecycle.State.CREATED
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        isInteractive = false
        isFullscreen = true
        val services = (application as FamilyApp).services
        services.library.start()
        val view = ComposeView(this)
        view.setViewTreeLifecycleOwner(this)
        view.setViewTreeSavedStateRegistryOwner(this)
        view.setContent {
            CompositionLocalProvider(LocalServices provides services) { FramePicture(rememberFrameShow()) }
        }
        setContentView(view)
        registry.currentState = Lifecycle.State.RESUMED
    }

    override fun onDetachedFromWindow() {
        registry.currentState = Lifecycle.State.CREATED
        super.onDetachedFromWindow()
    }

    override fun onDestroy() {
        registry.currentState = Lifecycle.State.DESTROYED
        super.onDestroy()
    }
}
