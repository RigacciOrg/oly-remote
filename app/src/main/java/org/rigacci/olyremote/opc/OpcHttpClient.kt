package org.rigacci.olyremote.opc

import java.io.IOException
import java.io.InputStream
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.NoRouteToHostException
import java.net.PortUnreachableException
import java.net.SocketTimeoutException
import java.net.URL
import java.net.URLConnection
import java.net.UnknownHostException

/** Base class of every failure of a camera command. */
open class OpcException(message: String, cause: Throwable? = null) : IOException(message, cause)

/** The camera could not be reached at all (no connection, connect timeout). */
class CameraUnreachableException(message: String, cause: Throwable? = null) : OpcException(message, cause)

/** The camera answered, but not with "200 OK". */
class OpcHttpException(val command: String, val code: Int) :
    OpcException("$command: HTTP $code")

/** The camera answered 200 OK, but the body is not what the command expects. */
class OpcProtocolException(message: String, cause: Throwable? = null) : OpcException(message, cause)

/** One HTTP reply from the camera. */
class OpcResponse(
    val command: String,
    val code: Int,
    /** As sent by the camera: "text/xml", "www/unknown", or null. Informational only. */
    val contentType: String?,
    val body: ByteArray,
) {
    val isOk: Boolean get() = code == HttpURLConnection.HTTP_OK
    val text: String get() = body.toString(Charsets.UTF_8)

    /** Throws [OpcHttpException] unless the camera answered "200 OK". */
    fun requireOk(): OpcResponse {
        if (!isOk) throw OpcHttpException(command, code)
        return this
    }
}

/**
 * Blocking HTTP client for the camera's command interface (plain
 * HttpURLConnection, as in oly-imageshare). Call it from a background thread:
 * in this app every call goes through LiveViewSession's single command queue.
 *
 * @param host camera address, normally 192.168.0.10 (from Settings)
 * @param opener opens the connection; the app passes Network.openConnection so
 *        that traffic goes over the camera's Wi-Fi even when mobile data is on
 */
class OpcHttpClient(
    private val host: String,
    private val opener: (URL) -> URLConnection = { it.openConnection() },
    private val connectTimeoutMs: Int = 3_000,
    private val readTimeoutMs: Int = 5_000,
) {
    /** GET http://host/[pathAndQuery], e.g. "get_caminfo.cgi". */
    /** [readTimeoutMs] overrides the default for slow commands (stopmovietake, long exposures). */
    fun get(pathAndQuery: String, readTimeoutMs: Int = this.readTimeoutMs): OpcResponse =
        request("GET", pathAndQuery, null, null, readTimeoutMs)

    /** POST http://host/[pathAndQuery] with a raw body sent exactly as given. */
    fun post(pathAndQuery: String, body: ByteArray, contentType: String): OpcResponse =
        request("POST", pathAndQuery, body, contentType, readTimeoutMs)

    /** Every exchange passes here, so the debug log (if enabled) sees all of them. */
    private fun request(method: String, pathAndQuery: String, body: ByteArray?, contentType: String?, timeoutMs: Int): OpcResponse {
        val t0 = System.nanoTime()
        fun elapsedMs() = (System.nanoTime() - t0) / 1_000_000
        OpcDebug.emit { it.request(method, pathAndQuery, body) }
        try {
            val r = exchange(method, pathAndQuery, body, contentType, timeoutMs)
            OpcDebug.emit { it.response(pathAndQuery, r.code, r.contentType, r.body, elapsedMs()) }
            return r
        } catch (e: OpcException) {
            OpcDebug.emit { it.failure(pathAndQuery, e.message ?: e.toString(), elapsedMs()) }
            throw e
        }
    }

    private fun exchange(method: String, pathAndQuery: String, body: ByteArray?, contentType: String?, timeoutMs: Int): OpcResponse {
        val url = URL("http://$host/$pathAndQuery")
        OpcLog.d("$method $url")
        val c = try {
            opener(url) as HttpURLConnection
        } catch (e: IOException) {
            throw CameraUnreachableException("$pathAndQuery: ${e.message}", e)
        }
        try {
            c.requestMethod = method
            c.connectTimeout = connectTimeoutMs
            c.readTimeout = timeoutMs
            c.useCaches = false
            c.instanceFollowRedirects = false
            // The camera's own app identifies itself like this; community tools that
            // drive Live View do the same.
            c.setRequestProperty("User-Agent", USER_AGENT)
            if (body != null) {
                c.doOutput = true
                c.setRequestProperty("Content-Type", contentType)
                c.setFixedLengthStreamingMode(body.size)
            }
            c.connect()
            if (body != null) c.outputStream.use { it.write(body) }

            val code = c.responseCode
            val stream: InputStream? = if (code in 200..299) c.inputStream else c.errorStream
            val bytes = stream?.use { it.readBytes() } ?: ByteArray(0)
            val type = c.contentType
            OpcLog.d("  -> $code type=${type ?: "(none)"} ${bytes.size} bytes")
            return OpcResponse(pathAndQuery, code, type, bytes)
        } catch (e: OpcException) {
            throw e
        } catch (e: IOException) {
            // Classify by exception type, not by where it surfaced: with keep-alive,
            // connect() may reuse a pooled socket and the refusal only shows up when
            // the reply is read.
            if (isUnreachable(e)) throw CameraUnreachableException("$pathAndQuery: ${e.message}", e)
            throw OpcException("$pathAndQuery: ${e.javaClass.simpleName} ${e.message ?: ""}".trim(), e)
        } finally {
            c.disconnect()
        }
    }

    companion object {
        const val USER_AGENT = "OI.Share v2"

        /**
         * True for failures meaning "no camera there": refused, no route, unknown
         * host, or a *connect* timeout (JDK: "connect timed out"; Android: "failed
         * to connect to ..."). A read timeout means the camera is there but slow.
         */
        fun isUnreachable(e: IOException): Boolean = when (e) {
            is ConnectException, is NoRouteToHostException, is UnknownHostException, is PortUnreachableException -> true
            is SocketTimeoutException -> e.message?.contains("connect", ignoreCase = true) == true
            else -> false
        }
    }
}
