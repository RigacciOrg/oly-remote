package org.rigacci.olyremote.ui

import android.os.SystemClock
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import org.rigacci.olyremote.R
import org.rigacci.olyremote.camera.CameraController
import org.rigacci.olyremote.camera.CameraProperty
import org.rigacci.olyremote.camera.LabelPart
import org.rigacci.olyremote.camera.LiveCompStage
import org.rigacci.olyremote.camera.NormRect
import org.rigacci.olyremote.camera.StreamInfo
import org.rigacci.olyremote.camera.ShutterKind
import org.rigacci.olyremote.camera.ShutterState
import org.rigacci.olyremote.camera.WidgetState
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

/** A widget on one of the bars: the camera property and the title on its button. */
private class BarItem(val property: CameraProperty, val title: String)

private val TOP_BAR = listOf(
    BarItem(CameraProperty.ISO_SPEED_VALUE, "ISO"),
    BarItem(CameraProperty.SHUT_SPEED_VALUE, "Speed"),
    BarItem(CameraProperty.FOCAL_VALUE, "f-stop"),
    BarItem(CameraProperty.WB_VALUE, "WB"),
)
private val BOTTOM_BAR = listOf(
    BarItem(CameraProperty.EXP_COMP, "EV"),
    BarItem(CameraProperty.ZOOM_INFO, "Zoom"),
    BarItem(CameraProperty.DRIVE_MODE, "Drive"),
)

private val BAR_COLOR = Color(0xFF101010)
private val BUTTON_COLOR = Color(0xFF2A2A2A)
private val AF_GREEN = Color(0xFF66BB6A)
/** A focus that failed (tap-to-focus), shown for a moment. */
private val AF_RED = Color(0xFFE53935)
/** touchactiveframe outline: faint, to show where taps count without spoiling the image. */
private val ACTIVE_FRAME_COLOR = Color(0x59FFFFFF)
private val TOUCH_OFF = Color(0xFF9E9E9E)
/** Content of a disabled button (also the zoom panel). */
internal val DISABLED_CONTENT = Color(0x66FFFFFF)
private val SHUTTER_RED = Color(0xFFD32F2F)
private val SHUTTER_BLUE = Color(0xFF1E88E5)
private val REC_RED = Color(0xFFFF3B30)
private val PRIMARY_BUTTON = 72.dp            // shutter and takemode share this size

/**
 * Rule-of-thirds grid, from Settings: [live] over the Live View image, [preview]
 * over the preview of the last shot.
 */
data class GridOptions(val live: Boolean = true, val preview: Boolean = true)

/** Which widget's drop-down is open, and where its button sits on screen. */
private data class OpenWidget(val property: CameraProperty, val anchor: Rect, val fromTop: Boolean)

