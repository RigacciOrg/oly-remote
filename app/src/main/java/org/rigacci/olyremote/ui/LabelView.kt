package org.rigacci.olyremote.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.isUnspecified
import androidx.compose.ui.unit.sp
import org.rigacci.olyremote.camera.LabelPart
import org.rigacci.olyremote.camera.PropertyLabels
import androidx.compose.ui.unit.dp

/**
 * Renders a label made of [LabelPart]s in one row: text, icons, strings of
 * letter-shaped icons, and bracketed icons. All parts share one colour so a label
 * can be dimmed or highlighted as a whole.
 */
@Composable
fun LabelView(
    parts: List<LabelPart>,
    iconSize: Dp,
    fontSize: TextUnit,
    color: Color,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(iconSize * 0.25f),
    ) {
        parts.forEach { part ->
            when (part) {
                is LabelPart.Text ->
                    Text(part.text, color = color, fontSize = fontSize, maxLines = 1)
                is LabelPart.Icon ->
                    Icon(painterResource(part.res), null, tint = color, modifier = Modifier.size(iconSize))
                is LabelPart.Glyphs ->
                    if (part.maxWidth > 0f) {
                        // Stands in for an icon: icon-high box, at most maxWidth icons wide.
                        Box(Modifier.height(iconSize), contentAlignment = Alignment.Center) {
                            GlyphString(part.text, height = iconSize, color = color,
                                maxWidth = iconSize * part.maxWidth)
                        }
                    } else {
                        GlyphString(part.text, height = iconSize * 0.8f, color = color)
                    }
                is LabelPart.Bracketed -> Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("[", color = color, fontSize = fontSize)
                    Icon(painterResource(part.res), null, tint = color, modifier = Modifier.size(iconSize * 0.8f))
                    Text("]", color = color, fontSize = fontSize)
                }
            }
        }
    }
}

/**
 * A takemode's icon at the round button's size (38 dp; letter icons such as
 * "SCN" 20 dp high). The same on the button and in its list.
 */
@Composable
fun TakeModeIcon(mode: String, color: Color) {
    when (val label = PropertyLabels.takeModeLabel(mode)) {
        is LabelPart.Glyphs -> GlyphString(label.text, height = 20.dp, color = color)
        else -> LabelView(listOf(label), iconSize = 38.dp, fontSize = 16.sp, color = color)
    }
}

/**
 * A string drawn with the letter-shaped icons, e.g. "CWB1". Each glyph is cropped
 * to its measured ink extent ([GLYPHS]) so letters sit evenly instead of each
 * occupying a padded 24x24 box. A character without an icon falls back to bold text.
 * With [maxWidth], the whole string is scaled down (never up) to fit that width.
 */
@Composable
fun GlyphString(text: String, height: Dp, color: Color, maxWidth: Dp = Dp.Unspecified) {
    val chars = text.uppercase()
    val h = if (maxWidth.isUnspecified) height else {
        val natural = glyphStringWidth(chars, height)
        if (natural > maxWidth) height * (maxWidth / natural) else height
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(h * GLYPH_GAP),
    ) {
        chars.forEach { ch ->
            val g = GLYPHS[ch]
            if (g == null) {
                Text(ch.toString(), color = color, fontSize = (h.value * 0.9f).sp, fontWeight = FontWeight.Bold)
            } else {
                Glyph(g, h, color)
            }
        }
    }
}

/** Gap between glyphs, as a fraction of the height. */
private const val GLYPH_GAP = 0.1f

/** Width of [chars] drawn at [height]: ink widths plus gaps (text fallback estimated). */
private fun glyphStringWidth(chars: String, height: Dp): Dp {
    if (chars.isEmpty()) return height * 0f
    val units = chars.sumOf { ch ->
        val g = GLYPHS[ch]
        (if (g == null) 0.65f else (g.right - g.left) / g.viewportHeight).toDouble()
    }.toFloat() + GLYPH_GAP * (chars.length - 1)
    return height * units
}

@Composable
private fun Glyph(g: GlyphMetric, height: Dp, color: Color) {
    val painter = painterResource(g.res)
    // `height` maps to the glyph's viewport height, so every letter gets the same
    // scale; a wide glyph (W, 30-unit viewport) is simply drawn wider, never squeezed.
    val width = height * ((g.right - g.left) / g.viewportHeight)
    Canvas(Modifier.size(width, height).clipToBounds()) {
        val k = size.height / g.viewportHeight
        translate(left = -g.left * k) {
            with(painter) {
                draw(Size(g.viewportWidth * k, g.viewportHeight * k), colorFilter = ColorFilter.tint(color))
            }
        }
    }
}
