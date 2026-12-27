package org.rigacci.olyremote.camera

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.toMutableStateList
import org.rigacci.olyremote.camera.PropertyLabels.driveOptions
import org.rigacci.olyremote.camera.PropertyLabels.parseEnum
import org.rigacci.olyremote.camera.PropertyLabels.textOptions
import org.rigacci.olyremote.camera.PropertyLabels.wbOptions

/**
 * In-memory camera for the mockup. Its lists are built from the same `<enum>`
 * XML the camera returns over Wi-Fi, run through the same [PropertyLabels]
 * tables the real controller will use. All state is Compose snapshot state, so a
 * change recomposes exactly the widgets that read it.
 */
class FakeCameraController : CameraController {

    private val _params = defaultParams().toMutableStateList()
    override val params: List<CameraParam> get() = _params

    override fun select(property: CameraProperty, key: String) =
        update(property) { (it as EnumParam).withKey(key) }

    // The power zoom moves 1 mm every 100 ms while a button is held.
    override var zoom: ZoomState? by mutableStateOf(ZoomState(wide = 14, tele = 42, current = 25, digital = 0))
        private set
    override val zoomEnabled: Boolean get() = true
    private var zoomDirection = 0
    private val zoomHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val zoomStep = object : Runnable {
        override fun run() {
            val z = zoom ?: return
            val next = (z.current + zoomDirection).coerceIn(z.wide, z.tele)
            zoom = z.copy(current = next)
            update(CameraProperty.ZOOM_INFO) { (it as RangeParam).withValue(next) }
            if (zoomDirection != 0 && next != z.wide && next != z.tele) zoomHandler.postDelayed(this, 100)
        }
    }
    override fun zoomStart(tele: Boolean) {
        if (zoomDirection != 0) return
        zoomDirection = if (tele) 1 else -1
        zoomHandler.post(zoomStep)
    }
    override fun zoomStop() {
        zoomDirection = 0
        zoomHandler.removeCallbacks(zoomStep)
    }

    private inline fun update(property: CameraProperty, transform: (CameraParam) -> CameraParam) {
        val i = _params.indexOfFirst { it.property == property }
        if (i >= 0) _params[i] = transform(_params[i])
    }

    override val takeModes: List<String> = parseEnum(TAKE_MODE_ENUM)
    override var takeMode: String by mutableStateOf("P")
        private set

    override fun selectTakeMode(mode: String) {
        if (mode !in takeModes) return
        takeMode = mode
        if (!tapToFocusAvailable) afByTapEnabled = false
        if (!tapToShotAvailable) shotByTapEnabled = false
    }

    override var shotCount: Int by mutableIntStateOf(0)
        private set

    override fun shutterDown() {}
    override fun shutterUp(completed: Boolean) { if (completed) shotCount++ }

    override var afByTapEnabled: Boolean by mutableStateOf(false)
        private set
    // Touch AF: a green 72x72 (of 640x480) frame where tapped, inside the active area.
    override var afFrame: AfMark? by mutableStateOf(null)
        private set
    override val touchActiveFrame = NormRect(0.15f, 0.15f, 0.7f, 0.7f)

    override fun toggleAfByTap() { afByTapEnabled = !afByTapEnabled; if (afByTapEnabled) shotByTapEnabled = false else afFrame = null }
    override var shotByTapEnabled: Boolean by mutableStateOf(false)
    // Values as in a captured stream, for the info strip.
    override val streamInfo = StreamInfo(remainingShots = 3880, maxRecSeconds = 15350, focusMode = "S-AF")
    override fun toggleShotByTap() { shotByTapEnabled = !shotByTapEnabled; if (shotByTapEnabled) afByTapEnabled = false }
    override val tapToFocusAvailable: Boolean get() = TakeModeRules.isActive(takeMode, TakeModeRules.TAP_TO_FOCUS)
    override val tapToShotAvailable: Boolean get() = TakeModeRules.isActive(takeMode, TakeModeRules.TAP_TO_SHOT)
    override fun isActive(property: CameraProperty): Boolean = TakeModeRules.isActive(takeMode, property.apiName)
    override fun frameTouchDown(x: Float, y: Float) {
        val a = touchActiveFrame
        if (!afByTapEnabled || x !in a.x..a.x + a.width || y !in a.y..a.y + a.height) return
        val w = 72f / 640; val h = 72f / 480
        afFrame = AfMark(NormRect(x - w / 2, y - h / 2, w, h), focused = true)
    }

