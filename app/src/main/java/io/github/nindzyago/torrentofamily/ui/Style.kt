package io.github.nindzyago.torrentofamily.ui

import android.content.Context
import androidx.annotation.FontRes
import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Border
import androidx.tv.material3.Glow
import androidx.tv.material3.Text
import androidx.tv.material3.Typography
import io.github.nindzyago.torrentofamily.R

// The look that Torrento Drive and Torrento Family share: the themes to choose from, typefaces, corners, what the focus looks like.
// This file is the same in both apps but for the package: change it in both, see CLAUDE.md. Colours are each app's own (Palette).

/** A typeface from one variable font file, in the weights the app uses. */
private fun variable(@FontRes file: Int) = FontFamily(
    listOf(FontWeight.Normal, FontWeight.Medium, FontWeight.SemiBold, FontWeight.Bold, FontWeight.ExtraBold).map {
        Font(file, it, variationSettings = FontVariation.Settings(FontVariation.weight(it.weight)))
    },
)

/**
 * The typefaces to choose from: [body] for everything, [heading] for titles (null: the system's Roboto). Licences: assets/font-licenses.
 * [scale] evens out typefaces that look larger or smaller than others at the same size. The names are saved in the settings.
 */
internal enum class Face(
    val title: String,
    @FontRes private val body: Int?,
    @FontRes private val heading: Int?,
    val weight: FontWeight,
    val spacing: TextUnit,
    val scale: Float,
) {
    Roboto("Roboto", null, null, FontWeight.Bold, (-0.01).em, 1f),
    Tektur("Tektur + Golos", R.font.golos_text, R.font.tektur, FontWeight.SemiBold, 0.em, 0.98f),
    JetBrains("JetBrains Mono", R.font.jetbrains_mono, R.font.jetbrains_mono, FontWeight.ExtraBold, (-0.04).em, 0.9f),
    Onest("Onest", R.font.onest, R.font.onest, FontWeight.Bold, (-0.01).em, 0.98f),
    Exo("Exo 2", R.font.exo2, R.font.exo2, FontWeight.Bold, 0.em, 1f);

    val bodyFamily: FontFamily by lazy { body?.let(::variable) ?: FontFamily.Default }
    val headingFamily: FontFamily by lazy { if (heading == body) bodyFamily else variable(heading!!) }
}

/** Corners: [s] tags, keys and bars, [button] everything one presses, [row] rows of a list, [m] cards, [l] panels, [note] short messages. */
internal class Corners(val s: Shape, val button: Shape, val row: Shape, val m: Shape, val l: RoundedCornerShape, val note: Shape, val picture: Dp)

/** The themes to choose from. The names are saved in the settings. */
internal enum class Look(
    @StringRes val title: Int,
    @StringRes val about: Int,
    val face: Face,
    val corners: Corners,
    val ring: Dp,
    val glow: Boolean,
    val buttonScale: Float,
    val cardScale: Float,
    val wideScale: Float,
    /** Everything stands in windows with a thin frame and a name on it, as on a desktop that tiles its windows. */
    val windows: Boolean = false,
) {
    Classic(
        R.string.look_classic, R.string.look_classic_about, Face.Roboto,
        Corners(round(8), RoundedCornerShape(50), round(12), round(12), round(16), RoundedCornerShape(50), 8.dp),
        ring = 2.dp, glow = false, buttonScale = 1.05f, cardScale = 1.02f, wideScale = 1.02f,
    ),
    Techno(
        R.string.look_techno, R.string.look_techno_about, Face.Tektur,
        Corners(round(7), round(12), round(12), round(16), round(20), round(16), 12.dp),
        ring = 3.dp, glow = true, buttonScale = 1.05f, cardScale = 1.03f, wideScale = 1.02f,
    ),
    Omarchy(
        R.string.look_omarchy, R.string.look_omarchy_about, Face.JetBrains,
        Corners(round(0), round(0), round(0), round(0), round(0), round(0), 0.dp),
        ring = 2.dp, glow = false, buttonScale = 1f, cardScale = 1f, wideScale = 1f, windows = true,
    ),
}

private fun round(dp: Int) = RoundedCornerShape(dp.dp)

/** The chosen theme and typeface, kept in the settings. Whatever is drawn with them changes at once. */
internal object Style {
    var look by mutableStateOf(Look.Classic)
        private set

