package io.github.nindzyago.torrentofamily.ui.viewer

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import io.github.nindzyago.torrentofamily.R
import io.github.nindzyago.torrentofamily.data.Deletion
import io.github.nindzyago.torrentofamily.data.MediaItem
import io.github.nindzyago.torrentofamily.ui.Icon
import io.github.nindzyago.torrentofamily.ui.LocalLiked
import io.github.nindzyago.torrentofamily.ui.Question
import io.github.nindzyago.torrentofamily.ui.Services
import io.github.nindzyago.torrentofamily.ui.homeOf
import io.github.nindzyago.torrentofamily.ui.leftBecause
import io.github.nindzyago.torrentofamily.ui.placeText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Back held in the viewer: deletes the file on the screen from the NAS, after a question. Only hidden files are ever deleted
 * (see Library.delete), so it is hidden first, and comes back when the NAS has refused.
 */
internal class Removal(private val viewer: Viewer, private val services: Services) {
    private enum class Step { Ask, Working, Failed, Busy }

    private var item by mutableStateOf<MediaItem?>(null)
    private var step by mutableStateOf(Step.Ask)
    private var reason by mutableStateOf<String?>(null)
    /** The highlighted button. */
    var answer by mutableIntStateOf(NO)
    /** The viewer is closed: what goes on is of no concern to it. */
    var closed = false

    val open get() = item != null

    /** False when there is nothing to delete. */
    fun ask(): Boolean {
        if (open) return true
        val now = viewer.item ?: return false
        viewer.pause()
        answer = NO
        step = if (services.library.deletion.value?.running == true) Step.Busy else Step.Ask
        item = now
        return true
    }

    private fun close() {
        item = null
    }

    private fun delete(doomed: MediaItem) {
        step = Step.Working
        viewer.release()
        // to the end, also when the viewer is closed meanwhile
        services.scope.launch(Dispatchers.Main) {
            val library = services.library
            val wasHidden = doomed.path in services.hidden.paths.value
            if (!wasHidden) library.hide(listOf(doomed))
            library.deletionSeen()
            library.delete(listOf(doomed))
            val end = library.deletion.first { it?.running != true }
            library.deletionSeen()
            val gone = end != null && end.deleted > 0
            if (!gone && !wasHidden) library.unhide(listOf(doomed))
            if (closed) return@launch
            if (gone) {
                close()
                viewer.removed(doomed.path)
            } else {
                reason = end?.left?.keys?.firstOrNull()
                answer = 0
                step = Step.Failed
            }
        }
    }

    /** The window over the picture, null while nobody has asked. */
    @Composable
    fun window(leave: () -> Unit): Question? {
        val now = item ?: return null
        return when (step) {
            Step.Ask -> Question(
                stringResource(if (now.isVideo) R.string.delete_this_video else R.string.delete_this_photo),
                listOfNotNull(
                    now.name + " · " + placeText(homeOf(now.path)),
                    if (now.path in LocalLiked.current) stringResource(R.string.delete_this_liked) else null,
                    if (now.copies.isNotEmpty()) stringResource(R.string.delete_this_copies) else null,
                    stringResource(R.string.delete_this_text),
                ).joinToString("\n"),
                listOf(Question.Answer(stringResource(R.string.delete), Icon.Trash) { delete(now) }, Question.Answer(stringResource(R.string.cancel), press = ::close)),
                back = ::close,
            )
            // a sleeping NAS may take half a minute: one may leave, the deletion goes on
            Step.Working -> Question(stringResource(R.string.working), "", emptyList(), back = leave)
            Step.Busy -> Question(stringResource(R.string.delete_busy), "", listOf(Question.Answer(stringResource(R.string.done), press = ::close)), back = ::close)
            Step.Failed -> Question(
                stringResource(R.string.deleted_none), stringResource(leftBecause(reason ?: "other"), "1") + "\n" + stringResource(R.string.delete_this_stays),
                listOf(Question.Answer(stringResource(R.string.done), press = ::close)), back = ::close,
            )
        }
    }

    private companion object {
        /** "Cancel" is the second button, and the highlight starts on it. */
        const val NO = 1
    }
}
