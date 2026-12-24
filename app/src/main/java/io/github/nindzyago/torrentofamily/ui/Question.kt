package io.github.nindzyago.torrentofamily.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import io.github.nindzyago.torrentofamily.R
import io.github.nindzyago.torrentofamily.data.Deletion
import io.github.nindzyago.torrentofamily.ui.viewer.RemoteKey

/** A window over the screen with a few buttons in a row; [back] is what the Back key does. */
internal class Question(val title: String, val text: String, val answers: List<Answer>, val progress: Float? = null, val back: () -> Unit) {
    class Answer(val label: String, val icon: Icon? = null, val press: () -> Unit)

    /** Everything goes here while the window is open. Returns the button the highlight is on now. */
    fun press(key: RemoteKey, repeat: Int, at: Int): Int {
        val here = at.coerceIn(0, (answers.size - 1).coerceAtLeast(0))
        when (key) {
            RemoteKey.Left -> return (here - 1).coerceAtLeast(0)
            RemoteKey.Right -> return (here + 1).coerceIn(0, (answers.size - 1).coerceAtLeast(0))
            RemoteKey.Ok -> if (repeat == 0) answers.getOrNull(here)?.press?.invoke()
            RemoteKey.Back -> back()
            else -> Unit
        }
        return here
    }

    fun label(at: Int) = title + ". " + answers.getOrNull(at.coerceIn(0, (answers.size - 1).coerceAtLeast(0)))?.label.orEmpty()
}

@Composable
internal fun BoxScope.QuestionWindow(question: Question, at: Int) {
    Box(Modifier.fillMaxSize().background(Color(0xB3000000)))
    Column(
        Modifier.align(Alignment.Center).width(600.dp)
            .background(Color(0xFF20232C), RoundedCornerShape(24.dp)).border(1.dp, Color(0x33FFFFFF), RoundedCornerShape(24.dp))
            .padding(horizontal = 32.dp, vertical = 28.dp),
    ) {
        Text(question.title, fontSize = Type.Headline, fontWeight = FontWeight.Bold, color = Palette.Text, lineHeight = 32.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (question.progress != null) {
            Spacer(Modifier.height(16.dp))
            ProgressLine(question.progress, Modifier.fillMaxWidth().height(6.dp))
        }
        if (question.text.isNotEmpty()) {
            Spacer(Modifier.height(12.dp))
            Text(question.text, fontSize = Type.Body, color = Color(0xFFC9CDD6), lineHeight = 24.sp)
        }
        Spacer(Modifier.height(24.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(ButtonGap)) {
            question.answers.forEachIndexed { i, a -> Pill(a.label, i == at.coerceIn(question.answers.indices), icon = a.icon) }
        }
    }
}

@Composable
internal fun ProgressLine(part: Float, modifier: Modifier) {
    Box(modifier.background(Color(0x40FFFFFF), RoundedCornerShape(50))) {
        Box(Modifier.fillMaxHeight().fillMaxWidth(part.coerceIn(0f, 1f)).background(Palette.Accent, RoundedCornerShape(50)))
    }
}

/** The window over a screen while files are being deleted and after it: [onLeave] closes the screen, the deletion goes on; [onSeen] when the user has read the result. */
@Composable
internal fun deletionWindow(deletion: Deletion, onStop: () -> Unit, onLeave: () -> Unit, onSeen: () -> Unit): Question {
    if (deletion.running) {
        return Question(
            stringResource(R.string.deleting, grouped(deletion.done), grouped(deletion.total)), stringResource(R.string.deleting_hint),
            listOf(Question.Answer(stringResource(R.string.stop), press = onStop)),
            progress = if (deletion.total == 0) 0f else deletion.done.toFloat() / deletion.total,
            back = onLeave,
        )
    }
    val lines = buildList {
        val reasons = deletion.left.entries.groupBy({ reason(it.key) }, { it.value }).mapValues { it.value.sum() }
        reasons.forEach { (text, n) -> add(stringResource(text, grouped(n))) }
        if (deletion.stopped) add(stringResource(R.string.deleted_stopped, grouped(deletion.total - deletion.done)))
        if (deletion.deleted < deletion.total) add(stringResource(R.string.deleted_rest))
    }
    return Question(
        stringResource(if (deletion.deleted == 0) R.string.deleted_none else R.string.deleted_count, grouped(deletion.deleted)),
        lines.joinToString("\n"), listOf(Question.Answer(stringResource(R.string.done), press = onSeen)), back = onSeen,
    )
}

/** Why files are still there. */
private fun reason(code: String): Int = when (code) {
    "denied" -> R.string.left_denied
    "changed" -> R.string.left_changed
    "kept" -> R.string.left_kept
    "early" -> R.string.left_early
    in Deletion.AWAY -> R.string.left_offline
    else -> R.string.left_other
}

/** The window that asks before files are deleted for good; the highlight belongs on the second button, "no". */
@Composable
internal fun deletionQuestion(count: Int, onDelete: () -> Unit, onCancel: () -> Unit) = Question(
    stringResource(R.string.delete_title, filesText(count)), stringResource(R.string.delete_text),
    listOf(Question.Answer(stringResource(R.string.delete), Icon.Trash, onDelete), Question.Answer(stringResource(R.string.cancel), press = onCancel)),
    back = onCancel,
)