@Composable
fun LiveViewScreen(controller: CameraController, grid: GridOptions = GridOptions(), onPlay: () -> Unit = {}) {
    var open by remember { mutableStateOf<OpenWidget?>(null) }
    /** The takemode list is open: where the round button sits on screen. */
    var takeModeAnchor by remember { mutableStateOf<Rect?>(null) }
    /** When the zoom panel was last closed by a touch outside it (uptimeMillis). */
    var zoomClosedAt by remember { mutableLongStateOf(0L) }
    // Back: closes the zoom panel, stops the self-timer, closes the preview; while
    // recording it only says to stop first (leaving would cut the movie). Otherwise
    // (not enabled) back leaves Live View as usual. The lists close on back by themselves.
    val context = LocalContext.current
    val zoomOpen = open?.property == CameraProperty.ZOOM_INFO
    val counting = controller.countdown != null
    val recording = controller.recordingStartedAt != null
    val bulbExposing = controller.bulbStartedAt != null
    val previewShown = controller.previewImage != null
    // Live Composite: Back drops a held reference, or stops the compositing; ignored
    // while the reference is being taken.
    val comp = controller.liveCompStage
    val compBusy = comp == LiveCompStage.REFERENCE || comp == LiveCompStage.READY || comp == LiveCompStage.COMPOSITING
    BackHandler(enabled = zoomOpen || counting || recording || bulbExposing || previewShown || compBusy) {
        when {
            zoomOpen -> { controller.zoomStop(); open = null }
            counting -> controller.cancelSelfTimer()
            recording -> Toast.makeText(context, R.string.back_stop_recording, Toast.LENGTH_SHORT).show()
            comp == LiveCompStage.READY -> controller.abortLiveComp()
            comp == LiveCompStage.COMPOSITING -> controller.stopLiveComp()
            comp == LiveCompStage.REFERENCE -> {}
            bulbExposing -> Toast.makeText(
                context,
                if (controller.shutter.kind == ShutterKind.TIME) R.string.back_stop_exposure else R.string.back_release_shutter,
                Toast.LENGTH_SHORT,
            ).show()
            previewShown -> controller.closePreview()
        }
    }

    // Widgets work only in Live View: a list (or the zoom panel) left open when
    // it stops is closed.
    val controlsEnabled = controller.controlsEnabled
    val zoomEnabled = controller.zoomEnabled
    LaunchedEffect(controlsEnabled, zoomEnabled) {
        val o = open
        if (o != null && !(if (o.property == CameraProperty.ZOOM_INFO) zoomEnabled else controlsEnabled)) open = null
        if (!controlsEnabled) takeModeAnchor = null
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        Column(Modifier.fillMaxSize()) {
            ControlBar(controller, TOP_BAR) { p, a -> open = OpenWidget(p, a, fromTop = true) }

            // The info strip (shots left / recording time, focus mode, warnings)
            // right under the top widgets; below it the live frame, 4:3, centred in
            // the space left, as large as fits (smaller on a short screen).
            InfoStrip(controller)
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                LiveFrame(controller, grid, Modifier.aspectRatio(4f / 3f))
            }

            ControlBar(controller, BOTTOM_BAR) { p, a ->
                // The zoom panel lets touches through: a tap on the Zoom button first
                // closes it (outside touch), then arrives here. Just closed = toggle off.
                val justClosed = p == CameraProperty.ZOOM_INFO &&
                    SystemClock.uptimeMillis() - zoomClosedAt < ZOOM_TOGGLE_MS
                if (!justClosed) open = OpenWidget(p, a, fromTop = false)
            }
            PrimaryControls(controller, onPlay) { anchor -> takeModeAnchor = anchor }
        }

        // Overlay: one drop-down, next to whichever button was tapped — downward
        // from the top bar, upward from the bottom one, flipping to stay on screen.
        open?.takeIf { controlsEnabled && it.property != CameraProperty.ZOOM_INFO }?.let { ow ->
            val live = controller.param(ow.property) ?: return@let
            Popup(
                popupPositionProvider = AnchoredProvider(ow.anchor, ow.fromTop),
                onDismissRequest = { open = null },
                properties = PopupProperties(focusable = true),
            ) {
                Surface(color = Color(0xF21A1A1A), shape = RoundedCornerShape(12.dp), tonalElevation = 8.dp) {
                    CameraParameterSelector(
                        param = live,
                        onSelect = { key -> controller.select(live.property, key); open = null },
                    )
                }
            }
        }

        // The power-zoom panel, wide, centred above the Zoom button. Not focusable:
        // a tap outside closes it *and* reaches what is under it (e.g. the shutter).
        open?.takeIf { zoomEnabled && it.property == CameraProperty.ZOOM_INFO }?.let { ow ->
            val zoom = controller.zoom ?: return@let
            Popup(
                popupPositionProvider = CenteredAboveProvider(ow.anchor, with(LocalDensity.current) { 8.dp.roundToPx() }),
                onDismissRequest = {
                    controller.zoomStop()
                    open = null
                    zoomClosedAt = SystemClock.uptimeMillis()
                },
                properties = PopupProperties(focusable = false),
            ) {
                Surface(
                    color = ZOOM_PANEL_COLOR,
                    shape = RoundedCornerShape(12.dp),
                    tonalElevation = 8.dp,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                ) {
                    ZoomPanel(zoom, onStart = controller::zoomStart, onStop = controller::zoomStop)
                }
            }
        }

        // The takemode list: icons only, centred above the round button.
        takeModeAnchor?.takeIf { controlsEnabled && controller.takeModeEnabled }?.let { anchor ->
            val margin = 8.dp
            // As tall as the space above the button allows; beyond that it scrolls.
            val maxHeight = with(LocalDensity.current) { anchor.top.toDp() } - margin * 2
            Popup(
                popupPositionProvider = CenteredAboveProvider(anchor, with(LocalDensity.current) { margin.roundToPx() }),
                onDismissRequest = { takeModeAnchor = null },
                properties = PopupProperties(focusable = true),
            ) {
                Surface(color = Color(0xF21A1A1A), shape = RoundedCornerShape(12.dp), tonalElevation = 8.dp) {
                    TakeModeList(
                        modes = controller.takeModes,
                        current = controller.takeMode,
                        maxHeight = maxHeight.coerceAtLeast(TAKE_MODE_LIST_WIDTH),
                        onSelect = { mode -> controller.selectTakeMode(mode); takeModeAnchor = null },
                    )
                }
            }
        }
    }
}

