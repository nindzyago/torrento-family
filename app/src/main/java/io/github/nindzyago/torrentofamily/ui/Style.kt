package io.github.nindzyago.torrentofamily.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Glow
import androidx.tv.material3.Text
import androidx.tv.material3.Typography
import io.github.nindzyago.torrentofamily.R

// The look that Torrento Drive and Torrento Family share: typefaces, corners and what the focus looks like.
// This file is the same in both apps but for the package: change it in both, see CLAUDE.md. Colours are each app's own (Palette).

/** A typeface from one variable font file, in the weights the app uses. */
private fun variable(file: Int) = FontFamily(
    listOf(FontWeight.Normal, FontWeight.Medium, FontWeight.SemiBold, FontWeight.Bold, FontWeight.ExtraBold).map {
        Font(file, it, variationSettings = FontVariation.Settings(FontVariation.weight(it.weight)))
    },
)

/** The app's typefaces: [Body] for everything, [Heading] for the titles drawn by [Heading]. Licences: assets/font-licenses. */
internal object Fonts {
    val Body: FontFamily = variable(R.font.golos_text)
    val Heading: FontFamily = variable(R.font.tektur)
    val HeadingWeight = FontWeight.SemiBold
    val HeadingSpacing = 0.em
    /** Evens out typefaces that look larger or smaller than others at the same size. */
    const val HeadingScale = 0.98f
}

/** What a [Text] without a style of its own is set in: `bodyLarge`, and `labelLarge` inside a button. */
internal val AppTypography = Typography().let {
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
        fontSize = size * Fonts.HeadingScale,
        letterSpacing = Fonts.HeadingSpacing,
        lineHeight = 1.2.em,
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis,
    )
}

/** Corner radii: [S] tags, keys and bars, [Button] everything one presses, [M] cards, [L] panels. */
internal object Radius {
    val S = RoundedCornerShape(7.dp)
    val Button = RoundedCornerShape(12.dp)
    val M = RoundedCornerShape(16.dp)
    val L = RoundedCornerShape(20.dp)
}

/** The soft light around whatever has the focus. */
internal val FocusGlow = Glow(Palette.Accent.copy(alpha = 0.4f), 10.dp)

/** The same light for what is not a TV button or card. */
internal fun Modifier.focusGlow(focused: Boolean, shape: Shape): Modifier =
    if (focused) dropShadow(shape, Shadow(radius = 10.dp, color = Palette.Accent.copy(alpha = 0.4f))) else this

/** The frame of a focused card. */
internal val FocusRing = BorderStroke(3.dp, Palette.Accent)

/** How much a focused button grows; the TV default (1.1) sticks out of rows and gets its ends cut off. */
internal const val ButtonFocusScale = 1.05f
internal const val CardFocusScale = 1.03f

/** For a card as wide as the screen. */
internal const val WideFocusScale = 1.02f
