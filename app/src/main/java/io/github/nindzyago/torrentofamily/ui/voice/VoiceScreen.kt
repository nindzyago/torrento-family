package io.github.nindzyago.torrentofamily.ui.voice

import android.Manifest
import android.content.pm.PackageManager
import android.speech.SpeechRecognizer
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import io.github.nindzyago.torrentofamily.R
import io.github.nindzyago.torrentofamily.data.Node
import io.github.nindzyago.torrentofamily.media.NasTile
import io.github.nindzyago.torrentofamily.ui.FocusAtStart
import io.github.nindzyago.torrentofamily.ui.Icon
import io.github.nindzyago.torrentofamily.ui.LocalServices
import io.github.nindzyago.torrentofamily.ui.Nav
import io.github.nindzyago.torrentofamily.ui.Palette
import io.github.nindzyago.torrentofamily.ui.ScreenGutter
import io.github.nindzyago.torrentofamily.ui.TvButton
import io.github.nindzyago.torrentofamily.ui.TvCard
import io.github.nindzyago.torrentofamily.ui.Type
import io.github.nindzyago.torrentofamily.ui.countsText
import io.github.nindzyago.torrentofamily.ui.onBack
import io.github.nindzyago.torrentofamily.ui.screenOf
import io.github.nindzyago.torrentofamily.ui.viewer.quiet

/**
 * Finds a trip by its name said into the remote. The only match opens at once. Whatever opens takes the place of this
 * screen (see BackStack), so Back does not start listening again. [query]: what the system search has already heard.
 */
@Composable
fun VoiceScreen(nav: Nav, query: String? = null) {
    val library = LocalServices.current.library
    var heard by remember { mutableStateOf(query?.takeIf { it.isNotBlank() }) }
    var hits by remember { mutableStateOf<List<Node>?>(null) }

    LaunchedEffect(heard) {
        hits = null
        val text = heard ?: return@LaunchedEffect
        val found = quiet { library.search(text) }.orEmpty()
        if (found.size == 1) nav.open(screenOf(found[0])) else hits = found
    }

    Box(Modifier.fillMaxSize().background(Palette.Bg).onBack { nav.back() }) {
        val text = heard
        val found = hits
        when {
            text == null -> WithMicrophone { Listening(R.string.voice_ready) { heard = it } }
            found == null -> Unit // searching the memory of the box takes no time worth a word
            found.isEmpty() -> NotFound(text) { heard = null }
            else -> Found(text, found, onAgain = { heard = null }) { nav.open(screenOf(it)) }
        }
    }
}

/** Asks for the microphone. Refused, it says so: without it the recognizer would only report that it hears nothing. */
@Composable
internal fun WithMicrophone(content: @Composable () -> Unit) {
    val context = LocalContext.current
    val available = remember { SpeechRecognizer.isRecognitionAvailable(context) }
    var allowed by remember { mutableStateOf<Boolean?>(if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) true else null) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed = it }
    LaunchedEffect(Unit) { if (available && allowed == null) ask.launch(Manifest.permission.RECORD_AUDIO) }
    when {
        !available -> Message(stringResource(R.string.voice_unavailable), stringResource(R.string.voice_unavailable_hint))
        allowed == true -> content()
        allowed == false -> Message(stringResource(R.string.voice_refused), stringResource(R.string.voice_refused_hint)) {
            val focus = remember { FocusRequester() }
            FocusAtStart(focus)
            TvButton(
                stringResource(R.string.voice_again), { ask.launch(Manifest.permission.RECORD_AUDIO) }, Modifier.focusRequester(focus),
                primary = true, large = true, icon = Icon.Mic,
            )
        }
    }
}

@Composable
private fun NotFound(text: String, onAgain: () -> Unit) {
    Message(stringResource(R.string.voice_not_found, text), stringResource(R.string.voice_not_found_hint)) {
        val focus = remember { FocusRequester() }
        FocusAtStart(focus)
        TvButton(stringResource(R.string.voice_again), onAgain, Modifier.focusRequester(focus), primary = true, large = true, icon = Icon.Mic)
    }
}

@Composable
private fun Message(title: String, hint: String, button: @Composable () -> Unit = {}) {
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(title, Modifier.widthIn(max = 760.dp), fontSize = Type.Headline, fontWeight = FontWeight.Bold, color = Palette.Text, textAlign = TextAlign.Center)
        Spacer(Modifier.height(12.dp))
        Text(hint, Modifier.widthIn(max = 640.dp), fontSize = Type.Body, color = Palette.Muted, textAlign = TextAlign.Center)
        Spacer(Modifier.height(28.dp))
        button()
    }
}

@Composable
private fun Found(text: String, hits: List<Node>, onAgain: () -> Unit, onOpen: (Node) -> Unit) {
    val first = remember { FocusRequester() }
    FocusAtStart(first, hits)
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center) {
        Text(
            stringResource(R.string.voice_found, text), Modifier.padding(horizontal = ScreenGutter), fontSize = Type.Headline, fontWeight = FontWeight.Bold,
            color = Palette.Text, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        LazyRow(contentPadding = PaddingValues(horizontal = ScreenGutter, vertical = 24.dp), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
            itemsIndexed(hits, key = { _, node -> node.path }) { i, node ->
                TvCard({ onOpen(node) }, if (i == 0) Modifier.width(CARD).focusRequester(first) else Modifier.width(CARD)) {
                    NasTile(node.frames.firstOrNull(), Modifier.size(CARD, 157.dp))
                    Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
                        Text(node.title, fontSize = Type.Title, fontWeight = FontWeight.SemiBold, color = Palette.Text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            listOfNotNull(if (node.subtitle == null) node.year?.toString() else node.dates(), countsText(node.photos, node.videos)).joinToString(", "),
                            fontSize = Type.Caption, color = Palette.Muted, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
        TvButton(stringResource(R.string.voice_again), onAgain, Modifier.padding(start = ScreenGutter), icon = Icon.Mic)
    }
}

private val CARD = 280.dp
