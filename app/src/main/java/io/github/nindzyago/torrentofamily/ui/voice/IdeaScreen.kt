package io.github.nindzyago.torrentofamily.ui.voice

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import io.github.nindzyago.torrentofamily.R
import io.github.nindzyago.torrentofamily.data.Idea
import io.github.nindzyago.torrentofamily.data.Sent
import io.github.nindzyago.torrentofamily.ui.ButtonGap
import io.github.nindzyago.torrentofamily.ui.FocusAtStart
import io.github.nindzyago.torrentofamily.ui.Icon
import io.github.nindzyago.torrentofamily.ui.LocalServices
import io.github.nindzyago.torrentofamily.ui.Nav
import io.github.nindzyago.torrentofamily.ui.Palette
import io.github.nindzyago.torrentofamily.ui.TvButton
import io.github.nindzyago.torrentofamily.ui.TvIcon
import io.github.nindzyago.torrentofamily.ui.Type
import io.github.nindzyago.torrentofamily.ui.onBack
import kotlinx.coroutines.launch
import java.util.Locale

/** An idea for the app: say it, read what was heard, send it. Nothing leaves the box before Send. */
@Composable
internal fun IdeaScreen(nav: Nav) {
    val ideas = LocalServices.current.ideas
    val scope = rememberCoroutineScope()
    var text by remember { mutableStateOf("") }
    var listening by remember { mutableStateOf(true) }
    var sending by remember { mutableStateOf(false) }
    var sent by remember { mutableStateOf<Sent?>(null) }

    // Back while adding to an idea keeps what was already said
    val back = { if (listening && text.isNotEmpty()) listening = false else nav.back() }
    BackHandler { back() }
    Box(Modifier.fillMaxSize().background(Palette.Bg).onBack(back)) {
        val result = sent
        when {
            result != null -> Sending(result, nav::back)
            listening -> WithMicrophone {
                Listening(R.string.idea_ready) {
                    text = Idea.join(text, it)
                    listening = false
                }
            }
            else -> Review(
                text, sending,
                onSend = {
                    sending = true
                    // the language the speech was recognized in, see AppLanguage
                    scope.launch { sent = ideas.send(text, Locale.getDefault().language) }
                },
                onAdd = { listening = true },
                onAgain = {
                    text = ""
                    listening = true
                },
            )
        }
    }
}

@Composable
internal fun Review(text: String, sending: Boolean, onSend: () -> Unit, onAdd: () -> Unit, onAgain: () -> Unit) {
    Centered {
        Text(stringResource(R.string.idea_review), fontSize = Type.Body, color = Palette.Muted)
        Spacer(Modifier.height(16.dp))
        Text(
            "«$text»", Modifier.widthIn(max = 760.dp), fontSize = if (text.length > 200) Type.Title else Type.Headline,
            fontWeight = FontWeight.SemiBold, color = Palette.Text, textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(16.dp))
        Text(stringResource(R.string.idea_what), Modifier.widthIn(max = 640.dp), fontSize = Type.Caption, color = Palette.Muted, textAlign = TextAlign.Center)
        Spacer(Modifier.height(28.dp))
        val focus = remember { FocusRequester() }
        FocusAtStart(focus)
        Row(horizontalArrangement = Arrangement.spacedBy(ButtonGap)) {
            val send = stringResource(R.string.idea_send)
            val busy = stringResource(R.string.idea_sending)
            TvButton(if (sending) busy else send, { if (!sending) onSend() }, Modifier.focusRequester(focus), primary = true, large = true, sizedFor = listOf(send, busy))
            if (text.length < Idea.MAX_TEXT) TvButton(stringResource(R.string.idea_add), { if (!sending) onAdd() }, large = true, icon = Icon.Mic)
            TvButton(stringResource(R.string.idea_again), { if (!sending) onAgain() }, large = true)
        }
    }
}

/** What became of it. */
@Composable
internal fun Sending(sent: Sent, onClose: () -> Unit) {
    val (title, hint) = when (sent) {
        Sent.ToAuthor -> R.string.idea_sent to R.string.idea_sent_hint
        Sent.Later -> R.string.idea_later to R.string.idea_later_hint
        Sent.Refused -> R.string.idea_refused to R.string.idea_refused_hint
    }
    Centered {
        TvIcon(if (sent == Sent.Refused) Icon.Info else Icon.Check, Palette.Accent, 48.dp)
        Spacer(Modifier.height(16.dp))
        Text(stringResource(title), fontSize = Type.Headline, fontWeight = FontWeight.Bold, color = Palette.Text)
        Spacer(Modifier.height(12.dp))
        Text(stringResource(hint), Modifier.widthIn(max = 640.dp), fontSize = Type.Body, color = Palette.Muted, textAlign = TextAlign.Center)
        Spacer(Modifier.height(28.dp))
        val focus = remember { FocusRequester() }
        FocusAtStart(focus)
        TvButton(stringResource(R.string.done), onClose, Modifier.focusRequester(focus), primary = true, large = true)
    }
}

@Composable
private fun Centered(content: @Composable () -> Unit) {
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) { content() }
}
