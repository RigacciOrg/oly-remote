// Protocol tests that run on a desktop JVM, no phone or camera needed.
// See run.sh. Runs LiveViewSession against a simulated camera (HTTP server + RTP stream).
import com.sun.net.httpserver.HttpServer
import org.rigacci.olyremote.opc.*
import java.io.File
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.random.Random

/** A simulated camera: replies from the captured dumps, RTP stream on startliveview. */
class FakeCamera(
    val frames: Int = 5,
    val dropPacketOfFrame: Int = -1,     // lose one middle packet of this frame
    val keepStreaming: Boolean = true,   // false: stop sending after `frames` (stall)
    val failPath: String? = null,        // reply 500 to the first request starting with this
    val commandListOverride: ByteArray? = null,
    val delayPath: String? = null,       // delay this request by 1.5 s
    val takeOk: Boolean = true,          // starttake answers <take>ok</take>
    val afFocus: String = "ok",          // assignafframe / starttake&point: <affocus> value
    val releaseAfStatus: Int = 200,      // HTTP status of releaseafframe
    val bulbProcessMs: Long = 0,         // Live Bulb: stream silent this long after stoptake
    val bulbFlag: Boolean = true,        // Live Bulb: report mntmediainfo "writing" (ID 3)
    val shotWriteMs: Long = 300,
    val expNum: Int? = null,             // Live Composite: stoptake replies <expnum>
    val startTakeDelayMs: Long = 0,      // single shot: starttake replies this late (stream silent meanwhile)         // single shot: "writing" this long after the starttake reply
    stopTakeFailures: Int = 0,           // reply 500 to this many stoptake requests
    val stopMovieDelayMs: Long = 0,      // stopmovietake replies after this long
    val recViewIsJpeg: Boolean = true,
    val takeModeAfterShot: String? = null, // desclist reports this takemode after a shot
    val applySets: Boolean = false,      // set_camprop values show up in later desclists
    val failSetProp: String? = null,     // set_camprop of this property is refused ...
    failSetPropTimes: Int = 0,           // ... this many times (HTTP 520 + <errorcode>3001)
    val errorWith200: Boolean = false,   // ... with HTTP 200 instead of 520
    val ignoreSetProp: String? = null,   // set_camprop of this property answers OK but changes nothing
) {
    @Volatile var failSetPropLeft = failSetPropTimes
    /** Live Bulb simulation: exposing, the writing flag, stream paused until. */
    @Volatile var bulbActive = false
    @Volatile var writing = false
    @Volatile var pauseUntil = 0L
    /** When stoptake ended a bulb, and when the writing flag cleared (ms). */
    @Volatile var bulbStoppedAt = 0L
    @Volatile var writingClearedAt = 0L
    /** When the last stopliveview arrived (ms). */
    @Volatile var stopLiveViewAt = 0L
    /** Values set through set_camprop (applySets), patched into the desclist. */
    val setValues: MutableMap<String, String> = java.util.concurrent.ConcurrentHashMap()
    val contentTypes: MutableList<String?> = Collections.synchronizedList(ArrayList())
    @Volatile var stopTakeFailuresLeft = stopTakeFailures
    @Volatile var shotTaken = false
    val streamPorts: MutableList<Int> = Collections.synchronizedList(ArrayList())
    val recView = ByteArray(5000) { (it * 7).toByte() }.also { it[0] = 0xFF.toByte(); it[1] = 0xD8.toByte() }
    val requests: MutableList<String> = Collections.synchronizedList(ArrayList())
    val postBodies: MutableList<ByteArray> = Collections.synchronizedList(ArrayList())
    val sentFrames: MutableList<ByteArray> = Collections.synchronizedList(ArrayList())
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    @Volatile private var streaming = false
    private var streamThread: Thread? = null
    val host get() = "127.0.0.1:${server.address.port}"

    private val dumps = mapOf(
        "get_caminfo.cgi" to "get_caminfo.dump",
        "get_connectmode.cgi" to "get_connectmode.dump",
        "get_commandlist.cgi" to "get_commandlist.dump",
        "switch_cammode.cgi" to "switch_cammode.mode.play.dump",
        "set_utctimediff.cgi" to "set_utctimediff.utctime.dump",
        "get_camprop.cgi" to "get_camprop.desc.desclist.dump",
        "set_camprop.cgi" to "set_camprop.takemode.p.dump",
    )

    init {
        server.executor = Executors.newCachedThreadPool()
        server.createContext("/") { ex ->
            val req = ex.requestURI.toString().removePrefix("/")
            requests += (if (ex.requestMethod == "POST") "POST " else "") + req
            if (ex.requestMethod == "POST") {
                postBodies += ex.requestBody.readBytes()
                contentTypes += ex.requestHeaders.getFirst("Content-Type")
            }
            if (req == "exec_takemisc.cgi?com=stopliveview") stopLiveViewAt = System.currentTimeMillis()
            if (req.startsWith("exec_takemotion.cgi?com=starttake") && req.contains("exposuremin=")) {
                bulbActive = true; writing = true
            } else if (req.startsWith("exec_takemotion.cgi?com=starttake") && !req.contains("upperlimit=") && shotWriteMs > 0) {
                if (startTakeDelayMs > 0) {              // long exposure + noise reduction: no frames, no reply
                    pauseUntil = System.currentTimeMillis() + startTakeDelayMs
                    Thread.sleep(startTakeDelayMs)
                }
                writing = true                           // single shot: card write after the reply
                writingClearedAt = 0L
                Thread {
                    Thread.sleep(shotWriteMs)
                    writing = false; writingClearedAt = System.currentTimeMillis()
                }.apply { isDaemon = true; start() }
            }
            if (req.startsWith("exec_takemotion.cgi?com=stoptake") && bulbActive) {
                bulbActive = false
                bulbStoppedAt = System.currentTimeMillis()
                pauseUntil = bulbStoppedAt + bulbProcessMs   // noise reduction: no frames
                Thread {
                    Thread.sleep(bulbProcessMs)
                    writing = false; writingClearedAt = System.currentTimeMillis()
                }.apply { isDaemon = true; start() }
            }
            if (req.startsWith("set_camprop.cgi")) {
                val prop = Regex("propname=(\\w+)").find(req)!!.groupValues[1]
                if (prop == failSetProp && failSetPropLeft-- > 0) {
                    val err = "<?xml version=\"1.0\"?><errorcode>3001</errorcode>".toByteArray()
                    ex.responseHeaders.add("Content-Type", "text/xml")
                    ex.sendResponseHeaders(if (errorWith200) 200 else 520, err.size.toLong())
                    ex.responseBody.write(err); ex.close(); return@createContext
                }
                val v = Regex("<value>(.*)</value>").find(postBodies.last().toString(Charsets.UTF_8))!!.groupValues[1]
                if (applySets && prop != ignoreSetProp) setValues[prop] = v
            }
            if (delayPath != null && req.startsWith(delayPath)) Thread.sleep(1500)
            if (failPath != null && req.startsWith(failPath) && requests.count { it.contains(failPath) } == 1) {
                ex.sendResponseHeaders(500, -1); ex.close(); return@createContext
            }
            if (req.contains("com=stoptake") && stopTakeFailuresLeft-- > 0) {
                ex.sendResponseHeaders(500, -1); ex.close(); return@createContext
            }
            val cgi = req.substringBefore("?")
            val (type, body) = when {
                cgi == "exec_takemisc.cgi" && req.contains("startliveview") -> {
                    val port = Regex("port=(\\d+)").find(req)!!.groupValues[1].toInt()
                    startStream(port)
                    split("exec_takemisc.startliveview.dump")
                }
                cgi == "exec_takemisc.cgi" && req.contains("getrecview") -> {
                    shotTaken = true
                    if (recViewIsJpeg) "image/jpeg" to recView else "text/xml" to "<oops/>".toByteArray()
                }
                cgi == "exec_takemisc.cgi" -> { streaming = false; split("exec_takemisc.stopliveview.dump") }
                // Captured replies (assignafframe.log, starttake-point.log).
                cgi == "exec_takemotion.cgi" && req.contains("com=assignafframe") -> "text/xml" to
                    ("<?xml version=\"1.0\"?><response><affocus>$afFocus</affocus><afframepoint>0174x0126</afframepoint>" +
                        "<afframesize>0072x0072</afframesize></response>").toByteArray()
                cgi == "exec_takemotion.cgi" && req.contains("com=releaseafframe") -> {
                    if (releaseAfStatus != 200) {
                        ex.sendResponseHeaders(releaseAfStatus, -1); ex.close(); return@createContext
                    }
                    "www/unknown" to ByteArray(0)
                }
                cgi == "exec_takemotion.cgi" && req.contains("com=starttake&point") -> "text/xml" to
                    ("<?xml version=\"1.0\"?><response><take>${if (takeOk) "ok" else "ng"}</take><affocus>$afFocus</affocus>" +
                        "<afframepoint>0362x0330</afframepoint><afframesize>0072x0072</afframesize></response>").toByteArray()
                cgi == "exec_takemotion.cgi" && req.contains("com=starttake") ->
                    "text/xml" to ("<?xml version=\"1.0\"?><response><take>" + (if (takeOk) "ok" else "ng") +
                        "</take><affocus>none</affocus></response>").toByteArray()
                cgi == "exec_takemotion.cgi" && req.contains("com=stoptake") ->
                    "text/xml" to ("<?xml version=\"1.0\"?><response>" +
                        (expNum?.let { "<expnum>$it</expnum>" } ?: "") + "</response>").toByteArray()
                cgi == "exec_takemotion.cgi" && req.contains("stopmovietake") -> {
                    Thread.sleep(stopMovieDelayMs); "www/unknown" to ByteArray(0)
                }
                cgi == "exec_takemotion.cgi" -> "www/unknown" to ByteArray(0)      // startmovietake
                cgi == "get_camprop.cgi" && shotTaken && takeModeAfterShot != null -> {
                    val (t, b) = split(dumps.getValue(cgi))
                    t to String(b, Charsets.ISO_8859_1).replace(
                        "<propname>takemode</propname><attribute>getset</attribute><value>M</value>",
                        "<propname>takemode</propname><attribute>getset</attribute><value>$takeModeAfterShot</value>",
                    ).toByteArray(Charsets.ISO_8859_1)
                }
                cgi == "get_commandlist.cgi" && commandListOverride != null -> "text/xml" to commandListOverride
                cgi == "get_camprop.cgi" && setValues.isNotEmpty() -> {
                    val (t, b) = split(dumps.getValue(cgi))
                    var x = String(b, Charsets.ISO_8859_1)
                    for ((p, v) in setValues) x = x.replace(
                        Regex("(<propname>$p</propname><attribute>\\w+</attribute><value>)[^<]*(</value>)"), "$1$v$2")
                    t to x.toByteArray(Charsets.ISO_8859_1)
                }
                else -> split(dumps.getValue(cgi))
            }
            if (type != null) ex.responseHeaders.add("Content-Type", type)
            ex.sendResponseHeaders(200, if (body.isEmpty()) -1 else body.size.toLong())
            if (body.isNotEmpty()) ex.responseBody.write(body)
            ex.close()
        }
        server.start()
    }

    private fun split(name: String): Pair<String?, ByteArray> {
        val raw = File(RESP, name).readBytes()
        val s = String(raw, Charsets.ISO_8859_1)
        val sep = s.indexOf("\r\n\r\n")
        val type = s.substring(0, sep).split("\r\n").firstOrNull { it.lowercase().startsWith("content-type:") }
            ?.substringAfter(":")?.trim()
        return type to raw.copyOfRange(sep + 4, raw.size)
    }

    /** Builds one RTP packet. */
    private fun rtp(seq: Int, ts: Long, marker: Boolean, ext: ByteArray?, payload: ByteArray, from: Int, len: Int): ByteArray {
        val extLen = if (ext == null) 0 else 4 + ext.size
        val p = ByteArray(12 + extLen + len)
        p[0] = (0x80 or (if (ext != null) 0x10 else 0)).toByte()
        p[1] = ((if (marker) 0x80 else 0) or 96).toByte()
        p[2] = (seq shr 8).toByte(); p[3] = seq.toByte()
        for (i in 0..3) p[4 + i] = (ts shr (24 - 8 * i)).toByte()
        p[8] = 0x12; p[9] = 0x34; p[10] = 0x56; p[11] = 0x78
        var o = 12
        if (ext != null) {
            p[o] = 0; p[o + 1] = 1; p[o + 2] = 0; p[o + 3] = (ext.size / 4).toByte()
            System.arraycopy(ext, 0, p, o + 4, ext.size); o += 4 + ext.size
        }
        System.arraycopy(payload, from, p, o, len)
        return p
    }

    private fun startStream(port: Int) {
        streamPorts += port
        streaming = true
        streamThread = Thread {
            val sock = DatagramSocket()
            val dst = InetAddress.getByName("127.0.0.1")
            var seq = 65_530                     // also exercises the sequence wrap-around
            var ts = 0L
            val rnd = Random(42)
            Thread.sleep(200)
            while (streaming) {
                if (ts >= frames && !keepStreaming) break
                if (System.currentTimeMillis() < pauseUntil) { Thread.sleep(20); continue }
                val size = 6_000 + rnd.nextInt(20_000)
                val jpeg = ByteArray(size).also { rnd.nextBytes(it) }
                jpeg[0] = 0xFF.toByte(); jpeg[1] = 0xD8.toByte(); jpeg[size - 2] = 0xFF.toByte(); jpeg[size - 1] = 0xD9.toByte()
                // framesize (id 1, len 1) as a sample extension field
                var ext = byteArrayOf(0, 1, 0, 1, (size shr 24).toByte(), (size shr 16).toByte(), (size shr 8).toByte(), size.toByte())
                // mntmediainfo (id 3): 0x22 while writing (Live Bulb), else 0x02, as captured.
                if (bulbFlag) ext += byteArrayOf(0, 3, 0, 1, 0, 0, 0, if (writing) 0x22 else 0x02)
                val chunks = ArrayList<IntRange>()
                var off = 0
                var first = true
                while (off < size) {
                    val n = minOf(if (first) 256 else 1472, size - off)
                    chunks += off until off + n; off += n; first = false
                }
                val dropIdx = if (ts.toInt() == dropPacketOfFrame) chunks.size / 2 else -1
                chunks.forEachIndexed { i, r ->
                    val pkt = rtp(seq, ts, i == chunks.lastIndex, if (i == 0) ext else null, jpeg, r.first, r.last - r.first + 1)
                    seq = (seq + 1) and 0xFFFF
                    if (i != dropIdx) sock.send(DatagramPacket(pkt, pkt.size, dst, port))
                }
                if (ts.toInt() != dropPacketOfFrame) sentFrames += jpeg
                ts++
                Thread.sleep(30)
            }
            sock.close()
        }.apply { isDaemon = true; start() }
    }

    fun shutdown() { streaming = false; server.stop(0) }
}

