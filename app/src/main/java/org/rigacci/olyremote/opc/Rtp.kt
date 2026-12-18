package org.rigacci.olyremote.opc

/*
 * RTP Live View stream (OPC spec ch. 4): each JPEG frame is split into several RTP
 * packets ("sub-frames"). The first one has X=1 and carries the extension header
 * with the camera status; the last one has M=1. All packets of a frame share the
 * same timestamp (= JPEG frame number); sequence numbers increase by one per packet.
 * Byte order is big endian.
 */

/** The parsed fixed part of one RTP packet; offsets index into the packet buffer. */
class RtpHeader(
    val marker: Boolean,
    val extension: Boolean,
    val sequence: Int,          // 0..65535
    val timestamp: Long,        // JPEG frame number, 0..2^32-1
    val ssrc: Long,
    /** Start/length of the extension header body (after its 4-byte header), 0 if none. */
    val extOffset: Int,
    val extLength: Int,
    val payloadOffset: Int,
    val payloadLength: Int,
) {
    companion object {
        private fun u8(b: ByteArray, i: Int) = b[i].toInt() and 0xFF
        private fun u16(b: ByteArray, i: Int) = (u8(b, i) shl 8) or u8(b, i + 1)
        private fun u32(b: ByteArray, i: Int) = (u16(b, i).toLong() shl 16) or u16(b, i + 2).toLong()

        /** Parses the first [length] bytes of [b]; returns null if it is not a valid RTP packet. */
        fun parse(b: ByteArray, length: Int): RtpHeader? {
            if (length < 12) return null
            val b0 = u8(b, 0)
            if (b0 ushr 6 != 2) return null                    // version must be 2
            val padding = (b0 and 0x20) != 0
            val extension = (b0 and 0x10) != 0
            val csrcCount = b0 and 0x0F
            var offset = 12 + 4 * csrcCount
            var extOffset = 0
            var extLength = 0
            if (extension) {
                if (offset + 4 > length) return null
                // 16-bit version ("defined by profile"), then 16-bit length in 32-bit words.
                extLength = u16(b, offset + 2) * 4
                extOffset = offset + 4
                offset = extOffset + extLength
            }
            var end = length
            if (padding) end -= u8(b, length - 1)
            if (offset > end) return null
            return RtpHeader(
                marker = (u8(b, 1) and 0x80) != 0,
                extension = extension,
                sequence = u16(b, 2),
                timestamp = u32(b, 4),
                ssrc = u32(b, 8),
                extOffset = extOffset,
                extLength = extLength,
                payloadOffset = offset,
                payloadLength = end - offset,
            )
        }
    }
}

/**
 * A complete JPEG frame. [jpeg] is the assembler's internal buffer and is only
 * valid until the next call to [JpegFrameAssembler.accept]: use it (e.g. decode
 * it) before handing the assembler another packet.
 */
class JpegFrame(
    val jpeg: ByteArray,
    val jpegLength: Int,
    /** Raw extension header body (individual information fields) of the frame. */
    val extension: ByteArray,
    val frameNumber: Long,
)

/**
 * Rebuilds JPEG frames from RTP packets. A frame is the run of packets with the
 * same timestamp, from the one with X=1 to the one with M=1. The whole frame is
 * dropped (never repaired) if a sequence number is missing, if the timestamp
 * changes before the marker, or if the data is not FFD8 ... FFD9. Not thread-safe:
 * feed it from one thread.
 */
class JpegFrameAssembler(private val maxFrameBytes: Int = 4 * 1024 * 1024) {

    private var buffer = ByteArray(256 * 1024)
    private var size = 0
    private var inFrame = false
    private var timestamp = 0L
    private var expectedSeq = 0
    private var extension = ByteArray(0)

    var framesCompleted = 0L; private set
    var framesDropped = 0L; private set
    var packetsInvalid = 0L; private set

    /** Feeds one UDP datagram; returns a frame when this packet completes one. */
    fun accept(packet: ByteArray, length: Int): JpegFrame? {
        val h = RtpHeader.parse(packet, length)
        if (h == null) { packetsInvalid++; return null }

        if (h.extension) {
            // First sub-frame of a new JPEG: anything still open is incomplete.
            if (inFrame) framesDropped++
            inFrame = true
            timestamp = h.timestamp
            size = 0
            extension = packet.copyOfRange(h.extOffset, h.extOffset + h.extLength)
        } else {
            if (!inFrame) return null                         // waiting for a frame start
            if (h.timestamp != timestamp || h.sequence != expectedSeq) {
                drop()                                        // lost or reordered packet
                return null
            }
        }
        expectedSeq = (h.sequence + 1) and 0xFFFF

        if (!append(packet, h.payloadOffset, h.payloadLength)) { drop(); return null }
        if (!h.marker) return null

        inFrame = false
        if (!looksLikeJpeg()) { framesDropped++; return null }
        framesCompleted++
        return JpegFrame(buffer, size, extension, timestamp)
    }

    private fun append(src: ByteArray, offset: Int, length: Int): Boolean {
        val needed = size + length
        if (needed > maxFrameBytes) return false
        if (needed > buffer.size) buffer = buffer.copyOf(maxOf(needed, buffer.size * 2).coerceAtMost(maxFrameBytes))
        System.arraycopy(src, offset, buffer, size, length)
        size = needed
        return true
    }

    private fun looksLikeJpeg(): Boolean =
        size >= 4 &&
            buffer[0] == 0xFF.toByte() && buffer[1] == 0xD8.toByte() &&
            buffer[size - 2] == 0xFF.toByte() && buffer[size - 1] == 0xD9.toByte()

    private fun drop() {
        if (inFrame) framesDropped++
        inFrame = false
        size = 0
    }
}
