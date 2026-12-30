package org.rigacci.olyremote.opc

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** The request lines (path + query) of the commands used by Live View. */
object OpcRequests {
    const val CAMINFO = "get_caminfo.cgi"
    const val CONNECTMODE = "get_connectmode.cgi"
    const val COMMANDLIST = "get_commandlist.cgi"
    const val MODE_PLAY = "switch_cammode.cgi?mode=play"
    const val DESCLIST = "get_camprop.cgi?com=desc&propname=desclist"
    const val STOP_LIVEVIEW = "exec_takemisc.cgi?com=stopliveview"

    fun modeRec(lvqty: String) = "switch_cammode.cgi?mode=rec&lvqty=$lvqty"

    // Shooting (as sent by OI.Share, see the captures).
    /**
     * starttake, optionally at a touch [point] ("0399x0366": AF there, then shoot).
     * The command list nests upperlimit under point: starttake&point=…&upperlimit=N.
     */
    fun startTake(upperLimit: Int? = null, point: String? = null, exposureMin: String? = null) = buildString {
        append("exec_takemotion.cgi?com=starttake")
        if (point != null) append("&point=").append(point)
        if (upperLimit != null) append("&upperlimit=").append(upperLimit)
        // Live Bulb: the camera's bulb time limit in minutes (desclist bulbtimelimit), as OI.Share.
        if (exposureMin != null) append("&exposuremin=").append(exposureMin)
    }
    /** Touch AF at [point]; the reply says where the AF frame went (<affocus>, <afframepoint>). */
    fun assignAfFrame(point: String) = "exec_takemotion.cgi?com=assignafframe&point=$point"
    const val RELEASE_AF_FRAME = "exec_takemotion.cgi?com=releaseafframe"
    const val STOP_TAKE = "exec_takemotion.cgi?com=stoptake"
    const val START_MOVIE = "exec_takemotion.cgi?com=startmovietake&limitter=-1&liveview=on"
    const val STOP_MOVIE = "exec_takemotion.cgi?com=stopmovietake"
    /** Power zoom: moves until [ZOOM_OFF] (captured from OI.Share; empty 200 replies). */
    const val ZOOM_TELE = "exec_takemisc.cgi?com=ctrlzoom&move=telemove"
    const val ZOOM_WIDE = "exec_takemisc.cgi?com=ctrlzoom&move=widemove"
    const val ZOOM_OFF = "exec_takemisc.cgi?com=ctrlzoom&move=off"
    const val GET_REC_VIEW = "exec_takemisc.cgi?com=getrecview"

    /** Exposure time of a shutspeedvalue: `60"` = 60 s, `1.3"` = 1.3 s, `125` = 1/125 s; null if not a time. */
    fun exposureSeconds(shutSpeed: String?): Double? {
        val v = shutSpeed?.trim() ?: return null
        if (v.endsWith("\"")) return v.dropLast(1).toDoubleOrNull()?.takeIf { it > 0 }
        return v.toDoubleOrNull()?.takeIf { it > 0 }?.let { 1.0 / it }
    }

    /**
     * Read timeout for starttake, which replies only after AF, exposure and noise
     * reduction (captured: 8.75 s for 4"): twice the exposure (noise reduction can
     * double it) plus 10 s, at least 10 s, plus [shutterDelayMs], the anti-shock
     * delay before the exposure. Unknown exposure: as for 60 s.
     */
    fun startTakeTimeoutMs(shutSpeed: String?, shutterDelayMs: Int = 0): Int =
        startTakeTimeoutMsFor(exposureSeconds(shutSpeed), shutterDelayMs)

    /** As [startTakeTimeoutMs], from an exposure in seconds (null: as for 60 s). */
    fun startTakeTimeoutMsFor(exposureS: Double?, shutterDelayMs: Int = 0): Int {
        val s = exposureS ?: 60.0
        return maxOf(10_000, (2 * s * 1000 + 10_000).toInt()) + shutterDelayMs.coerceAtLeast(0)
    }

    /**
     * The exposure a starttake will take, s: the longer of the desclist setting and
     * the stream's current speed ([reading], ID 8). In P, A, iAuto … the camera picks
     * the speed itself (the desclist keeps the S/M setting: 250 while A exposed 8"),
     * and it may meter again when focusing: +[AUTO_SPEED_MARGIN]. Live modes and
     * unknown: null.
     */
    fun takeExposureSeconds(setting: String?, reading: String?, takeMode: String?): Double? {
        val e = listOfNotNull(exposureSeconds(setting), exposureSeconds(reading)).maxOrNull() ?: return null
        return if (takeMode in SET_SPEED_MODES) e else e * AUTO_SPEED_MARGIN
    }

    /** Take modes in which the shutter speed is the one set. */
    val SET_SPEED_MODES = setOf("S", "M")
    const val AUTO_SPEED_MARGIN = 1.25

    /**
     * Anti-shock delay of a drive mode, ms: lowvibtime for the lowvib-* modes,
     * SilentTime for the silent-* ones (desclist values 0 125 … 30000, -1 = off).
     * [delayOf] reads a desclist value by property name.
     */
    fun shutterDelayMs(driveMode: String?, delayOf: (String) -> String?): Int {
        val prop = when {
            driveMode == null -> return 0
            driveMode.startsWith("lowvib") -> "lowvibtime"
            driveMode.startsWith("silent") -> "SilentTime"
            else -> return 0
        }
        return delayOf(prop)?.trim()?.toIntOrNull()?.coerceAtLeast(0) ?: 0
    }

    fun startLiveView(port: Int) = "exec_takemisc.cgi?com=startliveview&port=$port"

    fun setProp(propname: String) = "set_camprop.cgi?com=set&propname=$propname"

    /**
     * Body of set_camprop: exactly the bytes OI.Share sends, CR LF line ends.
     * Quotes are not escaped: a speed of 5 s goes out as `<value>5"</value>`.
     */
    fun setPropBody(value: String): ByteArray =
        "<?xml version=\"1.0\"?>\r\n<set>\r\n<value>${xmlEscape(value)}</value>\r\n</set>\r\n"
            .toByteArray(Charsets.UTF_8)

    /** As sent by OI.Share (the values are plain ASCII anyway). */
    const val SET_PROP_CONTENT_TYPE = "text/plain;charset=utf-8"

    /**
     * set_utctimediff.cgi?utctime=YYYYmmddTHHMMSS&diff=[+-]HHMM, like
     * `date -u +%Y%m%dT%H%M%S` and `date +%z`. The '+' of the offset is sent
     * literally, as in the reference requests.
     */
    fun utcTimeDiff(now: Date = Date(), zone: TimeZone = TimeZone.getDefault()): String {
        val utc = SimpleDateFormat("yyyyMMdd'T'HHmmss", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
        val diff = SimpleDateFormat("Z", Locale.US).apply { timeZone = zone }   // e.g. +0100
        return "set_utctimediff.cgi?utctime=${utc.format(now)}&diff=${diff.format(now)}"
    }

    private fun xmlEscape(s: String) =
        s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
}
