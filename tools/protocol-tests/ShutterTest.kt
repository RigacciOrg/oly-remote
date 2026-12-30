// Protocol tests that run on a desktop JVM, no phone or camera needed.
// See run.sh. Runs the shooting sequences (single, burst, movie, preview, return
// to Live View) against the simulated camera of SessionTest.kt (compiled with it).
import org.rigacci.olyremote.opc.*
import org.rigacci.olyremote.opc.LiveViewSession.Phase
import java.io.File
import java.util.concurrent.TimeUnit

fun waitUntil(ms: Long = 15_000, cond: () -> Boolean): Boolean {
    val end = System.currentTimeMillis() + ms
    while (System.currentTimeMillis() < end) { if (cond()) return true; Thread.sleep(20) }
    return cond()
}

fun shooting(cam: FakeCamera, rec: Recorder, upper: Int = 50) = LiveViewSession(
    OpcHttpClient(cam.host), syncTime = true, listener = rec,
    streamFirstPacketTimeoutMs = 2_000, streamSilenceTimeoutMs = 1_000,
    burstUpperLimit = upper, retryDelayMs = 100,
)

/** Requests after the start sequence (index 10 on), without the port number. */
fun after(cam: FakeCamera, from: Int = 10) = cam.requests.drop(from).map { it.replace(Regex("port=\\d+"), "port=N") }

val RESUME = listOf(
    "get_camprop.cgi?com=desc&propname=desclist", "POST set_camprop.cgi?com=set&propname=takemode",
    "get_camprop.cgi?com=desc&propname=desclist", "exec_takemisc.cgi?com=startliveview&port=N",
)
val STOP_SEQ = listOf("exec_takemisc.cgi?com=stopliveview", "switch_cammode.cgi?mode=play", "set_utctimediff.cgi", "switch_cammode.cgi?mode=play")

fun startsWithAll(actual: List<String>, expected: List<String>) =
    actual.size == expected.size && actual.zip(expected).all { (a, e) -> a.startsWith(e) }

