package org.rigacci.olyremote

import android.content.Context
import androidx.preference.PreferenceManager

/**
 * Single source of truth for settings keys and defaults (as in oly-imageshare).
 * Values live in the app's default SharedPreferences; every getter falls back to
 * the default, so the app works before the user ever opens Settings.
 */
object Prefs {
    const val SYNC_DATETIME = "sync_datetime"
    const val CAMERA_IP = "camera_ip"
    const val DEBUG_ENABLED = "debug_enabled"
    const val DEBUG_LOG_SIZE = "debug_log_size"   // stored as a string (ListPreference)
    const val DEBUG_VIEW = "debug_view"           // not a value: opens the log viewer
    const val BURST_UPPER_LIMIT = "burst_upper_limit" // stored as a string (ListPreference)
    const val SELF_TIMER_DELAY = "self_timer_delay"   // seconds, as a string (ListPreference)
    const val GRID_ENABLED = "grid_enabled"
    const val GRID_IN_PREVIEW = "grid_in_preview"

    const val DEF_SYNC_DATETIME = true
    const val DEF_CAMERA_IP = "192.168.0.10"
    const val DEF_DEBUG_ENABLED = false
    const val DEF_DEBUG_LOG_SIZE = 200
    /** The sizes offered; an older stored value (25..100) counts as the default. */
    val DEBUG_LOG_SIZES = listOf(200, 500, 1000)
    const val DEF_BURST_UPPER_LIMIT = 200
    const val DEF_SELF_TIMER_DELAY = 6
    val SELF_TIMER_DELAYS = listOf(2, 6, 12, 30, 60)
    const val DEF_GRID_ENABLED = true
    const val DEF_GRID_IN_PREVIEW = true

    private fun sp(c: Context) = PreferenceManager.getDefaultSharedPreferences(c)

    /** Set the camera clock to the phone's when entering/leaving Live View. */
    fun syncDateTime(c: Context): Boolean = sp(c).getBoolean(SYNC_DATETIME, DEF_SYNC_DATETIME)

    fun cameraIp(c: Context): String =
        sp(c).getString(CAMERA_IP, DEF_CAMERA_IP)?.trim()?.takeIf { it.isNotEmpty() } ?: DEF_CAMERA_IP

    /** Record camera commands and replies in the debug log. */
    fun debugEnabled(c: Context): Boolean = sp(c).getBoolean(DEBUG_ENABLED, DEF_DEBUG_ENABLED)

    /** Number of entries kept in the debug log. */
    fun debugLogSize(c: Context): Int =
        sp(c).getString(DEBUG_LOG_SIZE, null)?.toIntOrNull()?.takeIf { it in DEBUG_LOG_SIZES } ?: DEF_DEBUG_LOG_SIZE

    /** Most frames in one burst (starttake upperlimit). */
    fun burstUpperLimit(c: Context): Int =
        sp(c).getString(BURST_UPPER_LIMIT, null)?.toIntOrNull() ?: DEF_BURST_UPPER_LIMIT

    /** The app's self-timer: seconds of countdown before starttake. */
    fun selfTimerDelay(c: Context): Int =
        sp(c).getString(SELF_TIMER_DELAY, null)?.toIntOrNull()?.takeIf { it in SELF_TIMER_DELAYS } ?: DEF_SELF_TIMER_DELAY

    /** Rule-of-thirds lines over the Live View image. */
    fun gridEnabled(c: Context): Boolean = sp(c).getBoolean(GRID_ENABLED, DEF_GRID_ENABLED)

    /** Rule-of-thirds lines over the preview of the last shot (independent of [gridEnabled]). */
    fun gridInPreview(c: Context): Boolean = sp(c).getBoolean(GRID_IN_PREVIEW, DEF_GRID_IN_PREVIEW)

    /** Accepts an IPv4 address (optionally with :port) or a host name. */
    fun isValidHost(s: String): Boolean {
        val t = s.trim()
        val ipv4 = Regex("""(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})(:\d{1,5})?""").matchEntire(t)
        if (ipv4 != null) return (1..4).all { ipv4.groupValues[it].toInt() <= 255 }
        return Regex("""[A-Za-z0-9]([A-Za-z0-9.-]{0,252})(:\d{1,5})?""").matches(t) && !t.contains("..")
    }
}