class Recorder : LiveViewSession.Listener {
    val events: MutableList<String> = Collections.synchronizedList(ArrayList())
    val frames: MutableList<ByteArray> = Collections.synchronizedList(ArrayList())
    val closed = CountDownLatch(1)
    val live = CountDownLatch(1)
    @Volatile var error: String? = "(not closed)"
    @Volatile var warnings: List<String> = emptyList()
    var descLists = 0
    var lastProps: Map<String, PropDesc> = emptyMap()
    override fun onProgress(step: Int, total: Int, command: String) { events += "step $step" }
    val phases: MutableList<LiveViewSession.Phase> = Collections.synchronizedList(ArrayList())
    val previews: MutableList<ByteArray> = Collections.synchronizedList(ArrayList())
    override fun onPhase(phase: LiveViewSession.Phase) { phases += phase }
    override fun onPreview(jpeg: ByteArray) { previews += jpeg }
    override fun onDescList(props: Map<String, PropDesc>, includeTakeMode: Boolean) { descLists++; lastProps = props }
    override fun onLiveViewStarted(funcIds: List<String>, lvqty: String) { events += "live $lvqty ${funcIds.size}"; live.countDown() }
    override fun onFrame(frame: JpegFrame) { frames += frame.jpeg.copyOf(frame.jpegLength) }
    override fun onWarning(message: String) { events += "warn $message" }
    override fun onSetPropFailed(propname: String, value: String) { events += "setfail $propname=$value" }
    override fun onAfAssigned(result: AfResult) { events += "af $result" }
    override fun onAfReleaseFailed(message: String) { events += "afreleasefail" }
    override fun onShotAf(result: AfResult) { events += "shotaf $result" }
    override fun onCompositeExposures(count: Int) { events += "composite $count" }
    override fun onSetPropNotApplied(propname: String, requested: String, actual: String?) {
        events += "notapplied $propname=$requested got $actual"
    }
    override fun onClosed(error: String?, warnings: List<String>) { this.error = error; this.warnings = warnings; closed.countDown() }
}

