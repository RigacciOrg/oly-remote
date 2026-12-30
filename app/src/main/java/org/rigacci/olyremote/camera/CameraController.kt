package org.rigacci.olyremote.camera

import android.graphics.Bitmap

/**
 * One decoded Live View frame. [number] changes with every frame, so the UI
 * redraws even when a bitmap object is reused from the pool.
 */
class LiveImage(val bitmap: Bitmap, val number: Long)

/** Live Composite: waiting for the first press, taking the reference, ready, compositing. */
enum class LiveCompStage { IDLE, REFERENCE, READY, COMPOSITING }

/** What a press of the shutter does. */
enum class ShutterKind {
    /** Red, ic_mode_photo: one photo on release. */
    SINGLE,
    /** Red, ic_shooting_sequential: shoots while held. */
    BURST,
    /** Red, ic_mode_video (ic_square while recording): starts / stops a movie. */
    MOVIE,
    /** Red, ic_letter_upper_b: Live Bulb, exposes while held. */
    BULB,
    /** Red, ic_letter_upper_t (ic_square while exposing): Live Time, a press starts, the next stops. */
    TIME,
    /**
     * Red, ic_letter_upper_c (ic_square while compositing): Live Composite. First
     * press: the reference image; second: compositing starts; third: it stops.
     */
    COMP,
    /** Blue, ic_eye_slash_solid: closes the preview of the last shot. */
    PREVIEW,
}

/**
 * The shutter button's state. [enabled] false = dimmed: busy, or a mode not
 * supported yet (a tap then only explains why).
 */
data class ShutterState(
    val kind: ShutterKind = ShutterKind.SINGLE,
    val recording: Boolean = false,
    /** A Live Bulb / Live Time exposure is running. */
    val exposing: Boolean = false,
    val enabled: Boolean = true,
    /** The app's self-timer is on: a single shot starts a countdown (timer icon). */
    val selfTimer: Boolean = false,
    /** A countdown is running: the shutter stops it (stop icon). */
    val countingDown: Boolean = false,
)

/**
 * The surface the Live View UI talks to. The UI depends only on this interface,
 * so the mockup runs against [FakeCameraController] and a later OPC-backed
 * controller (HTTP commands + RTP/UDP stream) can be dropped in unchanged.
 */
interface CameraController {

    /** The parameter widgets (everything except takemode). */
    val params: List<CameraParam>

    fun param(property: CameraProperty): CameraParam? = params.firstOrNull { it.property == property }

    /** Select an option of an [EnumParam] by its [PropertyOption.key]. */
    fun select(property: CameraProperty, key: String)

    /**
     * The power zoom, from the stream; null without a zoom lens reading. The Zoom
     * widget opens a panel with − / + buttons and this as a level indicator.
     */
    val zoom: ZoomState? get() = null

    /**
     * True while the power zoom can be moved: Live View (not while recording: the
     * camera refuses it), a motorized zoom, and the camera's ctrlzoom command.
     */
    val zoomEnabled: Boolean get() = false

    /** − / + pressed: start moving toward wide or tele (until [zoomStop]). One at a time. */
    fun zoomStart(tele: Boolean) {}
    /** Button released (or the panel closed): stop the zoom. */
    fun zoomStop() {}

    /** Values of the takemode <enum>, in camera order. */
    val takeModes: List<String>
    val takeMode: String
    /**
     * A single shot with an exposure over 1 s is being taken: the frame is darkened
     * and [statusText] says "Waiting for exposure to complete…".
     */
    val waitingExposure: Boolean get() = false

    /** The Play button (opens oly-imageshare): in Live View and over the preview, not counting down. */
    val playEnabled: Boolean get() = true

    /**
     * Close the Live View session (stopliveview, stream), then run [then] on the
     * main thread: hands the camera over to another app. At most ~1.5 s wait.
     */
    fun closeAndThen(then: () -> Unit) { then() }

    /** Back over the preview: return to Live View, as the blue shutter does. */
    fun closePreview() {}

    /** Back during the self-timer countdown: stop it, as a second shutter press does. */
    fun cancelSelfTimer() {}

    /** Where a Live Composite is (shown over the frame, decides Back); null = speed not livecomp. */
    val liveCompStage: LiveCompStage? get() = null

    /** Back in [LiveCompStage.READY]: drop the reference (another speed, then livecomp again). */
    fun abortLiveComp() {}

    /** Back in [LiveCompStage.COMPOSITING]: stop it, as the third shutter press does. */
    fun stopLiveComp() {}

    /**
     * Seconds left in the app's self-timer countdown, or null. While it runs only
     * the shutter (which stops it) is active.
     */
    val countdown: Int? get() = null

    /** In movie mode, the camera's exposemovie (P/A/S/M), shown with the focus mode; else null. */
    val movieExposure: String? get() = null

    /** Values from the RTP stream shown around the frame. */
    val streamInfo: StreamInfo get() = StreamInfo()

