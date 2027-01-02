package io.github.nindzyago.torrentofamily.ui

import androidx.compose.foundation.border
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.tv.material3.Border
import androidx.tv.material3.Button
import androidx.tv.material3.ButtonDefaults
import androidx.tv.material3.Card
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.LocalContentColor
import androidx.tv.material3.Text
import io.github.nindzyago.torrentofamily.R
import io.github.nindzyago.torrentofamily.data.MediaItem
import io.github.nindzyago.torrentofamily.media.Loading
import io.github.nindzyago.torrentofamily.media.NasTile
import kotlinx.coroutines.delay

/** Palette of Torrento Drive with a pink accent, the hearts too; green and yellow only for the state of the NAS. */
internal object Palette {
    val Bg = Color(0xFF0B0C10)
    val Surface = Color(0xE6181A20)
    val SurfaceHi = Color(0xFF20232C)
    val Line = Color(0x56FFFFFF) // 34 % white: 3.02:1 against Bg for resting borders
    val Glass = Color(0x1FFFFFFF)
    val Text = Color(0xFFF2F3F5)
    val Muted = Color(0xFFA3A8B2)
    val Accent = Color(0xFFFF4F86)
    val AccentSoft = Color(0xFFFF9DBB)
    val AccentDim = Color(0x66FF4F86)
    /** Text and icons on an accent fill: light ones would be 3:1 there. */
    val OnAccent = Color(0xFF0B0C10)
    val Good = Color(0xFF3DDC97)
    val Warn = Color(0xFFFFB547)
}

/** Type scale: nothing below 14sp on a 10-foot screen. */
internal object Type {
    val Caption = 14.sp
    val Body = 17.sp
    val Title = 20.sp
    val Headline = 26.sp
    val Display = 34.sp
    val Hero = 48.sp
    val CaptionLine = 20.sp
}

/** Space between buttons in a row: room for the focused button's scale-up and its rounded ends. */
internal val ButtonGap = 12.dp

/** Left and right inset of the content from the screen edge. */
internal val ScreenGutter = 48.dp

/** Remote-friendly card: when focused, slightly lighter, with an accent frame, a glow and a slight scale-up, less for a [wide] one. */
@Composable
internal fun TvCard(onClick: () -> Unit, modifier: Modifier = Modifier, wide: Boolean = false, content: @Composable ColumnScope.() -> Unit) {
    Card(
        onClick = onClick,
        modifier = modifier,
        shape = CardDefaults.shape(Radius.M),
        colors = CardDefaults.colors(containerColor = CardFill, focusedContainerColor = Palette.SurfaceHi),
        border = CardDefaults.border(
            border = Border(BorderStroke(0.dp, Color.Transparent), shape = Radius.M),
            focusedBorder = Border(FocusRing, shape = Radius.M),
        ),
        scale = CardDefaults.scale(focusedScale = if (wide) WideFocusScale else CardFocusScale),
        glow = CardDefaults.glow(focusedGlow = FocusGlow),
        content = content,
    )
}

/**
 * Button: muted at rest, bright accent when focused; [primary] keeps a dim accent at rest so it still stands out.
 * [sizedFor] lists every text the button can show: it is as wide as the longest, so it keeps its size.
 */
