package io.github.nindzyago.torrentofamily.ui

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.nativeKeyCode
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import io.github.nindzyago.torrentofamily.R
import io.github.nindzyago.torrentofamily.core.NasException
import io.github.nindzyago.torrentofamily.data.Accounts
import io.github.nindzyago.torrentofamily.data.FoundNas
import io.github.nindzyago.torrentofamily.data.Nas
import io.github.nindzyago.torrentofamily.data.NasSearch
import io.github.nindzyago.torrentofamily.data.NetFolder
import io.github.nindzyago.torrentofamily.data.NetFolders
import io.github.nindzyago.torrentofamily.ui.viewer.RemoteKey
import io.github.nindzyago.torrentofamily.ui.viewer.remoteKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class Field(val label: Int, val hint: Int, val keyboard: KeyboardType) {
    Address(R.string.setup_address, R.string.setup_address_hint, KeyboardType.Uri),
    User(R.string.setup_user, R.string.setup_user_hint, KeyboardType.Ascii),
    Password(R.string.setup_password, R.string.setup_password_hint, KeyboardType.Password),
    Share(R.string.setup_share, R.string.setup_share_hint, KeyboardType.Text),
}

/**
 * The login of a NAS: of the [source] with this name, or of one more. A field is a button until OK is pressed on it: otherwise every step through the form would throw
 * the system keyboard over it. While one is edited it moves to the top, because the keyboard takes the lower half.
 */