fun main(args: Array<String>) {
    RESP = File(args.getOrElse(0) { "responses" })
    OpcLog.sink = { l, m -> if (l >= OpcLog.Level.WARN) println("      log[$l] $m") }

    println("Exposure timeouts")
    check("60\" -> 130 s", OpcRequests.startTakeTimeoutMs("60\"") == 130_000)
    check("2.5\" -> 15 s", OpcRequests.startTakeTimeoutMs("2.5\"") == 15_000)
    check("125 (1/125 s) -> 10.016 s", OpcRequests.startTakeTimeoutMs("125") == 10_016)
    check("unknown -> as 60 s", OpcRequests.startTakeTimeoutMs("livebulb") == 130_000 && OpcRequests.startTakeTimeoutMs(null) == 130_000)

    println("Anti-shock delay in the starttake timeout")
    val desc = mapOf("lowvibtime" to "30000", "SilentTime" to "2000")
    check("lowvib-normal: lowvibtime 30 s", OpcRequests.shutterDelayMs("lowvib-normal") { desc[it] } == 30_000)
    check("silent-normal: SilentTime 2 s", OpcRequests.shutterDelayMs("silent-normal") { desc[it] } == 2_000)
    check("normal: none", OpcRequests.shutterDelayMs("normal") { desc[it] } == 0)
    check("-1 (off) and missing: none", OpcRequests.shutterDelayMs("lowvib-normal") { "-1" } == 0 &&
        OpcRequests.shutterDelayMs("lowvib-normal") { null } == 0 && OpcRequests.shutterDelayMs(null) { "500" } == 0)
    check("4\" with 30 s anti-shock -> 48 s", OpcRequests.startTakeTimeoutMs("4\"", 30_000) == 48_000)

    println("Exposure for the starttake timeout: setting vs the stream's speed")
    val aMode = OpcRequests.takeExposureSeconds("250", "8\"", "A")
    check("A: desclist 250, stream 8\" -> 8 s + 25% = 10 s", aMode == 10.0, aMode)
    check("  -> timeout 30 s (was 10 s)", OpcRequests.startTakeTimeoutMsFor(aMode) == 30_000, OpcRequests.startTakeTimeoutMsFor(aMode))
    check("M: the set speed, no margin", OpcRequests.takeExposureSeconds("8\"", "8\"", "M") == 8.0)
    check("S: the longer of setting and reading", OpcRequests.takeExposureSeconds("4\"", "2\"", "S") == 4.0)
    check("no reading yet: the setting", OpcRequests.takeExposureSeconds("2\"", null, "M") == 2.0)
    check("live modes: unknown (as 60 s)", OpcRequests.takeExposureSeconds("livebulb", "livebulb", "M") == null &&
        OpcRequests.startTakeTimeoutMsFor(null) == 130_000)

    println("1. single shot, preview, back to Live View")
    run {
        val cam = FakeCamera(frames = 1000); val rec = Recorder(); val s = shooting(cam, rec)
        s.start(); check("live", rec.live.await(10, TimeUnit.SECONDS))
        s.takePicture()
        check("preview shown", waitUntil { s.phase == Phase.PREVIEW })
        check("starttake, stopliveview, getrecview", after(cam) == listOf(
            "exec_takemotion.cgi?com=starttake", "exec_takemisc.cgi?com=stopliveview", "exec_takemisc.cgi?com=getrecview"), after(cam))
        check("preview bytes are the camera's image", rec.previews.singleOrNull()?.contentEquals(cam.recView) == true)
        val framesBefore = rec.frames.size
        s.exitPreview()
        check("live again", waitUntil { s.phase == Phase.LIVE })
        check("return sequence", after(cam, 13) == RESUME, after(cam, 13))
        check("takemode re-sent as stored (M)", cam.postBodies.last().toString(Charsets.ISO_8859_1).contains("<value>M</value>"))
        check("new UDP port", cam.streamPorts.size == 2 && cam.streamPorts[0] != cam.streamPorts[1], cam.streamPorts)
        check("frames flow again", waitUntil(5_000) { rec.frames.size > framesBefore + 3 })
        s.stop(); rec.closed.await(10, TimeUnit.SECONDS)
        check("clean close", rec.error == null && rec.warnings.isEmpty(), "${rec.error} ${rec.warnings}")
        cam.shutdown()
    }

    println("1b. single shot: stopliveview only after the writing flag clears")
    run {
        val cam = FakeCamera(frames = 1000, shotWriteMs = 800); val rec = Recorder(); val s = shooting(cam, rec)
        s.start(); rec.live.await(10, TimeUnit.SECONDS)
        s.takePicture()
        check("preview shown", waitUntil { s.phase == Phase.PREVIEW })
        check("stopliveview after the write ended", cam.writingClearedAt in 1..cam.stopLiveViewAt,
            "cleared ${cam.writingClearedAt} stop ${cam.stopLiveViewAt}")
        check("and not much later", cam.stopLiveViewAt - cam.writingClearedAt < 500, cam.stopLiveViewAt - cam.writingClearedAt)
        s.stop(); rec.closed.await(10, TimeUnit.SECONDS)
        check("clean close", rec.error == null && rec.warnings.isEmpty(), "${rec.error} ${rec.warnings}")
        cam.shutdown()
    }

    println("1c. single shot, camera without the writing flag: on after about 1 s")
    run {
        val cam = FakeCamera(frames = 1000, bulbFlag = false); val rec = Recorder(); val s = shooting(cam, rec)
        s.start(); rec.live.await(10, TimeUnit.SECONDS)
        val t0 = System.currentTimeMillis()
        s.takePicture()
        check("preview shown", waitUntil { s.phase == Phase.PREVIEW })
        val wait = cam.stopLiveViewAt - t0
        check("stopliveview 1-2 s after the shot", wait in 1_000..2_000, wait)
        s.stop(); rec.closed.await(10, TimeUnit.SECONDS); cam.shutdown()
    }

    println("1d. single shot, write never reported done: on after 3 s")
    run {
        val cam = FakeCamera(frames = 1000, shotWriteMs = 60_000); val rec = Recorder(); val s = shooting(cam, rec)
        s.start(); rec.live.await(10, TimeUnit.SECONDS)
        val t0 = System.currentTimeMillis()
        s.takePicture()
        check("preview shown", waitUntil(8_000) { s.phase == Phase.PREVIEW })
        val wait = cam.stopLiveViewAt - t0
        check("stopliveview about 3 s after the shot", wait in 3_000..4_000, wait)
        s.stop(); rec.closed.await(10, TimeUnit.SECONDS); cam.shutdown()
    }

    println("1e. starttake replies after its 15 s timeout (17 s): wait, then the preview")
    run {
        val cam = FakeCamera(frames = 1000, startTakeDelayMs = 17_000, shotWriteMs = 500); val rec = Recorder(); val s = shooting(cam, rec)
        s.start(); rec.live.await(10, TimeUnit.SECONDS)
        s.takePicture()
        check("preview shown after all", waitUntil(40_000) { s.phase == Phase.PREVIEW }, s.phase)
        check("getrecview sent", cam.requests.any { it.contains("getrecview") })
        check("stopliveview only after the write", cam.writingClearedAt in 1..cam.stopLiveViewAt,
            "cleared ${cam.writingClearedAt} stop ${cam.stopLiveViewAt}")
        check("no 'Photo not taken' warning", rec.events.none { it.startsWith("warn Photo not taken") }, rec.events)
        s.stop(); rec.closed.await(10, TimeUnit.SECONDS); cam.shutdown()
    }

    println("1f. the same, camera without the writing flag: preview once frames come back")
    run {
        val cam = FakeCamera(frames = 1000, startTakeDelayMs = 17_000, bulbFlag = false); val rec = Recorder(); val s = shooting(cam, rec)
        s.start(); rec.live.await(10, TimeUnit.SECONDS)
        s.takePicture()
        check("preview shown after all", waitUntil(40_000) { s.phase == Phase.PREVIEW }, s.phase)
        check("no 'Photo not taken' warning", rec.events.none { it.startsWith("warn Photo not taken") }, rec.events)
        s.stop(); rec.closed.await(10, TimeUnit.SECONDS); cam.shutdown()
    }

    println("2. starttake answers take=ng: toast, restart Live View, no getrecview")
    run {
        val cam = FakeCamera(frames = 1000, takeOk = false); val rec = Recorder(); val s = shooting(cam, rec)
        s.start(); rec.live.await(10, TimeUnit.SECONDS)
        s.takePicture()
        check("live again", waitUntil { s.phase == Phase.LIVE && cam.streamPorts.size == 2 })
        check("starttake, stopliveview, then the return sequence",
            after(cam) == listOf("exec_takemotion.cgi?com=starttake", "exec_takemisc.cgi?com=stopliveview") + RESUME, after(cam))
        check("warning for the user", rec.events.any { it.startsWith("warn Photo not taken") }, rec.events.filter { it.startsWith("warn") })
        s.stop(); rec.closed.await(10, TimeUnit.SECONDS); cam.shutdown()
    }

    println("3. burst released before the camera answers")
    run {
        val cam = FakeCamera(frames = 1000); val rec = Recorder(); val s = shooting(cam, rec, upper = 50)
        s.start(); rec.live.await(10, TimeUnit.SECONDS)
        s.startBurst(); s.stopBurst()                      // a very quick tap
        check("preview shown", waitUntil { s.phase == Phase.PREVIEW })
        check("starttake&upperlimit=50, stoptake, stopliveview, getrecview", after(cam) == listOf(
            "exec_takemotion.cgi?com=starttake&upperlimit=50", "exec_takemotion.cgi?com=stoptake",
            "exec_takemisc.cgi?com=stopliveview", "exec_takemisc.cgi?com=getrecview"), after(cam))
        check("BURST phase seen", Phase.BURST in rec.phases)
        s.stop(); rec.closed.await(10, TimeUnit.SECONDS); cam.shutdown()
    }

    println("4. burst held: no frames passed on while shooting")
    run {
        val cam = FakeCamera(frames = 1000); val rec = Recorder(); val s = shooting(cam, rec)
        s.start(); rec.live.await(10, TimeUnit.SECONDS)
        waitUntil(3_000) { rec.frames.size > 3 }
        s.startBurst()
        waitUntil { s.phase == Phase.BURST && cam.requests.any { it.contains("starttake") } }
        val n = rec.frames.size
        Thread.sleep(600)                                  // stream still running on the camera side
        check("frames suppressed during the burst", rec.frames.size == n, "${rec.frames.size - n} extra")
        s.stopBurst()
        check("preview shown", waitUntil { s.phase == Phase.PREVIEW })
        s.stop(); rec.closed.await(10, TimeUnit.SECONDS); cam.shutdown()
    }

    println("5. stoptake fails twice, then works: retried")
    run {
        val cam = FakeCamera(frames = 1000, stopTakeFailures = 2); val rec = Recorder(); val s = shooting(cam, rec)
        s.start(); rec.live.await(10, TimeUnit.SECONDS)
        s.startBurst(); s.stopBurst()
        check("preview shown", waitUntil { s.phase == Phase.PREVIEW })
        check("3 stoptake requests", cam.requests.count { it.contains("stoptake") } == 3)
        s.stop(); rec.closed.await(10, TimeUnit.SECONDS); cam.shutdown()
    }

    println("6. stoptake always fails: 4 attempts, then recovery")
    run {
        val cam = FakeCamera(frames = 1000, stopTakeFailures = 100); val rec = Recorder(); val s = shooting(cam, rec)
        s.start(); rec.live.await(10, TimeUnit.SECONDS)
        s.startBurst(); s.stopBurst()
        check("closed with an error", rec.closed.await(15, TimeUnit.SECONDS) && rec.error?.contains("HTTP 500") == true, rec.error)
        check("4 stoptake attempts, then the recovery sequence",
            cam.requests.count { it.contains("stoptake") } == 4 && startsWithAll(cam.requests.takeLast(4), STOP_SEQ), cam.requests.takeLast(5))
        cam.shutdown()
    }

    println("7. movie: start, frames keep coming, slow stop (6 s) still succeeds")
    run {
        val cam = FakeCamera(frames = 1000, stopMovieDelayMs = 6_000); val rec = Recorder(); val s = shooting(cam, rec)
        s.start(); rec.live.await(10, TimeUnit.SECONDS)
        s.startMovie()
        check("recording", waitUntil { s.phase == Phase.RECORDING })
        check("startmovietake as OI.Share sends it", cam.requests.last() == "exec_takemotion.cgi?com=startmovietake&limitter=-1&liveview=on")
        val n = rec.frames.size
        check("frames keep coming while recording", waitUntil(3_000) { rec.frames.size > n + 3 })
        s.stopMovie()
        check("live again after the slow stop", waitUntil(20_000) { s.phase == Phase.LIVE })
        check("one stopmovietake, no error", cam.requests.count { it.contains("stopmovietake") } == 1 && rec.error == "(not closed)")
        s.stop(); rec.closed.await(10, TimeUnit.SECONDS)
        check("clean close", rec.error == null, rec.error)
        cam.shutdown()
    }

    println("8. leaving while recording: stopmovietake comes first")
    run {
        val cam = FakeCamera(frames = 1000); val rec = Recorder(); val s = shooting(cam, rec)
        s.start(); rec.live.await(10, TimeUnit.SECONDS)
        s.startMovie(); waitUntil { s.phase == Phase.RECORDING }
        s.stop(); rec.closed.await(10, TimeUnit.SECONDS)
        check("stopmovietake, then the stop sequence",
            startsWithAll(cam.requests.takeLast(5), listOf("exec_takemotion.cgi?com=stopmovietake") + STOP_SEQ), cam.requests.takeLast(5))
        cam.shutdown()
    }

    println("9. leaving during a burst: stoptake comes first")
    run {
        val cam = FakeCamera(frames = 1000); val rec = Recorder(); val s = shooting(cam, rec)
        s.start(); rec.live.await(10, TimeUnit.SECONDS)
        s.startBurst(); waitUntil { s.phase == Phase.BURST && cam.requests.any { it.contains("starttake") } }
        s.stop(); rec.closed.await(10, TimeUnit.SECONDS)
        check("stoptake, then the stop sequence",
            startsWithAll(cam.requests.takeLast(5), listOf("exec_takemotion.cgi?com=stoptake") + STOP_SEQ), cam.requests.takeLast(5))
        cam.shutdown()
    }

    println("10. camera keeps a different takemode after the shot")
    run {
        val cam = FakeCamera(frames = 1000, takeModeAfterShot = "P"); val rec = Recorder(); val s = shooting(cam, rec)
        s.start(); rec.live.await(10, TimeUnit.SECONDS)
        s.takePicture(); waitUntil { s.phase == Phase.PREVIEW }
        s.exitPreview(); waitUntil { s.phase == Phase.LIVE && cam.streamPorts.size == 2 }
        check("warning names both modes", rec.events.any { it.contains("takemode P instead of M") }, rec.events.filter { it.startsWith("warn") })
        check("app adopts the camera's value", rec.lastProps["takemode"]?.value == "P")
        s.takePicture(); waitUntil { s.phase == Phase.PREVIEW }
        s.exitPreview(); waitUntil { s.phase == Phase.LIVE && cam.streamPorts.size == 3 }
        check("next return sends P", cam.postBodies.last().toString(Charsets.ISO_8859_1).contains("<value>P</value>"))
        s.stop(); rec.closed.await(10, TimeUnit.SECONDS); cam.shutdown()
    }

    println("11. getrecview is not a JPEG: toast, back to Live View")
    run {
        val cam = FakeCamera(frames = 1000, recViewIsJpeg = false); val rec = Recorder(); val s = shooting(cam, rec)
        s.start(); rec.live.await(10, TimeUnit.SECONDS)
        s.takePicture()
        check("live again, no preview", waitUntil { s.phase == Phase.LIVE && cam.streamPorts.size == 2 } && rec.previews.isEmpty())
        check("warning", rec.events.any { it.startsWith("warn No preview") })
        s.stop(); rec.closed.await(10, TimeUnit.SECONDS); cam.shutdown()
    }

    println("12. shutter actions in the wrong phase are ignored")
    run {
        val cam = FakeCamera(frames = 1000); val rec = Recorder(); val s = shooting(cam, rec)
        s.start(); rec.live.await(10, TimeUnit.SECONDS)
        val n = cam.requests.size
        s.stopBurst(); s.stopMovie(); s.exitPreview()
        Thread.sleep(500)
        check("no command sent", cam.requests.size == n)
        s.takePicture(); s.takePicture()                   // double tap
        waitUntil { s.phase == Phase.PREVIEW }; Thread.sleep(300)
        check("only one starttake", cam.requests.count { it.contains("starttake") } == 1)
        s.stop(); rec.closed.await(10, TimeUnit.SECONDS); cam.shutdown()
    }

    println(if (failures == 0) "ALL PASSED" else "$failures FAILED")
}
