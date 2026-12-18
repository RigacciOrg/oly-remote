package org.rigacci.olyremote.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.rigacci.olyremote.camera.LabelPart
import org.rigacci.olyremote.camera.WidgetState

/** Shown instead of the value when the camera does not expose the property. */
const val UNAVAILABLE_VALUE = "-.-"

private val TITLE_COLOR = Color(0xFFB0B0B0)
private val VALUE_COLOR = Color.White
/** One grey for every inactive value (read-only, off in this takemode, outside Live View): the title's. */
private val READ_ONLY_COLOR = TITLE_COLOR

/**
 * A button on a control bar: the title (e.g. "WB") on top and, below it, the
 * current value as a short label (text and/or icons). An [WidgetState.UNAVAILABLE]
 * property shows "-.-"; a [WidgetState.READ_ONLY] one shows its value dimmed and
 * does not open. The button reports its window bounds so the drop-down can open
 * next to it.
 */
@Composable
fun ControlChip(
    title: String,
    shortLabel: List<LabelPart>,
    state: WidgetState,
    modifier: Modifier = Modifier,
    onOpen: (anchor: Rect) -> Unit,
) {
    var coords by remember { mutableStateOf<LayoutCoordinates?>(null) }

    Surface(
        color = Color(0xCC1E1E1E),
        contentColor = VALUE_COLOR,
        shape = RoundedCornerShape(8.dp),
        modifier = modifier
            .onGloballyPositioned { coords = it }
            .clickable(enabled = state == WidgetState.ENABLED) {
                coords?.let { onOpen(it.boundsInWindow()) }
            },
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
            modifier = Modifier
                .heightIn(min = 54.dp)
                .widthIn(min = 64.dp)
                .padding(horizontal = 10.dp, vertical = 6.dp),
        ) {
            Text(title, fontSize = 11.sp, color = TITLE_COLOR)
            when (state) {
                WidgetState.UNAVAILABLE ->
                    Text(UNAVAILABLE_VALUE, fontSize = 15.sp, color = READ_ONLY_COLOR, fontWeight = FontWeight.Medium)
                else -> LabelView(
                    parts = shortLabel,
                    iconSize = 22.dp,
                    fontSize = 15.sp,
                    color = if (state == WidgetState.READ_ONLY) READ_ONLY_COLOR else VALUE_COLOR,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
    }
}
