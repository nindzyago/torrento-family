package io.github.nindzyago.torrentofamily.ui

import android.app.Activity
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Border
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import io.github.nindzyago.torrentofamily.AppLanguage
import io.github.nindzyago.torrentofamily.R
import io.github.nindzyago.torrentofamily.data.CleanupLook
import io.github.nindzyago.torrentofamily.data.Connection
import io.github.nindzyago.torrentofamily.data.FrameSource
import io.github.nindzyago.torrentofamily.data.Settings
import io.github.nindzyago.torrentofamily.data.Show
import io.github.nindzyago.torrentofamily.data.LibraryState
import io.github.nindzyago.torrentofamily.data.Node
import io.github.nindzyago.torrentofamily.data.Source
import io.github.nindzyago.torrentofamily.data.Split
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal enum class SettingsSection(val label: Int, val icon: Icon) {
    Films(R.string.settings_films, Icon.Film),
    Split(R.string.settings_split, Icon.Picture),
    Cleanup(R.string.clean, Icon.Broom),
    Frame(R.string.header_frame, Icon.Frame),
    Storage(R.string.settings_storage, Icon.Disk),
    Sources(R.string.settings_sources, Icon.Nas),
    Look(R.string.settings_look, Icon.Contrast),
    Language(R.string.settings_language, Icon.Globe),
    About(R.string.settings_about, Icon.Info),
}

/** The open section, also after the sign-in screen or a change of the language. */
internal class SettingsState {
    var section by mutableStateOf(SettingsSection.Films)
}

/** Sections on the left (the highlight opens them), what is in them on the right. */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun SettingsScreen(state: SettingsState, nav: Nav) {
    val focus = remember { SettingsSection.entries.associateWith { FocusRequester() } }
    FocusAtStart(focus.getValue(state.section))
    Column(Modifier.fillMaxSize().background(Palette.Bg).onBack(nav::back).padding(horizontal = ScreenGutter).padding(top = 28.dp, bottom = if (Style.windows) 16.dp else 0.dp)) {
        Heading(stringResource(R.string.header_settings), Type.Headline)
        Spacer(Modifier.height(24.dp))
        Row(Modifier.fillMaxSize()) {
            // coming back from the right side lands on the open section, not on whichever one is nearest
            Column(
                Modifier.width(230.dp).window().focusProperties { enter = { focus.getValue(state.section) } }.focusGroup(),
                verticalArrangement = Arrangement.spacedBy(if (Style.windows) 1.dp else 6.dp),
            ) {
                SettingsSection.entries.forEach { s ->
                    SectionItem(s, state.section == s, Modifier.focusRequester(focus.getValue(s))) { state.section = s }
                }
            }
            Spacer(Modifier.width(36.dp))
            // each section starts from its top
            key(state.section) {
                Column(
                    Modifier.weight(1f).fillMaxHeight().window().verticalScroll(rememberScrollState()).padding(horizontal = 6.dp).padding(top = 4.dp, bottom = 28.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    when (state.section) {
                        SettingsSection.Films -> FilmsSection()
                        SettingsSection.Split -> SplitSection()
                        SettingsSection.Cleanup -> CleanupSection(nav)
                        SettingsSection.Frame -> FrameSection()
                        SettingsSection.Storage -> StorageSection()
                        SettingsSection.Sources -> SourcesSection(nav)
                        SettingsSection.Look -> LookSection()
                        SettingsSection.Language -> LanguageSection()
                        SettingsSection.About -> AboutSection(nav)
                    }
                }
            }
        }
    }
}

@Composable
private fun SectionItem(section: SettingsSection, selected: Boolean, modifier: Modifier, onFocus: () -> Unit) {
    val color = if (selected) Palette.Text else Palette.Muted
    Surface(
        onClick = onFocus,
        modifier = modifier.fillMaxWidth().onFocusChanged { if (it.isFocused) onFocus() },
        shape = ClickableSurfaceDefaults.shape(Radius.M),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = if (selected) Palette.Glass else Color.Transparent,
            contentColor = color,
            focusedContainerColor = Palette.SurfaceHi,
            focusedContentColor = Palette.Text,
        ),
        border = ClickableSurfaceDefaults.border(
            border = Border(BorderStroke(1.dp, if (selected) Palette.Line else Color.Transparent), shape = Radius.M),
            focusedBorder = Border(FocusRing, shape = Radius.M),
        ),
        scale = ClickableSurfaceDefaults.scale(focusedScale = WideFocusScale),
    ) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 11.dp), verticalAlignment = Alignment.CenterVertically) {
            TvIcon(section.icon, color, 18.dp)
            Spacer(Modifier.width(16.dp))
            Text(stringResource(section.label), fontSize = Type.Body, fontWeight = FontWeight.Medium, color = color, maxLines = 1)
        }
    }
}

