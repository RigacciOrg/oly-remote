// Protocol tests that run on a desktop JVM, no phone or camera needed.
// See run.sh. Checks the XML parsers and helpers against real camera replies.
import org.rigacci.olyremote.opc.*
import java.io.File
import java.util.Date
import java.util.TimeZone

/** Splits a captured HTTP reply into (status code, content type, body). */
fun dump(name: String): Triple<Int, String?, ByteArray> {
    val raw = File(RESP, name).readBytes()
    val sep = String(raw, Charsets.ISO_8859_1).indexOf("\r\n\r\n")
    val head = String(raw, 0, sep, Charsets.ISO_8859_1).split("\r\n")
    val code = head[0].split(" ")[1].toInt()
    val type = head.firstOrNull { it.lowercase().startsWith("content-type:") }?.substringAfter(":")?.trim()
    return Triple(code, type, raw.copyOfRange(sep + 4, raw.size))
}

/** Folder with the captured camera replies (*.dump), from the command line. */
lateinit var RESP: File

var failures = 0
fun check(label: String, cond: Boolean, detail: Any? = null) {
    println((if (cond) "  ok   " else "  FAIL ") + label + (if (detail != null) "  -> $detail" else ""))
    if (!cond) failures++
}

fun main(args: Array<String>) {
    RESP = File(args.getOrElse(0) { "responses" })
    OpcLog.sink = { _, _ -> }

    val ci = parseCamInfo(parseXml("caminfo", dump("get_caminfo.dump").third, "caminfo"))
    check("caminfo model", ci.model == "E-M10MarkIV", ci.model)
    check("caminfo serials (nested in SerialNumberList)", ci.serials == listOf("BJGA99719", "AC4627337"), ci.serials)
    check("caminfo extras kept", ci.extras["GetRawImageSupport"] == "available" && "Func1" in ci.extras, ci.extras.keys)

    check("connectmode", parseConnectMode(parseXml("cm", dump("get_connectmode.dump").third, "connectmode")) == "private")

    val cl = CommandList.parse(parseXml("cl", dump("get_commandlist.dump").third, "oishare"))
    val caps = Capabilities(cl)
    check("commandlist version", cl.version == "4.50", cl.version)
    check("no mandatory command missing", caps.missingMandatory.isEmpty(), caps.missingMandatory)
    for (c in OpcCommands.MANDATORY) check("has $c", cl.has(c))
    check("zoom ctrl", caps.canZoom)
    check("set_utctimediff (cmd2 directly inside cmd1)", caps.canSyncTime)
    check("tap to take", caps.canTapToTake)
    check("tap to focus", caps.canTapToFocus)
    for (p in listOf("takemode", "drivemode", "isospeedvalue", "shutspeedvalue", "focalvalue", "wbvalue", "expcomp"))
        check("can set $p", caps.canSet(p))
    check("can set 'artfilter ' (trailing space trimmed)", caps.canSet("artfilter"))
    check("unknown command absent", !cl.has(OpcCommand("exec_takemisc", "com", "nosuchthing")))
    check("path must follow nesting", !cl.has(OpcCommand("switch_cammode", "rec")))
    check("set_camprop is POST", cl.method("set_camprop") == "post")
    check("lvqty values", caps.lvqtyValues == listOf("0320x0240", "0640x0480", "0800x0600", "1024x0768", "1280x0960"), caps.lvqtyValues)
    check("command display", OpcCommands.MODE_REC_LVQTY.toString() == "switch_cammode.cgi?mode=rec&lvqty", OpcCommands.MODE_REC_LVQTY)

    check("lvqty: preferred present", chooseLvqty(caps.lvqtyValues) == "0640x0480")
    check("lvqty: largest below", chooseLvqty(listOf("0320x0240", "0480x0360", "0800x0600")) == "0480x0360")
    check("lvqty: none below -> smallest above", chooseLvqty(listOf("1280x0960", "0800x0600")) == "0800x0600")
    check("lvqty: empty -> preferred", chooseLvqty(emptyList()) == "0640x0480")

    val dl = parseDescList(parseXml("dl", dump("get_camprop.desc.desclist.dump").third, "desclist"))
    check("desclist shutspeedvalue", dl["shutspeedvalue"]?.let { !it.readOnly && it.value == "2.5\"" && it.values.size == 58 } == true,
        dl["shutspeedvalue"]?.let { "${it.value} ${it.values.size}" })
    check("desclist takemode", dl["takemode"]?.value == "M" && dl["takemode"]?.values?.size == 8)
    check("desclist read-only attribute", dl["touchactiveframe"]?.readOnly == true)
    check("desclist one-value expcomp", dl["expcomp"]?.values == listOf("0.0"))
    check("desclist wbvalue", dl["wbvalue"]?.values?.first() == "0" && dl["wbvalue"]?.value == "0")
    check("desclist covers all 7 widgets",
        listOf("isospeedvalue", "shutspeedvalue", "focalvalue", "wbvalue", "expcomp", "drivemode", "takemode").all { it in dl })

    val fl = parseFuncIdList(parseXml("fl", dump("exec_takemisc.startliveview.dump").third, "funcidlist"))
    check("funcidlist", fl.size == 20 && "zoominfo" in fl && "wbvalue" in fl, fl.size)

    // set_camprop's reply: XML but labelled www/unknown.
    val (code, type, body) = dump("set_camprop.takemode.p.dump")
    check("set_camprop reply is XML despite $type", code == 200 && parseXml("sc", body, "response").tagName == "response")

    val sample = File(RESP, "set_camprop-set-takemode-p-post.xml").readBytes()
    check("POST body identical to capture", OpcRequests.setPropBody("P").contentEquals(sample), "${sample.size} bytes")

    val rome = TimeZone.getTimeZone("Europe/Rome")
    val t = Date(1764800700000L)   // 2025-12-03 22:25:00 UTC
    check("utctime winter", OpcRequests.utcTimeDiff(t, rome) == "set_utctimediff.cgi?utctime=20251203T222500&diff=+0100", OpcRequests.utcTimeDiff(t, rome))
    val summer = Date(1751577900000L) // 2025-07-03 21:25:00 UTC
    check("utctime summer (DST)", OpcRequests.utcTimeDiff(summer, rome).endsWith("utctime=20250703T212500&diff=+0200"), OpcRequests.utcTimeDiff(summer, rome))
    check("utctime negative offset", OpcRequests.utcTimeDiff(t, TimeZone.getTimeZone("America/New_York")).endsWith("diff=-0500"))

    var notXml = false
    try { parseXml("x", ByteArray(0), "desclist") } catch (e: OpcProtocolException) { notXml = true }
    check("empty body rejected when XML expected", notXml)
    var wrongRoot = false
    try { parseXml("x", dump("get_connectmode.dump").third, "desclist") } catch (e: OpcProtocolException) { wrongRoot = true }
    check("wrong root rejected", wrongRoot)

    println(if (failures == 0) "ALL PASSED" else "$failures FAILED")
}
