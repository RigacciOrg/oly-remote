package org.rigacci.olyremote.opc

import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Receives the Live View RTP stream on its own thread, independent of the HTTP
 * command queue. Complete JPEG frames go to [onFrame] (called on the receiver
 * thread; the frame buffer is only valid during the call). If the stream stalls
 * or the socket fails while running, [onFailure] is called once and the thread
 * ends. [stop] ends it quietly.
 *
 * @param socket already bound (its local port is the one sent in startliveview)
 * @param firstPacketTimeoutMs how long to wait for the stream to begin
 * @param silenceTimeoutMs max gap between packets once the stream is running
 */
class RtpReceiver(
    private val socket: DatagramSocket,
    private val onFrame: (JpegFrame) -> Unit,
    private val onFailure: (OpcException) -> Unit,
    private val firstPacketTimeoutMs: Int = 8_000,
    private val silenceTimeoutMs: Int = 3_000,
) {
    private val running = AtomicBoolean(false)

    /**
     * While true, a silent stream is not an error: the camera pauses it while it
     * exposes, writes a burst or saves a movie. Set by the session around shooting.
     */
    @Volatile
    var watchdogPaused = false
    private var thread: Thread? = null
    val assembler = JpegFrameAssembler()

    val localPort: Int get() = socket.localPort

    fun start() {
        if (!running.compareAndSet(false, true)) return
        thread = Thread(::loop, "oly-rtp-receiver").apply { isDaemon = true; start() }
    }

    /**
     * Stops receiving and closes the socket. Safe to call more than once, from any
     * thread. With [waitMs] > 0 it also waits (at most that long) for the thread to
     * end, so its final statistics are logged before the caller goes on; never
     * wait from the main thread.
     */
    fun stop(waitMs: Long = 0) {
        running.set(false)
        socket.close()                      // unblocks receive()
        val t = thread
        if (waitMs > 0 && t != null && t !== Thread.currentThread()) t.join(waitMs)
    }

    private fun loop() {
        val buf = ByteArray(65_536)
        val packet = DatagramPacket(buf, buf.size)
        var started = false
        try {
            socket.soTimeout = firstPacketTimeoutMs
            while (running.get()) {
                packet.setLength(buf.size)
                try {
                    socket.receive(packet)
                } catch (e: SocketTimeoutException) {
                    if (watchdogPaused && running.get()) continue   // expected silence while shooting
                    throw e
                }
                if (!started) {
                    started = true
                    socket.soTimeout = silenceTimeoutMs
                    OpcLog.i("RTP stream started (port ${socket.localPort})")
                }
                val frame = assembler.accept(buf, packet.length) ?: continue
                try {
                    onFrame(frame)
                } catch (e: RuntimeException) {
                    OpcLog.w("Live View frame ${frame.frameNumber} not shown: $e")
                }
            }
        } catch (e: SocketTimeoutException) {
            if (running.get()) {
                val s = "%.1f".format(java.util.Locale.US, (if (started) silenceTimeoutMs else firstPacketTimeoutMs) / 1000.0)
                fail(OpcException(if (started) "Live View stream stopped (no data for $s s)" else "No Live View stream received in $s s"))
            }
        } catch (e: IOException) {
            if (running.get()) fail(OpcException("Live View stream error: ${e.message}", e))
        } finally {
            OpcLog.i("RTP receiver ended: ${assembler.framesCompleted} frames, ${assembler.framesDropped} dropped, ${assembler.packetsInvalid} invalid packets")
            socket.close()
        }
    }

    private fun fail(e: OpcException) {
        if (running.compareAndSet(true, false)) onFailure(e)
    }
}
