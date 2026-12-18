package org.rigacci.olyremote.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.rigacci.olyremote.camera.ZoomState
import kotlin.math.ln

/**
 * The power-zoom panel, opened above the Zoom button: − (hold: widemove),
 * the zoom level, + (hold: telemove). Releasing a button sends "off". The level
 * is only an indicator, fed by the stream's zoominfo, on a logarithmic scale
 * (zooming feels even in ratios: 14→28 mm looks like 28→56 mm).
 */
@Composable
fun ZoomPanel(zoom: ZoomState, onStart: (tele: Boolean) -> Unit, onStop: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ZoomButton("−", "Zoom out", enabled = zoom.current > zoom.wide, onPress = { onStart(false) }, onRelease = onStop)
        ZoomLevel(zoom, Modifier.weight(1f).padding(horizontal = 14.dp))
        ZoomButton("+", "Zoom in", enabled = zoom.current < zoom.tele, onPress = { onStart(true) }, onRelease = onStop)
    }
}

/**
 * Hold to zoom. [onRelease] runs whatever ends the press: lifting the finger,
 * a cancelled gesture, the button becoming disabled at the end of the range, or
 * the panel closing.
 */
@Composable
private fun ZoomButton(symbol: String, description: String, enabled: Boolean, onPress: () -> Unit, onRelease: () -> Unit) {
    val haptic = LocalHapticFeedback.current
    val press by rememberUpdatedState(onPress)
    val release by rememberUpdatedState(onRelease)
    var pressed by remember { mutableStateOf(false) }
    Surface(
        color = if (pressed) ZOOM_BUTTON_PRESSED else ZOOM_BUTTON,
        shape = CircleShape,
        modifier = Modifier
            .size(ZOOM_BUTTON_SIZE)
            .semantics { contentDescription = description }
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                detectTapGestures(onPress = {
                    pressed = true
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    press()
                    try {
                        tryAwaitRelease()
                    } finally {
                        pressed = false
                        release()
                    }
                })
            },
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(
                symbol,
                color = if (enabled) Color.White else DISABLED_CONTENT,
                fontSize = 38.sp,
                fontWeight = FontWeight.Bold,
            )
        }
    }
}

/** Track wide..tele with a thumb at the current focal length, values under it. */
@Composable
private fun ZoomLevel(zoom: ZoomState, modifier: Modifier) {
    val fraction = if (zoom.tele > zoom.wide && zoom.current > 0)
        ((ln(zoom.current.toDouble()) - ln(zoom.wide.toDouble())) /
            (ln(zoom.tele.toDouble()) - ln(zoom.wide.toDouble()))).toFloat().coerceIn(0f, 1f)
    else 0f
    Column(modifier) {
        Canvas(Modifier.fillMaxWidth().height(24.dp)) {
            val y = size.height / 2
            val r = 9.dp.toPx()
            val x = r + (size.width - 2 * r) * fraction
            drawLine(TRACK, Offset(r, y), Offset(size.width - r, y), 4.dp.toPx(), StrokeCap.Round)
            drawLine(TRACK_FILLED, Offset(r, y), Offset(x, y), 4.dp.toPx(), StrokeCap.Round)
            drawCircle(Color.White, r, Offset(x, y))
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("${zoom.wide}", color = LIMIT_TEXT, fontSize = 13.sp)
            Text(
                "${zoom.current}mm" + if (zoom.digital > 0) "  ×${zoom.digital}" else "",
                color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold,
            )
            Text("${zoom.tele}", color = LIMIT_TEXT, fontSize = 13.sp)
        }
    }
}

/** Panel background: a little see-through, the image stays visible under it. */
val ZOOM_PANEL_COLOR = Color(0xD91A1A1A)
private val ZOOM_BUTTON_SIZE = 64.dp
private val ZOOM_BUTTON = Color(0xFF3A3A3A)
private val ZOOM_BUTTON_PRESSED = Color(0xFF5A5A5A)
private val TRACK = Color(0xFF555555)
private val TRACK_FILLED = Color(0xFF90CAF9)
private val LIMIT_TEXT = Color(0xFFB0B0B0)
