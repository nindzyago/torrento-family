package io.github.nindzyago.torrentofamily.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.SystemClock
import android.os.storage.StorageManager
import android.os.storage.StorageVolume
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import io.github.nindzyago.torrentofamily.R
import io.github.nindzyago.torrentofamily.core.NasException
import io.github.nindzyago.torrentofamily.data.Nas
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** A folder of the box: [name] is what a person calls it, which for a whole stick is not the name of its folder. */
private class Place(val file: File, val name: String)

/** What the system has to be asked for before the app may see pictures and videos of the box. */
internal val MEDIA_PERMISSIONS: Array<String> =
    if (Build.VERSION.SDK_INT >= 33) arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
    else arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)

/** [ask] shows the question of the system, or its settings when it does not ask any more. */
internal class MediaAccess(val allowed: Boolean, val ask: () -> Unit)

@Composable
internal fun mediaAccess(): MediaAccess {
    val context = LocalContext.current
    val activity = LocalActivity.current
    var allowed by remember { mutableStateOf(context.maySeeMedia()) }
    var asked by remember { mutableLongStateOf(0L) }
    val question = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        allowed = context.maySeeMedia()
        // refused for good, maybe long ago: Android has answered by itself, faster than any person
        if (!allowed && activity != null && SystemClock.elapsedRealtime() - asked < BY_ITSELF_MS) {
            val settings = Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
            runCatching { activity.startActivity(settings) }
        }
    }
    // it may be given there, or taken away
    LaunchedEffect(Unit) {
        while (true) {
            delay(1_000)
            allowed = context.maySeeMedia()
        }
    }
    return MediaAccess(allowed) {
        asked = SystemClock.elapsedRealtime()
        question.launch(MEDIA_PERMISSIONS)
    }
}

private const val BY_ITSELF_MS = 600L

private fun Context.maySeeMedia() = MEDIA_PERMISSIONS.all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

/** The memory of the box and the sticks and disks plugged into it. Boxes have no file chooser of their own. */
private fun volumes(context: Context): List<Place> =
    context.getSystemService(StorageManager::class.java)?.storageVolumes.orEmpty()
        .filter { it.state == Environment.MEDIA_MOUNTED || it.state == Environment.MEDIA_MOUNTED_READ_ONLY }
        .mapNotNull { v -> folderOf(v)?.let { Place(it, v.getDescription(context) ?: it.name) } }

@Suppress("DEPRECATION")
private fun folderOf(volume: StorageVolume): File? = when {
    Build.VERSION.SDK_INT >= 30 -> volume.directory
    volume.isPrimary -> Environment.getExternalStorageDirectory()
    else -> volume.uuid?.let { File("/storage", it) }
}

/** What belongs to other apps cannot be read anyway. */
private fun inside(place: Place): List<Place> =
    place.file.listFiles().orEmpty().filter { it.isDirectory && !it.name.startsWith(".") && it.name != "Android" && !Nas.isLibrary(it.name) }
        .sortedBy { it.name.lowercase() }.map { Place(it, it.name) }

/** Chooses a folder of the box, or of a stick in it, as one more source. OK goes into a folder, the button on top takes it. */
@Composable
internal fun PickFolderScreen(onDone: () -> Unit, onCancel: () -> Unit) {
    val context = LocalContext.current
    val library = LocalServices.current.library
    val scope = rememberCoroutineScope()
    val access = mediaAccess()
    var trail by remember { mutableStateOf(emptyList<Place>()) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val here = trail.lastOrNull()

    fun take(place: Place) {
        if (busy) return
        busy = true
        error = null
        scope.launch {
            try {
                library.connect(Nas("folder", place.file.path, place.name.replace('/', ' ').trim(), "", ""))
                onDone()
            } catch (e: NasException) {
                error = context.getString(if (e.code == "twice") R.string.setup_error_twice else R.string.pick_error)
            } finally {
                busy = false
            }
        }
    }

    Column(
        Modifier.fillMaxSize().background(Palette.Bg).onBack {
            error = null
            if (trail.isEmpty()) onCancel() else trail = trail.dropLast(1)
        }.padding(horizontal = ScreenGutter).padding(top = 28.dp),
    ) {
        Text(stringResource(R.string.pick_title), fontSize = Type.Headline, fontWeight = FontWeight.Bold, color = Palette.Text)
        Spacer(Modifier.height(6.dp))
        val path = trail.joinToString(" / ") { it.name }
        Text(
            error ?: path.ifEmpty { stringResource(R.string.pick_hint) }, fontSize = 16.sp, color = if (error == null) Palette.Muted else Palette.Warn,
            maxLines = 1, overflow = TextOverflow.StartEllipsis,
        )
        Spacer(Modifier.height(18.dp))
        if (!access.allowed) {
            val start = remember { FocusRequester() }
            FocusAtStart(start)
            Text(stringResource(R.string.pick_permission), Modifier.width(600.dp), fontSize = Type.Body, color = Palette.Text, lineHeight = 24.sp)
            Spacer(Modifier.height(18.dp))
            TvButton(stringResource(R.string.pick_allow), access.ask, Modifier.focusRequester(start), primary = true, large = true)
            return@Column
        }
        // a stick may be plugged in while this list is open
        key(here?.file) {
            val folders by produceState<List<Place>?>(null) {
                while (true) {
                    value = withContext(Dispatchers.IO) { if (here == null) volumes(context) else inside(here) }
                    delay(2_000)
                }
            }
            FolderRows(
                take = here?.name, busy, folders?.map { it.name }, icon = if (here == null) Icon.Disk else Icon.Folder,
                onTake = { here?.let(::take) }, onOpen = { i -> folders?.getOrNull(i)?.let { trail = trail + it } },
            )
        }
    }
}

/** The names of [folders], one below the other (null: not known yet), and above them the button that takes the one they are in, called [take]. */
@Composable
internal fun FolderRows(take: String?, busy: Boolean, folders: List<String>?, icon: Icon, onTake: () -> Unit, onOpen: (Int) -> Unit) {
    val start = remember { FocusRequester() }
    FocusAtStart(start, folders != null)
    // the focused one is a little bigger, and the list would cut its edges
    LazyColumn(
        Modifier.fillMaxSize().offset(x = (-10).dp), verticalArrangement = Arrangement.spacedBy(8.dp),
        contentPadding = PaddingValues(start = 10.dp, end = 10.dp, top = 4.dp, bottom = 28.dp),
    ) {
        if (take != null) item(key = "take") {
            TvButton(if (busy) stringResource(R.string.connecting) else stringResource(R.string.pick_take, take), onTake, Modifier.focusRequester(start), primary = true)
        }
        itemsIndexed(folders.orEmpty()) { i, name ->
            TvCard({ onOpen(i) }, (if (take == null && i == 0) Modifier.focusRequester(start) else Modifier).fillMaxWidth(0.7f)) {
                Row(Modifier.padding(horizontal = 16.dp, vertical = 11.dp), verticalAlignment = Alignment.CenterVertically) {
                    TvIcon(icon, Palette.AccentSoft, 20.dp)
                    Spacer(Modifier.width(14.dp))
                    Text(name, fontSize = Type.Body, color = Palette.Text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}
