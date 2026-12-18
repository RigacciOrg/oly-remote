package org.rigacci.olyremote.debug

import android.content.Context
import android.os.Build
import android.util.Log
import org.rigacci.olyremote.Prefs
import org.rigacci.olyremote.opc.OpcDebug
import org.rigacci.olyremote.opc.OpcLog
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Owner of the debug log on Android: applies the settings, adds the header, and
 * keeps a copy in a file so the log survives the app being closed or crashing.
 *
 * The file is written when a Live View session ends and from the crash handler;
 * when the in-memory log is empty (app restarted), the viewer shows the file.
 */
object DebugLog {
    private const val TAG = "OlyRemote"
    private const val FILE_NAME = "debug-log.txt"

    /** Upper bound for shared text, well below Android's ~1 MB limit for intent data. */
    const val SHARE_MAX_CHARS = 300_000

    @Volatile
    var recorder: DebugRecorder? = null
        private set

    // Filled in by the Live View session, shown in the header.
    @Volatile var cameraModel: String? = null
    @Volatile var commandListVersion: String? = null

    private var crashHandlerInstalled = false

    /**
     * Starts or stops recording and sets the size, from Settings unless given.
     * Turning debug off stops recording but keeps what was recorded (still viewable).
     */
    @Synchronized
    fun configure(
        context: Context,
        enabled: Boolean = Prefs.debugEnabled(context),
        size: Int = Prefs.debugLogSize(context),
    ) {
        if (enabled) {
            val r = recorder ?: DebugRecorder(size).also { recorder = it }
            r.setCapacity(size)
            OpcDebug.trace = r
            installCrashHandler(context.applicationContext)
        } else {
            OpcDebug.trace = null
        }
    }

    fun isEnabled(): Boolean = OpcDebug.trace != null

    /** App, device, camera and settings: what is needed to read a log someone sent. */
    fun header(context: Context): String {
        val pm = context.packageManager
        val info = pm.getPackageInfo(context.packageName, 0)
        val code = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) info.longVersionCode
        else @Suppress("DEPRECATION") info.versionCode.toLong()
        val now = SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.US).format(Date())
        return buildString {
            append("Oly Remote ${info.versionName} (build $code) debug log, $now\n")
            append("Device: ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})\n")
            append("Camera: ${cameraModel ?: "unknown"}, commandlist ${commandListVersion ?: "unknown"}\n")
            append("Settings: camera_ip=${Prefs.cameraIp(context)} sync_datetime=${Prefs.syncDateTime(context)} ")
            append("log_size=${Prefs.debugLogSize(context)}\n")
            append("Marks: → request  ← reply  ✗ no reply  · event  ! warning/error")
        }
    }

    /** Writes the current log to the file (unmasked: it stays on the phone). */
    fun save(context: Context) {
        val r = recorder ?: return
        if (r.isEmpty()) return
        try {
            file(context).writeText(r.export(header(context), maskSerials = false))
        } catch (e: IOException) {
            Log.w(TAG, "Debug log not saved: $e")
        }
    }

    fun savedFile(context: Context): File? = file(context).takeIf { it.isFile }

    /** Empties the log in memory and deletes the saved copy. */
    fun clear(context: Context) {
        recorder?.clear()
        file(context).delete()
    }

    private fun file(context: Context) = File(context.applicationContext.filesDir, FILE_NAME)

    /** On a crash, record it and save the log before the app dies. */
    private fun installCrashHandler(app: Context) {
        if (crashHandlerInstalled) return
        crashHandlerInstalled = true
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            try {
                recorder?.event(OpcLog.Level.ERROR, "CRASH in thread ${thread.name}: $error")
                save(app)
            } catch (_: Throwable) {
                // never hide the original crash
            }
            previous?.uncaughtException(thread, error)
        }
    }
}
