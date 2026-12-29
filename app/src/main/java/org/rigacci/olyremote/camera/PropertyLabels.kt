package org.rigacci.olyremote.camera

import org.rigacci.olyremote.R
import org.rigacci.olyremote.camera.LabelPart.Bracketed
import org.rigacci.olyremote.camera.LabelPart.Glyphs
import org.rigacci.olyremote.camera.LabelPart.Icon
import org.rigacci.olyremote.camera.LabelPart.Text

/**
 * Turns raw camera values (as found in the OPC <enum> lists) into display labels.
 * The mockup and the real controller share these tables, so the UI looks the same
 * whether the values come from a fake or from the camera.
 */
object PropertyLabels {

    /** Extracts the values of an OPC `<enum>...</enum>` element. */
    fun parseEnum(xml: String): List<String> {
        val body = Regex("<enum>(.*?)</enum>", RegexOption.DOT_MATCHES_ALL)
            .find(xml)?.groupValues?.get(1) ?: xml
        return body.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
    }

    /** Plain text labels, used for isospeedvalue, shutspeedvalue, focalvalue, expcomp. */
    fun textOptions(values: List<String>): List<PropertyOption> =
        values.map { PropertyOption(it, it, listOf(Text(it))) }

    /** shutspeedvalue: plain text, the live modes as B, T, C (the list says the full name). */
    fun shutterOptions(values: List<String>): List<PropertyOption> = values.map { v ->
        val live = LIVE_SPEEDS[v]
        if (live == null) PropertyOption(v, v, listOf(Text(v)))
        else PropertyOption(v, v, listOf(Text(live.first)), listOf(Text(live.second)))
    }

    private val LIVE_SPEEDS = mapOf(
        "livebulb" to ("B" to "Live Bulb"),
        "livetime" to ("T" to "Live Time"),
        "livecomp" to ("C" to "Live Comp"),
    )

    // ---- wbvalue -------------------------------------------------------------

    private class Wb(val label: String, val icon: Int? = null, val glyphs: String? = null)

    private val WB: Map<Int, Wb> = mapOf(
        0 to Wb("Auto WB", R.drawable.ic_white_balance_auto_wb),
        1 to Wb("Auto WB", R.drawable.ic_white_balance_auto_wb),
        18 to Wb("Sunny", R.drawable.ic_white_balance_sunny),
        16 to Wb("Shade", R.drawable.ic_white_balance_shade),
        17 to Wb("Cloudy", R.drawable.ic_white_balance_cloudy),
        20 to Wb("Incandescent", R.drawable.ic_white_balance_incandescent),
        21 to Wb("Incandescent", R.drawable.ic_white_balance_incandescent),
        22 to Wb("Auto WB", R.drawable.ic_white_balance_auto_wb),
        23 to Wb("Flash", R.drawable.ic_white_balance_wb_flash),
        33 to Wb("Fluorescent", R.drawable.ic_white_balance_fluorescent),
        34 to Wb("Fluorescent", R.drawable.ic_white_balance_fluorescent),
        35 to Wb("Fluorescent", R.drawable.ic_white_balance_fluorescent),
        36 to Wb("Fluorescent", R.drawable.ic_white_balance_fluorescent),
        48 to Wb("Incandescent", R.drawable.ic_white_balance_incandescent),
        64 to Wb("Underwater", R.drawable.ic_white_balance_underwater),   // 0x40: E-M10 Mark II RTP dump
        67 to Wb("Underwater", R.drawable.ic_white_balance_underwater),
        256 to Wb("One Touch WB 1", R.drawable.ic_white_balance_one_touch_wb_1),
        257 to Wb("One Touch WB 2", R.drawable.ic_white_balance_one_touch_wb_2),
        258 to Wb("One Touch WB 3", R.drawable.ic_white_balance_one_touch_wb_3),
        259 to Wb("One Touch WB 4", R.drawable.ic_white_balance_one_touch_wb_4),
        512 to Wb("Custom WB 1", glyphs = "CWB1"),
        513 to Wb("Custom WB 2", glyphs = "CWB2"),
        514 to Wb("Custom WB 3", glyphs = "CWB3"),
        515 to Wb("Custom WB 4", glyphs = "CWB4"),
    )

    /** Letter-shaped icons standing in for a WB icon: at most 2 icons wide (48x24). */
    private const val WB_GLYPHS_MAX_WIDTH = 2f

    /**
     * Button: icon only. List: icon + label. A code without an icon (not in the
     * table, or a custom WB) is drawn with letter-shaped icons, fitted to 48x24.
     */
    fun wbOptions(values: List<String>): List<PropertyOption> = values.map { code ->
        val wb = code.toIntOrNull()?.let { WB[it] }
        val visual = when {
            wb == null -> Glyphs(code, WB_GLYPHS_MAX_WIDTH)
            wb.glyphs != null -> Glyphs(wb.glyphs, WB_GLYPHS_MAX_WIDTH)
            else -> Icon(wb.icon!!)
        }
        PropertyOption(code, code, listOf(visual), listOf(visual, Text(wb?.label ?: "WB $code")))
    }

