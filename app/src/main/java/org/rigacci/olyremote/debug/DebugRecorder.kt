package org.rigacci.olyremote.debug

import org.rigacci.olyremote.opc.OpcLog
import org.rigacci.olyremote.opc.OpcTrace
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/**
 * The debug log: a ring buffer of the last [capacity] exchanges with the camera
 * (plain Kotlin, no Android classes, so it is tested on a desktop JVM).
 *
 * Each entry is one line: time (HH:MM:SS.cc), a mark, and the text.
 *   →  request: method, path+query and the POST body, at most [REQUEST_MAX] chars
 *   ←  reply: HTTP code, Content-Type, time taken and the body if it is text,
 *      at most [REPLY_MAX] chars. "Text" is decided from the bytes, not from the
 *      Content-Type (this camera sends XML labelled www/unknown).
 *   ✗  no usable reply (unreachable, timeout, ...)
 *   ·  session event;  !  warning or error
 * Control characters are escaped (\r \n \t \xNN) so every entry stays on one line;
 * a trimmed entry ends with "…(+N)", N being the characters cut.
 *
 * The full replies of caminfo, commandlist and desclist (the last of each) are
 * also kept untrimmed: they are what is needed to support a new camera model.
 *
 * Thread-safe: written from the command and receiver threads, read by the UI.
 */
