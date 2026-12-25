package io.github.nindzyago.torrentofamily.ui

import androidx.compose.foundation.background
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DontMemoize
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import io.github.nindzyago.torrentofamily.R
import io.github.nindzyago.torrentofamily.data.Updates

/** A new version of the app: what is new in it, and whether to install it. The download goes on when this screen is left. */
@Composable
internal fun UpdateScreen(nav: Nav) {
    val updates = LocalServices.current.updates
    val state by updates.state.collectAsState()
    val russian = LocalConfiguration.current.locales[0].language == "ru"
    val release = state.release
    val loading = state.loading
    val question = when {
        release == null -> Question(stringResource(R.string.update_none), "", listOf(Question.Answer(stringResource(R.string.back), press = nav::back)), back = nav::back)
        loading != null -> Question(
            stringResource(R.string.update_loading, release.version), stringResource(R.string.update_loading_hint),
            listOf(Question.Answer(stringResource(R.string.stop), press = updates::stop)), progress = loading, back = nav::back,
        )
        state.asking -> Question(
            stringResource(R.string.update_asking), stringResource(R.string.update_asking_hint),
            listOf(Question.Answer(stringResource(R.string.update_ask_again), press = updates::ask), Question.Answer(stringResource(R.string.back), press = nav::back)),
            back = nav::back,
        )
        state.failed -> Question(
            stringResource(R.string.update_failed), stringResource(R.string.update_failed_hint),
            listOf(Question.Answer(stringResource(R.string.try_again), press = updates::install), Question.Answer(stringResource(R.string.update_later), press = nav::back)),
            back = nav::back,
        )
        else -> Question(
            stringResource(R.string.update_title, release.version),
            listOf(remember(release, russian) { Updates.whatsNew(release.notes, russian) }, stringResource(R.string.update_hint)).filter { it.isNotEmpty() }.joinToString("\n\n"),
            listOf(
                Question.Answer(stringResource(R.string.update_install), Icon.Download, updates::install),
                Question.Answer(stringResource(R.string.update_later), press = nav::back),
                Question.Answer(stringResource(R.string.update_skip), press = {
                    updates.skip()
                    nav.back()
                }),
            ),
            back = nav::back,
        )
    }
    // another question starts from its first button
    var at by remember(question.answers.size, question.title) { mutableIntStateOf(0) }
    RemoteSurface(question.label(at), @DontMemoize { key, repeat ->
        at = question.press(key, repeat, at)
        true
    }, Modifier.background(Palette.Bg)) { QuestionWindow(question, at) }
}
