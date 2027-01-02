package io.github.nindzyago.torrentofamily.ui.voice

import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import io.github.nindzyago.torrentofamily.ui.Fonts
import io.github.nindzyago.torrentofamily.R
import io.github.nindzyago.torrentofamily.ui.FocusAtStart
import io.github.nindzyago.torrentofamily.ui.Icon
import io.github.nindzyago.torrentofamily.ui.Palette
import io.github.nindzyago.torrentofamily.ui.Radius
import io.github.nindzyago.torrentofamily.ui.TvButton
import io.github.nindzyago.torrentofamily.ui.TvIcon
import io.github.nindzyago.torrentofamily.ui.Type
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale

private const val TAG = "TorrentoFamily"
/** How long our own recording runs before recognition starts, see [VoiceWarmup]; found on the box. */
private const val WARMUP_MS = 1_000L
private const val MAX_ATTEMPTS = 2
/** Below this level (recognizer RMS in dB) the sound of the remote has not got through. */
private const val SILENCE_RMS = 2f
/** How long the recognized phrase is shown before the search. */
private const val SHOW_RESULT_MS = 900L

private enum class Phase { Warming, Ready, Speaking, Recognizing, Done, Failed }

/**
 * Our own listening screen instead of Google's dialog: shows whether audio arrives (level bar) and what was heard, and
 * retries once on an empty result, since on some boxes the first start of the remote's mic gets lost. From Torrento Drive.
 * [ready] invites to speak.
 */
@Composable
internal fun Listening(@StringRes ready: Int, onResult: (String) -> Unit) {
    val context = LocalContext.current
    val warmup = remember { VoiceWarmup() }
    val result by rememberUpdatedState(onResult)
    var phase by remember { mutableStateOf(Phase.Warming) }
    var level by remember { mutableFloatStateOf(0f) }
    var maxLevel by remember { mutableFloatStateOf(-10f) }
    var partial by remember { mutableStateOf("") }
    var attempt by remember { mutableIntStateOf(1) }
    var session by remember { mutableIntStateOf(0) } // changed to restart listening
    var failure by remember { mutableStateOf<String?>(null) }

    val recognizer = remember { SpeechRecognizer.createSpeechRecognizer(context) }
    val scope = rememberCoroutineScope()

    fun retryOrFail(reason: String) {
        warmup.stop()
        Log.i(TAG, "listen: attempt=$attempt failed ($reason), maxRms=$maxLevel")
        if (attempt < MAX_ATTEMPTS) {
            attempt++
            session++
        } else {
            phase = Phase.Failed
            failure = if (maxLevel < SILENCE_RMS) context.getString(R.string.voice_no_sound) else context.getString(R.string.voice_not_understood, reason)
        }
    }

    val listener = remember {
        object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) { phase = Phase.Ready }
            override fun onBeginningOfSpeech() { phase = Phase.Speaking }
            override fun onRmsChanged(rmsdB: Float) {
                level = rmsdB
                if (rmsdB > maxLevel) maxLevel = rmsdB
            }
            override fun onBufferReceived(buffer: ByteArray?) = Unit
            override fun onEndOfSpeech() {
                phase = Phase.Recognizing
                warmup.stop()
            }
            override fun onPartialResults(partialResults: Bundle?) {
                heard(partialResults)?.let { partial = it }
            }
            override fun onResults(results: Bundle?) {
                val text = heard(results)
                if (text == null) {
                    retryOrFail(context.getString(R.string.voice_err_empty))
                    return
                }
                warmup.stop()
                partial = text
                phase = Phase.Done
                scope.launch {
                    delay(SHOW_RESULT_MS)
                    result(text)
                }
            }
            override fun onError(error: Int) = retryOrFail(context.getString(errorText(error), error))
            override fun onEvent(eventType: Int, params: Bundle?) = Unit
        }
    }

    DisposableEffect(recognizer) {
        recognizer.setRecognitionListener(listener)
        onDispose {
            recognizer.cancel()
            recognizer.destroy()
            warmup.stop()
        }
    }

    LaunchedEffect(session) {
        phase = Phase.Warming
        level = 0f
        maxLevel = -10f
        partial = ""
        failure = null
        recognizer.cancel()
        warmup.start()
        delay(WARMUP_MS) // wait for the remote service to turn on the mic and reroute audio
        recognizer.startListening(
            Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
                .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                // don't cut off early: people don't start speaking right away and they pause
                .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 3000L)
                .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 2000L)
                .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1500L),
        )
        warmup.stop()
    }

    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(142.dp), contentAlignment = Alignment.Center) {
            Box(Modifier.size(142.dp).border(2.dp, Palette.Accent.copy(alpha = 0.25f), CircleShape))
            Box(Modifier.size(110.dp).border(2.dp, Palette.Accent.copy(alpha = 0.45f), CircleShape))
            Box(Modifier.size(78.dp).background(Palette.Accent, CircleShape), contentAlignment = Alignment.Center) {
                TvIcon(Icon.Mic, Palette.OnAccent, 33.dp)
            }
        }
        Spacer(Modifier.height(16.dp))
        Text(
            stringResource(
                when (phase) {
                    Phase.Warming -> if (attempt > 1) R.string.voice_retry else R.string.voice_warming
                    Phase.Ready -> ready
                    Phase.Speaking -> R.string.voice_speaking
                    Phase.Recognizing -> R.string.voice_recognizing
                    Phase.Done -> R.string.voice_done
                    Phase.Failed -> R.string.voice_failed
                },
            ),
            fontSize = Type.Headline, fontFamily = Fonts.Heading, fontWeight = Fonts.HeadingWeight, color = Palette.Text,
        )
        Spacer(Modifier.height(24.dp))
        // audio level: if the bar doesn't move, audio from the remote isn't getting through
        val fraction = ((level + 2f) / 12f).coerceIn(0f, 1f)
        Box(Modifier.width(600.dp).height(16.dp).background(Palette.SurfaceHi, Radius.S)) {
            Box(
                Modifier
                    .fillMaxHeight()
                    .fillMaxWidth(if (phase == Phase.Failed) 0f else fraction)
                    .background(if (maxLevel >= SILENCE_RMS) Palette.Accent else Palette.Muted, Radius.S),
            )
        }
        Spacer(Modifier.height(24.dp))
        Text(partial.ifEmpty { " " }, fontSize = Type.Title, color = Palette.Text, maxLines = 2, textAlign = TextAlign.Center)
        failure?.let {
            Text(it, Modifier.widthIn(max = 700.dp), fontSize = Type.Body, color = Palette.Muted, textAlign = TextAlign.Center)
            Spacer(Modifier.height(24.dp))
            val focus = remember { FocusRequester() }
            FocusAtStart(focus)
            TvButton(stringResource(R.string.voice_again), { attempt = 1; session++ }, Modifier.focusRequester(focus), primary = true, icon = Icon.Mic)
        }
        Spacer(Modifier.height(24.dp))
        Text(stringResource(R.string.voice_back), fontSize = Type.Caption, color = Palette.Muted)
    }
}

private fun heard(results: Bundle?): String? =
    results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.takeIf { it.isNotBlank() }

@StringRes
private fun errorText(code: Int): Int = when (code) {
    SpeechRecognizer.ERROR_NO_MATCH -> R.string.voice_err_no_match
    SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> R.string.voice_err_timeout
    SpeechRecognizer.ERROR_AUDIO -> R.string.voice_err_audio
    SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> R.string.voice_err_network
    SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> R.string.voice_err_busy
    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> R.string.voice_err_permission
    else -> R.string.voice_err_other
}