@Composable
private fun ControlBar(
    controller: CameraController,
    items: List<BarItem>,
    onOpen: (CameraProperty, Rect) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(BAR_COLOR)
            .padding(horizontal = 6.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        items.forEach { item ->
            val p = controller.param(item.property)
            val state = p?.state ?: WidgetState.UNAVAILABLE
            ControlChip(
                title = controller.titleOf(item.property, item.title),
                shortLabel = p?.shortLabel ?: emptyList(),
                // Outside Live View, or when the takemode makes it inactive, an
                // active widget looks (and acts) read-only: value in grey, no list.
                // The zoom follows its own rule (motorized lens, ctrlzoom).
                state = if (state == WidgetState.ENABLED && !usable(controller, item.property)) WidgetState.READ_ONLY else state,
                onOpen = { anchor -> onOpen(item.property, anchor) },
            )
        }
    }
}

/** Play (review last shot) · shutter · takemode — the prominent row. */
@Composable
private fun PrimaryControls(controller: CameraController, onPlay: () -> Unit, onOpenTakeMode: (Rect) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(BAR_COLOR)
            .padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceEvenly,
    ) {
        // Play: a rectangle; opens oly-imageshare (after closing Live View). Only in
        // Live View and over the preview, not during a self-timer countdown.
        val playEnabled = controller.playEnabled
        Surface(
            color = BUTTON_COLOR,
            shape = RoundedCornerShape(8.dp),
            modifier = Modifier
                .size(width = 64.dp, height = 48.dp)
                .clickable(enabled = playEnabled) { onPlay() },
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    painterResource(R.drawable.ic_play),
                    contentDescription = stringResource(R.string.cd_play),
                    tint = if (playEnabled) Color.White else DISABLED_CONTENT,
                    modifier = Modifier.size(28.dp),
                )
            }
        }

        // Shutter: round with a white border, red (blue while a preview is shown),
        // the mode's icon in white; dimmed when unavailable. Press and release are
        // both reported: a burst runs while held, the other kinds act on release.
        val shutter = controller.shutter
        Surface(
            color = if (shutter.kind == ShutterKind.PREVIEW) SHUTTER_BLUE else SHUTTER_RED,
            shape = CircleShape,
            border = BorderStroke(5.dp, Color.White),
            modifier = Modifier
                .size(PRIMARY_BUTTON)
                .alpha(if (shutter.enabled) 1f else 0.45f)
                .pointerInput(controller) {
                    detectTapGestures(onPress = {
                        controller.shutterDown()
                        // false if the finger slid off or the gesture was cancelled
                        controller.shutterUp(completed = tryAwaitRelease())
                    })
                },
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    painterResource(shutterIcon(shutter)),
                    contentDescription = stringResource(R.string.cd_shutter),
                    tint = Color.White,
                    modifier = Modifier.size(30.dp),
                )
            }
        }

        // Takemode: round, shutter-sized, icon only; a tap opens the list of modes.
        // Dimmed and inactive outside Live View, or when the camera cannot set it.
        val takeModeEnabled = controller.takeModeEnabled
        val takeModeColor = if (takeModeEnabled) Color.White else DISABLED_CONTENT
        var takeModeBounds by remember { mutableStateOf<Rect?>(null) }
        Surface(
            color = BUTTON_COLOR,
            shape = CircleShape,
            modifier = Modifier
                .size(PRIMARY_BUTTON)
                .onGloballyPositioned { takeModeBounds = it.boundsInWindow() }
                .clickable(enabled = takeModeEnabled) { takeModeBounds?.let(onOpenTakeMode) },
        ) {
            Box(contentAlignment = Alignment.Center) {
                TakeModeIcon(controller.takeMode, takeModeColor)
            }
        }
    }
}

