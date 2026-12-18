package org.rigacci.olyremote.opc

/**
 * Logging for the protocol layer. The opc package is plain Kotlin (no Android
 * classes), so it can be tested on a desktop JVM; the app plugs in android.util.Log
 * at startup (see OlympusCameraController), tests keep the default println.
 */
object OpcLog {
    enum class Level { DEBUG, INFO, WARN, ERROR }

    @Volatile
    var sink: (Level, String) -> Unit = { level, msg -> println("[$level] $msg") }

    fun d(msg: String) = sink(Level.DEBUG, msg)
    fun i(msg: String) = log(Level.INFO, msg)
    fun w(msg: String) = log(Level.WARN, msg)
    fun e(msg: String) = log(Level.ERROR, msg)

    /** Info and above also go to the debug log as session events. */
    private fun log(level: Level, msg: String) {
        sink(level, msg)
        OpcDebug.emit { it.event(level, msg) }
    }
}
