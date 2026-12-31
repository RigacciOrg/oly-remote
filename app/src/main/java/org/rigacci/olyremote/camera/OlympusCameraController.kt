package org.rigacci.olyremote.camera

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.rigacci.olyremote.Prefs
import org.rigacci.olyremote.R
import org.rigacci.olyremote.debug.DebugLog
import org.rigacci.olyremote.opc.AfFrame
import org.rigacci.olyremote.opc.AfFrameInfo
import org.rigacci.olyremote.opc.AfResult
import org.rigacci.olyremote.opc.CameraInfo
import org.rigacci.olyremote.opc.Capabilities
import org.rigacci.olyremote.opc.JpegFrame
import org.rigacci.olyremote.opc.LiveInfo
import org.rigacci.olyremote.opc.LiveViewSession
import org.rigacci.olyremote.opc.LvRect
import org.rigacci.olyremote.opc.OpcHttpClient
import org.rigacci.olyremote.opc.OpcLog
import org.rigacci.olyremote.opc.PropDesc
import org.rigacci.olyremote.opc.ZoomInfo
import java.io.IOException
import java.net.DatagramSocket
import java.util.concurrent.ArrayBlockingQueue

/**
 * The real camera behind the Live View screen: runs a [LiveViewSession] and
 * exposes its results as Compose state. All state is written on the main thread.
 *
 * Implemented: entering and leaving Live View, the shutter (single shot, burst,
 * movie, preview of the last shot) and the widgets (set_camprop). The zoom does
 * nothing yet (it logs that it is not implemented).
 *
 * Widgets: a new value is shown at once and sent through the session; the
 * desclist that follows (or, after a refusal, the restart of Live View) brings
 * every widget back in line with the camera. takemode works the same way, from
 * its own list.
 *
 * Live values (RTP extension header, see [applyLiveInfo]): each widget keeps its
 * *setting* (the user's choice or the desclist's value: commands and list
 * centring use it) and the camera's *reading*, which the button shows. Right
 * after the user picks a value the reading is ignored for [READING_HOLD_MS], so
 * frames still carrying the old value don't make the button flicker. Readings
 * also trim the lists to the camera's current range (lens apertures, speeds, EV).
 *
 * @param onExit called on the main thread when the session is over, so the
 *        activity can return to the main menu
 */