/**
 * The live image area: the camera's frames (or a placeholder), with overlays on
 * top: rule-of-thirds grid, AF frame, exposure read-out, tap-to-focus toggle and,
 * while connecting, a status message.
 */
@Composable
private fun LiveFrame(controller: CameraController, grid: GridOptions, modifier: Modifier = Modifier) {
    val afByTap = controller.afByTapEnabled
    val inPreview = controller.previewImage != null
    // AF frame and tap-to-focus belong to the live image: gone over a preview or
    // the black burst screen. The grid follows its own settings, and is never drawn
    // over the black burst screen.
    val overlays = !inPreview && !controller.burstInProgress
    val showGrid = if (inPreview) grid.preview else overlays && grid.live
    val tapAvailable = controller.tapToFocusAvailable

    val touchMode = afByTap || controller.shotByTapEnabled
    val aspect = controller.liveAspect

    Box(
        modifier = modifier
            .background(Color(0xFF202020))
            // Tap-to-focus / tap-to-shot: the touch is normalized 0..1 to the image
            // (not the frame: a non-4:3 image has bands). The release is reported
            // too (a tap-to-shot burst lasts while the finger is down). Keys leave
            // out the black burst screen, so a held burst is not cut short.
            .pointerInput(touchMode, inPreview, aspect) {
                if (!touchMode || inPreview) return@pointerInput
                detectTapGestures(onPress = { off ->
                    val img = imageRect(Size(size.width.toFloat(), size.height.toFloat()), aspect)
                    if (img.width > 0f && img.height > 0f && img.contains(off)) {
                        controller.frameTouchDown((off.x - img.left) / img.width, (off.y - img.top) / img.height)
                        try {
                            tryAwaitRelease()
                        } finally {
                            controller.frameTouchUp()
                        }
                    }
                })
            },
        contentAlignment = Alignment.Center,
    ) {
        // Its own composable, so ~30 new frames per second recompose only the image.
        LiveImageLayer(controller)

        val activeFrame = controller.touchActiveFrame.takeIf { overlays && touchMode }
        val af = controller.afFrame.takeIf { overlays }
        if (showGrid || activeFrame != null || af != null) Canvas(Modifier.fillMaxSize()) {
            if (showGrid) {
                val lines = Color(0x33FFFFFF)
                for (i in 1..2) {
                    val x = size.width * i / 3f
                    val y = size.height * i / 3f
                    drawLine(lines, Offset(x, 0f), Offset(x, size.height), 1f)
                    drawLine(lines, Offset(0f, y), Offset(size.width, y), 1f)
                }
            }
            val img = imageRect(size, aspect)
            fun onImage(r: NormRect) = Rect(
                img.left + r.x * img.width, img.top + r.y * img.height,
                img.left + (r.x + r.width) * img.width, img.top + (r.y + r.height) * img.height,
            )
            // Where a tap counts (touchactiveframe), faint and dashed, while a touch mode is on.
            activeFrame?.let { r ->
                val a = onImage(r)
                drawRect(
                    color = ACTIVE_FRAME_COLOR, topLeft = a.topLeft, size = a.size,
                    style = Stroke(width = 1.5f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 8f))),
                )
            }
            // The AF frame where the camera put it: green focused, red (briefly) failed.
            af?.let { m ->
                val a = onImage(m.rect)
                drawRect(
                    color = if (m.focused) AF_GREEN else AF_RED,
                    topLeft = a.topLeft, size = a.size, style = Stroke(width = 3f),
                )
            }
        }

        // Shooting parameters belong to the live image: hidden over the preview.
        if (controller.previewImage == null) {
            ExposureReadout(controller, Modifier.align(Alignment.TopStart).padding(8.dp))
        }

        // Touch toggles, top right: tap-to-focus, and below it tap-to-shot (no
        // action yet). Green when on, gray when off, dim if the camera or the
        // takemode does not allow it. They are alternatives. Hidden over a preview
        // or the burst screen; back with Live View.
        if (overlays) Column(
            modifier = Modifier.align(Alignment.TopEnd).padding(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            TouchToggle(
                icon = R.drawable.ic_touch,
                description = stringResource(R.string.cd_touch_af),
                available = tapAvailable && controller.countdown == null,
                on = afByTap,
                onToggle = controller::toggleAfByTap,
            )
            TouchToggle(
                icon = R.drawable.ic_touch_shot,
                description = stringResource(R.string.cd_touch_shot),
                available = controller.tapToShotAvailable && controller.countdown == null,
                on = controller.shotByTapEnabled,
                onToggle = controller::toggleShotByTap,
            )
        }

        // A long exposure (over 1 s): the frozen image darkened under the message.
        if (controller.waitingExposure) {
            Box(Modifier.fillMaxSize().background(Color(0x99000000)))
        }

        // The self-timer countdown: a large number in the middle of the frame.
        controller.countdown?.let { n ->
            Box(
                Modifier.size(132.dp).background(Color(0x99000000), CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Text("$n", color = Color.White, fontSize = 84.sp, fontWeight = FontWeight.Bold)
            }
        }

        // Connection progress (and any other status) over the middle of the frame;
        // multi-line messages (e.g. the burst one) are centred line by line.
        controller.statusText?.let { text ->
            Surface(color = Color(0xCC000000), shape = RoundedCornerShape(8.dp)) {
                Text(
                    text,
                    color = Color.White,
                    fontSize = 14.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                )
            }
        }
    }
}

