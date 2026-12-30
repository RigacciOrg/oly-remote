// Protocol tests that run on a desktop JVM, no phone or camera needed.
// See run.sh. Runs the widget commands (set_camprop, then desclist) against the
// simulated camera of SessionTest.kt (compiled with it).
import org.rigacci.olyremote.opc.*
import org.rigacci.olyremote.opc.LiveViewSession.Phase
import java.io.File
import java.util.concurrent.TimeUnit

fun waitUntil(ms: Long = 15_000, cond: () -> Boolean): Boolean {
    val end = System.currentTimeMillis() + ms
    while (System.currentTimeMillis() < end) { if (cond()) return true; Thread.sleep(20) }
    return cond()
}

fun shooting(cam: FakeCamera, rec: Recorder) = LiveViewSession(
    OpcHttpClient(cam.host), syncTime = true, listener = rec,
    streamFirstPacketTimeoutMs = 2_000, streamSilenceTimeoutMs = 1_000, retryDelayMs = 100,
)

/** Requests after the start sequence (index 10 on), without the port number. */
fun after(cam: FakeCamera, from: Int = 10) = cam.requests.drop(from).map { it.replace(Regex("port=\\d+"), "port=N") }

val RESUME = listOf(
    "get_camprop.cgi?com=desc&propname=desclist", "POST set_camprop.cgi?com=set&propname=takemode",
    "get_camprop.cgi?com=desc&propname=desclist", "exec_takemisc.cgi?com=startliveview&port=N",
)

private const val SET = "POST set_camprop.cgi?com=set&propname="
private const val DESC = "get_camprop.cgi?com=desc&propname=desclist"

/** Requests after the start sequence, port numbers hidden. */
private fun sent(cam: FakeCamera) = after(cam)

/** Waits for the session to go quiet: the request count stops changing. */
private fun settle(cam: FakeCamera) {
    var n = -1
    while (n != cam.requests.size) { n = cam.requests.size; Thread.sleep(300) }
}