    private companion object {

        // ---- Simulated camera replies (OPC <enum> elements) ------------------

        const val ISO_SPEED_VALUE_ENUM = """<enum>Auto Low 200 250 320 400 500 640 800 1000 1250 1600 2000 2500
3200 4000 5000 6400 8000 10000 12800 16000 20000 25600</enum>"""

        const val SHUT_SPEED_VALUE_ENUM = """<enum>livecomp livetime livebulb 60" 50" 40" 30" 25" 20" 15" 13" 10"
8" 6" 5" 4" 3.2" 2.5" 2" 1.6" 1.3" 1" 1.3 1.6 2 2.5 3 4 5 6 8 10 13
15 20  25 30 40 50 60 80 100 125 160 200 250 320 400 500 640 800 1000
1250 1600 2000 2500 3200 4000</enum>"""

        const val FOCAL_VALUE_ENUM = """<enum>1.0 1.1 1.2 1.4 1.6 1.8 2.0 2.2 2.5 2.8 3.2 3.5 4.0 4.5 5.0
5.6 6.3 7.1 8.0 9.0 10 11 13 14 16 18 20 22 25 29 32 36 40 45 51
57 64 72 81 91</enum>"""

        const val WB_VALUE_ENUM = "<enum>0 18 16 17 20 35 23 256 257 258 259 512</enum>"

        const val EXP_COMP_ENUM = """<enum>-5.0 -4.7 -4.3 -4.0 -3.7 -3.3 -3.0 -2.7 -2.3 -2.0 -1.7
-1.3 -1.0 -0.7 -0.3 0.0 +0.3 +0.7 +1.0 +1.3 +1.7 +2.0 +2.3
+2.7 +3.0 +3.3 +3.7 +4.0 +4.3 +4.7 +5.0</enum>"""

        const val DRIVE_MODE_ENUM = """<enum>normal lowvib-normal silent-normal continuous-H
silent-continuous-H continuous-L lowvib-continuous-L
silent-continuous-L lowvib-selftimer customselftimer
lowvib-customselftimer silent-customselftimer</enum>"""

        const val TAKE_MODE_ENUM = "<enum>iAuto P A Scene2 S M ART movie</enum>"

        // ---- Simulated Live View stream data --------------------------------

        /** focalvalue bounds for the mounted lens (normally from the RTP stream). */
        const val FOCAL_VALUE_MIN = "2.8"
        const val FOCAL_VALUE_MAX = "22"

        /** zoominfo bounds in mm (normally from the RTP stream). */
        const val ZOOM_INFO_MIN = 14
        const val ZOOM_INFO_MAX = 42

        /** Restrict the full focalvalue list to the lens' [min, max], inclusive. */
        fun clampFocal(all: List<String>, min: String, max: String): List<String> {
            val from = all.indexOf(min).coerceAtLeast(0)
            val to = all.indexOf(max).let { if (it < 0) all.lastIndex else it }
            return all.subList(from, to + 1)
        }

        fun defaultParams(): List<CameraParam> = listOf(
            EnumParam(
                CameraProperty.ISO_SPEED_VALUE, "ISO sensitivity",
                textOptions(parseEnum(ISO_SPEED_VALUE_ENUM)), currentKey = "Auto",
            ),
            EnumParam(
                CameraProperty.SHUT_SPEED_VALUE, "Shutter speed",
                PropertyLabels.shutterOptions(parseEnum(SHUT_SPEED_VALUE_ENUM)), currentKey = "125",
            ),
            EnumParam(
                CameraProperty.FOCAL_VALUE, "Aperture (f-stop)",
                textOptions(clampFocal(parseEnum(FOCAL_VALUE_ENUM), FOCAL_VALUE_MIN, FOCAL_VALUE_MAX)),
                currentKey = "8.0",
            ),
            EnumParam(
                CameraProperty.WB_VALUE, "White balance",
                wbOptions(parseEnum(WB_VALUE_ENUM)), currentKey = "0",
            ),
            EnumParam(
                CameraProperty.EXP_COMP, "Exposure compensation",
                textOptions(parseEnum(EXP_COMP_ENUM)), currentKey = "0.0",
            ),
            RangeParam(
                CameraProperty.ZOOM_INFO, "Zoom (focal length)",
                value = ZOOM_INFO_MIN, min = ZOOM_INFO_MIN, max = ZOOM_INFO_MAX,
            ),
            EnumParam(
                CameraProperty.DRIVE_MODE, "Drive mode",
                driveOptions(parseEnum(DRIVE_MODE_ENUM)), currentKey = "normal",
            ),
        )
    }
}