/**
 * What the frame shows, in order of precedence: the preview of the last shot,
 * black during a burst, the latest live frame, or a placeholder icon.
 */
@Composable
private fun LiveImageLayer(controller: CameraController) {
    val preview = controller.previewImage
    val image = controller.liveImage
    if (preview != null) {
        Image(
            bitmap = preview.asImageBitmap(),
            contentDescription = stringResource(R.string.cd_live_frame),
            contentScale = ContentScale.Fit,
            modifier = Modifier.fillMaxSize(),
        )
    } else if (controller.burstInProgress) {
        Box(Modifier.fillMaxSize().background(Color.Black))
    } else if (image != null) {
        Image(
            bitmap = image.bitmap.asImageBitmap(),
            contentDescription = stringResource(R.string.cd_live_frame),
            contentScale = ContentScale.Fit,
            modifier = Modifier.fillMaxSize(),
        )
    } else {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(
                painterResource(
                    if (controller.takeMode == "movie") R.drawable.ic_mode_video else R.drawable.ic_mode_photo
                ),
                contentDescription = stringResource(R.string.cd_live_frame),
                tint = Color(0x55FFFFFF),
                modifier = Modifier.size(56.dp),
            )
            if (controller.shotCount > 0) {
                Text("frames captured: ${controller.shotCount}", color = Color(0x88FFFFFF), fontSize = 11.sp)
            }
        }
    }
}

/** Corner HUD: takemode, f-stop, speed and ISO, like the camera's own display. */
@Composable
private fun ExposureReadout(controller: CameraController, modifier: Modifier = Modifier) {
    fun v(p: CameraProperty): String {
        val param = controller.param(p) ?: return UNAVAILABLE_VALUE
        if (param.state == WidgetState.UNAVAILABLE) return UNAVAILABLE_VALUE
        return param.shortLabel.filterIsInstance<LabelPart.Text>().joinToString(" ") { it.text }
    }
    Surface(color = Color(0x66000000), shape = RoundedCornerShape(6.dp), modifier = modifier) {
        Text(
            text = "${controller.takeMode}  f/${v(CameraProperty.FOCAL_VALUE)}  " +
                "${v(CameraProperty.SHUT_SPEED_VALUE)}  ISO ${v(CameraProperty.ISO_SPEED_VALUE)}",
            color = Color.White,
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
        )
    }
}

