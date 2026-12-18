package org.rigacci.olyremote.camera

import androidx.annotation.DrawableRes

/**
 * The camera properties shown in Live View. Each entry carries the exact name
 * used by the Olympus OPC Wi-Fi API ([apiName]), so code and protocol map 1:1:
 * ISO_SPEED_VALUE <-> "isospeedvalue", SHUT_SPEED_VALUE <-> "shutspeedvalue", ...
 */
enum class CameraProperty(val apiName: String) {
    ISO_SPEED_VALUE("isospeedvalue"),
    SHUT_SPEED_VALUE("shutspeedvalue"),
    FOCAL_VALUE("focalvalue"),       // the f-stop, despite the API name
    WB_VALUE("wbvalue"),
    EXP_COMP("expcomp"),
    ZOOM_INFO("zoominfo"),           // received through the Live View RTP stream
    DRIVE_MODE("drivemode"),
    TAKE_MODE("takemode"),
}

/** Whether a widget can be operated, only shown, or is not exposed at all. */
enum class WidgetState {
    /** Value shown; tapping opens the selector. */
    ENABLED,
    /** Value shown but cannot be changed (e.g. zoominfo on a non-motorized lens). */
    READ_ONLY,
    /** Camera does not expose the property right now: the button shows "-.-". */
    UNAVAILABLE,
}

/**
 * One piece of a label. Labels are short sequences of these, e.g. the drive mode
 * "Anti-Shock self-timer 12s" is [Icon(diamond), Icon(self-timer), Text("12s")].
 */
sealed interface LabelPart {
    data class Text(val text: String) : LabelPart
    data class Icon(@param:DrawableRes val res: Int) : LabelPart
    /**
     * A string drawn with the letter-shaped icons, e.g. "CWB1", "SCN".
     * [maxWidth] > 0 makes it stand in for an icon: drawn at full icon height in a
     * box at most [maxWidth] icons wide (2 = a 48x24 viewbox), scaled down to fit.
     * 0 = plain glyph text, no limit.
     */
    data class Glyphs(val text: String, val maxWidth: Float = 0f) : LabelPart
    /** An icon between literal square brackets, e.g. "[♥]". */
    data class Bracketed(@param:DrawableRes val res: Int) : LabelPart
}

/**
 * One selectable value of a property.
 *
 * @param key unique within its list (normally equal to [apiValue]; differs only when
 *            one camera value appears twice, as lowvib-selftimer 12s / 2s)
 * @param apiValue the value as reported by / sent to the camera
 * @param shortLabel what the bar button shows
 * @param fullLabel what the drop-down list row shows
 */
data class PropertyOption(
    val key: String,
    val apiValue: String,
    val shortLabel: List<LabelPart>,
    val fullLabel: List<LabelPart> = shortLabel,
)

sealed interface CameraParam {
    val property: CameraProperty
    /** Long name, shown as the header of the drop-down. */
    val title: String
    val state: WidgetState
    val shortLabel: List<LabelPart>
}

/**
 * A property chosen from a list, as announced by the camera in an <enum>.
 *
 * [currentKey] is the *setting* (chosen by the user or reported by the desclist):
 * commands use it and the list highlights it. [reading] is the camera's live
 * value from the RTP stream: when present, the button shows it instead.
 */
data class EnumParam(
    override val property: CameraProperty,
    override val title: String,
    val options: List<PropertyOption>,
    val currentKey: String,
    override val state: WidgetState = WidgetState.ENABLED,
    /** Shown when the camera's current value is not one of [options]. */
    val fallback: PropertyOption? = null,
    /** The camera's live value (RTP extension header), shown on the button; null = the setting. */
    val reading: PropertyOption? = null,
    /** Where the list opens centred when the setting is not among [options] (out of range). */
    val anchorKey: String? = null,
) : CameraParam {
    /**
     * The option matching [currentKey]; if the camera reported a value that is
     * not in its <enum> (or sent no <enum>), [fallback] or the plain value.
     */
    val current: PropertyOption
        get() = options.firstOrNull { it.key == currentKey }
            ?: fallback
            ?: PropertyOption(currentKey, currentKey, listOf(LabelPart.Text(currentKey)))
    override val shortLabel: List<LabelPart> get() = (reading ?: current).shortLabel
    /** The option the list opens centred on. */
    val centerKey: String get() = anchorKey ?: currentKey
    fun withKey(key: String) = copy(currentKey = key)
}

/** An integer property chosen with a slider (the zoom, in mm). */
data class RangeParam(
    override val property: CameraProperty,
    override val title: String,
    val value: Int,
    val min: Int,
    val max: Int,
    val unit: String = "mm",
    override val state: WidgetState = WidgetState.ENABLED,
) : CameraParam {
    fun format(v: Int) = "$v$unit"
    override val shortLabel: List<LabelPart> get() = listOf(LabelPart.Text(format(value)))
    fun withValue(v: Int) = copy(value = v.coerceIn(min, max))
}