@Composable
internal fun SetupScreen(source: String?, onDone: () -> Unit, onFolder: () -> Unit, onCancel: () -> Unit) {
    val context = LocalContext.current
    val library = LocalServices.current.library
    val scope = rememberCoroutineScope()
    val keyboard = LocalSoftwareKeyboardController.current

    var values by remember { mutableStateOf(emptyMap<Field, String>()) }
    var editing by remember { mutableStateOf<Field?>(null) }
    var visible by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var checking by remember { mutableStateOf<Job?>(null) }
    var slow by remember { mutableStateOf(false) }
    /** signed in, and choosing a folder there */
    var choosing by remember { mutableStateOf<Choosing?>(null) }
    var help by remember { mutableStateOf(false) }
    /** back from one of these two the focus is on the buttons again */
    var seen by remember { mutableStateOf(false) }
    var saved by remember { mutableStateOf<Nas?>(null) }
    val found = rememberFound()
    val busy = checking != null
    val focus = remember { Field.entries.associateWith { FocusRequester() } }
    val connect = remember { FocusRequester() }
    val input = remember { FocusRequester() }
    fun value(f: Field) = values[f].orEmpty()

    // a login that stopped working: everything but the password is still right
    LaunchedEffect(Unit) {
        val old = if (source == null) null else withContext(Dispatchers.IO) { Accounts(context.applicationContext).names().firstOrNull { it.name == source } }
        if (old != null && old.kind == "smb" && value(Field.Address).isEmpty()) {
            saved = old
            values = mapOf(Field.Address to old.host, Field.User to old.user, Field.Share to old.share)
            // after FocusAtStart
            delay(100)
            runCatching { focus.getValue(Field.Password).requestFocus() }
        }
    }
    LaunchedEffect(editing) {
        if (editing == null) return@LaunchedEffect
        delay(50)
        runCatching { input.requestFocus() }
        keyboard?.show()
    }
    LaunchedEffect(busy) {
        slow = false
        if (busy) {
            delay(4_000)
            slow = true
        }
    }

    fun finish(to: FocusRequester) {
        keyboard?.hide()
        runCatching { to.requestFocus() }
        editing = null
    }

    /** The key in the corner of the system keyboard: on to the next empty field, then to the button. */
    fun next(f: Field) {
        // the folder is chosen from a list, unless somebody wants to type it
        val empty = Field.entries.drop(f.ordinal + 1).firstOrNull { it != Field.Share && value(it).isEmpty() }
        if (empty != null) editing = empty else finish(connect)
    }

    fun check() {
        // asked from the state itself: a second check with the same password counts as another attempt for the NAS
        if (checking != null) return
        val (address, share) = typedAddress(value(Field.Address))
        if (share != null) values = values + mapOf(Field.Address to address, Field.Share to share)
        val missing = when {
            address.isEmpty() -> Field.Address
            value(Field.User).isBlank() -> Field.User
            else -> null
        }
        if (missing != null) {
            error = context.getString(R.string.setup_missing, context.getString(missing.label))
            finish(focus.getValue(missing))
            return
        }
        val folder = value(Field.Share).trim().trim('/', '\\')
        // by this name it is found again when the router gives it another address
        val server = found.firstOrNull { it.address == address }?.name ?: saved?.takeIf { it.host == address }?.server
        val login = Nas("smb", address, folder, value(Field.User).trim(), value(Field.Password), server = server)
        error = null
        checking = scope.launch {
            try {
                if (folder.isEmpty()) {
                    val server = library.look(login)
                    val shares = try {
                        server.inside("")
                    } catch (e: Throwable) {
                        server.close()
                        throw e
                    }
                    if (shares.isEmpty()) {
                        server.close()
                        error = context.getString(R.string.setup_no_shares)
                        runCatching { focus.getValue(Field.Share).requestFocus() }
                    } else {
                        choosing = Choosing(login, server, shares)
                    }
                } else {
                    library.connect(login, instead = source)
                    onDone()
                }
            } catch (e: NasException) {
                error = context.setupError(e.code, address, folder)
                // OK pressed twice more with the same password, and the NAS would lock the box out
                if (e.code == "auth") runCatching { focus.getValue(Field.Password).requestFocus() }
            } finally {
                if (checking === coroutineContext[Job]) checking = null
            }
        }
    }

    val at = choosing
    if (at != null) {
        NetFolderScreen(at, source, onDone) { choosing = null }
        return
    }
    if (help) {
        ComputerHelp { help = false }
        return
    }
    FocusAtStart(if (seen) connect else focus.getValue(Field.Address))
    LaunchedEffect(Unit) { seen = true }

    val shift = editing?.let { -it.ordinal * FIELD_STEP } ?: 0
    Box(
        Modifier.fillMaxSize().background(Palette.Bg).onBack {
            when {
                editing != null -> finish(focus.getValue(editing ?: Field.Address))
                // the request itself may hang until the disk wakes up; nobody has to watch that
                busy -> {
                    checking?.cancel()
                    checking = null
                }
                else -> onCancel()
            }
        },
    ) {
        Column(Modifier.offset(ScreenGutter, (28 + shift).dp).width(520.dp)) {
            Text(stringResource(R.string.setup_title), fontSize = Type.Headline, fontWeight = FontWeight.Bold, color = Palette.Text)
            Spacer(Modifier.height(18.dp))
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Field.entries.forEach { f ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        FieldRow(
                            field = f,
                            value = value(f),
                            editing = editing == f,
                            hidden = f == Field.Password && !visible,
                            input = input,
                            modifier = Modifier.width(if (f == Field.Password) 390.dp else 520.dp)
                                // the button under its middle is the other one
                                .focusProperties { if (f == Field.Share) down = connect }.focusRequester(focus.getValue(f)),
                            onChange = { text ->
                                values = values + (f to text)
                                error = null
                            },
                            onEdit = { if (!busy) editing = f },
                            onNext = { next(f) },
                            onLeave = { by -> finish(Field.entries.getOrNull(f.ordinal + by)?.let { focus.getValue(it) } ?: if (by > 0) connect else focus.getValue(f)) },
                        )
                        if (f == Field.Password) {
                            Spacer(Modifier.width(ButtonGap))
                            val show = stringResource(R.string.show)
                            val hide = stringResource(R.string.hide)
                            TvButton(if (visible) hide else show, { visible = !visible }, sizedFor = listOf(show, hide))
                        }
                    }
                }
            }
            Spacer(Modifier.height(18.dp))
            val idle = stringResource(R.string.connect)
            val working = stringResource(R.string.connecting)
            Row(horizontalArrangement = Arrangement.spacedBy(ButtonGap), verticalAlignment = Alignment.CenterVertically) {
                TvButton(if (busy) working else idle, { check() }, Modifier.focusRequester(connect), primary = true, large = true, sizedFor = listOf(idle, working))
                TvButton(stringResource(R.string.help_open), { if (!busy) help = true }, large = true)
            }
            Spacer(Modifier.height(14.dp))
            val note = error
            when {
                note != null -> Text(note, fontSize = 16.sp, color = Palette.Warn, lineHeight = 22.sp)
                busy && slow -> Text(stringResource(R.string.setup_waking), fontSize = 16.sp, color = Palette.Muted, lineHeight = 22.sp)
                else -> Text(stringResource(R.string.setup_read_only), fontSize = Type.Caption, color = Palette.Muted, lineHeight = Type.CaptionLine)
            }
        }
        // nobody types an address that has been found
        LaunchedEffect(found.size) {
            if (found.size == 1 && editing == null && value(Field.Address).isEmpty()) values = values + (Field.Address to found[0].address)
        }
        if (editing == null) FoundList(found, Modifier.offset(616.dp, 28.dp).width(296.dp)) { box ->
            values = values + (Field.Address to box.address)
            error = null
            runCatching { focus.getValue(if (value(Field.User).isEmpty()) Field.User else Field.Password).requestFocus() }
        }
        // no NAS at all: pictures may be on a stick
        if (editing == null && source == null) TvButton(stringResource(R.string.add_folder), onFolder, Modifier.offset(616.dp, 474.dp), icon = Icon.Folder)
    }
}

