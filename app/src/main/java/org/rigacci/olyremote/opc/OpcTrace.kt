package org.rigacci.olyremote.opc

/**
 * Receives every exchange with the camera, for the optional debug log. The
 * protocol layer only knows this interface; the recorder and its settings live
 * outside the opc package.
 */
interface OpcTrace {
    fun request(method: String, pathAndQuery: String, body: ByteArray?)
    fun response(pathAndQuery: String, code: Int, contentType: String?, body: ByteArray, elapsedMs: Long)
    /** No usable reply: unreachable camera, timeout, connection reset, ... */
    fun failure(pathAndQuery: String, message: String, elapsedMs: Long)
    /** Session events (stream started/stopped, errors), from OpcLog info and above. */
    fun event(level: OpcLog.Level, message: String)
}

object OpcDebug {
    /** The active recorder, or null when debug is off (then tracing costs one null check). */
    @Volatile
    var trace: OpcTrace? = null

    /** Calls the recorder, if any. A failing recorder never breaks the protocol. */
    internal inline fun emit(block: (OpcTrace) -> Unit) {
        val t = trace ?: return
        try {
            block(t)
        } catch (e: RuntimeException) {
            trace = null
            OpcLog.sink(OpcLog.Level.ERROR, "Debug recorder failed, disabled: $e")
        }
    }
}