@Composable
internal fun TvButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    primary: Boolean = false,
    selected: Boolean = false,
    large: Boolean = false,
    icon: Icon? = null,
    sizedFor: List<String> = emptyList(),
) {
    Button(
        onClick = onClick,
        modifier = modifier,
        shape = ButtonDefaults.shape(Radius.Button),
        contentPadding = if (large) PaddingValues(horizontal = 22.dp, vertical = 12.dp) else PaddingValues(horizontal = 14.dp, vertical = 7.dp),
        colors = ButtonDefaults.colors(
            containerColor = buttonFill(primary, selected),
            contentColor = if (selected && !primary) Palette.Bg else Palette.Text,
            focusedContainerColor = Palette.Accent,
            focusedContentColor = Palette.OnAccent,
        ),
        border = ButtonDefaults.border(border = buttonBorder(primary, selected)),
        scale = ButtonDefaults.scale(focusedScale = ButtonFocusScale),
        glow = ButtonDefaults.glow(focusedGlow = FocusGlow),
    ) {
        if (icon != null) {
            TvIcon(icon, LocalContentColor.current, if (large) 17.dp else 14.dp)
            Spacer(Modifier.width(if (large) 9.dp else 6.dp))
        }
        val size = if (large) Type.Body else Type.Caption
        val weight = if (large) FontWeight.SemiBold else FontWeight.Medium
        // the other texts take up room invisibly, so the button is as wide as the longest of them
        Box(contentAlignment = Alignment.Center) {
            sizedFor.forEach { Text(it, fontSize = size, fontWeight = weight, maxLines = 1, softWrap = false, modifier = Modifier.alpha(0f)) }
            Text(text, fontSize = size, fontWeight = weight, maxLines = 1, softWrap = false)
        }
    }
}

/**
 * A button without a focus of its own, for the screens that move their highlight themselves (see [RemoteSurface]):
 * [focused] says whether the highlight is on it, [selected] that it is the chosen one of several. Without [text] only the
 * icon is seen.
 */
@Composable
internal fun Pill(text: String?, focused: Boolean, modifier: Modifier = Modifier, icon: Icon? = null, sides: Dp = 18.dp, selected: Boolean = false, sign: Color? = null) {
    val content = if (focused) Palette.OnAccent else if (selected) Palette.Bg else Palette.Text
    Row(
        modifier
            .height(36.dp)
            .then(if (focused) Modifier.graphicsLayer { scaleX = ButtonFocusScale; scaleY = ButtonFocusScale } else Modifier)
            .focusGlow(focused, Radius.Button)
            .background(if (focused) Palette.Accent else if (selected) Palette.Text else Palette.Glass, Radius.Button)
            .then(if (Style.windows && !focused && !selected) Modifier.border(1.dp, Palette.Line, Radius.Button) else Modifier)
            .padding(horizontal = sides),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            TvIcon(icon, if (focused || sign == null) content else sign, 16.dp)
            if (text != null) Spacer(Modifier.width(8.dp))
        }
        if (text != null) Text(text, fontSize = 15.sp, fontWeight = FontWeight.Medium, color = content, maxLines = 1, softWrap = false)
    }
}

/**
 * A button that shows only its icon says its [name] below itself, over whatever is there: in the button the name would make it
 * wider and push its neighbours aside with every step of the highlight. Null: nothing to say now.
 */
@Composable
internal fun Named(name: String?, button: @Composable () -> Unit) {
    Box {
        button()
        if (name != null) Text(
            name, fontSize = Type.Caption, fontWeight = FontWeight.Medium, color = Palette.Text, maxLines = 1, softWrap = false,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                // takes up no room
                .layout { text, _ ->
                    val placed = text.measure(Constraints())
                    layout(0, 0) { placed.place(-placed.width / 2, 6.dp.roundToPx()) }
                }
                // solid: there may be another button under it
                .background(Color(0xFF262A36), Radius.Button)
                .padding(horizontal = 10.dp, vertical = 3.dp),
        )
    }
}

/**
 * A picture from the NAS, also without a focus of its own. Under the highlight it grows a little and gets an accent border
 * with a dark gap: a border alone is lost on a bright photo. [content] is drawn over the picture and clipped with it.
 */
