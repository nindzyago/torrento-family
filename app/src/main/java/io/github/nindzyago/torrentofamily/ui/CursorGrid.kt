package io.github.nindzyago.torrentofamily.ui

import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.nindzyago.torrentofamily.data.MediaItem
import kotlinx.coroutines.delay
import kotlin.math.abs

/**
 * Equal tiles in [columns]. The highlight is a number, [at], and the grid brings its row to the second place on the
 * screen; [lit] is false while the highlight is somewhere else. [pictures] are what the tiles show, when they are to be
 * fetched ahead.
 */
@Composable
internal fun CursorGrid(
    count: Int,
    key: (Int) -> Any,
    at: () -> Int,
    lit: () -> Boolean,
    modifier: Modifier,
    columns: Int = GRID_COLUMNS,
    /** rows that fit on the screen */
    page: Int = GRID_PAGE,
    height: Dp = 91.dp,
    padding: PaddingValues = PaddingValues(start = ScreenGutter, end = ScreenGutter, top = 12.dp, bottom = 48.dp),
    pictures: List<MediaItem> = emptyList(),
    tile: @Composable (index: Int, focused: Boolean, modifier: Modifier) -> Unit,
) {
    val rows = (count - 1) / columns + 1
    val place by rememberUpdatedState(at)
    val isLit by rememberUpdatedState(lit)
    val top by remember(rows, columns, page) { derivedStateOf { topRow(place() / columns, rows, page) } }
    val grid = rememberLazyGridState(initialFirstVisibleItemIndex = top * columns)
    val step = with(LocalDensity.current) { (height + 10.dp).toPx() }
    LaunchedEffect(top, rows) {
        val by = (top - grid.firstVisibleItemIndex / columns) * step - grid.firstVisibleItemScrollOffset
        if (abs(by) > 3.5f * step) grid.scrollToItem(top * columns) else if (abs(by) >= 1f) grid.animateScrollBy(by, tween(120))
    }
    val images = LocalServices.current.images
    LaunchedEffect(top, pictures) {
        if (pictures.isEmpty()) return@LaunchedEffect
        delay(400)
        val from = ((top + page) * columns).coerceAtMost(pictures.size)
        images.prefetch(pictures.subList(from, (from + 2 * page * columns).coerceAtMost(pictures.size)))
    }
    LazyVerticalGrid(
        GridCells.Fixed(columns), modifier, grid, padding,
        verticalArrangement = Arrangement.spacedBy(10.dp), horizontalArrangement = Arrangement.spacedBy(9.6.dp), userScrollEnabled = false,
    ) {
        items(count, key = key) { i ->
            // only the two tiles between which the highlight moves are drawn again
            val focused by remember(i) { derivedStateOf { isLit() && place() == i } }
            tile(i, focused, Modifier.height(height))
        }
    }
}
