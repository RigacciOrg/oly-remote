package org.rigacci.olyremote.opc

import org.w3c.dom.Element

/**
 * A command the camera may support, as a path through get_commandlist.cgi:
 * the <cgi name> followed by the `name` attributes of the nested cmdN / paramN
 * elements. For example switch_cammode.cgi?mode=rec&lvqty=... is
 *
 *   <cgi name="switch_cammode"><http_method type="get">
 *     <cmd1 name="mode"><param1 name="rec"><cmd2 name="lvqty">...
 *
 * i.e. OpcCommand("switch_cammode", "mode", "rec", "lvqty"). Nesting does not
 * always alternate cmd/param (set_utctimediff has cmd2 directly inside cmd1), so
 * the path only lists names, whatever the element.
 */
class OpcCommand(val cgi: String, vararg val path: String) {
    /** Human-readable form for messages, e.g. "switch_cammode.cgi?mode=rec&lvqty". */
    override fun toString(): String {
        val pairs = path.toList().chunked(2).joinToString("&") { it.joinToString("=") }
        return if (pairs.isEmpty()) "$cgi.cgi" else "$cgi.cgi?$pairs"
    }
}

/** Parsed reply of get_commandlist.cgi (root element <oishare>). */
class CommandList(private val cgis: Map<String, Element>, val version: String?) {

    fun has(cmd: OpcCommand): Boolean = node(cmd.cgi, cmd.path) != null

    /** HTTP method declared for a cgi ("get" / "post"), or null. */
    fun method(cgi: String): String? =
        cgis[cgi]?.childElements()?.firstOrNull { it.tagName == "http_method" }?.getAttribute("type")

    /** Names of the elements nested directly under a node, e.g. the lvqty values. */
    fun valuesOf(cmd: OpcCommand): List<String> =
        node(cmd.cgi, cmd.path)?.childElements()
            ?.filter { isCmdOrParam(it) }
            ?.map { it.getAttribute("name").trim() }
            ?.filter { it.isNotEmpty() }
            .orEmpty()

    private fun node(cgi: String, path: Array<out String>): Element? {
        val c = cgis[cgi] ?: return null
        // The tree below a cgi starts inside its <http_method>.
        var level: List<Element> = c.childElements().filter { it.tagName == "http_method" }
        var found: Element = c
        for (segment in path) {
            found = level.flatMap { it.childElements() }
                .firstOrNull { isCmdOrParam(it) && it.getAttribute("name").trim() == segment }
                ?: return null
            level = listOf(found)
        }
        return found
    }

    private fun isCmdOrParam(e: Element) = e.tagName.startsWith("cmd") || e.tagName.startsWith("param")

    companion object {
        fun parse(root: Element): CommandList {
            val cgis = LinkedHashMap<String, Element>()
            for (e in root.childElements()) {
                if (e.tagName == "cgi") cgis[e.getAttribute("name").trim()] = e
            }
            return CommandList(cgis, root.childText("version"))
        }
    }
}

/** The commands this app relies on, as paths in the command list. */
object OpcCommands {
    // Mandatory: without them there is no Live View.
    val START_LIVEVIEW = OpcCommand("exec_takemisc", "com", "startliveview", "port")
    val STOP_LIVEVIEW = OpcCommand("exec_takemisc", "com", "stopliveview")
    val START_TAKE = OpcCommand("exec_takemotion", "com", "starttake")
    val DESCLIST = OpcCommand("get_camprop", "com", "desc", "propname", "desclist")
    val MODE_PLAY = OpcCommand("switch_cammode", "mode", "play")
    val MODE_REC_LVQTY = OpcCommand("switch_cammode", "mode", "rec", "lvqty")

    val MANDATORY = listOf(START_LIVEVIEW, STOP_LIVEVIEW, START_TAKE, DESCLIST, MODE_PLAY, MODE_REC_LVQTY)

    // Optional: each disables a function or widget when missing.
    fun setProp(propname: String) = OpcCommand("set_camprop", "com", "set", "propname", propname)
    val ZOOM_WIDE = OpcCommand("exec_takemisc", "com", "ctrlzoom", "move", "widemove")
    val ZOOM_TELE = OpcCommand("exec_takemisc", "com", "ctrlzoom", "move", "telemove")
    val ZOOM_OFF = OpcCommand("exec_takemisc", "com", "ctrlzoom", "move", "off")
    val SET_UTC_TIME_DIFF = OpcCommand("set_utctimediff", "utctime", "diff")
    val TAP_TO_TAKE = OpcCommand("exec_takemotion", "com", "starttake", "point")
    val TAP_TO_FOCUS = OpcCommand("exec_takemotion", "com", "assignafframe", "point")
    val STOP_TAKE = OpcCommand("exec_takemotion", "com", "stoptake")
    val START_MOVIE = OpcCommand("exec_takemotion", "com", "startmovietake")
    val STOP_MOVIE = OpcCommand("exec_takemotion", "com", "stopmovietake")
    val GET_REC_VIEW = OpcCommand("exec_takemisc", "com", "getrecview")
    /** Listed under starttake -> point, though OI.Share sends it without point. */
    val BURST_UPPER_LIMIT = OpcCommand("exec_takemotion", "com", "starttake", "point", "upperlimit")
}

/** What this camera can do, derived once from its command list. */
class Capabilities(private val list: CommandList) {
    /** <version> of the command list, e.g. "4.50" (shown in the debug log header). */
    val commandListVersion: String? = list.version

    val missingMandatory: List<OpcCommand> = OpcCommands.MANDATORY.filterNot { list.has(it) }

    val canZoom: Boolean = listOf(OpcCommands.ZOOM_WIDE, OpcCommands.ZOOM_TELE, OpcCommands.ZOOM_OFF).all { list.has(it) }
    val canSyncTime: Boolean = list.has(OpcCommands.SET_UTC_TIME_DIFF)
    val canTapToTake: Boolean = list.has(OpcCommands.TAP_TO_TAKE)
    val canTapToFocus: Boolean = list.has(OpcCommands.TAP_TO_FOCUS)
    /** Burst needs stoptake to end it. */
    val canBurst: Boolean = list.has(OpcCommands.STOP_TAKE)
    val canBurstUpperLimit: Boolean = list.has(OpcCommands.BURST_UPPER_LIMIT)
    val canRecordMovie: Boolean = list.has(OpcCommands.START_MOVIE) && list.has(OpcCommands.STOP_MOVIE)
    val canGetRecView: Boolean = list.has(OpcCommands.GET_REC_VIEW)

    /** Whether set_camprop.cgi?com=set&propname=[propname] is supported. */
    fun canSet(propname: String): Boolean = list.has(OpcCommands.setProp(propname))

    /** Live View sizes offered by the camera, e.g. "0640x0480". */
    val lvqtyValues: List<String> = list.valuesOf(OpcCommands.MODE_REC_LVQTY)
}

/**
 * Picks the Live View size: [preferred] if offered; otherwise the largest one
 * below it; otherwise the smallest one above it. Unparsable entries are ignored.
 */
fun chooseLvqty(offered: List<String>, preferred: String = "0640x0480"): String {
    if (preferred in offered) return preferred
    fun area(s: String): Long? {
        val m = Regex("(\\d+)x(\\d+)").matchEntire(s) ?: return null
        return m.groupValues[1].toLong() * m.groupValues[2].toLong()
    }
    val target = area(preferred) ?: 0L
    val sized = offered.mapNotNull { s -> area(s)?.let { s to it } }
    return sized.filter { it.second < target }.maxByOrNull { it.second }?.first
        ?: sized.minByOrNull { it.second }?.first
        ?: preferred
}