fun main(args: Array<String>) {
    RESP = File(args.getOrElse(0) { "responses" })
    OpcLog.sink = { l, m -> if (l >= OpcLog.Level.WARN) println("      log[$l] $m") }

    println("Error code in a reply")
    check("<errorcode>3001</errorcode>", parseErrorCode("<?xml version=\"1.0\"?><errorcode>3001</errorcode>".toByteArray()) == "3001")
    check("an OK reply has none", parseErrorCode("<?xml version=\"1.0\"?><response><drivemode>normal</drivemode></response>".toByteArray()) == null)
    check("an empty body has none", parseErrorCode(ByteArray(0)) == null)
    check("body as OI.Share: CR LF, quote not escaped",
        OpcRequests.setPropBody("5\"").toString(Charsets.UTF_8) == "<?xml version=\"1.0\"?>\r\n<set>\r\n<value>5\"</value>\r\n</set>\r\n")

    println("1. ISO: set_camprop then desclist, widgets updated")
    run {
        val cam = FakeCamera(frames = 1000, applySets = true); val rec = Recorder(); val s = shooting(cam, rec)
        s.start(); check("live", rec.live.await(10, TimeUnit.SECONDS))
        val lists = rec.descLists
        s.setProp("isospeedvalue", "400"); settle(cam)
        check("POST + desclist", sent(cam) == listOf(SET + "isospeedvalue", DESC), sent(cam))
        check("body carries the value", cam.postBodies.last().toString(Charsets.UTF_8).contains("<value>400</value>"))
        check("Content-Type as OI.Share", cam.contentTypes.last() == "text/plain;charset=utf-8", cam.contentTypes.last())
        check("desclist delivered, with the new value", rec.descLists == lists + 1 && rec.lastProps["isospeedvalue"]?.value == "400")
        check("no toast", rec.events.none { it.startsWith("setfail") || it.startsWith("notapplied") }, rec.events)
        check("still live, same stream", s.phase == Phase.LIVE && cam.streamPorts.size == 1)
        s.stop(); rec.closed.await(10, TimeUnit.SECONDS)
        check("clean close", rec.error == null && rec.warnings.isEmpty(), "${rec.error} ${rec.warnings}")
        cam.shutdown()
    }

    println("2. expcomp, focalvalue, wbvalue: no desclist afterwards")
    run {
        val cam = FakeCamera(frames = 1000); val rec = Recorder(); val s = shooting(cam, rec)
        s.start(); rec.live.await(10, TimeUnit.SECONDS)
        s.setProp("wbvalue", "18"); s.setProp("focalvalue", "8.0"); s.setProp("expcomp", "+0.3"); settle(cam)
        check("three POSTs only", sent(cam) == listOf(SET + "wbvalue", SET + "focalvalue", SET + "expcomp"), sent(cam))
        s.stop(); rec.closed.await(10, TimeUnit.SECONDS); cam.shutdown()
    }

    println("3. refused once (520 + errorcode): retried after the delay, then OK")
    run {
        val cam = FakeCamera(frames = 1000, failSetProp = "shutspeedvalue", failSetPropTimes = 1)
        val rec = Recorder(); val s = shooting(cam, rec)
        s.start(); rec.live.await(10, TimeUnit.SECONDS)
        s.setProp("shutspeedvalue", "5\""); settle(cam)
        check("POST, POST, desclist", sent(cam) == listOf(SET + "shutspeedvalue", SET + "shutspeedvalue", DESC), sent(cam))
        check("no failure toast, no restart", rec.events.none { it.startsWith("setfail") } && cam.streamPorts.size == 1)
        s.stop(); rec.closed.await(10, TimeUnit.SECONDS); cam.shutdown()
    }

    println("4. refused twice: toast, Live View restarted")
    run {
        val cam = FakeCamera(frames = 1000, failSetProp = "isospeedvalue", failSetPropTimes = 2)
        val rec = Recorder(); val s = shooting(cam, rec)
        s.start(); rec.live.await(10, TimeUnit.SECONDS)
        s.setProp("isospeedvalue", "25600")
        check("live again", waitUntil { s.phase == Phase.LIVE && cam.streamPorts.size == 2 })
        check("POST, POST, stopliveview, return sequence",
            sent(cam) == listOf(SET + "isospeedvalue", SET + "isospeedvalue", "exec_takemisc.cgi?com=stopliveview") + RESUME, sent(cam))
        check("failure reported once", rec.events.filter { it.startsWith("setfail") } == listOf("setfail isospeedvalue=25600"), rec.events)
        s.stop(); rec.closed.await(10, TimeUnit.SECONDS)
        check("session ends cleanly", rec.error == null, rec.error)
        cam.shutdown()
    }

    println("5. <errorcode> with HTTP 200 is a failure too")
    run {
        val cam = FakeCamera(frames = 1000, failSetProp = "isospeedvalue", failSetPropTimes = 2, errorWith200 = true)
        val rec = Recorder(); val s = shooting(cam, rec)
        s.start(); rec.live.await(10, TimeUnit.SECONDS)
        s.setProp("isospeedvalue", "400")
        check("restarted", waitUntil { s.phase == Phase.LIVE && cam.streamPorts.size == 2 })
        check("failure reported", rec.events.contains("setfail isospeedvalue=400"), rec.events)
        s.stop(); rec.closed.await(10, TimeUnit.SECONDS); cam.shutdown()
    }

    println("6. accepted but not applied: reported with the camera's value")
    run {
        val cam = FakeCamera(frames = 1000, applySets = true, ignoreSetProp = "isospeedvalue")
        val rec = Recorder(); val s = shooting(cam, rec)
        s.start(); rec.live.await(10, TimeUnit.SECONDS)
        s.setProp("isospeedvalue", "400"); settle(cam)
        check("reported", rec.events.contains("notapplied isospeedvalue=400 got 200"), rec.events)
        check("no restart", cam.streamPorts.size == 1)
        s.stop(); rec.closed.await(10, TimeUnit.SECONDS); cam.shutdown()
    }

    println("7. takemode S: kept, and sent again when Live View resumes")
    run {
        val cam = FakeCamera(frames = 1000, applySets = true); val rec = Recorder(); val s = shooting(cam, rec)
        s.start(); rec.live.await(10, TimeUnit.SECONDS)
        s.setProp("takemode", "S"); settle(cam)
        check("POST + desclist", sent(cam) == listOf(SET + "takemode", DESC), sent(cam))
        check("desclist reports S", rec.lastProps["takemode"]?.value == "S")
        s.takePicture(); waitUntil { s.phase == Phase.PREVIEW }
        s.exitPreview(); waitUntil { s.phase == Phase.LIVE && cam.streamPorts.size == 2 }
        check("resume re-sends S", cam.postBodies.last().toString(Charsets.UTF_8).contains("<value>S</value>"))
        s.stop(); rec.closed.await(10, TimeUnit.SECONDS); cam.shutdown()
    }

    println("8. takemode refused twice: the restart sends the previous mode (M)")
    run {
        val cam = FakeCamera(frames = 1000, failSetProp = "takemode")
        val rec = Recorder(); val s = shooting(cam, rec)
        s.start(); rec.live.await(10, TimeUnit.SECONDS)
        cam.failSetPropLeft = 2                      // the start sequence's takemode went through
        s.setProp("takemode", "ART")
        check("restarted", waitUntil { s.phase == Phase.LIVE && cam.streamPorts.size == 2 })
        val bodies = cam.postBodies.map { Regex("<value>(.*)</value>").find(it.toString(Charsets.UTF_8))!!.groupValues[1] }
        check("start M, ART, ART, then M again", bodies == listOf("M", "ART", "ART", "M"), bodies)
        check("failure reported", rec.events.contains("setfail takemode=ART"), rec.events)
        s.stop(); rec.closed.await(10, TimeUnit.SECONDS); cam.shutdown()
    }

    println("9. ignored outside Live View (during the preview)")
    run {
        val cam = FakeCamera(frames = 1000); val rec = Recorder(); val s = shooting(cam, rec)
        s.start(); rec.live.await(10, TimeUnit.SECONDS)
        s.takePicture(); waitUntil { s.phase == Phase.PREVIEW }
        val n = cam.requests.size
        s.setProp("isospeedvalue", "400"); settle(cam)
        check("nothing sent", cam.requests.size == n, cam.requests.drop(n))
        s.stop(); rec.closed.await(10, TimeUnit.SECONDS); cam.shutdown()
    }

    val TELE = "exec_takemisc.cgi?com=ctrlzoom&move=telemove"
    val WIDE = "exec_takemisc.cgi?com=ctrlzoom&move=widemove"
    val OFF = "exec_takemisc.cgi?com=ctrlzoom&move=off"

    println("10. Power zoom: press telemove, release off; a second press while moving is ignored")
    run {
        val cam = FakeCamera(frames = 1000); val rec = Recorder(); val s = shooting(cam, rec)
        s.start(); rec.live.await(10, TimeUnit.SECONDS)
        s.zoomStart(tele = true); s.zoomStart(tele = false); s.zoomStop(); settle(cam)
        check("telemove, off", sent(cam) == listOf(TELE, OFF), sent(cam))
        s.zoomStart(tele = false); s.zoomStop(); s.zoomStop(); settle(cam)
        check("widemove, off (a second release sends nothing)", sent(cam) == listOf(TELE, OFF, WIDE, OFF), sent(cam))
        s.stop(); rec.closed.await(10, TimeUnit.SECONDS); cam.shutdown()
    }

    println("11. A lost release: off is sent before the next action, and at the end")
    run {
        val cam = FakeCamera(frames = 1000); val rec = Recorder(); val s = shooting(cam, rec)
        s.start(); rec.live.await(10, TimeUnit.SECONDS)
        s.zoomStart(tele = true); s.setProp("wbvalue", "18"); settle(cam)
        check("telemove, off, then set_camprop", sent(cam) == listOf(TELE, OFF, SET + "wbvalue"), sent(cam))
        s.zoomStart(tele = true); settle(cam)
        val n = cam.requests.size
        s.stop(); rec.closed.await(10, TimeUnit.SECONDS)
        val end = cam.requests.drop(n)
        check("teardown: off before stopliveview", end.take(2) == listOf(OFF, "exec_takemisc.cgi?com=stopliveview"), end)
        cam.shutdown()
    }

    println("12. Zoom ignored outside Live View / recording (during the preview)")
    run {
        val cam = FakeCamera(frames = 1000); val rec = Recorder(); val s = shooting(cam, rec)
        s.start(); rec.live.await(10, TimeUnit.SECONDS)
        s.takePicture(); waitUntil { s.phase == Phase.PREVIEW }
        val n = cam.requests.size
        s.zoomStart(tele = true); s.zoomStop(); settle(cam)
        check("nothing sent", cam.requests.size == n, cam.requests.drop(n))
        s.stop(); rec.closed.await(10, TimeUnit.SECONDS); cam.shutdown()
    }

    println("Touch coordinates (pure)")
    check("lvqty 0640x0480", AfFrame.parseSize("0640x0480") == (640 to 480))
    val active = AfFrame.parseActiveFrame("0096-0072_0448x0336")
    check("touchactiveframe 0096-0072_0448x0336", active == LvRect(96, 72, 448, 336), active)
    check("point format 0211x0162", AfFrame.formatPoint(211, 162) == "0211x0162")
    check("centre tap -> 0320x0240", AfFrame.toLvPoint(0.5f, 0.5f, 640 to 480, active) == (320 to 240))
    check("tap in the border (outside the active frame) -> null", AfFrame.toLvPoint(0.05f, 0.5f, 640 to 480, active) == null)
    check("edge of the active frame counts", AfFrame.toLvPoint(96f / 640, 72f / 480, 640 to 480, active) == (96 to 72))
    check("no active frame: everything counts", AfFrame.toLvPoint(0.01f, 0.01f, 640 to 480, null) == (6 to 5))
    check("starttake&point&upperlimit as the command list nests them",
        OpcRequests.startTake(200, "0399x0366") == "exec_takemotion.cgi?com=starttake&point=0399x0366&upperlimit=200")

    val ASSIGN = "exec_takemotion.cgi?com=assignafframe&point=0211x0162"
    val RELEASE = "exec_takemotion.cgi?com=releaseafframe"

    println("13. Tap-to-focus: assignafframe -> frame where the camera put it; release")
    run {
        val cam = FakeCamera(frames = 1000); val rec = Recorder(); val s = shooting(cam, rec)
        s.start(); rec.live.await(10, TimeUnit.SECONDS)
        s.assignAfFrame("0211x0162"); settle(cam)
        check("assignafframe sent", sent(cam) == listOf(ASSIGN), sent(cam))
        check("focused, frame 0174x0126 72x72 (top-left corner)",
            rec.events.contains("af ${AfResult(true, LvRect(174, 126, 72, 72))}"), rec.events)
        s.releaseAfFrame(); settle(cam)
        check("releaseafframe sent", sent(cam) == listOf(ASSIGN, RELEASE), sent(cam))
        s.stop(); rec.closed.await(10, TimeUnit.SECONDS)
        check("no second release at the end", cam.requests.count { it.contains("releaseafframe") } == 1)
        cam.shutdown()
    }

    println("14. Focus failed: reported, not focused")
    run {
        val cam = FakeCamera(frames = 1000, afFocus = "ng"); val rec = Recorder(); val s = shooting(cam, rec)
        s.start(); rec.live.await(10, TimeUnit.SECONDS)
        s.assignAfFrame("0211x0162"); settle(cam)
        check("not focused, with its position", rec.events.contains("af ${AfResult(false, LvRect(174, 126, 72, 72))}"), rec.events)
        s.stop(); rec.closed.await(10, TimeUnit.SECONDS); cam.shutdown()
    }

    println("15. Release not 200: reported (toast); assigned point released at the end")
    run {
        val cam = FakeCamera(frames = 1000, releaseAfStatus = 520); val rec = Recorder(); val s = shooting(cam, rec)
        s.start(); rec.live.await(10, TimeUnit.SECONDS)
        s.releaseAfFrame(); settle(cam)
        check("failure reported", rec.events.contains("afreleasefail"), rec.events)
        check("session still live", s.phase == Phase.LIVE)
        s.assignAfFrame("0211x0162"); settle(cam)
        val n = cam.requests.size
        s.stop(); rec.closed.await(10, TimeUnit.SECONDS)
        check("teardown releases the assigned point before stopliveview",
            cam.requests.drop(n).take(2) == listOf(RELEASE, "exec_takemisc.cgi?com=stopliveview"), cam.requests.drop(n))
        cam.shutdown()
    }

    println("16. Tap-to-shot: starttake&point, AF reported, then the preview as usual")
    run {
        val cam = FakeCamera(frames = 1000); val rec = Recorder(); val s = shooting(cam, rec)
        s.start(); rec.live.await(10, TimeUnit.SECONDS)
        s.takePictureAt("0399x0366")
        check("preview", waitUntil { s.phase == Phase.PREVIEW })
        check("starttake&point then the preview requests",
            sent(cam).take(3) == listOf("exec_takemotion.cgi?com=starttake&point=0399x0366",
                "exec_takemisc.cgi?com=stopliveview", "exec_takemisc.cgi?com=getrecview"), sent(cam))
        check("shot AF stored", rec.events.contains("shotaf ${AfResult(true, LvRect(362, 330, 72, 72))}"), rec.events)
        s.stop(); rec.closed.await(10, TimeUnit.SECONDS); cam.shutdown()
    }

    println("17. Tap-to-shot burst: hold = starttake&point&upperlimit, release = stoptake")
    run {
        val cam = FakeCamera(frames = 1000); val rec = Recorder(); val s = shooting(cam, rec)
        s.start(); rec.live.await(10, TimeUnit.SECONDS)
        s.startBurstAt("0399x0366"); waitUntil { s.phase == Phase.BURST }
        s.stopBurst()
        check("preview", waitUntil { s.phase == Phase.PREVIEW })
        check("starttake&point=…&upperlimit=…, stoptake",
            sent(cam).take(2).let { it[0].startsWith("exec_takemotion.cgi?com=starttake&point=0399x0366&upperlimit=") &&
                it[1] == "exec_takemotion.cgi?com=stoptake" }, sent(cam))
        s.stop(); rec.closed.await(10, TimeUnit.SECONDS); cam.shutdown()
    }

    fun bodyOf(b: ByteArray) = Regex("<value>(.*)</value>").find(b.toString(Charsets.UTF_8))!!.groupValues[1]

    println("18. Into movie from M: exposemovie=M between the takemode set and the desclist")
    run {
        val cam = FakeCamera(frames = 1000, applySets = true); val rec = Recorder(); val s = shooting(cam, rec)
        s.start(); rec.live.await(10, TimeUnit.SECONDS)
        s.setProp("takemode", "movie"); settle(cam)
        check("takemode, exposemovie, desclist", sent(cam) == listOf(SET + "takemode", SET + "exposemovie", DESC), sent(cam))
        check("exposemovie body M, CR LF", cam.postBodies.last().toString(Charsets.UTF_8) ==
            "<?xml version=\"1.0\"?>\r\n<set>\r\n<value>M</value>\r\n</set>\r\n")
        s.setProp("takemode", "movie"); settle(cam)
        check("already movie: no exposemovie again", sent(cam).count { it == SET + "exposemovie" } == 1, sent(cam))
        s.stop(); rec.closed.await(10, TimeUnit.SECONDS); cam.shutdown()
    }

    println("19. From iAuto (not in exposemovie's P A S M): no exposemovie")
    run {
        val cam = FakeCamera(frames = 1000, applySets = true); val rec = Recorder(); val s = shooting(cam, rec)
        s.start(); rec.live.await(10, TimeUnit.SECONDS)
        s.setProp("takemode", "iAuto"); s.setProp("takemode", "movie"); settle(cam)
        check("takemode, desclist, takemode, desclist",
            sent(cam) == listOf(SET + "takemode", DESC, SET + "takemode", DESC), sent(cam))
        s.stop(); rec.closed.await(10, TimeUnit.SECONDS); cam.shutdown()
    }

    println("20. exposemovie refused twice: logged, desclist anyway, no toast, no restart")
    run {
        val cam = FakeCamera(frames = 1000, failSetProp = "exposemovie", failSetPropTimes = 2)
        val rec = Recorder(); val s = shooting(cam, rec)
        s.start(); rec.live.await(10, TimeUnit.SECONDS)
        s.setProp("takemode", "movie"); settle(cam)
        check("takemode, exposemovie x2, desclist",
            sent(cam) == listOf(SET + "takemode", SET + "exposemovie", SET + "exposemovie", DESC), sent(cam))
        check("no failure reported, same stream", rec.events.none { it.startsWith("setfail") } && cam.streamPorts.size == 1, rec.events)
        check("bodies: movie, M, M", cam.postBodies.drop(1).map { bodyOf(it) } == listOf("movie", "M", "M"), cam.postBodies.map { bodyOf(it) })
        s.stop(); rec.closed.await(10, TimeUnit.SECONDS); cam.shutdown()
    }

    println("21. Camera in its own self-timer at start: drivemode set to the first other mode, before Live View")
    run {
        val cam = FakeCamera(frames = 1000, applySets = true)
        cam.setValues["drivemode"] = "customselftimer"
        val rec = Recorder(); val s = shooting(cam, rec)
        s.start(); check("live", rec.live.await(10, TimeUnit.SECONDS))
        val i = cam.requests.indexOf(SET + "drivemode")
        check("set drivemode after takemode, before the desclist and startliveview",
            i > 0 && cam.requests[i - 1] == SET + "takemode" && cam.requests[i + 1] == DESC &&
                cam.requests[i + 2].startsWith("exec_takemisc.cgi?com=startliveview"), cam.requests)
        check("set to normal", bodyOf(cam.postBodies[1]) == "normal", cam.postBodies.map { bodyOf(it) })
        check("the desclist after it reports normal", rec.lastProps["drivemode"]?.value == "normal", rec.lastProps["drivemode"])
        s.stop(); rec.closed.await(10, TimeUnit.SECONDS); cam.shutdown()
    }

    println("22. Camera not in a self-timer mode: no drivemode set at start")
    run {
        val cam = FakeCamera(frames = 1000); val rec = Recorder(); val s = shooting(cam, rec)
        s.start(); rec.live.await(10, TimeUnit.SECONDS)
        check("no set drivemode", cam.requests.none { it == SET + "drivemode" }, cam.requests)
        s.stop(); rec.closed.await(10, TimeUnit.SECONDS); cam.shutdown()
    }

    val BULB_START = "exec_takemotion.cgi?com=starttake&exposuremin=8"
    val STOP_TAKE = "exec_takemotion.cgi?com=stoptake"

    println("23. Live Bulb: hold = starttake&exposuremin=8 (bulbtimelimit); release = stoptake; preview after the writing flag clears")
    run {
        val cam = FakeCamera(frames = 1000, bulbProcessMs = 1500); val rec = Recorder(); val s = shooting(cam, rec)
        s.start(); rec.live.await(10, TimeUnit.SECONDS)
        s.startBulb(); check("BULB", waitUntil { s.phase == Phase.BULB })
        Thread.sleep(600)
        check("starttake&exposuremin=8", sent(cam).firstOrNull() == BULB_START, sent(cam))
        check("stream still running while exposing", cam.requests.none { it.contains("stopliveview") })
        s.stopBulb()
        check("preview", waitUntil { s.phase == Phase.PREVIEW })
        val i = cam.requests.indexOf("exec_takemisc.cgi?com=stopliveview")
        check("stoptake, then stopliveview and getrecview", sent(cam).take(4) ==
            listOf(BULB_START, STOP_TAKE, "exec_takemisc.cgi?com=stopliveview", "exec_takemisc.cgi?com=getrecview"), sent(cam))
        check("waited for the camera (writing cleared before stopliveview)",
            cam.writingClearedAt in 1..cam.stopLiveViewAt && cam.stopLiveViewAt - cam.bulbStoppedAt >= 1400,
            "cleared ${cam.writingClearedAt - cam.bulbStoppedAt} ms, stopliveview ${cam.stopLiveViewAt - cam.bulbStoppedAt} ms after stoptake")
        s.stop(); rec.closed.await(10, TimeUnit.SECONDS); cam.shutdown()
    }

    println("24. Live Bulb, camera without the writing flag: waits for the frames to resume")
    run {
        val cam = FakeCamera(frames = 1000, bulbProcessMs = 2500, bulbFlag = false); val rec = Recorder(); val s = shooting(cam, rec)
        s.start(); rec.live.await(10, TimeUnit.SECONDS)
        s.startBulb(); waitUntil { s.phase == Phase.BULB }; Thread.sleep(300)
        s.stopBulb()
        check("preview", waitUntil { s.phase == Phase.PREVIEW })
        check("stopliveview after the silence ended", cam.stopLiveViewAt - cam.bulbStoppedAt >= 2400,
            "${cam.stopLiveViewAt - cam.bulbStoppedAt} ms")
        s.stop(); rec.closed.await(10, TimeUnit.SECONDS); cam.shutdown()
    }

    println("25. Live Bulb: leaving during the exposure sends stoptake before stopliveview")
    run {
        val cam = FakeCamera(frames = 1000); val rec = Recorder(); val s = shooting(cam, rec)
        s.start(); rec.live.await(10, TimeUnit.SECONDS)
        s.startBulb(); waitUntil { s.phase == Phase.BULB }; settle(cam)
        val n = cam.requests.size
        s.stop(); rec.closed.await(10, TimeUnit.SECONDS)
        check("stoptake, stopliveview", cam.requests.drop(n).take(2) == listOf(STOP_TAKE, "exec_takemisc.cgi?com=stopliveview"),
            cam.requests.drop(n))
        cam.shutdown()
    }

    val COMP_START = "exec_takemotion.cgi?com=starttake&exposuremin=180"
    val SET_SPEED = SET + "shutspeedvalue"

    println("26. Live Composite: reference, start, stop (expnum), preview after the writing flag")
    run {
        val cam = FakeCamera(frames = 1000, bulbProcessMs = 800, expNum = 39); val rec = Recorder(); val s = shooting(cam, rec)
        s.start(); rec.live.await(10, TimeUnit.SECONDS)
        s.startCompReference("10\"")
        check("ready", waitUntil { s.phase == Phase.COMP_READY })
        check("phases: reference, then ready", rec.phases.takeLast(2) == listOf(Phase.COMP_REFERENCE, Phase.COMP_READY), rec.phases)
        check("starttake&exposuremin=180 (not bulbtimelimit)", sent(cam) == listOf(COMP_START), sent(cam))
        s.startComposite()
        check("compositing", waitUntil { s.phase == Phase.BULB })
        Thread.sleep(400)
        check("the same starttake again, stream still running", sent(cam) == listOf(COMP_START, COMP_START), sent(cam))
        s.stopBulb()
        check("preview", waitUntil { s.phase == Phase.PREVIEW })
        check("stoptake, stopliveview, getrecview", sent(cam).drop(2).take(3) ==
            listOf(STOP_TAKE, "exec_takemisc.cgi?com=stopliveview", "exec_takemisc.cgi?com=getrecview"), sent(cam))
        check("expnum reported", "composite 39" in rec.events, rec.events)
        check("waited for the write", cam.writingClearedAt in 1..cam.stopLiveViewAt)
        s.stop(); rec.closed.await(10, TimeUnit.SECONDS); cam.shutdown()
    }

    println("27. Live Composite ready, Back: the earlier speed, then livecomp again; nothing saved")
    run {
        val cam = FakeCamera(frames = 1000); val rec = Recorder(); val s = shooting(cam, rec)
        s.start(); rec.live.await(10, TimeUnit.SECONDS)
        s.startCompReference("10\""); waitUntil { s.phase == Phase.COMP_READY }
        val bodies = cam.postBodies.size
        s.abortComposite("10\"")
        check("back in Live View", waitUntil { s.phase == Phase.LIVE && cam.requests.last().contains("desclist") })
        check("set speed twice, then desclist", sent(cam).drop(1) == listOf(SET_SPEED, SET_SPEED, DESC), sent(cam))
        check("10\", then livecomp", cam.postBodies.drop(bodies).map { bodyOf(it) } == listOf("10\"", "livecomp"),
            cam.postBodies.map { bodyOf(it) })
        check("no stoptake, no getrecview", sent(cam).none { it.contains("stoptake") || it.contains("getrecview") })
        s.stop(); rec.closed.await(10, TimeUnit.SECONDS); cam.shutdown()
    }

    println("28. Live Composite ready: aperture keeps the reference, another speed drops it")
    run {
        val cam = FakeCamera(frames = 1000); val rec = Recorder(); val s = shooting(cam, rec)
        s.start(); rec.live.await(10, TimeUnit.SECONDS)
        s.startCompReference("10\""); waitUntil { s.phase == Phase.COMP_READY }
        s.setProp("focalvalue", "8.0"); settle(cam)
        check("still ready after focalvalue", s.phase == Phase.COMP_READY, s.phase)
        s.setProp("shutspeedvalue", "4\""); settle(cam)
        check("Live View after another speed", waitUntil { s.phase == Phase.LIVE }, s.phase)
        s.stop(); rec.closed.await(10, TimeUnit.SECONDS); cam.shutdown()
    }

    println("29. Live Composite ready: tap-to-focus works")
    run {
        val cam = FakeCamera(frames = 1000); val rec = Recorder(); val s = shooting(cam, rec)
        s.start(); rec.live.await(10, TimeUnit.SECONDS)
        s.startCompReference("10\""); waitUntil { s.phase == Phase.COMP_READY }
        s.assignAfFrame("0320x0240"); settle(cam)
        check("assignafframe sent", sent(cam).any { it.startsWith("exec_takemotion.cgi?com=assignafframe") }, sent(cam))
        s.stop(); rec.closed.await(10, TimeUnit.SECONDS); cam.shutdown()
    }

    println("30. Live Composite: leaving when ready drops the reference (no stoptake)")
    run {
        val cam = FakeCamera(frames = 1000); val rec = Recorder(); val s = shooting(cam, rec)
        s.start(); rec.live.await(10, TimeUnit.SECONDS)
        s.startCompReference("10\""); waitUntil { s.phase == Phase.COMP_READY }; settle(cam)
        val n = cam.requests.size; val bodies = cam.postBodies.size
        s.stop(); rec.closed.await(10, TimeUnit.SECONDS)
        check("releaseafframe?, set speed twice, then stopliveview", cam.requests.drop(n).filter { !it.contains("releaseafframe") }.take(3) ==
            listOf(SET_SPEED, SET_SPEED, "exec_takemisc.cgi?com=stopliveview"), cam.requests.drop(n))
        check("10\", then livecomp", cam.postBodies.drop(bodies).map { bodyOf(it) } == listOf("10\"", "livecomp"))
        check("no stoptake", cam.requests.drop(n).none { it.contains("stoptake") })
        cam.shutdown()
    }

    println(if (failures == 0) "ALL PASSED" else "$failures FAILED")
    if (failures != 0) System.exit(1)
}