class DebugRecorder(
    capacity: Int,
    private val clock: () -> Long = System::currentTimeMillis,
) : OpcTrace {

    enum class Kind(val mark: String) { REQUEST("→"), RESPONSE("←"), FAILURE("✗"), INFO("·"), WARNING("!") }

    class Entry(val timeMs: Long, val kind: Kind, val text: String)

    private val lock = Any()
    private val entries = ArrayDeque<Entry>()
    private val fullReplies = LinkedHashMap<String, String>()

    @Volatile
    var capacity: Int = capacity.coerceAtLeast(1)
        private set

    /** Changes the size; when shrinking, the newest entries are kept. */
    fun setCapacity(n: Int) = synchronized(lock) {
        capacity = n.coerceAtLeast(1)
        while (entries.size > capacity) entries.removeFirst()
    }

    fun isEmpty(): Boolean = synchronized(lock) { entries.isEmpty() && fullReplies.isEmpty() }

    fun clear() = synchronized(lock) { entries.clear(); fullReplies.clear() }

    fun snapshot(): List<Entry> = synchronized(lock) { entries.toList() }

    fun fullRepliesSnapshot(): Map<String, String> = synchronized(lock) { LinkedHashMap(fullReplies) }

    // ---- OpcTrace --------------------------------------------------------------

    override fun request(method: String, pathAndQuery: String, body: ByteArray?) {
        val text = if (body == null) pathAndQuery else "$pathAndQuery | ${bodyText(body)}"
        add(Kind.REQUEST, trimTo("$method ${escape(text)}", REQUEST_MAX))
    }

    override fun response(pathAndQuery: String, code: Int, contentType: String?, body: ByteArray, elapsedMs: Long) {
        val text = if (body.isEmpty()) "(empty)" else trimTo(escape(bodyText(body)), REPLY_MAX)
        add(Kind.RESPONSE, "$code ${contentType ?: "(no Content-Type)"} ${elapsedMs}ms $text")
        if (FULL_REPLIES.any { pathAndQuery.startsWith(it) }) {
            decodeText(body)?.let { synchronized(lock) { fullReplies[pathAndQuery] = it } }
        }
    }

    override fun failure(pathAndQuery: String, message: String, elapsedMs: Long) =
        add(Kind.FAILURE, trimTo(escape("$message (${elapsedMs}ms)"), REPLY_MAX))

    override fun event(level: OpcLog.Level, message: String) =
        add(if (level >= OpcLog.Level.WARN) Kind.WARNING else Kind.INFO, trimTo(escape(message), REPLY_MAX))

    private fun add(kind: Kind, text: String) = synchronized(lock) {
        entries.addLast(Entry(clock(), kind, text))
        while (entries.size > capacity) entries.removeFirst()
    }

    // ---- output ----------------------------------------------------------------

    /**
     * The log as display blocks: [header], one block per entry (oldest first), then
     * one block per full reply.
     */
    fun blocks(header: String, zone: TimeZone = TimeZone.getDefault()): List<String> {
        val fmt = timeFormat(zone)
        return listOf(header) +
            snapshot().map { format(it, fmt) } +
            fullRepliesSnapshot().map { (cmd, text) -> "=== Full reply: $cmd ===\n" + normalizeNewlines(text) }
    }

    /**
     * The log as one text, for sharing or saving. If longer than [maxChars], the
     * oldest entries are left out (and counted); the header and the full replies
     * are always kept. [maskSerials] hides the camera serial numbers.
     */
    fun export(
        header: String,
        maskSerials: Boolean,
        maxChars: Int = Int.MAX_VALUE,
        zone: TimeZone = TimeZone.getDefault(),
    ): String {
        val fmt = timeFormat(zone)
        val lines = snapshot().map { format(it, fmt) }
        val replies = fullRepliesSnapshot().map { (cmd, text) ->
            "=== Full reply: $cmd ===\n" + normalizeNewlines(text).trimEnd()
        }
        val fixed = header.length + replies.sumOf { it.length + 2 } + 64
        var used = fixed
        var keep = 0                                   // newest entries that fit
        for (line in lines.asReversed()) {
            if (used + line.length + 1 > maxChars) break
            used += line.length + 1
            keep++
        }
        val omitted = lines.size - keep
        val sb = StringBuilder(used)
        sb.append(header).append("\n\n")
        if (omitted > 0) sb.append("(… $omitted older entries omitted)\n")
        lines.takeLast(keep).forEach { sb.append(it).append('\n') }
        replies.forEach { sb.append('\n').append(it).append('\n') }
        val text = sb.toString()
        return if (maskSerials) maskSerials(text) else text
    }

    companion object {
        const val REQUEST_MAX = 256
        const val REPLY_MAX = 2048

        /** Replies kept in full (path prefixes). */
        val FULL_REPLIES = listOf("get_caminfo.cgi", "get_commandlist.cgi", "get_camprop.cgi?com=desc&propname=desclist")

        fun timeFormat(zone: TimeZone): SimpleDateFormat =
            SimpleDateFormat("HH:mm:ss", Locale.US).apply { timeZone = zone }

        /** "HH:MM:SS.cc → text". SimpleDateFormat has no hundredths, so they are added by hand. */
        fun format(e: Entry, fmt: SimpleDateFormat): String {
            val cs = (e.timeMs % 1000) / 10
            return "${fmt.format(e.timeMs)}.${if (cs < 10) "0" else ""}$cs ${e.kind.mark} ${e.text}"
        }

        /** Escapes control characters so an entry stays on one line. */
        fun escape(s: String): String {
            val sb = StringBuilder(s.length + 16)
            for (c in s) {
                when {
                    c == '\r' -> sb.append("\\r")
                    c == '\n' -> sb.append("\\n")
                    c == '\t' -> sb.append("\\t")
                    c < ' ' || c == '\u007F' -> sb.append("\\x").append("%02X".format(c.code))
                    else -> sb.append(c)
                }
            }
            return sb.toString()
        }

        fun trimTo(s: String, max: Int): String =
            if (s.length <= max) s else s.substring(0, max) + "…(+${s.length - max})"

        /** The body as text if it is valid UTF-8 without control characters (\r \n \t allowed). */
        fun decodeText(body: ByteArray): String? {
            val text = try {
                Charsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(body)).toString()
            } catch (e: CharacterCodingException) {
                return null
            }
            return if (text.any { (it < ' ' && it != '\r' && it != '\n' && it != '\t') || it == '\u007F' }) null else text
        }

        private fun bodyText(body: ByteArray): String = decodeText(body) ?: "(${body.size} bytes binary)"

        private fun normalizeNewlines(s: String) = s.replace("\r\n", "\n").replace('\r', '\n')

        private val SERIAL = Regex("<(Serial\\d+)>[^<]*</\\1>")

        /** Replaces the content of <SerialN> elements with ***. */
        fun maskSerials(s: String): String = SERIAL.replace(s) { "<${it.groupValues[1]}>***</${it.groupValues[1]}>" }
    }
}