    /** A widget's title, which may depend on live values ("ISO-A" while ISO is automatic). */
    fun titleOf(property: CameraProperty, default: String): String = default

    /** A mode picked from the takemode list (one of [takeModes]). */
    fun selectTakeMode(mode: String)

    /** Number of frames "taken" so far (drives the mockup's shot counter). */
    val shotCount: Int

    /** How the shutter button looks and behaves right now. */
    val shutter: ShutterState get() = ShutterState()

    /**
     * Finger down on the shutter. In burst mode this starts shooting; the other
     * modes act on release, like an ordinary button.
     */
    fun shutterDown()

    /**
     * Finger up. [completed] is false when the gesture was cancelled (finger slid
     * off, another touch): a burst still stops, but nothing else is triggered.
     */
    fun shutterUp(completed: Boolean)

    /** The getrecview image shown instead of the live stream, or null. */
    val previewImage: Bitmap? get() = null

    /** True from the start of a burst until its preview: the frame stays black. */
    val burstInProgress: Boolean get() = false

    /** android.os.SystemClock.elapsedRealtime() when recording started, or null. */
    val recordingStartedAt: Long? get() = null
    /** elapsedRealtime() when a Live Bulb / Live Time exposure started, or null. */
    val bulbStartedAt: Long? get() = null

    /**
     * Tap-to-focus is on: a tap on the live image focuses there (assignafframe).
     * It and [shotByTapEnabled] are alternatives: turning one on turns the other off.
     */
    val afByTapEnabled: Boolean
    fun toggleAfByTap()

    /** The AF frame to draw (green: focused; red for a moment: focus failed), or null. */
    val afFrame: AfMark? get() = null
    /** touchactiveframe: where a tap counts, drawn faintly while a touch mode is on; null = all. */
    val touchActiveFrame: NormRect? get() = null
    /** Width / height of the Live View image (lvqty), to place taps and frames on it. */
    val liveAspect: Float get() = 4f / 3f

    /**
     * Finger down on the live image at ([x], [y]), normalized 0..1 to the image:
     * tap-to-focus or tap-to-shot, if one is on and the point is in [touchActiveFrame].
     */
    fun frameTouchDown(x: Float, y: Float) {}
    /** Finger up (ends a tap-to-shot burst). */
    fun frameTouchUp() {}

    /** Latest Live View frame, or null (the frame shows its placeholder). */
    val liveImage: LiveImage? get() = null

    /** Message overlaid on the frame (e.g. while connecting), or null for none. */
    val statusText: String? get() = null

    /**
     * False if the camera lacks the tap-to-focus command, or the takemode does not
     * allow it ([TakeModeRules]): the toggle is disabled (and switched off).
     */
    val tapToFocusAvailable: Boolean get() = true

    /** Tap-to-shot is on (no action yet: the camera command comes later). */
    val shotByTapEnabled: Boolean get() = false
    /** As [tapToFocusAvailable], for the tap-to-shot toggle. */
    val tapToShotAvailable: Boolean get() = true
    fun toggleShotByTap() {}

    /**
     * False if the current takemode makes this widget inactive ([TakeModeRules]):
     * it shows its value in grey and does not open.
     */
    fun isActive(property: CameraProperty): Boolean = true

    /**
     * False if takemode is read-only or cannot be set, or Live View is not
     * running: the round button is disabled.
     */
    val takeModeEnabled: Boolean get() = true

    /**
     * True only while Live View is running: the parameter widgets can be changed.
     * Otherwise (connecting, shooting, preview, resuming) they are greyed out.
     */
    val controlsEnabled: Boolean get() = true
}

/**
 * What the RTP extension header says besides the widget values, for the strip
 * between the top widgets and the frame. Null = not received (hidden).
 */
data class StreamInfo(
    /** maxtakenum: shots that still fit on the card. */
    val remainingShots: Int? = null,
    /** maxmovietime: seconds of movie that still fit on the card. */
    val maxRecSeconds: Long? = null,
    /** focusinfo: "S-AF", "C-AF" or "MF". */
    val focusMode: String? = null,
    /** isospeedvalue: Auto ISO reached the extended (low quality) range. */
    val isoWarning: Boolean = false,
    /** expphotowarning: 0 none, 1 exposure warning (yellow-orange), 2 also/only metering warning (red). */
    val expWarningLevel: Int = 0,
)

/** The power zoom: focal lengths in mm, [digital] the teleconverter factor (0 = off). */
data class ZoomState(val wide: Int, val tele: Int, val current: Int, val digital: Int)

/** A rectangle normalized 0..1 to the Live View image. */
data class NormRect(val x: Float, val y: Float, val width: Float, val height: Float)

/** An AF frame on the image: [focused] = green, otherwise red (shown briefly). */
data class AfMark(val rect: NormRect, val focused: Boolean)