class OlympusCameraController(
    context: Context,
    private val onExit: () -> Unit,
) : CameraController {

    private val app = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private var session: LiveViewSession? = null
    private var caps: Capabilities? = null           // main thread

    init {
        OpcLog.sink = { level, msg ->
            when (level) {
                OpcLog.Level.DEBUG -> Log.d(TAG, msg)
                OpcLog.Level.INFO -> Log.i(TAG, msg)
                OpcLog.Level.WARN -> Log.w(TAG, msg)
                OpcLog.Level.ERROR -> Log.e(TAG, msg)
            }
        }
    }

    // ---- Compose state ---------------------------------------------------------

    override var params: List<CameraParam> by mutableStateOf(DescMapping.params(emptyMap(), { false }))
        private set
    override var streamInfo: StreamInfo by mutableStateOf(StreamInfo())
        private set
    override var zoom: ZoomState? by mutableStateOf(null)
        private set
    override var zoomEnabled: Boolean by mutableStateOf(false)
        private set
    /** The zoom button held: true = tele, false = wide, null = none. */
    private var zoomHeld: Boolean? = null

    /** The widgets as built from the last desclist (and the user's picks), before live values. */
    private var baseParams: List<CameraParam> = params
    /** Live value of each widget from the stream, as a desclist-style value ("200", "LOW", "5.6", "125"). */
    private val readings = HashMap<CameraProperty, String>()
    /** Range reported by the stream, as numbers comparable with [numericValue]. */
    private val ranges = HashMap<CameraProperty, ClosedFloatingPointRange<Double>>()
    /** Until when (elapsedRealtime) a widget ignores its reading, after a user pick. */
    private val holdUntil = HashMap<CameraProperty, Long>()
    /** isospeedvalue Auto flag from the stream; null until received. */
    private var isoAuto: Boolean? = null
    private var zoomInfo: ZoomInfo? = null
    /** ISO shown as automatic ("ISO-A"), recomputed with the widgets (Compose state). */
    private var isoShownAuto: Boolean by mutableStateOf(false)

    /** The last successful AF reported by the stream, for the preview of the shot (later). */
    var lastAfSuccess: AfSuccess? = null
        private set
    override var takeModes: List<String> by mutableStateOf(emptyList())
        private set
    override var takeMode: String by mutableStateOf(UNKNOWN_TAKEMODE)
        private set
    override var takeModeEnabled: Boolean by mutableStateOf(false)
        private set
    override var controlsEnabled: Boolean by mutableStateOf(false)
        private set
    override var liveImage: LiveImage? by mutableStateOf(null)
        private set
    override var statusText: String? by mutableStateOf(null)
        private set
    /** The camera has the AF-frame command (tap-to-focus and tap-to-shot need it). */
    private var touchCommandsAvailable: Boolean by mutableStateOf(false)
    /** The camera has starttake&point. */
    private var touchShotAvailable: Boolean by mutableStateOf(false)
    override val tapToFocusAvailable: Boolean
        get() = touchCommandsAvailable && focusIsAf && TakeModeRules.isActive(takeMode, TakeModeRules.TAP_TO_FOCUS, exposeMovie) &&
            (liveCompStage == null || liveCompStage == LiveCompStage.READY)   // Live Composite: only when ready
    override val tapToShotAvailable: Boolean
        get() = touchShotAvailable && focusIsAf && !liveExposure &&
            TakeModeRules.isActive(takeMode, TakeModeRules.TAP_TO_SHOT, exposeMovie)
    override val shotCount: Int = 0
    override var shutter: ShutterState by mutableStateOf(ShutterState(enabled = false))
        private set
    override var previewImage: Bitmap? by mutableStateOf(null)
        private set
    override var burstInProgress: Boolean by mutableStateOf(false)
        private set
    override var recordingStartedAt: Long? by mutableStateOf(null)
        private set

    // Main thread only:
    private var phase = LiveViewSession.Phase.IDLE
    /** Why the shutter is disabled in the current mode (shown as a toast on tap), or null. */
    private var shutterBlockedReason: String? = null
    /** Finger down in burst mode: the release must stop the burst whatever happens. */
    private var burstHeld = false
    /** The camera allows setting takemode (getset and set_camprop supported). */
    private var takeModeSettable = false

    // ---- tap-to-focus / tap-to-shot -------------------------------------------------

    override var afByTapEnabled: Boolean by mutableStateOf(false)
        private set
    override var shotByTapEnabled: Boolean by mutableStateOf(false)
        private set
    override var afFrame: AfMark? by mutableStateOf(null)
        private set
    override var touchActiveFrame: NormRect? by mutableStateOf(null)
        private set
    override var liveAspect: Float by mutableStateOf(4f / 3f)
        private set
    /** The Live View size requested (lvqty), in which touch coordinates are given. */
    private var lvSize: Pair<Int, Int> = 640 to 480
    /** touchactiveframe in lvqty pixels; null = the whole image counts. */
    private var activeFrame: LvRect? = null
    /** focusinfo is an AF mode (S-AF, C-AF): the touch modes need it. Off until the stream says so. */
    private var focusIsAf: Boolean by mutableStateOf(false)
    /** A green frame is shown: the camera holds a touch AF point to release. */
    private var afAssigned = false
    /** The last point sent to assignafframe, sent again after a preview. */
    private var lastAfPoint: String? = null
    /** The last tap sent to assignafframe, for a red frame if the reply has no position. */
    private var lastAfTap: LvRect? = null
    /** Finger down on the image in a continuous drive mode (tap-to-shot burst). */
    private var touchBurstHeld = false
    private val clearFailedAf = Runnable { if (afFrame?.focused == false) afFrame = null }

    /** The AF part of the last tap-to-shot reply, for the preview of the shot (later). */
    var lastShotAf: AfResult? = null
        private set

    /** Turning one touch mode on turns the other off (they are alternatives). */
    override fun toggleAfByTap() {
        if (!tapToFocusAvailable || previewImage != null) return
        if (afByTapEnabled) {
            afByTapEnabled = false
            releaseAf(always = true)                       // the button turned off: always release
        } else {
            afByTapEnabled = true
            shotByTapEnabled = false
        }
    }

    override fun toggleShotByTap() {
        if (!tapToShotAvailable || previewImage != null) return
        shotByTapEnabled = !shotByTapEnabled
        if (shotByTapEnabled && afByTapEnabled) {
            afByTapEnabled = false
            releaseAf(always = false)
        }
    }

    private fun applyActiveFrame() {
        val n = activeFrame?.let { normalize(it) }
        if (n != touchActiveFrame) touchActiveFrame = n
    }

    /** releaseafframe (if [always], or if a frame is assigned) and clear the frame. */
    private fun releaseAf(always: Boolean) {
        if (always || afAssigned) session?.releaseAfFrame()
        afAssigned = false
        main.removeCallbacks(clearFailedAf)
        afFrame = null
        updateZoomEnabled()
    }

    override fun frameTouchDown(x: Float, y: Float) {
        if (phase !in LiveViewSession.AF_PHASES || countdown != null || (!afByTapEnabled && !shotByTapEnabled)) return
        val (px, py) = AfFrame.toLvPoint(x, y, lvSize, activeFrame) ?: return   // outside: ignored
        val point = AfFrame.formatPoint(px, py)
        if (afByTapEnabled) {
            if (!tapToFocusAvailable) return
            lastAfPoint = point
            lastAfTap = LvRect(px - DEFAULT_AF_SIZE / 2, py - DEFAULT_AF_SIZE / 2, DEFAULT_AF_SIZE, DEFAULT_AF_SIZE)
            session?.assignAfFrame(point)
            return
        }
        // Tap-to-shot: the shutter's rules (self-timer, live bulb… blocked with a toast).
        if (phase != LiveViewSession.Phase.LIVE) return       // Live Composite ready: AF only
        val s = shutter
        val blocked = shutterBlockedReason
        when {
            blocked != null -> toast(blocked, Toast.LENGTH_SHORT)
            !s.enabled -> {}
            s.kind == ShutterKind.BURST -> { touchBurstHeld = true; session?.startBurstAt(point) }
            s.kind == ShutterKind.SINGLE -> if (s.selfTimer) startCountdown(point) else session?.takePictureAt(point)
            else -> {}
        }
    }

    override fun frameTouchUp() {
        if (touchBurstHeld) {                               // any release ends the burst
            touchBurstHeld = false
            session?.stopBurst()
        }
    }

    /** Reply to assignafframe: green frame where the camera put it, or red for a moment. */
    private fun applyAfAssigned(result: AfResult) {
        if (!afByTapEnabled) return                           // turned off meanwhile
        val rect = result.rect ?: lastAfTap ?: return
        main.removeCallbacks(clearFailedAf)
        afFrame = AfMark(normalize(rect), result.focused)
        afAssigned = result.focused || afAssigned
        updateZoomEnabled()
        if (!result.focused) main.postDelayed(clearFailedAf, FAILED_AF_SHOW_MS)
    }

    private fun normalize(r: LvRect) = NormRect(
        r.x.toFloat() / lvSize.first, r.y.toFloat() / lvSize.second,
        r.width.toFloat() / lvSize.first, r.height.toFloat() / lvSize.second,
    )

    override fun isActive(property: CameraProperty): Boolean =
        TakeModeRules.isActive(takeMode, property.apiName, exposeMovie) &&
            (liveCompStage != LiveCompStage.READY || property in COMP_READY_PROPERTIES)

    /** exposemovie as the last desclist reports it (null if the camera has none). */
    private var exposeMovie: String? by mutableStateOf(null)

    override val movieExposure: String?
        get() = exposeMovie?.takeIf { takeMode == TakeModeRules.MOVIE && it.isNotEmpty() }

    /**
     * After a takemode, focus mode or capability change: a touch mode no longer
     * allowed is switched off (releasing the AF point), and stays off when allowed again.
     */
    private fun applyTouchRules() {
        if (afByTapEnabled && !tapToFocusAvailable) {
            afByTapEnabled = false
            releaseAf(always = false)
        }
        if (shotByTapEnabled && !tapToShotAvailable) shotByTapEnabled = false
    }

    // ---- shutter ---------------------------------------------------------------

    override fun shutterDown() {
        if (countdown != null) return                    // the release stops the countdown
        val s = shutter
        if (s.kind == ShutterKind.BURST && s.enabled && phase == LiveViewSession.Phase.LIVE) {
            burstHeld = true
            session?.startBurst()
        }
        if (s.kind == ShutterKind.BULB && s.enabled && phase == LiveViewSession.Phase.LIVE) {
            bulbHeld = true                              // exposes until the release
            session?.startBulb()
        }
    }

    override fun shutterUp(completed: Boolean) {
        if (burstHeld) {                                 // any release ends a burst
            burstHeld = false
            session?.stopBurst()
            return
        }
        if (bulbHeld) {                                  // and a Live Bulb exposure
            bulbHeld = false
            stopExposure()
            return
        }
        if (!completed) return
        if (countdown != null) { cancelCountdown(); return }   // second press: stop the self-timer
        val s = shutter
        if (s.kind == ShutterKind.COMP && s.enabled) {    // Live Composite: reference, start, stop
            when (phase) {
                LiveViewSession.Phase.LIVE -> session?.startCompReference(compAbortSpeed())
                LiveViewSession.Phase.COMP_READY -> session?.startComposite()
                LiveViewSession.Phase.BULB -> stopExposure()
                else -> {}
            }
            return
        }
        if (s.kind == ShutterKind.TIME && s.enabled) {    // Live Time: a press starts, the next one stops
            when (phase) {
                LiveViewSession.Phase.LIVE -> session?.startBulb()
                LiveViewSession.Phase.BULB -> stopExposure()
                else -> {}
            }
            return
        }
        val blocked = shutterBlockedReason
        when {
            s.kind == ShutterKind.PREVIEW -> session?.exitPreview()
            blocked != null -> toast(blocked, Toast.LENGTH_SHORT)
            !s.enabled -> {}                             // busy
            s.kind == ShutterKind.SINGLE -> if (s.selfTimer) startCountdown(point = null) else session?.takePicture()
            s.kind == ShutterKind.MOVIE -> if (s.recording) session?.stopMovie() else session?.startMovie()
            else -> {}
        }
    }

    /**
     * The shutter's kind and state, from the phase, takemode, drive mode, shutter
     * speed and what the camera supports. Main thread.
     */
    private fun updateShutter() {
        val p = phase
        if (p == LiveViewSession.Phase.PREVIEW) {
            shutterBlockedReason = null
            shutter = ShutterState(ShutterKind.PREVIEW, enabled = true)
            return
        }
        val c = caps
        val drive = (param(CameraProperty.DRIVE_MODE) as? EnumParam)?.current?.apiValue.orEmpty()
        val speed = (param(CameraProperty.SHUT_SPEED_VALUE) as? EnumParam)?.current?.apiValue.orEmpty()
        val recording = p == LiveViewSession.Phase.RECORDING ||
            (p == LiveViewSession.Phase.SHOOTING && recordingStartedAt != null)
        val kind = when {
            takeMode == "movie" || recording -> ShutterKind.MOVIE
            speed == LIVE_BULB -> ShutterKind.BULB
            speed == LIVE_TIME -> ShutterKind.TIME
            speed == LIVE_COMP -> ShutterKind.COMP
            "continuous" in drive -> ShutterKind.BURST
            else -> ShutterKind.SINGLE
        }
        // Modes not supported yet (no capture of OI.Share's behaviour): disabled, a tap explains.
        shutterBlockedReason = when {
            kind == ShutterKind.MOVIE -> if (c?.canRecordMovie == false) app.getString(R.string.shutter_no_movie) else null
            "selftimer" in drive -> app.getString(R.string.shutter_selftimer)
            kind == ShutterKind.BURST && c?.canBurst == false -> app.getString(R.string.shutter_no_burst)
            else -> null
        }
        val ready = p == LiveViewSession.Phase.LIVE || p == LiveViewSession.Phase.RECORDING ||
            p == LiveViewSession.Phase.BURST || p == LiveViewSession.Phase.BULB || p == LiveViewSession.Phase.COMP_READY
        val new = ShutterState(
            kind, recording = recording, exposing = p == LiveViewSession.Phase.BULB, enabled = ready && shutterBlockedReason == null,
            selfTimer = selfTimerOn && kind == ShutterKind.SINGLE,
            countingDown = countdown != null,
        )
        if (new != shutter) shutter = new
    }

    // ---- widgets ---------------------------------------------------------------------

    /** A value picked from a widget's list: shown at once, then set on the camera. */
    override fun select(property: CameraProperty, key: String) {
        if (!controlsEnabled) return
        val p = param(property) as? EnumParam ?: return
        if (p.state != WidgetState.ENABLED || !isActive(property) || key == p.currentKey) return
        val option = p.options.firstOrNull { it.key == key } ?: return
        if (property == CameraProperty.DRIVE_MODE) {
            // The app's self-timer entries are the camera's "normal" modes plus a local flag.
            selfTimerOn = key.startsWith(LiveValues.SELF_TIMER_KEY)
            val baseKey = key.removePrefix(LiveValues.SELF_TIMER_KEY)
            val base = baseParams.firstOrNull { it.property == property } as? EnumParam
            if (base != null && baseKey == base.currentKey) {     // same camera mode: no command
                rebuildParams()
                updateShutter()
                return
            }
            selectOnCamera(property, baseKey, option.apiValue)
            return
        }
        selectOnCamera(property, key, option.apiValue)
    }

    private fun selectOnCamera(property: CameraProperty, key: String, apiValue: String) {
        baseParams = baseParams.map { if (it.property == property && it is EnumParam) it.withKey(key) else it }
        // The user's pick shows at once; frames still carrying the old value are ignored.
        holdUntil[property] = SystemClock.elapsedRealtime() + READING_HOLD_MS
        main.postDelayed({ rebuildParams() }, READING_HOLD_MS + 10)
        rebuildParams()
        updateShutter()
        session?.setProp(property.apiName, apiValue)
    }

    // ---- self-timer (in the app: the camera's own can't be triggered over Wi-Fi) ------

    override var countdown: Int? by mutableStateOf(null)
        private set
    /** The app's self-timer entry is selected (this Live View session only). */
    private var selfTimerOn = false
    /** Tap-to-shot point for the shot at the end of the countdown; null = plain starttake. */
    private var countdownPoint: String? = null
    private val beeper = Beeper()
    private val countdownTick = Runnable { tickCountdown() }

    private fun startCountdown(point: String?) {
        val seconds = Prefs.selfTimerDelay(app)
        countdownPoint = point
        countdown = seconds
        beep(seconds)
        updateControls()
        updateShutter()
        main.postDelayed(countdownTick, 1000)
    }

    private fun tickCountdown() {
        val left = (countdown ?: return) - 1
        if (left > 0) {
            countdown = left
            beep(left)
            main.postDelayed(countdownTick, 1000)
            return
        }
        countdown = null
        updateControls()
        updateShutter()
        if (phase == LiveViewSession.Phase.LIVE) {
            beeper.go()                                  // zero: higher and longer, as the shot goes
            val point = countdownPoint
            if (point != null) session?.takePictureAt(point) else session?.takePicture()
        }
    }

    /** Stops a running countdown (second press, Live View stopped, app left). */
    private fun cancelCountdown() {
        main.removeCallbacks(countdownTick)
        if (countdown == null) return
        countdown = null
        updateControls()
        updateShutter()
    }

    /** A short beep on each of the last four seconds (zero has its own, see [tickCountdown]). */
    private fun beep(secondsLeft: Int) {
        if (secondsLeft in 1..BEEP_SECONDS) beeper.tick()
    }

    override var waitingExposure: Boolean by mutableStateOf(false)
        private set
    override var bulbStartedAt: Long? by mutableStateOf(null)
        private set
    /** Finger down in Live Bulb: the release must send stoptake whatever happens. */
    private var bulbHeld = false
    /** After a Live Bulb / Live Time stop, until the preview: "Processing…". */
    private var bulbProcessing = false
    /** The speed is livebulb or livetime: tap-to-shot off (as OI.Share), no self-timer. */
    private var liveExposure: Boolean by mutableStateOf(false)
    /** desclist bulbtimelimit, minutes: the camera's longest Live Bulb / Live Time. */
    private var bulbLimitMinutes: Int? = null
    /** The camera has sent all its screen updates: the picture is frozen, the exposure goes on. */
    private var displayPaused = false

    override var liveCompStage: LiveCompStage? by mutableStateOf(null)
        private set
    /** The last shutter speed that is not a live mode: Back in Live Composite ready sets it. */
    private var lastPlainSpeed: String? = null

    /** The speed that cancels a held Live Composite reference (then livecomp is set again). */
    private fun compAbortSpeed(): String = lastPlainSpeed ?: LIVE_BULB

    override fun abortLiveComp() {
        if (phase == LiveViewSession.Phase.COMP_READY) session?.abortComposite(compAbortSpeed())
    }

    override fun stopLiveComp() {
        if (phase == LiveViewSession.Phase.BULB && liveCompStage == LiveCompStage.COMPOSITING) stopExposure()
    }

    /** From the speed and the phase; also the message over the frame. Main thread. */
    private fun updateLiveComp() {
        val stage = if (lastSpeed != LIVE_COMP) null else when (phase) {
            LiveViewSession.Phase.COMP_REFERENCE -> LiveCompStage.REFERENCE
            LiveViewSession.Phase.COMP_READY -> LiveCompStage.READY
            LiveViewSession.Phase.BULB -> LiveCompStage.COMPOSITING
            else -> LiveCompStage.IDLE
        }
        if (stage != liveCompStage) {
            liveCompStage = stage
            // Idle: no touch AF (a point set before is released). Not on the way to
            // REFERENCE/COMPOSITING: the point set when ready is kept for the shot.
            if (stage == LiveCompStage.IDLE) {
                if (phase == LiveViewSession.Phase.LIVE) applyTouchRules()
                else if (afByTapEnabled) {
                    // After a composite (preview, resuming): off now, so the point is not
                    // assigned again; releaseafframe only once Live View runs again, as
                    // OI.Share (sent with the preview shown the camera answers HTTP 520).
                    afByTapEnabled = false
                    releaseAfWhenLive = afAssigned
                    main.removeCallbacks(clearFailedAf)
                    afFrame = null
                    updateZoomEnabled()
                }
            }
            updateControls()
        }
        if (releaseAfWhenLive && phase == LiveViewSession.Phase.LIVE) {
            releaseAfWhenLive = false
            releaseAf(always = true)
        }
        // The camera's own messages over the frame; none while compositing.
        val text = when {
            stage == LiveCompStage.IDLE && phase == LiveViewSession.Phase.LIVE -> app.getString(R.string.lv_comp_idle)
            stage == LiveCompStage.REFERENCE -> app.getString(R.string.lv_comp_reference)
            stage == LiveCompStage.READY -> app.getString(R.string.lv_comp_ready)
            else -> null
        }
        if (text != null) statusText = text
        else if (compText != null && statusText == compText) statusText = null   // only our own message
        compText = text
    }
    /** Touch AF was turned off at the end of a composite: release the point once in Live View. */
    private var releaseAfWhenLive = false
    /** The Live Composite message [statusText] holds, if any. */
    private var compText: String? = null
    /** desclist shutspeedvalue, for [updateLiveComp] before the widgets exist. */
    private var lastSpeed: String? = null

    /**
     * At the camera's time limit the app stops the exposure itself (a second
     * before, as the camera started a moment after the request): "Processing…"
     * follows as after a press, and nothing waits on a stop that never comes.
     */
    private val exposureLimit = Runnable {
        if (phase != LiveViewSession.Phase.BULB) return@Runnable
        bulbHeld = false
        session?.stopBulb()
        val limit = if (lastSpeed == LIVE_COMP) LiveViewSession.COMP_TIME_LIMIT_MIN.toInt() else bulbLimitMinutes ?: 0
        toast(app.getString(R.string.lv_exposure_limit, limit), Toast.LENGTH_SHORT)
    }

    private fun stopExposure() {
        main.removeCallbacks(exposureLimit)
        session?.stopBulb()
    }

    /**
     * The exposure of the next shot is longer than [LONG_EXPOSURE_S]: the camera's
     * live speed if the stream sent one (it chooses it in P and A), else the setting.
     */
    private fun longExposure(): Boolean {
        val speed = readings[CameraProperty.SHUT_SPEED_VALUE]
            ?: (baseParams.firstOrNull { it.property == CameraProperty.SHUT_SPEED_VALUE } as? EnumParam)?.current?.apiValue
            ?: return false
        val seconds = LiveValues.numericValue(CameraProperty.SHUT_SPEED_VALUE, speed) ?: return false
        return seconds > LONG_EXPOSURE_S
    }

    override fun cancelSelfTimer() = cancelCountdown()

    override fun closePreview() {
        if (previewImage != null) session?.exitPreview()
    }

    // ---- hand-over to another app (Play: oly-imageshare) ---------------------------

    override var playEnabled: Boolean by mutableStateOf(false)
        private set
    /** Run once the session is closed (or after [HAND_OVER_TIMEOUT_MS]). */
    private var afterClose: (() -> Unit)? = null
    private val afterCloseTimeout = Runnable { runAfterClose() }

    override fun closeAndThen(then: () -> Unit) {
        if (afterClose != null) return                     // already handing over
        afterClose = then
        cancelCountdown()
        val s = session ?: return runAfterClose()
        main.postDelayed(afterCloseTimeout, HAND_OVER_TIMEOUT_MS)
        s.stop()                                           // onClosed -> closed() -> runAfterClose()
    }

    private fun runAfterClose() {
        main.removeCallbacks(afterCloseTimeout)
        val then = afterClose ?: return
        afterClose = null
        then()
    }

    /** Widgets, takemode and zoom: only in Live View and not during a countdown. */
    private fun updateControls() {
        val free = (phase == LiveViewSession.Phase.LIVE || phase == LiveViewSession.Phase.COMP_READY) && countdown == null
        if (controlsEnabled != free) controlsEnabled = free
        val play = (phase == LiveViewSession.Phase.LIVE || phase == LiveViewSession.Phase.PREVIEW) && countdown == null
        if (playEnabled != play) playEnabled = play
        val tm = free && takeModeSettable && phase == LiveViewSession.Phase.LIVE
        if (takeModeEnabled != tm) takeModeEnabled = tm
        updateZoomEnabled()
    }

    // ---- power zoom ------------------------------------------------------------------

    override fun zoomStart(tele: Boolean) {
        if (!zoomEnabled || zoomHeld != null) return        // one button at a time
        zoomHeld = tele
        session?.zoomStart(tele)
    }

    override fun zoomStop() {
        if (zoomHeld == null) return
        zoomHeld = null
        session?.zoomStop()
    }

    /** Live View (not recording), a motorized zoom with a known range, and ctrlzoom. */
    private fun updateZoomEnabled() {
        val z = zoomInfo
        // Not with a green touch AF frame: the camera ignores ctrlzoom while it holds the point.
        val enabled = phase in LiveViewSession.ZOOM_PHASES && countdown == null && caps?.canZoom == true &&
            z != null && z.motorized && z.wide > 0 && z.tele > 0 && z.current > 0 && afFrame?.focused != true
        if (enabled != zoomEnabled) zoomEnabled = enabled
        if (!enabled) zoomStop()
    }

    // ---- live values (RTP extension header) ---------------------------------------

    /** Main thread: the fields that changed in a frame. */
    private fun applyLiveInfo(info: LiveInfo) {
        var widgets = false
        info.shutSpeed?.let {
            // An unknown live-mode code: no reading, the widget shows the setting.
            if (it.current != null) readings[CameraProperty.SHUT_SPEED_VALUE] = it.current
            else readings.remove(CameraProperty.SHUT_SPEED_VALUE)
            val fast = LiveValues.numericValue(CameraProperty.SHUT_SPEED_VALUE, it.fastest)
            val slow = LiveValues.numericValue(CameraProperty.SHUT_SPEED_VALUE, it.slowest)
            if (fast != null && slow != null && fast <= slow) ranges[CameraProperty.SHUT_SPEED_VALUE] = fast..slow
            widgets = true
        }
        info.focal?.let {
            // 0 (no lens) arrives as null: "-.-" and no trimming.
            readings[CameraProperty.FOCAL_VALUE] = it.current ?: UNAVAILABLE_READING
            val lo = it.min?.toDoubleOrNull()
            val hi = it.max?.toDoubleOrNull()
            if (lo != null && hi != null && lo <= hi) ranges[CameraProperty.FOCAL_VALUE] = lo..hi
            else ranges.remove(CameraProperty.FOCAL_VALUE)
            widgets = true
        }
        info.expComp?.let {
            readings[CameraProperty.EXP_COMP] = it.current
            val lo = it.min.toDoubleOrNull()
            val hi = it.max.toDoubleOrNull()
            if (lo != null && hi != null && lo <= hi) ranges[CameraProperty.EXP_COMP] = lo..hi
            widgets = true
        }
        info.wb?.let { readings[CameraProperty.WB_VALUE] = it; widgets = true }
        info.iso?.let { readings[CameraProperty.ISO_SPEED_VALUE] = it.current; isoAuto = it.auto; widgets = true }
        info.zoom?.let {
            zoomInfo = it
            val state = if (it.current > 0) ZoomState(it.wide, it.tele, it.current, it.digital) else null
            if (state != zoom) zoom = state
            updateZoomEnabled()
            widgets = true
        }
        info.liveUpdate?.let {
            // Only during the exposure: the field keeps its last value in between.
            if (phase == LiveViewSession.Phase.BULB && it.exhausted != displayPaused) {
                displayPaused = it.exhausted
                statusText = pausedText()
            }
        }
        info.afFrame?.let { if (it.succeeded) lastAfSuccess = AfSuccess(it, SystemClock.elapsedRealtime()) }

        var s = streamInfo
        info.maxTakeNum?.let { s = s.copy(remainingShots = it) }
        info.maxMovieSeconds?.let { s = s.copy(maxRecSeconds = it) }
        info.focusMode?.let {
            s = s.copy(focusMode = it.ifEmpty { null })
            val af = it == "S-AF" || it == "C-AF"              // MF or unknown: no touch modes
            if (af != focusIsAf) { focusIsAf = af; applyTouchRules() }
        }
        info.iso?.let { s = s.copy(isoWarning = it.extendedWarning) }
        info.expWarning?.let {
            s = s.copy(expWarningLevel = when { it.meter -> 2; it.exposure -> 1; else -> 0 })
        }
        if (s != streamInfo) streamInfo = s
        if (widgets) rebuildParams()
    }

    /** params = the desclist's widgets with the live values applied. */
    private fun rebuildParams() {
        val now = SystemClock.elapsedRealtime()
        val fresh = baseParams.map { p ->
            when (p) {
                is EnumParam -> {
                    var q: EnumParam = p
                    if (p.property == CameraProperty.DRIVE_MODE) {
                        // The camera left its "normal" modes (e.g. changed on the body): timer off.
                        // Live Bulb / Live Time: no self-timer at all (no timer entries either).
                        if (selfTimerOn && (liveExposure || !LiveValues.isSelfTimerBase(p.current.apiValue))) selfTimerOn = false
                        if (!liveExposure) q = LiveValues.driveWithSelfTimer(p, selfTimerOn, R.drawable.ic_self_timer)
                    }
                    val held = (holdUntil[q.property] ?: 0L) > now
                    LiveValues.apply(q, if (held) null else readings[q.property], ranges[q.property])
                }
                is RangeParam -> LiveValues.zoomParam(zoomInfo, caps?.canZoom == true)
            }
        }
        // Keep unchanged elements identical, so Compose skips them.
        val merged = fresh.map { new -> params.firstOrNull { it == new } ?: new }
        if (merged != params) params = merged
        val auto = isoAutoNow(now)
        if (auto != isoShownAuto) isoShownAuto = auto
        updateShutter()                                   // the self-timer flag may have changed
    }

    /** ISO is automatic: the user's pick while its hold lasts, then the camera's flag. */
    private fun isoAutoNow(now: Long): Boolean {
        val property = CameraProperty.ISO_SPEED_VALUE
        val setting = (baseParams.firstOrNull { it.property == property } as? EnumParam)?.current?.apiValue
        val held = (holdUntil[property] ?: 0L) > now
        return if (held) setting == ISO_AUTO else isoAuto ?: (setting == ISO_AUTO)
    }

    /** "ISO-A" while ISO is automatic (see [isoAutoNow]). */
    override fun titleOf(property: CameraProperty, default: String): String =
        if (property == CameraProperty.ISO_SPEED_VALUE && isoShownAuto) "$default-A" else default

    /** A mode picked from the takemode list: shown at once, then set on the camera. */
    override fun selectTakeMode(mode: String) {
        if (!takeModeEnabled || mode == takeMode || mode !in takeModes) return
        takeMode = mode
        applyTouchRules()
        updateShutter()
        session?.setProp(CameraProperty.TAKE_MODE.apiName, mode)
    }

    /** Title and label of [apiValue] for a toast, e.g. "ISO sensitivity", "25600". */
    private fun describe(propname: String, apiValue: String?): Pair<String, String> {
        if (propname == CameraProperty.TAKE_MODE.apiName) return "Mode" to (apiValue ?: "-")
        val p = params.firstOrNull { it.property.apiName == propname } as? EnumParam
            ?: return propname to (apiValue ?: "-")
        val option = p.options.firstOrNull { it.apiValue == apiValue }
        val text = option?.fullLabel?.filterIsInstance<LabelPart.Text>()?.joinToString(" ") { it.text }
        return p.title to (text?.takeIf { it.isNotBlank() } ?: apiValue ?: "-")
    }

    // ---- not implemented yet -------------------------------------------------------

    private fun notYet(what: String) { Log.i(TAG, "Not implemented yet: $what") }

    // ---- lifecycle -------------------------------------------------------------

    /** Starts the session (once). Call from the activity's onStart. */
    fun start() {
        if (session != null) return
        DebugLog.configure(app)                  // apply the debug settings
        val network = wifiNetwork()
        OpcLog.i("Live View: camera ${Prefs.cameraIp(app)}, date/time sync ${if (Prefs.syncDateTime(app)) "on" else "off"}, " +
            "network ${if (network != null) "Wi-Fi $network" else "default (no Wi-Fi found)"}")
        val http = OpcHttpClient(
            host = Prefs.cameraIp(app),
            opener = { url -> network?.openConnection(url) ?: url.openConnection() },
        )
        val s = LiveViewSession(
            http, Prefs.syncDateTime(app), listener,
            openSocket = { openSocket(network) },
            burstUpperLimit = Prefs.burstUpperLimit(app),
        )
        session = s
        statusText = app.getString(R.string.lv_connecting, 0, LiveViewSession.START_STEPS)
        s.start()
    }

    /** The user leaves Live View: runs the stop sequence in the background. */
    fun stop() {
        cancelCountdown()
        beeper.release()
        session?.stop()
    }

    // ---- session events (command thread -> main thread) --------------------------

    private val listener = object : LiveViewSession.Listener {
        override fun onProgress(step: Int, total: Int, command: String) = ui {
            statusText = app.getString(R.string.lv_connecting, step, total)
        }

        override fun onCameraInfo(info: CameraInfo) {
            DebugLog.cameraModel = info.model
        }

        override fun onCapabilities(caps: Capabilities) = ui {
            DebugLog.commandListVersion = caps.commandListVersion
            this@OlympusCameraController.caps = caps
            touchCommandsAvailable = caps.canTapToFocus
            touchShotAvailable = caps.canTapToTake
            applyTouchRules()
            updateZoomEnabled()
            updateShutter()
        }

        override fun onPhase(phase: LiveViewSession.Phase) = ui { applyPhase(phase) }

        override fun onDescList(props: Map<String, PropDesc>, includeTakeMode: Boolean) =
            ui { applyDescList(props, includeTakeMode) }

        override fun onPreview(jpeg: ByteArray) {
            // Decoded here, on the command thread; shown on the main thread.
            val bitmap = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)
            ui {
                if (bitmap == null) toast(app.getString(R.string.lv_preview_bad))
                else { previewImage = bitmap; releaseLiveImage() }
            }
        }

        override fun onLiveViewStarted(funcIds: List<String>, lvqty: String) = ui {
            statusText = null
            compText = null
            AfFrame.parseSize(lvqty)?.let { lvSize = it; liveAspect = it.first.toFloat() / it.second }
            applyActiveFrame()
            updateLiveComp()                              // e.g. the Live Composite idle message
        }

        override fun onAfAssigned(result: AfResult) = ui { applyAfAssigned(result) }

        override fun onAfReleaseFailed(message: String) = ui {
            toast(app.getString(R.string.af_release_failed, message), Toast.LENGTH_SHORT)
        }

        override fun onShotAf(result: AfResult) = ui { lastShotAf = result }

        override fun onCompositeExposures(count: Int) = ui {
            toast(app.resources.getQuantityString(R.plurals.lv_comp_exposures, count, count), Toast.LENGTH_LONG)
        }

        override fun onFrame(frame: JpegFrame) = decode(frame)

        override fun onWarning(message: String) = ui { toast(message) }

        override fun onLiveInfo(info: LiveInfo) = ui { applyLiveInfo(info) }

        override fun onSetPropFailed(propname: String, value: String) = ui {
            val (title, label) = describe(propname, value)
            toast(app.getString(R.string.prop_set_failed, title, label))
        }

        override fun onSetPropNotApplied(propname: String, requested: String, actual: String?) = ui {
            // Runs after the desclist was applied, so the labels are the camera's.
            val (title, wanted) = describe(propname, requested)
            val (_, got) = describe(propname, actual)
            toast(app.getString(R.string.prop_not_applied, title, got, wanted))
        }

        override fun onClosed(error: String?, warnings: List<String>) {
            DebugLog.save(app)                   // command thread: keep file I/O off the UI thread
            ui { closed(error, warnings) }
        }
    }

    /** Session over (main thread): one toast summarising what went wrong, then back to the menu. */
    private fun closed(error: String?, warnings: List<String>) {
        statusText = null
        val msg = when {
            error != null -> app.getString(R.string.lv_closed_error, error) +
                (if (warnings.isEmpty()) "" else "\n" + warnings.joinToString("; "))
            warnings.isNotEmpty() -> app.getString(R.string.lv_closed_warnings, warnings.joinToString("; "))
            else -> null
        }
        msg?.let { toast(it) }
        runAfterClose()                                    // e.g. open oly-imageshare
        onExit()
    }

    /** What each session phase means for the screen. Main thread. */
    private fun applyPhase(p: LiveViewSession.Phase) {
        val before = phase
        phase = p
        // Live Bulb / Live Time: timer while exposing, stopped by the app at the camera's
        // limit; after the stop "Processing…" on a dark frame.
        val bulb = p == LiveViewSession.Phase.BULB
        if (bulb && bulbStartedAt == null) {
            bulbStartedAt = SystemClock.elapsedRealtime()
            displayPaused = false
            val limit = if (lastSpeed == LIVE_COMP) LiveViewSession.COMP_TIME_LIMIT_MIN.toInt() else bulbLimitMinutes
            limit?.takeIf { it > 0 }?.let { m ->
                main.postDelayed(exposureLimit, (m * 60_000L - EXPOSURE_LIMIT_LEAD_MS).coerceAtLeast(0))
            }
        }
        if (!bulb) {
            bulbStartedAt = null
            displayPaused = false
            main.removeCallbacks(exposureLimit)
        }
        if (before == LiveViewSession.Phase.BULB && p == LiveViewSession.Phase.SHOOTING) bulbProcessing = true
        if (p != LiveViewSession.Phase.SHOOTING) bulbProcessing = false
        // The camera drops the touch AF point across the preview (OI.Share sends it again).
        if (before == LiveViewSession.Phase.RESUMING && p == LiveViewSession.Phase.LIVE &&
            afByTapEnabled && afAssigned) lastAfPoint?.let { session?.assignAfFrame(it) }
        val waiting = bulbProcessing || p == LiveViewSession.Phase.COMP_REFERENCE || (p == LiveViewSession.Phase.SHOOTING && !burstInProgress &&
            recordingStartedAt == null && longExposure())
        if (waiting != waitingExposure) waitingExposure = waiting
        if (p != LiveViewSession.Phase.LIVE) cancelCountdown()
        updateControls()
        when (p) {
            LiveViewSession.Phase.BURST -> {
                burstInProgress = true
                statusText = app.getString(R.string.lv_burst)
            }
            LiveViewSession.Phase.BULB -> statusText = pausedText()   // the picture builds up in Live View
            LiveViewSession.Phase.SHOOTING -> statusText = when {
                bulbProcessing -> app.getString(R.string.lv_processing)
                burstInProgress -> app.getString(R.string.lv_saving_burst)
                recordingStartedAt != null -> app.getString(R.string.lv_stopping_recording)
                longExposure() -> app.getString(R.string.lv_waiting_exposure)
                else -> null
            }
            LiveViewSession.Phase.RECORDING -> {
                recordingStartedAt = SystemClock.elapsedRealtime()
                statusText = null
            }
            LiveViewSession.Phase.PREVIEW -> {
                burstInProgress = false
                statusText = null
            }
            LiveViewSession.Phase.RESUMING -> {
                burstInProgress = false
                previewImage = null
                releaseLiveImage()
                statusText = app.getString(R.string.lv_resuming)
            }
            LiveViewSession.Phase.LIVE -> {
                burstInProgress = false
                recordingStartedAt = null
                statusText = null
            }
            else -> {}
        }
        updateLiveComp()
        updateShutter()
    }

    /** Only properties whose description actually changed produce a new widget value. */
    private fun applyDescList(props: Map<String, PropDesc>, includeTakeMode: Boolean) {
        val c = caps
        val em = props[LiveViewSession.EXPOSE_MOVIE]?.value
        if (em != exposeMovie) { exposeMovie = em; applyTouchRules() }
        val speed = props["shutspeedvalue"]?.value
        lastSpeed = speed
        if (speed != null && speed !in LIVE_SPEEDS) lastPlainSpeed = speed
        val live = speed in LIVE_SPEEDS
        if (live != liveExposure) { liveExposure = live; applyTouchRules() }
        bulbLimitMinutes = props[LiveViewSession.BULB_TIME_LIMIT]?.value?.toIntOrNull()
        updateLiveComp()
        activeFrame = AfFrame.parseActiveFrame(props["touchactiveframe"]?.value)
        applyActiveFrame()
        baseParams = DescMapping.params(props, { name -> c?.canSet(name) == true })
        rebuildParams()

        // When returning to Live View, the first desclist leaves takemode alone: it is
        // about to be set again, and the second desclist confirms it.
        if (includeTakeMode) {
            val tm = props[CameraProperty.TAKE_MODE.apiName]
            val modes = tm?.values?.ifEmpty { listOfNotNull(tm.value) }.orEmpty()
            if (modes != takeModes) takeModes = modes
            val mode = tm?.value ?: UNKNOWN_TAKEMODE
            if (mode != takeMode) { takeMode = mode; applyTouchRules() }
            takeModeSettable = tm != null && !tm.readOnly && modes.size > 1 &&
                c?.canSet(CameraProperty.TAKE_MODE.apiName) == true
            updateControls()
        }
        updateShutter()
    }

    /** Takes the live frame off the screen, returning its bitmap to the pool. */
    private fun releaseLiveImage() {
        liveImage?.bitmap?.let { pool.offer(it) }
        liveImage = null
    }

    // ---- frames ----------------------------------------------------------------

    /*
     * JPEG decoding happens on the receiver thread into a pool of POOL_SIZE reusable
     * bitmaps: one on screen, one being decoded, one spare. A bitmap goes back to
     * the pool only when a newer one has replaced it on screen (on the main
     * thread), so a bitmap is never overwritten while displayed. If the pool is
     * empty the screen is behind: the frame is skipped, so it always shows the
     * latest image instead of falling further behind.
     */
    private val pool = ArrayBlockingQueue<Bitmap>(POOL_SIZE)
    private var bitmapsCreated = 0                      // receiver thread only
    private var frameNumber = 0L                        // receiver thread only

    private fun decode(frame: JpegFrame) {
        val reuse = pool.poll()
        if (reuse == null && bitmapsCreated >= POOL_SIZE) return
        val bitmap = try {
            BitmapFactory.decodeByteArray(frame.jpeg, 0, frame.jpegLength, options(reuse))
        } catch (e: IllegalArgumentException) {
            // The size changed (another lvqty): the old bitmap cannot be reused.
            BitmapFactory.decodeByteArray(frame.jpeg, 0, frame.jpegLength, options(null))
        }
        if (bitmap == null) {                           // corrupt JPEG
            if (reuse != null) pool.offer(reuse)
            return
        }
        if (reuse == null) bitmapsCreated++
        val image = LiveImage(bitmap, ++frameNumber)
        main.post {
            val old = liveImage?.bitmap
            liveImage = image
            if (old != null && old !== bitmap) pool.offer(old)
        }
    }

    private fun options(reuse: Bitmap?) = BitmapFactory.Options().apply {
        inMutable = true
        inBitmap = reuse
    }

    // ---- helpers ---------------------------------------------------------------

    private fun ui(block: () -> Unit) { main.post(block) }

    private fun pausedText(): String? = if (displayPaused) app.getString(R.string.lv_display_paused) else null

    private fun toast(msg: String, length: Int = Toast.LENGTH_LONG) = Toast.makeText(app, msg, length).show()

    /** The camera's Wi-Fi network, so traffic does not go out over mobile data. */
    private fun wifiNetwork(): Network? {
        val cm = app.getSystemService(ConnectivityManager::class.java) ?: return null
        @Suppress("DEPRECATION")
        return cm.allNetworks.firstOrNull {
            cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        }
    }

    private fun openSocket(network: Network?): DatagramSocket {
        val socket = LiveViewSession.defaultSocket()
        if (network != null) {
            try {
                network.bindSocket(socket)
            } catch (e: IOException) {
                Log.w(TAG, "Could not bind the RTP socket to Wi-Fi: $e")
            }
        }
        return socket
    }

    companion object {
        private const val TAG = "OlyRemote"
        private const val POOL_SIZE = 3
        private const val UNKNOWN_TAKEMODE = "-"
        /** Exposures longer than this (seconds) show "Waiting for exposure to complete…". */
        private const val LONG_EXPOSURE_S = 1.0
        /** Longest wait for the session to close before handing over to another app. */
        private const val HAND_OVER_TIMEOUT_MS = 1500L
        /** The self-timer beeps on its last this many seconds. */
        private const val BEEP_SECONDS = 4
        /** The app's stoptake comes this long before the camera's bulbtimelimit. */
        private const val EXPOSURE_LIMIT_LEAD_MS = 1_000L
        /** A focus failure shows a red frame this long. */
        const val FAILED_AF_SHOW_MS = 750L
        /** AF frame size (lvqty pixels) for a red frame when the reply has no position. */
        private const val DEFAULT_AF_SIZE = 72
        /** After a user pick, the stream's value for that widget is ignored this long. */
        const val READING_HOLD_MS = 250L
        /** Shown by the f-stop widget when the stream reports no lens (F-number 0). */
        private const val UNAVAILABLE_READING = UNAVAILABLE_VALUE_TEXT
        private const val ISO_AUTO = "Auto"

        /** Shutter speeds whose shooting behaviour is not captured yet: shutter disabled. */
        private const val LIVE_BULB = "livebulb"
        private const val LIVE_TIME = "livetime"
        private const val LIVE_COMP = "livecomp"
        private val LIVE_SPEEDS = setOf(LIVE_BULB, LIVE_TIME, LIVE_COMP)
        /** Live Composite ready: what can change without dropping the reference (as OI.Share). */
        private val COMP_READY_PROPERTIES = setOf(
            CameraProperty.FOCAL_VALUE, CameraProperty.WB_VALUE,
            CameraProperty.SHUT_SPEED_VALUE,   // any other speed cancels it
        )
    }
}

/** A successful autofocus from the stream (afframeinfo), with elapsedRealtime() of its arrival. */
data class AfSuccess(val frame: AfFrameInfo, val atMillis: Long)
