package io.github.nindzyago.torrentofamily.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import io.github.nindzyago.torrentofamily.R
import io.github.nindzyago.torrentofamily.data.Show

/** The word on the switch and on the tiles. */
internal val Show.label
    get() = when (this) {
        Show.Photos -> R.string.show_photos
        Show.Videos -> R.string.show_videos
        Show.All -> R.string.show_all
    }

/** "videos only": where the switch itself is not on the screen, so that nobody looks for his photos. */
@Composable
internal fun onlyText(show: Show): String? = when (show) {
    Show.Photos -> stringResource(R.string.only_photos)
    Show.Videos -> stringResource(R.string.only_videos)
    Show.All -> null
}

/** Nothing of the chosen kind here, though there is something else. */
internal val Show.nothing get() = if (this == Show.Photos) R.string.no_photos else R.string.no_videos