@Composable
private fun SectionHeader(title: String, subtitle: String? = null) {
    Column {
        Heading(title, Type.Title)
        if (subtitle != null) Text(subtitle, fontSize = Type.Caption, color = Palette.Muted, lineHeight = Type.CaptionLine)
    }
}

/** A line with a switch; the whole line takes the focus. */
@Composable
private fun SwitchRow(title: String, on: Boolean, onToggle: () -> Unit) {
    TvCard(onToggle, Modifier.fillMaxWidth(), wide = true) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 11.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(title, fontSize = Type.Body, color = Palette.Text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            Spacer(Modifier.width(16.dp))
            Text(stringResource(if (on) R.string.on else R.string.off), fontSize = Type.Caption, color = Palette.Muted)
            Spacer(Modifier.width(12.dp))
            SwitchMark(on)
        }
    }
}

/** One of several. */
@Composable
private fun RadioRow(title: String, selected: Boolean, hint: String? = null, font: FontFamily? = null, onClick: () -> Unit) {
    TvCard(onClick, Modifier.fillMaxWidth(), wide = true) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 11.dp), verticalAlignment = Alignment.CenterVertically) {
            RadioMark(selected)
            Spacer(Modifier.width(16.dp))
            Column {
                Text(title, fontSize = Type.Body, fontFamily = font, color = Palette.Text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (hint != null) Text(hint, fontSize = Type.Caption, color = Palette.Muted, lineHeight = Type.CaptionLine)
            }
        }
    }
}

/** With several sources two of them may have a section of the same name. */
private fun LibraryState.label(section: Node): String = section.title + if (sources.size > 1) " (" + source(section.path)?.name + ")" else ""

/** Which sections of the archive give films to the main screen. */
@Composable
private fun FilmsSection() {
    val services = LocalServices.current
    val library by services.library.state.collectAsState()
    val choices by services.settings.choices.collectAsState()
    SectionHeader(stringResource(R.string.settings_films_title), stringResource(R.string.settings_films_hint))
    if (library.sections.isEmpty()) Text(stringResource(R.string.settings_films_later), fontSize = Type.Body, color = Palette.Muted)
    library.sections.forEach { section ->
        // what the user has not decided, the core has: films are there or not
        val on = choices.cinema[section.path] ?: remember(section.path, library.films) { library.films.any { it.path == section.path || it.path.startsWith(section.path + "/") } }
        SwitchRow(library.label(section), on) { services.settings.update { it.copy(cinema = it.cinema + (section.path to !on)) } }
    }
}

/** How photos and videos are kept apart: all the ways there are, to try them out. */
@Composable
private fun SplitSection() {
    val settings = LocalServices.current.settings
    val choices by settings.choices.collectAsState()
    SectionHeader(stringResource(R.string.split_title), stringResource(R.string.split_hint))
    Split.entries.forEach { split ->
        val (title, hint) = when (split) {
            Split.Tiles -> R.string.split_tiles to R.string.split_tiles_hint
            Split.Shelves -> R.string.split_shelves to R.string.split_shelves_hint
            Split.Switch -> R.string.split_switch to R.string.split_switch_hint
        }
        RadioRow(stringResource(title), choices.split == split, stringResource(hint)) {
            if (choices.split != split) {
                settings.show(Show.All)
                settings.update { it.copy(split = split) }
            }
        }
    }
}