    // ---- drivemode -----------------------------------------------------------

    private val SINGLE = R.drawable.ic_shooting_single
    private val SEQ_H = R.drawable.ic_shooting_sequential_high
    private val SEQ_L = R.drawable.ic_shooting_sequential_low
    private val TIMER = R.drawable.ic_self_timer
    private val DIAMOND = R.drawable.ic_suit_diamond   // Anti-Shock
    private val HEART = R.drawable.ic_suit_heart       // Silent

    private fun opt(value: String, short: List<LabelPart>, full: List<LabelPart>, key: String = value) =
        PropertyOption(key, value, short, full)

    /**
     * One camera value can produce several entries: "lowvib-selftimer" is offered
     * as both 12 s and 2 s. Those two share apiValue but have distinct keys.
     */
    fun driveOptions(values: List<String>): List<PropertyOption> = values.flatMap { v ->
        when (v) {
            "normal" -> listOf(opt(v, listOf(Icon(SINGLE)), listOf(Icon(SINGLE), Text("Single"))))
            "lowvib-normal" -> listOf(opt(v,
                listOf(Icon(DIAMOND), Icon(SINGLE)),
                listOf(Icon(SINGLE), Text("Anti-Shock"), Bracketed(DIAMOND))))
            "silent-normal" -> listOf(opt(v,
                listOf(Icon(HEART), Icon(SINGLE)),
                listOf(Icon(SINGLE), Text("Silent"), Bracketed(HEART))))
            "continuous-H" -> listOf(opt(v, listOf(Icon(SEQ_H)), listOf(Icon(SEQ_H), Text("Sequential High"))))
            "silent-continuous-H" -> listOf(opt(v,
                listOf(Icon(HEART), Icon(SEQ_H)),
                listOf(Icon(SEQ_H), Text("Silent"), Bracketed(HEART))))
            "continuous-L" -> listOf(opt(v, listOf(Icon(SEQ_L)), listOf(Icon(SEQ_L), Text("Sequential Low"))))
            "lowvib-continuous-L" -> listOf(opt(v,
                listOf(Icon(DIAMOND), Icon(SEQ_L)),
                listOf(Icon(SEQ_L), Text("Anti-Shock"), Bracketed(DIAMOND))))
            "silent-continuous-L" -> listOf(opt(v,
                listOf(Icon(HEART), Icon(SEQ_L)),
                listOf(Icon(SEQ_L), Text("Silent"), Bracketed(HEART))))
            "lowvib-selftimer" -> listOf(
                opt(v, listOf(Icon(DIAMOND), Icon(TIMER), Text("12s")),
                    listOf(Icon(TIMER), Text("12s Anti-Shock"), Bracketed(DIAMOND)), key = "$v/12s"),
                opt(v, listOf(Icon(DIAMOND), Icon(TIMER), Text("2s")),
                    listOf(Icon(TIMER), Text("2s Anti-Shock"), Bracketed(DIAMOND)), key = "$v/2s"),
            )
            "customselftimer" -> listOf(opt(v,
                listOf(Icon(TIMER), Glyphs("C")),
                listOf(Icon(TIMER), Text("C"), Text("Custom Self-Timer"))))
            "lowvib-customselftimer" -> listOf(opt(v,
                listOf(Icon(DIAMOND), Icon(TIMER), Glyphs("C")),
                listOf(Icon(TIMER), Text("C"), Text("Anti-Shock"), Bracketed(DIAMOND))))
            "silent-customselftimer" -> listOf(opt(v,
                listOf(Icon(HEART), Icon(TIMER), Glyphs("C")),
                listOf(Icon(TIMER), Text("C"), Text("Silent"), Bracketed(HEART))))
            else -> listOf(opt(v, listOf(Text(v)), listOf(Text(v))))   // unknown: raw value
        }
    }

    // ---- takemode ------------------------------------------------------------

    /** Spoken name of a takemode (TalkBack), as the list shows icons only. */
    fun takeModeName(value: String): String = when (value) {
        "iAuto" -> "Auto"
        "P" -> "Program"
        "A" -> "Aperture priority"
        "S" -> "Shutter priority"
        "M" -> "Manual"
        "movie" -> "Movie"
        "Scene2" -> "Scene"
        "ART" -> "Art filter"
        else -> value
    }

    /** Icon for a takemode; unknown values become the first three letters as glyphs. */
    fun takeModeLabel(value: String): LabelPart = when (value) {
        "iAuto" -> Icon(R.drawable.ic_mode_photo_auto)
        "P" -> Icon(R.drawable.ic_mode_program)
        "A" -> Icon(R.drawable.ic_mode_aperture_priority)
        "S" -> Icon(R.drawable.ic_mode_shutter_priority)
        "M" -> Icon(R.drawable.ic_mode_manual)
        "movie" -> Icon(R.drawable.ic_mode_video)
        "Scene2" -> Glyphs("SCN")
        "ART" -> Glyphs("ART")
        else -> Glyphs(value.filter { it.isLetterOrDigit() }.take(3).uppercase())
    }
}
