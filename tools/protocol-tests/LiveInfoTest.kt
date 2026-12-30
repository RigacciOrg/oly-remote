// Tests of the RTP extension-header decoder (opc/LiveInfo.kt) on headers captured
// from a real stream (rtp-extension-samples.txt), plus edge cases. Plain JVM, see run.sh.
import org.rigacci.olyremote.opc.*
import java.io.File

private var failures = 0
private fun check(what: String, ok: Boolean, detail: Any? = null) {
    if (ok) println("  ok   $what") else { failures++; println("  FAIL $what ${detail ?: ""}") }
}

private fun hex(s: String) = ByteArray(s.length / 2) { s.substring(2 * it, 2 * it + 2).toInt(16).toByte() }

/** One field: id, data as 16-bit words. */
private fun field(id: Int, vararg words: Int): ByteArray {
    val b = ByteArray(4 + words.size * 2)
    b[0] = (id shr 8).toByte(); b[1] = id.toByte(); b[2] = 0; b[3] = (words.size / 2).toByte()
    words.forEachIndexed { i, w -> b[4 + 2 * i] = (w shr 8).toByte(); b[5 + 2 * i] = w.toByte() }
    return b
}
private fun header(vararg fields: ByteArray) = fields.fold(ByteArray(0)) { a, f -> a + f }