/** What a clean-up looks like and does, and everything that is hidden. */
@Composable
private fun CleanupSection(nav: Nav) {
    val services = LocalServices.current
    val settings = services.settings
    val choices by settings.choices.collectAsState()
    val hidden by services.hidden.items.collectAsState()
    SectionHeader(stringResource(R.string.clean_settings), stringResource(R.string.clean_settings_hint))
    CleanupLook.entries.forEach { look ->
        val (title, hint) = when (look) {
            CleanupLook.Marks -> R.string.clean_marks to R.string.clean_marks_hint
            CleanupLook.Halves -> R.string.clean_halves to R.string.clean_halves_hint
        }
        RadioRow(stringResource(title), choices.cleanup == look, stringResource(hint)) { settings.update { it.copy(cleanup = look) } }
    }
    Spacer(Modifier.height(6.dp))
    SectionHeader(stringResource(R.string.clean_what))
    RadioRow(stringResource(R.string.clean_what_hide), !choices.deleteAtOnce, stringResource(R.string.clean_what_hide_hint)) { settings.update { it.copy(deleteAtOnce = false) } }
    RadioRow(stringResource(R.string.clean_what_delete), choices.deleteAtOnce, stringResource(R.string.clean_what_delete_hint)) { settings.update { it.copy(deleteAtOnce = true) } }
    Spacer(Modifier.height(6.dp))
    val title = stringResource(R.string.hidden_title)
    SectionHeader(if (hidden.isEmpty()) stringResource(R.string.hidden_none) else stringResource(R.string.hidden_now, filesText(hidden.size)))
    TvButton(stringResource(R.string.hidden_see), { nav.open(Screen.HiddenGrid(ARCHIVE, title)) })
    TvButton(stringResource(R.string.hidden_delete_all), { nav.open(Screen.HiddenGrid(ARCHIVE, title, delete = true)) })
}

@Composable
private fun FrameSection() {
    val services = LocalServices.current
    val library by services.library.state.collectAsState()
    val choices by services.settings.choices.collectAsState()
    val frame = choices.frame
    fun pick(source: FrameSource) = services.settings.update { it.copy(frame = it.frame.copy(source = source)) }
    SectionHeader(stringResource(R.string.frame_seconds_title))
    Row(horizontalArrangement = Arrangement.spacedBy(ButtonGap)) {
        Settings.SECONDS.forEach { s ->
            TvButton(stringResource(R.string.seconds, s), { services.settings.update { it.copy(frame = it.frame.copy(seconds = s)) } }, selected = frame.seconds == s)
        }
    }
    SwitchRow(stringResource(R.string.frame_clock), frame.clock) { services.settings.update { it.copy(frame = it.frame.copy(clock = !frame.clock)) } }
    Spacer(Modifier.height(6.dp))
    SectionHeader(stringResource(R.string.frame_source_title))
    RadioRow(stringResource(R.string.frame_source_films), frame.source == FrameSource.Films) { pick(FrameSource.Films) }
    RadioRow(stringResource(R.string.header_favorites), frame.source == FrameSource.Favorites) { pick(FrameSource.Favorites) }
    library.sections.forEach { s -> RadioRow(library.label(s), frame.source == FrameSource.Folder(s.path)) { pick(FrameSource.Folder(s.path)) } }
    // a folder that is not among the sections any more
    val other = (frame.source as? FrameSource.Folder)?.path?.takeIf { p -> library.sections.none { it.path == p } }
    if (other != null) RadioRow(crumbs(other).lastOrNull() ?: other, true) { }
}

/** Measured on a real archive: a small copy takes 17 KB on average, 10 for a photo and 28 for a video. */
private const val TILES_PER_MB = 60
/** Not to be taken from the box: Android itself needs it. */
private const val SPARE_MB = 150

