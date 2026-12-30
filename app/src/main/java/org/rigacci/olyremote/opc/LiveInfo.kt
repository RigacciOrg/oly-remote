package org.rigacci.olyremote.opc

import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.roundToInt

/*
 * The RTP extension header of each Live View frame: the camera's current values,
 * about 30 times a second. Layout (OPC spec, checked on a captured stream):
 * a list of fields, each "function ID" (16 bits) + "length" (16 bits, in 32-bit
 * words, excluding these 4 bytes) + data, all big-endian.
 *
 * LiveInfoDecoder compares each wanted field with the previous frame's bytes and
 * decodes only those that changed; most frames change nothing. Measured cost:
 * about 0.1 µs per frame on a desktop JVM, negligible next to the JPEG decode.
 * Pure Kotlin, no Android dependencies (tested on the JVM).
 */

/** ID 2: result of the AF (1 = succeeded) and the AF frame, in camera coordinates. */
data class AfFrameInfo(val result: Int, val x: Int, val y: Int, val width: Int, val height: Int) {
    val succeeded: Boolean get() = result == 1
}

/**
 * ID 8, as shutspeedvalue labels: 60", 1.3", 6 (= 1/6 s), 125, 16000. In the live
 * modes [current] is the desclist name (livebulb, livetime, livecomp); null for a
 * special code not known yet (the widget then shows the setting).
 */
data class ShutSpeedInfo(val slowest: String, val fastest: String, val current: String?)

/** ID 9, as focalvalue labels ("3.5", "22"); null where the camera sends 0 (no lens). */
data class FocalInfo(val max: String?, val min: String?, val current: String?)

/** ID 10, as expcomp labels ("+0.3", "0.0", "-1.7"). */
data class ExpCompInfo(val max: String, val min: String, val current: String)

/** ID 12: the effective ISO ("200", or "LOW"), the Auto flag, the extended-ISO warning. */
data class IsoInfo(val current: String, val auto: Boolean, val extendedWarning: Boolean)

/**
 * ID 15 liveaddinfo, during Live Bulb / Live Time: the screen updates of the
 * picture building up. Captured: `0018 000N 01f4 0000` = at most 24 updates, N
 * so far, one every 500 ms. After the last one the camera stops sending frames
 * but the exposure goes on until stoptake.
 */
data class LiveUpdateInfo(val max: Int, val count: Int, val intervalMs: Int) {
    val exhausted: Boolean get() = max > 0 && count >= max
}

/** ID 16: exposure warning and exposure-metering warning. */
data class ExpWarning(val exposure: Boolean, val meter: Boolean)

/** ID 18: focal lengths in mm (0 = no lens) and the digital zoom / teleconverter factor (0 = off). */
data class ZoomInfo(val motorized: Boolean, val wide: Int, val current: Int, val tele: Int, val digital: Int)

/**
 * The fields of one frame that changed since the previous one; null = unchanged
 * (or not sent). [focusMode] is "S-AF", "C-AF", "MF", or "" for an unknown code.
 */
class LiveInfo {
    var afFrame: AfFrameInfo? = null; internal set
    var maxTakeNum: Int? = null; internal set
    var shutSpeed: ShutSpeedInfo? = null; internal set
    var focal: FocalInfo? = null; internal set
    var expComp: ExpCompInfo? = null; internal set
    var wb: String? = null; internal set
    var iso: IsoInfo? = null; internal set
    var expWarning: ExpWarning? = null; internal set
    var focusMode: String? = null; internal set
    var zoom: ZoomInfo? = null; internal set
    /**
     * mntmediainfo (ID 3) bit 0x20: the camera is writing (set from the start of a
     * Live Bulb / Live Time to the end of its processing: the photo is ready when it clears).
     */
    var mediaWriting: Boolean? = null; internal set
    /** Live Bulb / Live Time screen updates (ID 15). */
    var liveUpdate: LiveUpdateInfo? = null; internal set
    /** Seconds of movie that still fit on the card (ID 19, or ID 106 if 19 is absent). */
    var maxMovieSeconds: Long? = null; internal set
    /**
     * ID 20 nrimage: the camera holds a noise-reduction / reference image. Captured
     * in Live Composite: `0001 0000` from the reference shot until the composite is
     * saved (or the reference dropped), else 0.
     */
    var nrImage: Boolean? = null; internal set

    override fun toString() = listOfNotNull(
        afFrame?.let { "af=$it" }, mediaWriting?.let { "writing=$it" }, maxTakeNum?.let { "maxtakenum=$it" }, shutSpeed?.let { "speed=$it" },
        focal?.let { "focal=$it" }, expComp?.let { "expcomp=$it" }, wb?.let { "wb=$it" }, iso?.let { "iso=$it" },
        expWarning?.let { "warn=$it" }, focusMode?.let { "focus=$it" }, zoom?.let { "zoom=$it" },
        liveUpdate?.let { "liveadd=$it" }, maxMovieSeconds?.let { "maxmovie=${it}s" }, nrImage?.let { "nrimage=$it" },
    ).joinToString(", ", "LiveInfo(", ")")
}