    /** Null: the theme's own. */
    var chosenFace by mutableStateOf<Face?>(null)
        private set
    val face: Face get() = chosenFace ?: look.face
    val windows: Boolean get() = look.windows

    fun load(context: Context) {
        val prefs = prefs(context)
        look = lookNamed(prefs.getString(LOOK, null))
        chosenFace = faceNamed(prefs.getString(FACE, null))
    }

    fun choose(context: Context, look: Look) {
        this.look = look
        prefs(context).edit().putString(LOOK, look.name).apply()
    }

    fun choose(context: Context, face: Face?) {
        chosenFace = face
        prefs(context).edit().apply { if (face == null) remove(FACE) else putString(FACE, face.name) }.apply()
    }

    private fun prefs(context: Context) = context.getSharedPreferences("style", Context.MODE_PRIVATE)
    private const val LOOK = "look"
    private const val FACE = "face"
}

/** A theme that this version does not have (any more) gives the usual one. */
internal fun lookNamed(name: String?): Look = Look.entries.firstOrNull { it.name == name } ?: Look.Classic

internal fun faceNamed(name: String?): Face? = Face.entries.firstOrNull { it.name == name }

/** The typefaces in use: [Body] for everything, [Heading] for the titles drawn by [Heading]. */
internal object Fonts {
    val Body: FontFamily get() = Style.face.bodyFamily
    val Heading: FontFamily get() = Style.face.headingFamily
    val HeadingWeight: FontWeight get() = Style.face.weight
}

/** What a [Text] without a style of its own is set in: `bodyLarge`, and `labelLarge` inside a button. */
internal val AppTypography: Typography
    get() = Typography().let {
        it.copy(
            bodyLarge = it.bodyLarge.copy(fontFamily = Fonts.Body, letterSpacing = 0.sp),
            labelLarge = it.labelLarge.copy(fontFamily = Fonts.Body, letterSpacing = 0.sp),
        )
    }

/** A title, from [Type.Title] up; its lines are as far apart as its size asks for. */
@Composable
internal fun Heading(text: String, size: TextUnit, modifier: Modifier = Modifier, color: Color = Palette.Text, maxLines: Int = 1) {
    Text(
        text,
        modifier = modifier,
        color = color,
        fontFamily = Fonts.Heading,
        fontWeight = Fonts.HeadingWeight,
        fontSize = size * Style.face.scale,
        letterSpacing = Style.face.spacing,
        lineHeight = 1.2.em,
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis,
    )
}

/** The corners of the chosen theme, see [Corners]. */
internal object Radius {
    val S: Shape get() = Style.look.corners.s
    val Button: Shape get() = Style.look.corners.button
    val Row: Shape get() = Style.look.corners.row
    val M: Shape get() = Style.look.corners.m
    val L: RoundedCornerShape get() = Style.look.corners.l
    val Note: Shape get() = Style.look.corners.note
    /** Of a picture, in dp: the frame around it needs the number. */
    val Picture: Dp get() = Style.look.corners.picture
}

private val GlowColor: Color get() = Palette.Accent.copy(alpha = 0.4f)

/** The soft light around whatever has the focus, in the themes that have it. */
internal val FocusGlow: Glow get() = if (Style.look.glow) Glow(GlowColor, 10.dp) else Glow.None

/** The same light for what is not a TV button or card. */
internal fun Modifier.focusGlow(focused: Boolean, shape: Shape): Modifier =
    if (focused && Style.look.glow) dropShadow(shape, Shadow(radius = 10.dp, color = GlowColor)) else this

/** The frame of a focused card. */
internal val FocusRing: BorderStroke get() = BorderStroke(Style.look.ring, Palette.Accent)

/** How much a focused button grows; the TV default (1.1) sticks out of rows and gets its ends cut off. */
internal val ButtonFocusScale: Float get() = Style.look.buttonScale
internal val CardFocusScale: Float get() = Style.look.cardScale

/** For a card as wide as the screen. */
internal val WideFocusScale: Float get() = Style.look.wideScale

/** A card at rest: in a window it is a plain line of it. */
internal val CardFill: Color get() = if (Style.windows) Color.Transparent else Palette.Surface