@Composable
private fun StorageSection() {
    val services = LocalServices.current
    val scope = rememberCoroutineScope()
    var cleared by remember { mutableStateOf(false) }
    val choices by services.settings.choices.collectAsState()
    val room by produceState<Pair<Long, Long>?>(null, cleared, choices.cacheMb) {
        // the oldest pictures may be on their way out
        while (true) {
            value = services.library.cacheSize() to services.library.freeSpace()
            delay(1_000)
        }
    }
    val size = room?.first
    val free = room?.second
    val library by services.library.state.collectAsState()
    val megabytes = size?.let { (it + (1 shl 20) - 1) / (1 shl 20) }
    SectionHeader(
        if (megabytes == null) stringResource(R.string.settings_storage) else stringResource(R.string.storage_size, grouped(megabytes.toInt()), choices.cacheMb),
        stringResource(R.string.storage_hint),
    )
    // as much as leaves the box some room of its own; what is chosen now is always there
    val most = if (size == null || free == null) 0 else ((size + free) / (1 shl 20) - SPARE_MB).toInt()
    val archive = library.sections.sumOf { it.total.coerceAtLeast(0) }
    Settings.CACHE_SIZES.filter { it <= most || it <= Settings.CACHE_MB || it == choices.cacheMb }.forEach { mb ->
        val about = mb * TILES_PER_MB
        RadioRow(
            stringResource(R.string.megabytes, grouped(mb)), choices.cacheMb == mb,
            if (archive in 1..about) stringResource(R.string.storage_enough) else stringResource(R.string.storage_about, grouped(about)),
        ) { services.settings.update { it.copy(cacheMb = mb) } }
    }
    free?.let { Text(stringResource(R.string.storage_free, grouped((it / (1 shl 20)).toInt())), fontSize = Type.Caption, color = Palette.Muted, lineHeight = Type.CaptionLine) }
    if (archive > 0) Text(stringResource(R.string.storage_archive, grouped(archive)), fontSize = Type.Caption, color = Palette.Muted, lineHeight = Type.CaptionLine)
    val clear = stringResource(R.string.storage_clear)
    val done = stringResource(R.string.storage_cleared)
    TvButton(
        if (cleared) done else clear,
        {
            if (!cleared) scope.launch {
                services.images.clear()
                cleared = true
            }
        },
        sizedFor = listOf(clear, done),
    )
}

/** All sources, each with its state and what can be done about it, then the ways to add one more. */
@Composable
private fun SourcesSection(nav: Nav) {
    val library by LocalServices.current.library.state.collectAsState()
    library.sources.forEach { source ->
        key(source.name) { SourceBlock(source, nav) }
        Spacer(Modifier.height(10.dp))
    }
    SectionHeader(stringResource(R.string.add_title), stringResource(R.string.add_hint))
    TvButton(stringResource(R.string.add_nas), { nav.open(Screen.Setup()) }, icon = Icon.Nas)
    TvButton(stringResource(R.string.add_folder), { nav.open(Screen.PickFolder) }, icon = Icon.Folder)
}

@Composable
private fun SourceBlock(source: Source, nav: Nav) {
    val library = LocalServices.current.library
    val folder = source.kind == "folder"
    val offline = source.connection as? Connection.Offline
    SectionHeader(source.name, if (source.user.isEmpty()) source.host else source.host + ", " + source.user)
    val scan = source.scan
    val (dot, status) = when {
        offline != null || source.connection == Connection.Waking -> Palette.Warn to connectionText(source.connection).orEmpty()
        source.connection != Connection.Online -> Palette.Muted to stringResource(R.string.connecting)
        scan != null -> Palette.Good to stringResource(R.string.nas_counting, grouped(scan.first), grouped(scan.second))
        else -> Palette.Good to stringResource(R.string.nas_online)
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(9.dp).background(dot, CircleShape))
        Spacer(Modifier.width(12.dp))
        Text(status, fontSize = Type.Body, color = Palette.Text)
    }
    if (offline != null) Text(errorHint(offline.code), fontSize = Type.Caption, color = Palette.Muted, lineHeight = Type.CaptionLine)
    val access = mediaAccess()
    LaunchedEffect(access.allowed) { if (access.allowed && offline?.code == "permission") library.retry("/" + source.name) }
    // the second press disconnects: the first may be a slip, and typing the password with a remote takes minutes
    var sure by remember { mutableStateOf(false) }
    LaunchedEffect(sure) {
        if (sure) {
            delay(5_000)
            sure = false
        }
    }
    val ask = stringResource(R.string.source_remove)
    val again = stringResource(R.string.source_remove_sure)
    // always there: a button that disappears when the NAS answers would take the focus with it
    Row(horizontalArrangement = Arrangement.spacedBy(ButtonGap)) {
        TvButton(stringResource(R.string.nas_check), { if (offline?.code == "permission" && !access.allowed) access.ask() else library.retry("/" + source.name) })
        if (!folder) TvButton(stringResource(R.string.nas_change), { nav.open(Screen.Setup(source.name)) })
    }
    TvButton(if (sure) again else ask, { if (sure) library.disconnect(source.name) else sure = true }, sizedFor = listOf(ask, again))
    Text(stringResource(R.string.source_remove_hint), fontSize = Type.Caption, color = Palette.Muted, lineHeight = Type.CaptionLine)
}

