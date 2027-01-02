package io.github.nindzyago.torrentofamily.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import io.github.nindzyago.torrentofamily.R
import io.github.nindzyago.torrentofamily.data.Ideas
import io.github.nindzyago.torrentofamily.data.Settings
import io.github.nindzyago.torrentofamily.data.Show
import io.github.nindzyago.torrentofamily.data.Split
import io.github.nindzyago.torrentofamily.ui.viewer.RemoteKey

/** The screens beside each other, named at the top of all of them. Coming to a name is enough to go there, as in Torrento Drive. */
enum class Tab(val label: Int, val screen: Screen) {
    Home(R.string.tab_home, Screen.Cinema),
    Folders(R.string.header_folders, Screen.Folders(ARCHIVE)),
    Recent(R.string.header_history, Screen.History),
}

/** The state of a screen with the header on it: the highlighted button, -1 when the highlight is on the screen itself. */
internal interface WithHeader {
    var header: Int
}

/** An icon on the right; its name comes up under it, see [Named]. */
internal enum class HeaderIcon(val label: Int, val icon: Icon, val screen: Screen) {
    Favorites(R.string.header_favorites, Icon.Heart, Screen.FavoritesGrid),
    Voice(R.string.header_voice, Icon.Mic, Screen.Voice),
    Frame(R.string.header_frame, Icon.Frame, Screen.Frame),
    Idea(R.string.header_idea, Icon.Bulb, Screen.Idea),
    Settings(R.string.header_settings, Icon.Gear, Screen.Settings),
}

internal sealed interface HeaderButton {
    val label: Int

    data class Name(val tab: Tab) : HeaderButton {
        override val label get() = tab.label
    }
    data class Go(val to: HeaderIcon) : HeaderButton {
        override val label get() = to.label
    }
    /** a part of the switch for the whole app */
    data class Only(val show: Show) : HeaderButton {
        override val label get() = show.label
    }
    /** there is a new version of the app */
    data object Update : HeaderButton {
        override val label get() = R.string.update_button
    }
}

/** What is not always there comes last, so that the other buttons keep their numbers. */
internal fun headerButtons(switch: Boolean, update: Boolean): List<HeaderButton> =
    Tab.entries.map(HeaderButton::Name) +
        HeaderIcon.entries.filter { it != HeaderIcon.Idea || Ideas.AVAILABLE }.map(HeaderButton::Go) +
        (if (switch) Show.entries.map(HeaderButton::Only) else emptyList()) +
        if (update) listOf(HeaderButton.Update) else emptyList()

/** The buttons there are now. */
@Composable
internal fun headerButtons(): List<HeaderButton> {
    val switch = LocalSplit.current == Split.Switch
    val updates = LocalServices.current.updates
    val update by updates.state.collectAsState()
    val reminds by updates.automatic.collectAsState()
    val offered = reminds && update.release != null && !update.skipped
    return remember(switch, offered) { headerButtons(switch, offered) }
}

/** The next button along the header with [count] of them. From the icons one comes back to the name of the open screen, not past it to another one. */
internal fun stepInHeader(at: Int, by: Int, tab: Tab, count: Int): Int =
    if (by < 0 && at == Tab.entries.size) tab.ordinal else (at + by).coerceIn(0, count - 1)

/**
 * A key while the button [at] is highlighted on the screen of [tab]. Returns the button to highlight now, -1 to go down into the
 * screen, or null when nothing changes here, also because another screen has come.
 */
internal fun pressInHeader(buttons: List<HeaderButton>, at: Int, key: RemoteKey, repeat: Int, tab: Tab, nav: Nav, settings: Settings): Int? {
    when (key) {
        RemoteKey.Left, RemoteKey.Right -> {
            val to = stepInHeader(at, if (key == RemoteKey.Left) -1 else 1, tab, buttons.size)
            val other = (buttons[to] as? HeaderButton.Name)?.tab?.takeIf { it != tab } ?: return to
            // a held arrow must not run through the screens
            if (repeat == 0) nav.tab(other)
        }
        // a key held on the way up must not bounce back
        RemoteKey.Down -> if (repeat == 0) return -1
        RemoteKey.Ok -> when (val button = buttons[at]) {
            is HeaderButton.Name -> return -1
            is HeaderButton.Go -> nav.open(button.to.screen)
            is HeaderButton.Only -> settings.show(button.show)
            HeaderButton.Update -> nav.open(Screen.Update)
        }
        else -> Unit
    }
    return null
}

/**
 * The logo, the names of the screens in the middle and the icons on the right. With the switch for the whole app there is no
 * room for the logo. No button changes its width under the highlight.
 */
@Composable
internal fun BoxScope.Header(selected: Int, buttons: List<HeaderButton>, tab: Tab) {
    val show = LocalShow.current
    val switch = buttons.any { it is HeaderButton.Only }
    // the button for updates and the switch fit when all of them move closer together
    val sides = if (switch) 11.dp else 14.dp
    Row(
        Modifier.align(Alignment.TopStart).fillMaxWidth().padding(start = ScreenGutter, end = ScreenGutter, top = 22.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (!switch) Logo(32.dp)
        Box(Modifier.weight(1f).padding(end = 12.dp), contentAlignment = if (switch) Alignment.CenterStart else Alignment.Center) {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                buttons.forEachIndexed { i, button -> if (button is HeaderButton.Name) TabName(button.tab, i == selected, button.tab == tab) }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(if (switch) 7.dp else 10.dp)) {
            buttons.forEachIndexed { i, button ->
                val lit = i == selected
                val name = stringResource(button.label)
                when (button) {
                    is HeaderButton.Name -> Unit
                    is HeaderButton.Go -> Named(name.takeIf { lit }) { Pill(null, lit, icon = button.to.icon, sides = sides) }
                    is HeaderButton.Only -> Pill(name, lit, Modifier.padding(start = if (button.show.ordinal == 0) 8.dp else 0.dp), sides = sides, selected = button.show == show)
                    HeaderButton.Update -> Named(name.takeIf { lit }) { Pill(null, lit, icon = Icon.Download, sides = sides, sign = Palette.Accent) }
                }
            }
        }
    }
}

@Composable
private fun TabName(tab: Tab, focused: Boolean, open: Boolean) {
    val name = stringResource(tab.label)
    Box(
        Modifier
            .height(36.dp)
            .focusGlow(focused, Radius.Button)
            .background(if (focused) Palette.Accent else if (open && !Style.windows) Palette.Text else Color.Transparent, Radius.Button)
            .drawBehind {
                // a numbered workspace, the open one underlined
                val line = 2.dp.toPx()
                if (Style.windows && open) drawRect(Palette.Accent, Offset(0f, size.height - line), Size(size.width, line))
            }
            .padding(horizontal = 14.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            if (Style.windows) "${tab.ordinal + 1} $name" else name, fontSize = 15.sp, fontWeight = FontWeight.Medium, maxLines = 1, softWrap = false,
            color = if (focused) Palette.OnAccent else if (!open) Color(0xFFD5D8DF) else if (Style.windows) Palette.Text else Palette.Bg,
        )
    }
}