/** A button at rest: muted, [primary] with a dim accent; in windows both are only frames. */
internal fun buttonFill(primary: Boolean = false, selected: Boolean = false): Color = when {
    Style.windows && !selected -> Color.Transparent
    primary -> Palette.AccentDim
    selected -> Palette.Text
    else -> Palette.Glass
}

internal fun buttonBorder(primary: Boolean = false, selected: Boolean = false): Border = Border(
    when {
        Style.windows && primary -> BorderStroke(2.dp, Palette.AccentDim)
        primary || selected -> BorderStroke(1.dp, Color.Transparent)
        else -> BorderStroke(if (Style.windows) 2.dp else 1.dp, Palette.Line)
    },
    shape = Radius.Button,
)

/**
 * In a theme with windows: a frame around this part of the screen, [out] away from it, with [title] on its upper edge, lit while
 * the focus is inside. It is drawn outside of the part itself, so nothing moves; in the other themes there is none.
 */
@Composable
internal fun Modifier.window(title: String? = null, out: Dp = 12.dp): Modifier {
    if (!Style.windows) return this
    var active by remember { mutableStateOf(false) }
    val measurer = rememberTextMeasurer()
    val style = TextStyle(fontFamily = Fonts.Body, fontSize = 14.sp, fontWeight = if (active) FontWeight.Bold else FontWeight.Normal)
    return onFocusChanged { active = it.hasFocus }.drawBehind {
        val o = out.toPx()
        val line = 2.dp.toPx()
        val frame = Size(size.width + 2 * o, size.height + 2 * o)
        drawRect(Palette.Bg.copy(alpha = 0.88f), Offset(-o, -o), frame)
        drawRect(if (active) Palette.Accent else WindowLine, Offset(-o + line / 2, -o + line / 2), Size(frame.width - line, frame.height - line), style = Stroke(line))
        if (title == null) return@drawBehind
        val room = (frame.width - 40.dp.toPx()).toInt()
        if (room <= 0) return@drawBehind
        val name = measurer.measure(title.lowercase(), style, TextOverflow.Ellipsis, maxLines = 1, constraints = Constraints(maxWidth = room))
        val at = Offset(-o + 16.dp.toPx(), -o + line / 2 - name.size.height / 2f)
        val side = 6.dp.toPx()
        drawRect(Palette.Bg, at.copy(x = at.x - side), Size(name.size.width + 2 * side, name.size.height.toFloat()))
        drawText(name, if (active) Palette.Accent else Palette.Muted, at)
    }
}

private val WindowLine = Color(0xFF474A52)

/** In a theme with windows a bar that fills up is made of cells. */
internal fun Modifier.cells(): Modifier = if (!Style.windows) this else drawWithContent {
    drawContent()
    val step = 12.dp.toPx()
    val gap = 2.dp.toPx()
    var x = step - gap
    while (x < size.width) {
        drawRect(Palette.Bg, Offset(x, 0f), Size(gap, size.height))
        x += step
    }
}

/** The mark of one of several: round, or typed in a theme with windows. */
@Composable
internal fun RadioMark(selected: Boolean, modifier: Modifier = Modifier) {
    val color = if (selected) Palette.Accent else Palette.Muted
    if (Style.windows) return Typed(if (selected) "(•)" else "( )", color, modifier)
    Box(modifier.size(18.dp).border(2.dp, color, CircleShape), contentAlignment = Alignment.Center) {
        if (selected) Box(Modifier.size(8.dp).background(Palette.Accent, CircleShape))
    }
}

/** An on/off mark: a switch, or typed in a theme with windows. */
@Composable
internal fun SwitchMark(on: Boolean, modifier: Modifier = Modifier) {
    if (Style.windows) return Typed(if (on) "[x]" else "[ ]", if (on) Palette.Accent else Palette.Muted, modifier)
    Box(
        modifier.size(38.dp, 22.dp).background(if (on) Palette.Accent else Color(0xFF3A3F4B), CircleShape).padding(3.dp),
        contentAlignment = if (on) Alignment.CenterEnd else Alignment.CenterStart,
    ) { Box(Modifier.size(16.dp).background(Color.White, CircleShape)) }
}

@Composable
private fun Typed(mark: String, color: Color, modifier: Modifier) {
    Text(mark, modifier, color = color, fontFamily = Face.JetBrains.bodyFamily, fontWeight = FontWeight.Bold, fontSize = 17.sp, maxLines = 1, softWrap = false)
}