fun main(args: Array<String>) {
    val samples = File(args.getOrElse(0) { "rtp-extension-samples.txt" }).readLines()
        .filter { it.isNotBlank() && !it.startsWith("#") }.map { hex(it.substringAfter(' ').trim()) }

    println("Captured stream: first frame reports every field")
    val logged = mutableListOf<String>()
    val d = LiveInfoDecoder { id, name, _ -> logged += "$id $name" }
    val a = d.decode(samples[0])!!
    check("maxtakenum 3880", a.maxTakeNum == 3880, a.maxTakeNum)
    check("speed 60\" .. 16000, current 6 (1/6 s)", a.shutSpeed == ShutSpeedInfo("60\"", "16000", "6"), a.shutSpeed)
    check("f-number F22 .. F3.5, current 5.6 (sent x10)", a.focal == FocalInfo("22", "3.5", "5.6"), a.focal)
    check("expcomp +5.0 .. -5.0, current 0.0", a.expComp == ExpCompInfo("+5.0", "-5.0", "0.0"), a.expComp)
    check("wb 0 (Auto)", a.wb == "0", a.wb)
    check("ISO 200, manual, no warning", a.iso == IsoInfo("200", auto = false, extendedWarning = false), a.iso)
    check("no exposure warnings", a.expWarning == ExpWarning(false, false), a.expWarning)
    check("focus S-AF", a.focusMode == "S-AF", a.focusMode)
    check("zoom: motorized 14-42 mm at 14, no digital", a.zoom == ZoomInfo(true, 14, 14, 42, 0), a.zoom)
    check("max movie 15350 s (4:15:50)", a.maxMovieSeconds == 15350L, a.maxMovieSeconds)
    check("af frame: not performed", a.afFrame == AfFrameInfo(0, 0, 0, 0, 0), a.afFrame)
    check("framesize (ID 1) and unknown IDs not reported", logged.none { it.startsWith("1 ") || it.startsWith("26 ") }, logged)

    println("Same frame again: nothing changed")
    check("null", d.decode(samples[0]) == null)

    println("t=7.8 s: only speed and f-number changed")
    val b = d.decode(samples[1])!!
    check("speed: fastest 4000, current 1\" (sent as 10/10)", b.shutSpeed == ShutSpeedInfo("60\"", "4000", "1\""), b.shutSpeed)
    check("f-number current 14", b.focal?.current == "14", b.focal)
    check("the rest unchanged (null)", b.iso == null && b.zoom == null && b.wb == null && b.maxTakeNum == null)

    println("t=20.4 s: 1/125, F3.5, exposure warning")
    val c = d.decode(samples[2])!!
    check("speed current 125", c.shutSpeed?.current == "125", c.shutSpeed)
    check("f-number current 3.5", c.focal?.current == "3.5", c.focal)
    check("exposure warning on, meter off (two 16-bit words)", c.expWarning == ExpWarning(true, false), c.expWarning)

    println("Live modes: ID 8 current speed as a code in numerator and denominator")
    fun speedOf(num: Int, den: Int) =
        LiveInfoDecoder().decode(header(field(8, 0x003c, 0x0001, 0x0001, 0x0fa0, num, den)))?.shutSpeed
    check("captured 0001/00a0 -> 160", speedOf(0x0001, 0x00a0)?.current == "160", speedOf(0x0001, 0x00a0))
    check("captured fffe/fffe -> livebulb (not 1\")", speedOf(0xfffe, 0xfffe)?.current == "livebulb", speedOf(0xfffe, 0xfffe))
    check("captured fffd/fffd -> livetime", speedOf(0xfffd, 0xfffd)?.current == "livetime", speedOf(0xfffd, 0xfffd))
    check("captured fffb/fffb -> livecomp", speedOf(0xfffb, 0xfffb)?.current == "livecomp", speedOf(0xfffb, 0xfffb))
    check("unknown fffc/fffc -> null (the setting is shown)", speedOf(0xfffc, 0xfffc)?.current == null, speedOf(0xfffc, 0xfffc))
    check("slowest/fastest still decoded", speedOf(0xfffe, 0xfffe)?.let { it.slowest == "60\"" && it.fastest == "4000" } == true)
    check("1/1 is still 1\"", speedOf(1, 1)?.current == "1\"", speedOf(1, 1))

    println("nrimage (ID 20), captured in Live Composite: 0001 0000 while the reference is held")
    val nr = LiveInfoDecoder()
    check("held", nr.decode(header(field(20, 0x0001, 0x0000)))?.nrImage == true)
    check("dropped", nr.decode(header(field(20, 0x0000, 0x0000)))?.nrImage == false)
    check("Live Composite liveaddinfo (2 words, zero): ignored", LiveInfoDecoder().decode(header(field(15, 0, 0)))?.liveUpdate == null)

    println("liveaddinfo (ID 15), captured in Live Time: 0018 000N 01f4 0000")
    val lt = LiveInfoDecoder()
    val first = lt.decode(header(field(15, 0x0018, 0x0001, 0x01f4, 0x0000)))?.liveUpdate
    check("update 1 of 24, every 500 ms", first == LiveUpdateInfo(24, 1, 500), first)
    check("not exhausted", first?.exhausted == false)
    val last = lt.decode(header(field(15, 0x0018, 0x0018, 0x01f4, 0x0000)))?.liveUpdate
    check("update 24 of 24: display paused", last?.exhausted == true, last)
    check("same value again: unchanged", lt.decode(header(field(15, 0x0018, 0x0018, 0x01f4, 0x0000))) == null)

    println("reset(): a new stream reports everything again")
    d.reset()
    check("all fields back", d.decode(samples[2])?.zoom != null)

    println("Labels")
    check("shutter 4/1 -> 4\"", shutterLabel(4, 1) == "4\"")
    check("shutter 13/10 -> 1.3\"", shutterLabel(13, 10) == "1.3\"")
    check("shutter 32/10 and 16/5 -> 3.2\"", shutterLabel(32, 10) == "3.2\"" && shutterLabel(16, 5) == "3.2\"")
    check("shutter 10/25 and 2/5 -> 2.5 (1/2.5 s)", shutterLabel(10, 25) == "2.5" && shutterLabel(2, 5) == "2.5")
    check("shutter 1/8 and 10/80 -> 8", shutterLabel(1, 8) == "8" && shutterLabel(10, 80) == "8")
    check("shutter 1/3 -> 3, 1/13 -> 13", shutterLabel(1, 3) == "3" && shutterLabel(1, 13) == "13")
    check("shutter off-list 1/7 -> 7", shutterLabel(1, 7) == "7", shutterLabel(1, 7))
    check("seconds of 60\", 2.5, 125, livebulb", shutterSeconds("60\"") == 60.0 && shutterSeconds("2.5") == 0.4 &&
        shutterSeconds("125") == 1.0 / 125 && shutterSeconds("livebulb") == null)
    check("F 18 -> 1.8, 100 -> 10, 105 -> 10.5, 0 -> null",
        fNumberLabel(18) == "1.8" && fNumberLabel(100) == "10" && fNumberLabel(105) == "10.5" && fNumberLabel(0) == null)
    check("EV 3 -> +0.3, -17 -> -1.7, -3 -> -0.3", expCompLabel(3) == "+0.3" && expCompLabel(-17) == "-1.7" && expCompLabel(-3) == "-0.3")

    println("Edge cases (synthetic)")
    val e = LiveInfoDecoder()
    val low = e.decode(header(field(12, 0, 0xFFFE, 1, 0, 0, 1)))!!
    check("ISO 0xFFFE -> LOW, auto, extended warning", low.iso == IsoInfo("LOW", auto = true, extendedWarning = true), low.iso)
    check("focus 1 -> C-AF, 2 and 7 -> MF, 9 -> \"\"",
        LiveInfoDecoder().decode(field(17, 1, 0))!!.focusMode == "C-AF" &&
            LiveInfoDecoder().decode(field(17, 2, 0))!!.focusMode == "MF" &&
            LiveInfoDecoder().decode(field(17, 7, 0))!!.focusMode == "MF" &&
            LiveInfoDecoder().decode(field(17, 9, 0))!!.focusMode == "")
    check("ID 106 used when 19 is absent (first 32-bit word)",
        LiveInfoDecoder().decode(field(106, 0, 3600, 0, 0))!!.maxMovieSeconds == 3600L)
    check("ID 19 wins over 106",
        LiveInfoDecoder().decode(header(field(19, 0, 100, 0, 0), field(106, 0, 3600, 0, 0)))!!.maxMovieSeconds == 100L)
    check("AF succeeded with its frame", LiveInfoDecoder().decode(field(2, 0, 1, 0, 100, 0, 80, 0, 40, 0, 30))!!.afFrame
        ?.let { it.succeeded && it.x == 100 && it.height == 30 } == true)
    check("mntmediainfo 0x22 -> writing (Live Bulb), 0x02 -> not",
        LiveInfoDecoder().decode(field(3, 0, 0x22))!!.mediaWriting == true &&
            LiveInfoDecoder().decode(field(3, 0, 0x02))!!.mediaWriting == false)
    check("captured stream: not writing", LiveInfoDecoder().decode(samples[0])!!.mediaWriting == false,
        LiveInfoDecoder().decode(samples[0])!!.mediaWriting)
    val trunc = samples[0].copyOf(samples[0].size - 3)
    check("truncated header: no exception, earlier fields kept", LiveInfoDecoder().decode(trunc)?.maxTakeNum == 3880)
    check("empty header: null", LiveInfoDecoder().decode(ByteArray(0)) == null)

    println("Cost per frame (captured headers, change detection only)")
    val perf = LiveInfoDecoder()
    val n = 3_000_000
    var t0 = System.nanoTime()
    for (k in 0 until n) perf.decode(samples[k % 3])   // a change on every frame: worst case
    val worst = (System.nanoTime() - t0) / n.toDouble()
    t0 = System.nanoTime()
    for (k in 0 until n) perf.decode(samples[2])       // nothing changes: the usual case
    val usual = (System.nanoTime() - t0) / n.toDouble()
    println("  %.0f ns/frame when fields change every frame, %.0f ns/frame when nothing changes".format(worst, usual))

    println(if (failures == 0) "ALL PASSED" else "$failures FAILED")
    if (failures != 0) System.exit(1)
}
