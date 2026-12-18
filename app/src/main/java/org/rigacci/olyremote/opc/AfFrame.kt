package org.rigacci.olyremote.opc

import kotlin.math.roundToInt

/*
 * Touch AF and touch shutter (assignafframe, starttake&point): coordinates are
 * pixels of the Live View size requested with switch_cammode lvqty (e.g.
 * 0640x0480), written as four-digit numbers: "0211x0162". Pure Kotlin, tested on
 * the JVM with captured replies.
 */

/** A rectangle in Live View pixels (lvqty space). */
data class LvRect(val x: Int, val y: Int, val width: Int, val height: Int) {
    fun contains(px: Int, py: Int) = px >= x && py >= y && px < x + width && py < y + height
}

/**
 * The AF part of an assignafframe or starttake&point reply. [rect] is where the
 * camera put the AF frame: afframepoint is its top-left corner (a tap at
 * 0211x0162 gave 0174x0126 with size 0072x0072), afframesize its size.
 */
data class AfResult(val focused: Boolean, val rect: LvRect?)

object AfFrame {
    /** "0640x0480" -> (640, 480). */
    fun parseSize(s: String?): Pair<Int, Int>? {
        val m = Regex("""(\d+)x(\d+)""").matchEntire(s?.trim() ?: return null) ?: return null
        val w = m.groupValues[1].toInt()
        val h = m.groupValues[2].toInt()
        return if (w > 0 && h > 0) w to h else null
    }

    /** touchactiveframe "0096-0072_0448x0336": x-y_widthxheight. */
    fun parseActiveFrame(s: String?): LvRect? {
        val m = Regex("""(\d+)-(\d+)_(\d+)x(\d+)""").matchEntire(s?.trim() ?: return null) ?: return null
        val (x, y, w, h) = m.destructured
        return LvRect(x.toInt(), y.toInt(), w.toInt(), h.toInt()).takeIf { it.width > 0 && it.height > 0 }
    }

    /** (211, 162) -> "0211x0162". */
    fun formatPoint(x: Int, y: Int): String = "%04dx%04d".format(x, y)

    /**
     * A point normalized to the image (0..1) -> Live View pixels, or null if it
     * falls outside [active] (touchactiveframe; null = everything counts).
     */
    fun toLvPoint(nx: Float, ny: Float, lv: Pair<Int, Int>, active: LvRect?): Pair<Int, Int>? {
        if (nx !in 0f..1f || ny !in 0f..1f) return null
        val x = (nx * lv.first).roundToInt().coerceIn(0, lv.first - 1)
        val y = (ny * lv.second).roundToInt().coerceIn(0, lv.second - 1)
        if (active != null && !active.contains(x, y)) return null
        return x to y
    }

    /** The AF result of a reply's <response>; null if it has no <affocus>. */
    fun parseResult(response: org.w3c.dom.Element): AfResult? {
        val focus = response.childText("affocus") ?: return null
        val point = parseSize(response.childText("afframepoint"))
        val size = parseSize(response.childText("afframesize"))
        val rect = if (point != null && size != null) LvRect(point.first, point.second, size.first, size.second) else null
        return AfResult(focused = focus == "ok", rect = rect)
    }
}