/** Folder with the captured camera replies (*.dump), from the command line. */
lateinit var RESP: File

var failures = 0
fun check(label: String, cond: Boolean, detail: Any? = null) {
    println((if (cond) "  ok   " else "  FAIL ") + label + (if (detail != null) "  -> $detail" else ""))
    if (!cond) failures++
}

fun session(cam: FakeCamera, rec: Recorder, sync: Boolean = true, silenceMs: Int = 1_000) =
    LiveViewSession(OpcHttpClient(cam.host), sync, rec, streamFirstPacketTimeoutMs = 2_000, streamSilenceTimeoutMs = silenceMs)

val START = listOf(
    "get_caminfo.cgi", "get_connectmode.cgi", "get_commandlist.cgi", "switch_cammode.cgi?mode=play",
    "set_utctimediff.cgi", "switch_cammode.cgi?mode=rec&lvqty=0640x0480", "get_camprop.cgi?com=desc&propname=desclist",
    "POST set_camprop.cgi?com=set&propname=takemode", "get_camprop.cgi?com=desc&propname=desclist",
    "exec_takemisc.cgi?com=startliveview&port=",
)
val STOP = listOf("exec_takemisc.cgi?com=stopliveview", "switch_cammode.cgi?mode=play", "set_utctimediff.cgi", "switch_cammode.cgi?mode=play")