/**
 * Positions the drop-down: aligned with the tapped button (kept on screen), just
 * below a top-bar button or just above a bottom-bar one, flipping if the
 * preferred side has no room. Coordinates are window coordinates, as returned
 * by boundsInWindow().
 */
private class AnchoredProvider(
    private val anchor: Rect,
    private val fromTop: Boolean,
    private val marginPx: Int = 8,
) : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize,
    ): IntOffset {
        val maxX = (windowSize.width - popupContentSize.width).coerceAtLeast(0)
        val x = anchor.left.roundToInt().coerceIn(0, maxX)

        val below = anchor.bottom.roundToInt() + marginPx
        val above = anchor.top.roundToInt() - popupContentSize.height - marginPx
        var y = if (fromTop) below else above
        if (y + popupContentSize.height > windowSize.height) y = above
        if (y < 0) y = below
        y = y.coerceIn(0, (windowSize.height - popupContentSize.height).coerceAtLeast(0))
        return IntOffset(x, y)
    }
}

/** A widget can be opened now: Live View and the takemode allow it; the zoom has its own rule. */
private fun usable(controller: CameraController, property: CameraProperty): Boolean =
    if (property == CameraProperty.ZOOM_INFO) controller.zoomEnabled
    else controller.controlsEnabled && controller.isActive(property)

/** Where an image of [aspect] (width / height) sits when fitted into [box]. */
private fun imageRect(box: Size, aspect: Float): Rect {
    if (box.width <= 0f || box.height <= 0f || aspect <= 0f) return Rect.Zero
    return if (box.width / box.height > aspect) {
        val w = box.height * aspect
        Rect((box.width - w) / 2, 0f, (box.width + w) / 2, box.height)
    } else {
        val h = box.width / aspect
        Rect(0f, (box.height - h) / 2, box.width, (box.height + h) / 2)
    }
}

/** One of the touch toggles over the frame's top-right corner. */
@Composable
private fun TouchToggle(icon: Int, description: String, available: Boolean, on: Boolean, onToggle: () -> Unit) {
    Surface(
        color = Color(0x66000000),
        shape = RoundedCornerShape(6.dp),
        modifier = Modifier.clickable(enabled = available) { onToggle() },
    ) {
        Icon(
            painterResource(icon),
            contentDescription = description,
            tint = when {
                !available -> DISABLED_CONTENT
                on -> AF_GREEN
                else -> TOUCH_OFF
            },
            modifier = Modifier.padding(6.dp).size(26.dp),
        )
    }
}

/**
 * Places a popup centred above [anchor] (the takemode button), [marginPx] away,
 * kept inside the window; below it only if there is no room above.
 */
private class CenteredAboveProvider(private val anchor: Rect, private val marginPx: Int) : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize,
    ): IntOffset {
        val maxX = (windowSize.width - popupContentSize.width).coerceAtLeast(0)
        val x = (anchor.center.x - popupContentSize.width / 2f).roundToInt().coerceIn(0, maxX)
        var y = anchor.top.roundToInt() - popupContentSize.height - marginPx
        if (y < 0) y = anchor.bottom.roundToInt() + marginPx
        y = y.coerceIn(0, (windowSize.height - popupContentSize.height).coerceAtLeast(0))
        return IntOffset(x, y)
    }
}

/** The shutter's icon for its kind (and recording state). */
private fun shutterIcon(s: ShutterState): Int = when {
    s.countingDown -> R.drawable.ic_square                 // a press stops the self-timer
    s.kind == ShutterKind.SINGLE && s.selfTimer -> R.drawable.ic_self_timer
    else -> shutterKindIcon(s)
}

private fun shutterKindIcon(s: ShutterState): Int = when (s.kind) {
    ShutterKind.SINGLE -> R.drawable.ic_mode_photo
    ShutterKind.BURST -> R.drawable.ic_shooting_sequential
    ShutterKind.BULB -> R.drawable.ic_letter_upper_b
    ShutterKind.TIME -> if (s.exposing) R.drawable.ic_square else R.drawable.ic_letter_upper_t
    ShutterKind.COMP -> if (s.exposing) R.drawable.ic_square else R.drawable.ic_letter_upper_c
    ShutterKind.MOVIE -> if (s.recording) R.drawable.ic_square else R.drawable.ic_mode_video
    ShutterKind.PREVIEW -> R.drawable.ic_eye_slash_solid
}