class LiveInfoDecoder(
    /** Called for each changed field: id, name, raw bytes (debug log); null = no logging. */
    private val onChange: ((id: Int, name: String, raw: ByteArray) -> Unit)? = null,
) {
    private val previous = arrayOfNulls<ByteArray>(MAX_ID + 1)

    /** Forget the previous frame: the next one reports every field (a new stream). */
    fun reset() = previous.fill(null)

    /** Decodes the changed fields of one frame's extension header; null if none changed. */
    fun decode(ext: ByteArray): LiveInfo? {
        var info: LiveInfo? = null
        var has19 = false
        var start106 = -1
        var len106 = 0
        var i = 0
        while (i + 4 <= ext.size) {
            val id = u16(ext, i)
            val len = u16(ext, i + 2) * 4
            val start = i + 4
            if (start + len > ext.size) break                   // truncated: ignore the rest
            when {
                id == ID_MAX_MOVIE_TIME_2 -> { start106 = start; len106 = len }
                id <= MAX_ID && NAMES[id] != null -> {
                    if (id == ID_MAX_MOVIE_TIME) has19 = true
                    if (changed(id, ext, start, len)) {
                        val target = info ?: LiveInfo().also { info = it }
                        apply(target, id, ext, start, len)
                    }
                }
            }
            i = start + len
        }
        // ID 106 (maxmovietime2) stands in for 19 only when 19 is absent; same slot.
        if (!has19 && start106 >= 0 && changed(ID_MAX_MOVIE_TIME, ext, start106, len106)) {
            val target = info ?: LiveInfo().also { info = it }
            apply(target, ID_MAX_MOVIE_TIME, ext, start106, len106)
        }
        return info
    }

    /** True (and remembered) if field [id] differs from the previous frame's. */
    private fun changed(id: Int, b: ByteArray, start: Int, len: Int): Boolean {
        val p = previous[id]
        if (p != null && p.size == len && java.util.Arrays.equals(p, 0, len, b, start, start + len)) return false
        val raw = b.copyOfRange(start, start + len)
        previous[id] = raw
        onChange?.invoke(id, NAMES[id] ?: "id$id", raw)
        return true
    }

    private fun apply(out: LiveInfo, id: Int, b: ByteArray, s: Int, len: Int) {
        fun w(n: Int) = u16(b, s + 2 * n)          // n-th 16-bit word
        fun dw(n: Int) = s32(b, s + 4 * n)         // n-th 32-bit word, signed
        val words = len / 2
        when (id) {
            2 -> if (words >= 10) out.afFrame = AfFrameInfo(dw(0), dw(1), dw(2), dw(3), dw(4))
            3 -> if (words >= 2) out.mediaWriting = (dw(0) and MEDIA_WRITING) != 0
            5 -> if (words >= 2) out.maxTakeNum = dw(0)
            8 -> if (words >= 6) out.shutSpeed = ShutSpeedInfo(
                shutterLabel(w(0), w(1)), shutterLabel(w(2), w(3)), currentShutterLabel(w(4), w(5)))
            9 -> if (words >= 6) out.focal = FocalInfo(fNumberLabel(dw(0)), fNumberLabel(dw(1)), fNumberLabel(dw(2)))
            10 -> if (words >= 6) out.expComp = ExpCompInfo(expCompLabel(dw(0)), expCompLabel(dw(1)), expCompLabel(dw(2)))
            11 -> if (words >= 2) out.wb = dw(0).toString()
            12 -> if (words >= 6) out.iso = IsoInfo(
                current = if (dw(0) == ISO_LOW) "LOW" else dw(0).toString(),
                auto = w(2) == 1,
                extendedWarning = dw(2) == 1,
            )
            15 -> if (words >= 3) out.liveUpdate = LiveUpdateInfo(max = w(0), count = w(1), intervalMs = w(2))
            16 -> if (words >= 2) out.expWarning = ExpWarning(exposure = w(0) == 1, meter = w(1) == 1)
            // 7 = MF too, seen in captured streams.
            17 -> if (words >= 1) out.focusMode = when (w(0)) { 0 -> "S-AF"; 1 -> "C-AF"; 2, 7 -> "MF"; else -> "" }
            18 -> if (words >= 5) out.zoom = ZoomInfo(
                motorized = (w(0) and 1) != 0, wide = w(1), current = w(2), tele = w(3), digital = w(4))
            20 -> if (words >= 1) out.nrImage = w(0) != 0
            ID_MAX_MOVIE_TIME -> if (words >= 2) out.maxMovieSeconds = dw(0).toLong() and 0xFFFFFFFFL
        }
    }

    companion object {
        const val MAX_ID = 31
        const val ID_MAX_MOVIE_TIME = 19
        const val ID_MAX_MOVIE_TIME_2 = 106
        private const val ISO_LOW = 0xFFFE
        private const val MEDIA_WRITING = 0x20

        /** The fields decoded (others, e.g. 1 framesize, which changes every frame, are skipped). */
        private val NAMES = arrayOfNulls<String>(MAX_ID + 1).also {
            it[2] = "afframeinfo"; it[3] = "mntmediainfo"; it[5] = "maxtakenum"; it[8] = "shutspeedvalue"; it[9] = "focalvalue"
            it[10] = "expcomp"; it[11] = "wbvalue"; it[12] = "isospeedvalue"; it[15] = "liveaddinfo"; it[16] = "expphotowarning"
            it[17] = "focusinfo"; it[18] = "zoominfo"; it[19] = "maxmovietime"; it[20] = "nrimage"
        }

        private fun u8(b: ByteArray, i: Int) = b[i].toInt() and 0xFF
        private fun u16(b: ByteArray, i: Int) = (u8(b, i) shl 8) or u8(b, i + 1)
        private fun s32(b: ByteArray, i: Int) = (u16(b, i) shl 16) or u16(b, i + 2)
    }
}