fun matches(actual: List<String>, expected: List<String>) =
    actual.size == expected.size && actual.zip(expected).all { (a, e) -> a.startsWith(e) }

fun main(args: Array<String>) {
    RESP = File(args.getOrElse(0) { "responses" })
    OpcLog.sink = { l, m -> if (l >= OpcLog.Level.WARN || m.startsWith("RTP") || m.startsWith("Live View")) println("      log[$l] $m") }

    println("A. normal session, user stops after a few frames")
    run {
        val cam = FakeCamera(frames = 100)
        val rec = Recorder()
        val s = session(cam, rec)
        s.start()
        check("went live", rec.live.await(10, TimeUnit.SECONDS))
        Thread.sleep(500)
        s.stop()
        check("closed", rec.closed.await(10, TimeUnit.SECONDS))
        check("start + stop commands in order", matches(cam.requests, START + STOP), cam.requests)
        check("utctime/diff format", cam.requests[4].matches(Regex("set_utctimediff\\.cgi\\?utctime=\\d{8}T\\d{6}&diff=[+-]\\d{4}")), cam.requests[4])
        check("POST body sets takemode from desclist (M)", cam.postBodies.single().toString(Charsets.ISO_8859_1) ==
            "<?xml version=\"1.0\"?>\r\n<set>\r\n<value>M</value>\r\n</set>\r\n")
        check("desclist delivered twice", rec.descLists == 2)
        check("frames received", rec.frames.size >= 5, rec.frames.size)
        val sent = cam.sentFrames.toList()
        check("every received frame is byte-identical to a sent one",
            rec.frames.all { f -> sent.any { it.contentEquals(f) } })
        check("no error, no warnings", rec.error == null && rec.warnings.isEmpty(), "${rec.error} ${rec.warnings}")
        check("phase CLOSED", s.phase == LiveViewSession.Phase.CLOSED)
        cam.shutdown()
    }

    println("B. one packet lost: that frame is dropped, the next ones are fine")
    run {
        val cam = FakeCamera(frames = 100, dropPacketOfFrame = 2)
        val rec = Recorder()
        val s = session(cam, rec)
        s.start(); rec.live.await(10, TimeUnit.SECONDS); Thread.sleep(600); s.stop(); rec.closed.await(10, TimeUnit.SECONDS)
        val sent = cam.sentFrames.toList()
        check("frames after the loss still arrive", rec.frames.size >= 5, rec.frames.size)
        check("no corrupted frame delivered", rec.frames.all { f -> sent.any { it.contentEquals(f) } })
        cam.shutdown()
    }

    println("C. stream stalls: watchdog triggers the recovery sequence")
    run {
        val cam = FakeCamera(frames = 3, keepStreaming = false)
        val rec = Recorder()
        val s = session(cam, rec, silenceMs = 800)
        s.start()
        check("closed by itself", rec.closed.await(10, TimeUnit.SECONDS))
        check("error says the stream stopped", rec.error?.contains("stopped") == true, rec.error)
        check("recovery commands sent", matches(cam.requests, START + STOP), cam.requests.takeLast(4))
        cam.shutdown()
    }

    println("D. a mandatory command is missing: no mode change, no recovery")
    run {
        val full = File(RESP, "get_commandlist.dump").readBytes().toString(Charsets.ISO_8859_1)
        val body = full.substring(full.indexOf("\r\n\r\n") + 4).replace("<param1 name=\"stopliveview\"/>", "")
        val cam = FakeCamera(commandListOverride = body.toByteArray(Charsets.ISO_8859_1))
        val rec = Recorder()
        session(cam, rec).start()
        check("closed", rec.closed.await(10, TimeUnit.SECONDS))
        check("error names the missing command", rec.error?.contains("exec_takemisc.cgi?com=stopliveview") == true, rec.error)
        check("only the three get_* commands sent", cam.requests == START.take(3), cam.requests)
        cam.shutdown()
    }

    println("E. HTTP 500 on switch to rec: recovery sequence, error reported")
    run {
        val cam = FakeCamera(failPath = "switch_cammode.cgi?mode=rec")
        val rec = Recorder()
        session(cam, rec).start()
        check("closed", rec.closed.await(10, TimeUnit.SECONDS))
        check("error mentions HTTP 500", rec.error?.contains("HTTP 500") == true, rec.error)
        check("recovery after the failed command", matches(cam.requests, START.take(6) + STOP), cam.requests)
        cam.shutdown()
    }

    println("F. user leaves during the start sequence")
    run {
        val cam = FakeCamera(delayPath = "get_camprop.cgi")
        val rec = Recorder()
        val s = session(cam, rec)
        s.start(); Thread.sleep(700); s.stop()
        check("closed", rec.closed.await(10, TimeUnit.SECONDS))
        check("startliveview never sent", cam.requests.none { it.contains("startliveview") }, cam.requests)
        check("stop sequence still sent (mode was changed)", cam.requests.takeLast(4).let { matches(it, STOP) }, cam.requests.takeLast(4))
        check("no error (user left)", rec.error == null, rec.error)
        cam.shutdown()
    }

    println("G. date/time sync off: no set_utctimediff anywhere")
    run {
        val cam = FakeCamera(frames = 100)
        val rec = Recorder()
        val s = session(cam, rec, sync = false)
        s.start(); rec.live.await(10, TimeUnit.SECONDS); s.stop(); rec.closed.await(10, TimeUnit.SECONDS)
        check("no set_utctimediff", cam.requests.none { it.startsWith("set_utctimediff") }, cam.requests.size)
        check("9 + 3 commands", cam.requests.size == 12, cam.requests.size)
        cam.shutdown()
    }

    println("H. camera vanishes while live: stop skips the rest quickly")
    run {
        val cam = FakeCamera(frames = 100)
        val rec = Recorder()
        val s = session(cam, rec)
        s.start(); rec.live.await(10, TimeUnit.SECONDS)
        cam.shutdown()
        val t0 = System.nanoTime()
        s.stop()
        check("closed", rec.closed.await(15, TimeUnit.SECONDS))
        val ms = (System.nanoTime() - t0) / 1_000_000
        check("one 'not reachable' warning, finished fast", rec.warnings == listOf("Camera not reachable") && ms < 4000, "${rec.warnings} in $ms ms")
    }

    println("I. nothing listening at all (wrong IP / camera off)")
    run {
        val rec = Recorder()
        val dead = DatagramSocket().use { it.localPort }   // a port with no HTTP server
        LiveViewSession(OpcHttpClient("127.0.0.1:$dead"), true, rec).start()
        check("closed", rec.closed.await(10, TimeUnit.SECONDS))
        check("error, no recovery attempted", rec.error != null && rec.warnings.isEmpty(), rec.error)
    }

    println(if (failures == 0) "ALL PASSED" else "$failures FAILED")
}
