package org.rigacci.olyremote.camera

import org.rigacci.olyremote.opc.ZoomInfo
import org.rigacci.olyremote.opc.shutterSeconds
import kotlin.math.abs

/** What a widget shows for "no value" (no lens: F-number 0). */
const val UNAVAILABLE_VALUE_TEXT = "-.-"

/**
 * Applies the camera's live values (RTP extension header) to the widgets built
 * from the desclist. No Android dependencies (tested on the JVM).
 */
object LiveValues {

    /**
     * [p] with the camera's [reading] (a desclist-style value, or null to show the
     * setting), its list trimmed to [range] (see [numericValue]), and the key the
     * list opens on if the setting falls outside the range.
     */
    fun apply(p: EnumParam, reading: String?, range: ClosedFloatingPointRange<Double>?): EnumParam {
        var options = p.options
        if (range != null) {
            // Values without a number (livebulb, livetime, livecomp) are always kept.
            val kept = options.filter { o -> numericValue(p.property, o.apiValue)?.let { inRange(p.property, it, range) } ?: true }
            if (kept.isNotEmpty()) options = kept
        }
        val shown = reading?.let { v ->
            options.firstOrNull { it.apiValue == v } ?: p.options.firstOrNull { it.apiValue == v }
                ?: DescMapping.optionFor(p.property, v)
                ?: PropertyOption(v, v, listOf(LabelPart.Text(v)))
        }
        // A setting outside the range is kept; the list opens on the nearest option.
        val anchor = if (options.any { it.key == p.currentKey }) null else nearestKey(p.property, options, p.current.apiValue)
        val state = if (p.state == WidgetState.UNAVAILABLE && shown != null) WidgetState.READ_ONLY else p.state
        return p.copy(options = options, reading = shown, anchorKey = anchor, state = state)
    }

    /** Key prefix of the app's self-timer entries in the drive list ("timer:normal"). */
    const val SELF_TIMER_KEY = "timer:"

    /** A drive mode the app's self-timer can be added to: "normal", "lowvib-normal", "silent-normal". */
    fun isSelfTimerBase(value: String): Boolean = "normal" in value && "selftimer" !in value

    /**
     * The drive list as the app offers it: the camera's own self-timer modes left
     * out (the camera can't be triggered over Wi-Fi in them; shown only if the
     * camera is in one), then, at the end as in the camera menu, an app
     * self-timer entry for each "normal" mode: the same labels with the
     * self-timer icon in front. [selfTimerOn] selects the entry of the current mode.
     */
    fun driveWithSelfTimer(p: EnumParam, selfTimerOn: Boolean, timerIcon: Int): EnumParam {
        val kept = p.options.filter { "selftimer" !in it.apiValue }
        val timers = kept.filter { isSelfTimerBase(it.apiValue) }.map { o ->
            o.copy(
                key = SELF_TIMER_KEY + o.key,
                shortLabel = listOf(LabelPart.Icon(timerIcon)) + o.shortLabel,
                fullLabel = listOf(LabelPart.Icon(timerIcon)) + o.fullLabel,
            )
        }
        val current = p.current
        val key = if (selfTimerOn && isSelfTimerBase(current.apiValue)) SELF_TIMER_KEY + current.key else p.currentKey
        // The camera in one of its own self-timer modes: shown, though not offered.
        val fallback = if (kept.none { it.key == p.currentKey }) current else p.fallback
        return p.copy(options = kept + timers, currentKey = key, fallback = fallback)
    }

    /** The zoom widget from zoominfo: the current focal length ("25mm"), or "-.-" when 0. */
    fun zoomParam(z: ZoomInfo?, controlImplemented: Boolean): RangeParam {
        if (z == null || z.current == 0) return DescMapping.ZOOM_UNAVAILABLE
        val min = if (z.wide > 0) z.wide else z.current
        val max = if (z.tele > 0) z.tele else z.current
        // Disabled without a motorized zoom (flag bit 0) or a known range; for now always.
        val usable = controlImplemented && z.motorized && z.wide > 0 && z.tele > 0
        return DescMapping.ZOOM_UNAVAILABLE.copy(
            value = z.current, min = min, max = max,
            state = if (usable) WidgetState.ENABLED else WidgetState.READ_ONLY,
        )
    }

    /** A comparable number: seconds for speeds, the F-number, the EV; null if none. */
    fun numericValue(property: CameraProperty, value: String): Double? = when (property) {
        CameraProperty.SHUT_SPEED_VALUE -> shutterSeconds(value)
        CameraProperty.FOCAL_VALUE, CameraProperty.EXP_COMP -> value.toDoubleOrNull()
        else -> null
    }

    /** Range test with a little slack: nominal speeds (1/3 = "3") are not exact. */
    private fun inRange(property: CameraProperty, v: Double, r: ClosedFloatingPointRange<Double>): Boolean =
        if (property == CameraProperty.SHUT_SPEED_VALUE) v >= r.start * 0.95 && v <= r.endInclusive * 1.05
        else v >= r.start - 0.05 && v <= r.endInclusive + 0.05

    private fun nearestKey(property: CameraProperty, options: List<PropertyOption>, value: String): String? {
        val v = numericValue(property, value) ?: return null
        return options.minByOrNull { o -> numericValue(property, o.apiValue)?.let { abs(it - v) } ?: Double.MAX_VALUE }?.key
    }
}