// ---- labels in the conventions of the desclist <enum> values ----------------------

/**
 * Every shutter speed the cameras name, slowest first: `N"` = N seconds, a plain
 * number N = 1/N s. A measured value is snapped to the nearest of these, as the
 * camera may send any equivalent fraction (32/10 or 16/5 for 3.2 s; 10/10 for 1 s).
 */
val SHUTTER_SPEEDS: List<String> = listOf(
    "60\"", "50\"", "40\"", "30\"", "25\"", "20\"", "15\"", "13\"", "10\"", "8\"", "6\"", "5\"", "4\"",
    "3.2\"", "2.5\"", "2\"", "1.6\"", "1.3\"", "1\"", "1.3", "1.6", "2", "2.5", "3", "4", "5", "6", "8",
    "10", "13", "15", "20", "25", "30", "40", "50", "60", "80", "100", "125", "160", "200", "250", "320",
    "400", "500", "640", "800", "1000", "1250", "1600", "2000", "2500", "3200", "4000", "5000", "6400",
    "8000", "10000", "12800", "16000", "20000", "25000", "32000",
)

/** Exposure time in seconds of a shutspeedvalue label; null for livebulb & co. */
fun shutterSeconds(label: String): Double? =
    if (label.endsWith("\"")) label.dropLast(1).toDoubleOrNull()
    else label.toDoubleOrNull()?.takeIf { it > 0 }?.let { 1.0 / it }

private val SHUTTER_LOG = SHUTTER_SPEEDS.map { ln(shutterSeconds(it)!!) }

/** [num]/[den] seconds as a shutspeedvalue label: 4/1 -> 4", 13/10 -> 1.3", 1/6 -> 6, 1/125 -> 125. */
fun shutterLabel(num: Int, den: Int): String {
    if (num <= 0 || den <= 0) return "-"
    val seconds = num.toDouble() / den
    val l = ln(seconds)
    val nearest = SHUTTER_LOG.indices.minBy { abs(SHUTTER_LOG[it] - l) }
    // Within about 1/10 EV of a known speed: use its name (1/3 s -> "3", 1/13 -> "13").
    if (abs(SHUTTER_LOG[nearest] - l) < 0.07) return SHUTTER_SPEEDS[nearest]
    return if (seconds >= 1.0) oneDecimal(seconds) + "\"" else oneDecimal(1.0 / seconds)
}

/**
 * The current speed of ID 8: in the live modes the camera sends a code in both
 * numerator and denominator (captured: 0xFFFE livebulb, 0xFFFD livetime,
 * 0xFFFB livecomp), which as a fraction would read 1". Other 0xFFxx codes: null.
 */
fun currentShutterLabel(num: Int, den: Int): String? {
    if (num == den && num >= SPECIAL_SPEED_MIN) return SPECIAL_SPEEDS[num]
    return shutterLabel(num, den)
}

private const val SPECIAL_SPEED_MIN = 0xFF00
private val SPECIAL_SPEEDS = mapOf(0xFFFE to "livebulb", 0xFFFD to "livetime", 0xFFFB to "livecomp")

/** 10x F-number as a focalvalue label: 35 -> "3.5", 56 -> "5.6", 140 -> "14", 220 -> "22"; 0 -> null. */
fun fNumberLabel(x10: Int): String? = when {
    x10 <= 0 -> null
    x10 >= 100 && x10 % 10 == 0 -> (x10 / 10).toString()
    else -> "${x10 / 10}.${x10 % 10}"
}

/** 10x EV as an expcomp label: 3 -> "+0.3", 0 -> "0.0", -17 -> "-1.7". */
fun expCompLabel(x10: Int): String {
    val a = abs(x10)
    val sign = when { x10 > 0 -> "+"; x10 < 0 -> "-"; else -> "" }
    return "$sign${a / 10}.${a % 10}"
}

/** 4.0 -> "4", 1.3 -> "1.3", 2.5 -> "2.5". */
private fun oneDecimal(v: Double): String {
    val t = (v * 10).roundToInt()
    return if (t % 10 == 0) (t / 10).toString() else "${t / 10}.${t % 10}"
}