/**
 * "Rec: MM:SS" in red just above the frame while a movie is recording. The line
 * is always reserved, so the frame does not move when recording starts.
 */
@Composable
private fun RecTimer(since: Long, format: Int = R.string.lv_rec_timer, color: Color = REC_RED) {
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(since) {
        while (true) {
            now = SystemClock.elapsedRealtime()
            delay(250)
        }
    }
    val seconds = ((now - since) / 1000).coerceAtLeast(0)
    Text(
        stringResource(format, seconds / 60, seconds % 60),
        color = color,
        fontSize = INFO_TEXT,
        fontWeight = FontWeight.Bold,
        maxLines = 1,
        softWrap = false,
    )
}

/**
 * The band right under the top widgets, values from the RTP stream: left
 * "Maximum Shots: N" (photo modes) or "Maximum Rec. Time: HH:MM:SS" (movie; the
 * recording timer while recording), the focus mode under it; right the exposure
 * warning, the extended-ISO warning under it. Hidden values leave their place
 * empty, so the frame never moves.
 */
@Composable
private fun InfoStrip(controller: CameraController) {
    // Over the preview of a shot the live values don't apply: all hidden (the
    // band keeps its height, so the frame doesn't move), back with Live View.
    val info = if (controller.previewImage == null) controller.streamInfo else StreamInfo()
    val movie = controller.takeMode == MOVIE_TAKEMODE
    // Three independent spots, not three equal columns: the left text takes the
    // width it needs (a third of the screen cut "Maximum Shots: 3880" short).
    // The band is as tall as its two text lines (they follow the system font
    // size); both lines are always laid out, empty until values arrive, so the
    // frame below never moves.
    Box(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 4.dp)) {
        Column(Modifier.align(Alignment.TopStart)) {
            val since = controller.recordingStartedAt
            val bulb = controller.bulbStartedAt
            when {
                since != null -> RecTimer(since)
                bulb != null -> RecTimer(bulb, R.string.lv_exposure_timer)   // Live Bulb / Time / Composite, red
                movie -> InfoText(info.maxRecSeconds?.let { s ->
                    stringResource(R.string.lv_max_rec, s / 3600, s % 3600 / 60, s % 60)
                } ?: "")
                else -> InfoText(info.remainingShots?.let { stringResource(R.string.lv_remaining_shots, it) } ?: "")
            }
            // In movie mode the exposure mode too: "C-AF, M".
            val exposure = controller.movieExposure.takeIf { controller.previewImage == null }
            InfoText(listOfNotNull(info.focusMode, exposure).joinToString(", "))
        }
        // Right: the exposure warning on the first line, the ISO warning under it.
        Column(Modifier.align(Alignment.TopEnd), horizontalAlignment = Alignment.End) {
            when (info.expWarningLevel) {
                1 -> WarningDot(stringResource(R.string.lv_exp_warning), WARNING_YELLOW)
                2 -> WarningDot(stringResource(R.string.lv_exp_warning), WARNING_RED)
                else -> InfoText("")
            }
            if (info.isoWarning) WarningDot(stringResource(R.string.lv_iso_warning), WARNING_YELLOW)
        }
    }
}

@Composable
private fun InfoText(text: String) =
    Text(text, color = INFO_COLOR, fontSize = INFO_TEXT, fontWeight = FontWeight.Medium, maxLines = 1, softWrap = false)

/** "ISO: ●" / "Exp: ●" with the dot in [color]. */
@Composable
private fun WarningDot(label: String, color: Color) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        InfoText(label)
        Box(Modifier.size(11.dp).background(color, CircleShape))
    }
}

private val INFO_TEXT = 13.sp
/** A Zoom button tap this soon after the panel closed is the closing tap, not a reopen. */
private const val ZOOM_TOGGLE_MS = 400L
private val INFO_COLOR = Color(0xFFE0E0E0)
private val WARNING_YELLOW = Color(0xFFFFD000)
private val WARNING_RED = Color(0xFFE53935)
private const val MOVIE_TAKEMODE = "movie"
