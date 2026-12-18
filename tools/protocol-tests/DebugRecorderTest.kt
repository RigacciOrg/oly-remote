// Protocol tests that run on a desktop JVM, no phone or camera needed.
// See run.sh. Checks the debug log recorder, alone and attached to a session
// against the simulated camera of SessionTest.kt (compiled together with it).
import org.rigacci.olyremote.debug.DebugRecorder
import org.rigacci.olyremote.opc.*
import java.io.File
import java.util.TimeZone
import java.util.concurrent.TimeUnit

fun main(args: Array<String>) {
    RESP = File(args.getOrElse(0) { "responses" })
    OpcLog.sink = { _, _ -> }
    val utc = TimeZone.getTimeZone("UTC")

    println("Recorder alone")
    run {
        var now = 1_764_945_600_000L + 37_456       // 15:20:37.456 UTC
        val r = DebugRecorder(3, clock = { now })
        r.request("GET", "switch_cammode.cgi?mode=play", null)
        val line = r.blocks("H", utc)[1]
        check("time HH:MM:SS.cc + request", line == "14:40:37.45 → GET switch_cammode.cgi?mode=play", line)
        now += 5
        r.response("switch_cammode.cgi?mode=play", 200, "www/unknown", ByteArray(0), 41)
        check("empty reply", r.blocks("H", utc)[2].endsWith("← 200 www/unknown 41ms (empty)"), r.blocks("H", utc)[2])

        r.request("POST", "set_camprop.cgi?com=set&propname=takemode", OpcRequests.setPropBody("P"))
        check("POST body escaped on one line",
            r.snapshot().last().text == "POST set_camprop.cgi?com=set&propname=takemode | <?xml version=\"1.0\"?>\\r\\n<set>\\r\\n<value>P</value>\\r\\n</set>\\r\\n",
            r.snapshot().last().text)
        r.event(OpcLog.Level.WARN, "tab\there \u0001")
        check("ring keeps the newest 3", r.snapshot().size == 3 && r.snapshot().first().kind == DebugRecorder.Kind.RESPONSE)
        check("control chars escaped, warning mark", r.snapshot().last().let { it.text == "tab\\there \\x01" && it.kind.mark == "!" })

        r.response("x.cgi", 200, null, ByteArray(5000) { 'a'.code.toByte() }, 3)
        check("reply trimmed to 2048 + marker", r.snapshot().last().text.endsWith("a…(+2952)"), r.snapshot().last().text.takeLast(12))
        r.request("GET", "q".repeat(400), null)
        check("request trimmed to 256", r.snapshot().last().text.length == 256 + "…(+148)".length)
        r.response("img.cgi", 200, "image/jpeg", byteArrayOf(-1, -40, -1, -32, 0, 16), 9)
        check("binary body summarised", r.snapshot().last().text == "200 image/jpeg 9ms (6 bytes binary)", r.snapshot().last().text)
        r.response("y.cgi", 200, "text/xml", "<a>è</a>".toByteArray(), 1)
        check("UTF-8 text kept", r.snapshot().last().text.endsWith("<a>è</a>"))
        r.failure("exec_takemisc.cgi?com=startliveview&port=1", "exec_takemisc.cgi?com=startliveview&port=1: SocketTimeoutException Read timed out", 5003)
        check("failure entry", r.snapshot().last().let { it.kind.mark == "✗" && it.text.endsWith("Read timed out (5003ms)") })

        r.setCapacity(1)
        check("shrinking keeps the newest", r.snapshot().single().kind == DebugRecorder.Kind.FAILURE)
        r.setCapacity(50)
        repeat(60) { r.request("GET", "n$it", null) }
        check("grows to new capacity", r.snapshot().size == 50 && r.snapshot().last().text == "GET n59")
        r.clear()
        check("clear", r.isEmpty())
    }

    println("Full replies, masking, size cap")
    run {
        val r = DebugRecorder(50)
        fun body(n: String) = File(RESP, n).readBytes().let { raw ->
            val i = String(raw, Charsets.ISO_8859_1).indexOf("\r\n\r\n"); raw.copyOfRange(i + 4, raw.size) }
        r.response("get_caminfo.cgi", 200, "text/xml", body("get_caminfo.dump"), 30)
        r.response("get_commandlist.cgi", 200, "text/xml", body("get_commandlist.dump"), 80)
        r.response(OpcRequests.DESCLIST, 200, "text/xml", "<desclist>first</desclist>".toByteArray(), 50)
        r.response(OpcRequests.DESCLIST, 200, "text/xml", body("get_camprop.desc.desclist.dump"), 60)
        r.response(OpcRequests.MODE_PLAY, 200, "www/unknown", ByteArray(0), 10)
        val full = r.fullRepliesSnapshot()
        check("three full replies kept", full.keys == setOf("get_caminfo.cgi", "get_commandlist.cgi", OpcRequests.DESCLIST), full.keys)
        check("desclist: the last one is kept, untrimmed", full.getValue(OpcRequests.DESCLIST).length == body("get_camprop.desc.desclist.dump").size, full.getValue(OpcRequests.DESCLIST).length)
        val plain = r.export("HEADER", maskSerials = false)
        val masked = r.export("HEADER", maskSerials = true)
        check("unmasked export has the serials", "BJGA99719" in plain)
        check("masked export hides them everywhere", "BJGA99719" !in masked && "AC4627337" !in masked && "<Serial1>***</Serial1>" in masked)
        check("full replies printed with real newlines", masked.contains("=== Full reply: get_commandlist.cgi ===\n<?xml"))
        repeat(50) { r.request("GET", "filler-$it-" + "z".repeat(200), null) }
        val capped = r.export("HEADER", maskSerials = true, maxChars = 20_000)
        check("size cap drops oldest entries, keeps header and full replies",
            capped.length <= 20_000 && capped.startsWith("HEADER") && "older entries omitted" in capped &&
                "filler-49-" in capped && "=== Full reply: get_caminfo.cgi" in capped, capped.length)
    }

    println("Attached to a session (simulated camera)")
    run {
        val cam = FakeCamera(frames = 100)
        val rec = Recorder()
        val log = DebugRecorder(50)
        OpcDebug.trace = log
        val s = session(cam, rec)
        s.start(); rec.live.await(10, TimeUnit.SECONDS); Thread.sleep(400); s.stop(); rec.closed.await(10, TimeUnit.SECONDS)
        OpcDebug.trace = null
        val e = log.snapshot()
        val reqs = e.filter { it.kind == DebugRecorder.Kind.REQUEST }
        check("every command logged (10 start + 4 stop)", reqs.size == 14, reqs.size)
        // Not necessarily adjacent: an event from the stream thread can fall in between.
        check("every reply logged", e.count { it.kind == DebugRecorder.Kind.RESPONSE } == 14)
        check("session events recorded", e.any { it.text.startsWith("RTP stream started") } && e.any { it.text.startsWith("Live View started") })
        check("stream statistics at the end", e.any { it.text.startsWith("RTP receiver ended") })
        check("no packet-level noise: 14 requests + 14 replies + a few events", e.size - 28 in 1..6, e.size)
        log.blocks("H").forEach { if (!it.startsWith("=== Full")) println("      " + it.take(110)) }
        cam.shutdown()
    }

    println("Camera disappears: the failure is in the log")
    run {
        val cam = FakeCamera(frames = 100)
        val rec = Recorder()
        val log = DebugRecorder(50)
        OpcDebug.trace = log
        val s = session(cam, rec)
        s.start(); rec.live.await(10, TimeUnit.SECONDS); cam.shutdown(); s.stop(); rec.closed.await(15, TimeUnit.SECONDS)
        OpcDebug.trace = null
        val fail = log.snapshot().firstOrNull { it.kind == DebugRecorder.Kind.FAILURE }
        check("✗ entry for stopliveview", fail?.text?.contains("stopliveview") == true, fail?.text)
        check("warning event for skipping the rest", log.snapshot().any { it.kind == DebugRecorder.Kind.WARNING && "skipping" in it.text })
    }

    println("Overhead with debug off")
    run {
        OpcDebug.trace = null
        val t0 = System.nanoTime()
        repeat(1_000_000) { OpcDebug.emit { it.event(OpcLog.Level.INFO, "x") } }
        val ns = (System.nanoTime() - t0) / 1_000_000.0
        check("1,000,000 disabled calls well under 50 ms", ns < 50, "%.1f ns per call".format(ns))
        val r = DebugRecorder(50)
        val body = File(RESP, "get_commandlist.dump").readBytes()
        repeat(200) { r.response("get_commandlist.cgi", 200, "text/xml", body, 1) }   // warm-up
        val t1 = System.nanoTime()
        repeat(1000) { r.response("get_commandlist.cgi", 200, "text/xml", body, 1) }
        val us = (System.nanoTime() - t1) / 1000.0 / 1000
        check("recording an 8 KB reply takes well under 1 ms", us < 1000, "%.0f µs per entry".format(us))
    }

    println(if (failures == 0) "ALL PASSED" else "$failures FAILED")
}