private class Choosing(val login: Nas, val server: NetFolders, val shares: List<NetFolder>)

/** The shares of a server and the folders in them: OK goes into a folder, the button on top takes it. */
@Composable
private fun NetFolderScreen(at: Choosing, source: String?, onDone: () -> Unit, onBack: () -> Unit) {
    val context = LocalContext.current
    val library = LocalServices.current.library
    val scope = rememberCoroutineScope()
    var trail by remember { mutableStateOf(emptyList<NetFolder>()) }
    val known = remember { mutableStateMapOf("" to at.shares) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val here = trail.lastOrNull()
    DisposableEffect(at) { onDispose { at.server.close() } }
    LaunchedEffect(here) {
        val path = here?.path ?: return@LaunchedEffect
        if (path in known) return@LaunchedEffect
        try {
            known[path] = at.server.inside(path)
        } catch (e: NasException) {
            error = context.setupError(e.code, at.login.host, here.name)
            trail = trail.dropLast(1)
        }
    }

    fun take(folder: NetFolder) {
        if (busy) return
        busy = true
        error = null
        scope.launch {
            try {
                library.connect(at.login.copy(share = folder.path.trim('/')), instead = source)
                onDone()
            } catch (e: NasException) {
                error = context.setupError(e.code, at.login.host, folder.name)
            } finally {
                busy = false
            }
        }
    }

    Column(
        Modifier.fillMaxSize().background(Palette.Bg).onBack {
            error = null
            if (trail.isEmpty()) onBack() else trail = trail.dropLast(1)
        }.padding(horizontal = ScreenGutter).padding(top = 28.dp),
    ) {
        Text(stringResource(R.string.pick_title), fontSize = Type.Headline, fontWeight = FontWeight.Bold, color = Palette.Text)
        Spacer(Modifier.height(6.dp))
        val path = (listOf(at.login.server ?: at.login.host) + trail.map { it.name }).joinToString(" / ")
        Text(
            error ?: path, fontSize = 16.sp, color = if (error == null) Palette.Muted else Palette.Warn, lineHeight = 22.sp,
            maxLines = if (error == null) 1 else 2, overflow = if (error == null) TextOverflow.StartEllipsis else TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(18.dp))
        val folders = known[here?.path.orEmpty()]
        key(here?.path) {
            FolderRows(
                take = here?.name, busy, folders?.map { it.name }, icon = Icon.Folder,
                onTake = { here?.let(::take) },
                onOpen = { i ->
                    error = null
                    if (!busy) folders?.getOrNull(i)?.let { trail = trail + it }
                },
            )
        }
    }
}

/** What has to be switched on in a Mac or in Windows before a folder of it can be seen from the TV. */
@Composable
private fun ComputerHelp(onBack: () -> Unit) {
    val start = remember { FocusRequester() }
    FocusAtStart(start)
    Column(Modifier.fillMaxSize().background(Palette.Bg).onBack(onBack).padding(horizontal = ScreenGutter).padding(top = 28.dp)) {
        Text(stringResource(R.string.help_title), fontSize = Type.Headline, fontWeight = FontWeight.Bold, color = Palette.Text)
        Spacer(Modifier.height(18.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(40.dp)) {
            listOf(R.string.help_mac to R.array.help_mac_steps, R.string.help_windows to R.array.help_windows_steps).forEach { (title, steps) ->
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(stringResource(title), fontSize = Type.Title, fontWeight = FontWeight.Bold, color = Palette.Text)
                    stringArrayResource(steps).forEachIndexed { i, step ->
                        Row {
                            Text("${i + 1}", Modifier.width(22.dp), fontSize = 16.sp, color = Palette.Accent, lineHeight = 22.sp)
                            Text(step, fontSize = 16.sp, color = Palette.Text, lineHeight = 22.sp)
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(14.dp))
        Text(stringResource(R.string.help_both), fontSize = Type.Caption, color = Palette.Muted, lineHeight = Type.CaptionLine)
        Spacer(Modifier.height(16.dp))
        TvButton(stringResource(R.string.help_done), onBack, Modifier.focusRequester(start), primary = true, large = true)
    }
}

/** From one field to the next, see [SetupScreen]. */
private const val FIELD_STEP = 60

private fun Context.setupError(code: String, address: String, share: String): String = when (code) {
    "auth" -> getString(R.string.setup_error_auth)
    "notfound" -> getString(R.string.setup_error_share, share)
    "denied" -> getString(R.string.setup_error_denied, share)
    "offline" -> getString(R.string.setup_error_offline, address)
    "timeout" -> getString(R.string.setup_error_timeout)
    "cancelled" -> getString(R.string.setup_error_again)
    "twice" -> getString(R.string.setup_error_twice)
    "library" -> getString(R.string.setup_error_library)
    else -> getString(R.string.setup_error_other, code)
}

@Composable
private fun FieldRow(
    field: Field,
    value: String,
    editing: Boolean,
    hidden: Boolean,
    input: FocusRequester,
    modifier: Modifier,
    onChange: (String) -> Unit,
    onEdit: () -> Unit,
    onNext: () -> Unit,
    onLeave: (by: Int) -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val keyboard = LocalSoftwareKeyboardController.current
    val lit = focused || editing
    Row(
        modifier
            .height(50.dp)
            .onFocusChanged { focused = it.isFocused }
            .clickable(interactionSource = null, indication = null, onClick = onEdit)
            .background(if (lit) Palette.SurfaceHi else Palette.Glass, Radius.M)
            .border(if (lit) 2.dp else 1.dp, if (lit) Palette.Accent else Palette.Line, Radius.M)
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(stringResource(field.label), fontSize = Type.Caption, color = Palette.Muted, maxLines = 1, modifier = Modifier.width(118.dp))
        if (editing) {
            // the cursor starts behind the last letter
            var typed by remember { mutableStateOf(TextFieldValue(value, TextRange(value.length))) }
            if (typed.text != value) typed = TextFieldValue(value, TextRange(value.length))
            BasicTextField(
                value = typed,
                onValueChange = {
                    val changed = it.text != typed.text
                    typed = it
                    if (changed) onChange(it.text)
                },
                modifier = Modifier
                    .weight(1f)
                    .focusRequester(input)
                    .onPreviewKeyEvent { ev ->
                        // the keyboard keeps the arrows to itself while it is open; when they come here, it is closed
                        val key = remoteKey(ev.key.nativeKeyCode)
                        val down = ev.type == KeyEventType.KeyDown
                        when (key) {
                            RemoteKey.Up, RemoteKey.Down -> {
                                if (down) onLeave(if (key == RemoteKey.Up) -1 else 1)
                                true
                            }
                            // left to itself the field gives the focus away sideways and stays half open
                            RemoteKey.Left, RemoteKey.Right -> {
                                if (down) {
                                    val to = typed.selection.end + if (key == RemoteKey.Left) -1 else 1
                                    typed = typed.copy(selection = TextRange(to.coerceIn(0, typed.text.length)))
                                }
                                true
                            }
                            RemoteKey.Ok -> if (ev.key.nativeKeyCode == android.view.KeyEvent.KEYCODE_DPAD_CENTER) {
                                if (!down) keyboard?.show()
                                true
                            } else {
                                false
                            }
                            else -> false
                        }
                    },
                singleLine = true,
                textStyle = TextStyle(color = Palette.Text, fontSize = Type.Body),
                cursorBrush = SolidColor(Palette.Accent),
                visualTransformation = if (hidden) PasswordVisualTransformation() else VisualTransformation.None,
                keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = field.keyboard, imeAction = ImeAction.Next),
                keyboardActions = KeyboardActions(onAny = { onNext() }),
            )
        } else {
            val text = when {
                value.isEmpty() -> stringResource(field.hint)
                hidden -> "•".repeat(value.length.coerceAtMost(24))
                else -> value
            }
            Text(
                text, fontSize = if (value.isEmpty()) Type.Caption else Type.Body, color = if (value.isEmpty()) Palette.Muted else Palette.Text,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun FoundList(found: List<FoundNas>, modifier: Modifier, onPick: (FoundNas) -> Unit) {
    if (found.isEmpty()) return
    Column(modifier) {
        Text(stringResource(R.string.setup_found), fontSize = Type.Title, fontWeight = FontWeight.Bold, color = Palette.Text)
        Spacer(Modifier.height(24.dp))
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            found.take(5).forEach { box ->
                TvCard({ onPick(box) }, Modifier.width(296.dp)) {
                    Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        TvIcon(Icon.Nas, Palette.AccentSoft, 22.dp)
                        Spacer(Modifier.width(14.dp))
                        Column {
                            Text(box.name, fontSize = 16.sp, color = Palette.Text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(box.address, fontSize = Type.Caption, color = Palette.Muted, maxLines = 1)
                        }
                    }
                }
            }
        }
    }
}

/** File servers that announce themselves in the home network, while the screen is open. */
@Composable
private fun rememberFound(): List<FoundNas> {
    val app = LocalContext.current.applicationContext
    val found = remember { mutableStateListOf<FoundNas>() }
    DisposableEffect(app) {
        val search = NasSearch(app) { box -> if (found.none { it.address == box.address }) found += box }
        search.start()
        onDispose { search.stop() }
    }
    return found
}