/** The theme and the typeface; what is picked is seen at once. */
@Composable
private fun LookSection() {
    val context = LocalContext.current
    SectionHeader(stringResource(R.string.look_theme))
    Look.entries.forEach { l ->
        RadioRow(stringResource(l.title), Style.look == l, stringResource(l.about), l.face.headingFamily) { Style.choose(context, l) }
    }
    Spacer(Modifier.height(6.dp))
    SectionHeader(stringResource(R.string.look_font))
    RadioRow(stringResource(R.string.look_font_auto, Style.look.face.title), Style.chosenFace == null) { Style.choose(context, null as Face?) }
    Face.entries.forEach { f -> RadioRow(f.title, Style.chosenFace == f, font = f.headingFamily) { Style.choose(context, f) } }
}

@Composable
private fun LanguageSection() {
    val context = LocalContext.current
    val chosen = remember { AppLanguage.chosen(context) }
    fun pick(language: AppLanguage.Language?) {
        if (language == chosen) return
        AppLanguage.choose(context, language)
        // the open screens belong to the application, so the new activity shows the same place
        (context as? Activity)?.recreate()
    }
    SectionHeader(stringResource(R.string.settings_language))
    RadioRow(stringResource(R.string.language_auto, remember { AppLanguage.auto() }.title), chosen == null) { pick(null) }
    AppLanguage.Language.entries.forEach { l -> RadioRow(l.title, chosen == l) { pick(l) } }
}

@Composable
private fun AboutSection(nav: Nav) {
    val context = LocalContext.current
    val version = remember { runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull().orEmpty() }
    SectionHeader(stringResource(R.string.app_name), stringResource(R.string.about_version, version))
    Text(stringResource(R.string.about_read_only), fontSize = Type.Body, color = Palette.Text, lineHeight = Type.Headline)
    val updates = LocalServices.current.updates
    if (!updates.possible) return
    val scope = rememberCoroutineScope()
    val state by updates.state.collectAsState()
    val automatic by updates.automatic.collectAsState()
    /** what the last look has found; null before it */
    var said by remember { mutableStateOf<Int?>(null) }
    Spacer(Modifier.height(6.dp))
    SwitchRow(stringResource(R.string.update_automatic), automatic) { updates.automatic(!automatic) }
    val release = state.release
    // one button for both, so that it keeps the focus when the look has found something
    TvButton(
        if (release != null) stringResource(R.string.update_to, release.version) else stringResource(R.string.update_check),
        {
            if (release != null) nav.open(Screen.Update)
            else if (said != R.string.update_checking) scope.launch {
                said = R.string.update_checking
                said = when (updates.check()) {
                    true -> null
                    false -> R.string.update_none
                    null -> R.string.update_unknown
                }
            }
        },
        icon = Icon.Download,
    )
    said?.let { Text(stringResource(it), fontSize = Type.Caption, color = Palette.Muted, lineHeight = Type.CaptionLine) }
}