@Composable
internal fun PictureTile(
    item: MediaItem?,
    focused: Boolean,
    modifier: Modifier = Modifier,
    liked: Boolean = item != null && item.path in LocalLiked.current,
    /** the sign of a tile that has no picture yet */
    empty: Icon? = null,
    content: @Composable BoxScope.() -> Unit = {},
) {
    Box(
        modifier
            .zIndex(if (focused) 1f else 0f)
            .then(
                if (!focused) Modifier else Modifier
                    .graphicsLayer { scaleX = ButtonFocusScale; scaleY = ButtonFocusScale }
                    .drawBehind {
                        val out = 5.dp.toPx()
                        val line = FocusRing.width.toPx()
                        // round enough to run along the picture's own corners
                        val round = CornerRadius(if (Style.windows) 0f else out + Radius.Picture.toPx())
                        // the glow of [focusGlow], in rings: blurring one for every picture the highlight passes takes a small box too long
                        if (Style.look.glow) for (i in 5 downTo 1) {
                            val o = out + 2 * i.dp.toPx()
                            drawRoundRect(
                                Palette.Accent.copy(alpha = 0.07f), Offset(-o, -o), Size(size.width + 2 * o, size.height + 2 * o),
                                CornerRadius(round.x + 2 * i.dp.toPx()),
                            )
                        }
                        drawRoundRect(Palette.Bg, Offset(-out, -out), Size(size.width + 2 * out, size.height + 2 * out), round)
                        val mid = out - line / 2
                        drawRoundRect(
                            Palette.Accent, Offset(-mid, -mid), Size(size.width + 2 * mid, size.height + 2 * mid),
                            CornerRadius(round.x - line / 2), style = Stroke(line),
                        )
                    },
            ),
    ) {
        Box(Modifier.fillMaxSize().clip(RoundedCornerShape(Radius.Picture)).background(Palette.SurfaceHi)) {
            if (item != null) {
                NasTile(item, Modifier.fillMaxSize())
                if (item.isVideo) VideoMark(Modifier.align(Alignment.BottomEnd).padding(6.dp))
            } else if (empty != null) {
                TvIcon(empty, NoPicture, 30.dp, Modifier.align(Alignment.Center))
            }
            content()
            if (liked) HeartMark(Modifier.align(Alignment.TopEnd).padding(5.dp))
        }
    }
}

private val NoPicture = Color(0x40FFFFFF)

/** Stands on a tile while its picture is on the way; crossed out when there is none to be had. */
@Composable
internal fun PictureSign(video: Boolean, missing: Boolean, modifier: Modifier = Modifier) {
    TvIcon(
        if (video) Icon.Film else Icon.Picture, NoPicture, 30.dp,
        modifier.drawBehind {
            val r = size.width / 24
            if (missing) drawLine(NoPicture, Offset(-r, size.height + r), Offset(size.width + r, -r), 2 * r)
            // three dots under it: wait
            else for (i in -1..1) drawCircle(NoPicture, 1.5f * r, Offset(size.width / 2 + i * 6 * r, size.height + 5 * r))
        },
    )
}

/** How many of the pictures on the screen have come; seen only when it takes longer than a moment. */
@Composable
internal fun BoxScope.LoadingBar() {
    val services = LocalServices.current
    val loading by services.images.loading.collectAsState()
    val busy = loading != null
    var seen by remember { mutableStateOf(false) }
    var last by remember { mutableStateOf(Loading(0, 1)) }
    loading?.let { last = it }
    LaunchedEffect(busy) {
        delay(if (busy) 350 else 250)
        seen = busy
    }
    if (!seen) return
    Row(
        Modifier.align(Alignment.BottomCenter).padding(bottom = 14.dp).background(Color(0xF2262A36), RoundedCornerShape(50)).padding(horizontal = 18.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ProgressLine(last.done.toFloat() / last.total, Modifier.size(160.dp, 5.dp))
        Spacer(Modifier.width(12.dp))
        Text(stringResource(R.string.loading_pictures, grouped(last.done), grouped(last.total)), fontSize = Type.Caption, color = Palette.Text, maxLines = 1)
    }
}

/** Small play sign in the corner of a video's picture. */
@Composable
internal fun VideoMark(modifier: Modifier = Modifier) {
    Box(modifier.background(Color(0xD90B0C10), CircleShape).padding(5.dp)) { TvIcon(Icon.Play, Palette.Text, 10.dp) }
}

/** The lockup (ring mark with a house and the name), drawn from art/brand/torrento-family-lockup.svg. */
@Composable
internal fun Logo(height: Dp = 32.dp) {
    Image(painterResource(R.drawable.logo_lockup), contentDescription = stringResource(R.string.app_name), modifier = Modifier.height(height))
}
