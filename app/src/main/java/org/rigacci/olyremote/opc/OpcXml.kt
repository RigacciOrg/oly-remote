package org.rigacci.olyremote.opc

import org.w3c.dom.Element
import org.w3c.dom.Node
import org.xml.sax.ErrorHandler
import org.xml.sax.SAXParseException
import javax.xml.parsers.DocumentBuilderFactory

/*
 * Parsers for the XML replies of the camera. They use the DOM parser shipped with
 * both Android and the JDK: the replies are small (the largest, the command list,
 * is about 8 KB), so a tree is simpler than a pull parser.
 */

/** Parses [body] as XML and checks the root element name. */
/**
 * The camera's error code in a reply, e.g. `<errorcode>3001</errorcode>` (sent
 * with HTTP 520 by set_camprop), or null. Lenient on purpose: replies to
 * set_camprop are `www/unknown` and need not be well-formed XML.
 */
fun parseErrorCode(body: ByteArray): String? =
    Regex("""<errorcode>\s*([^<]*?)\s*</errorcode>""").find(String(body, Charsets.ISO_8859_1))?.groupValues?.get(1)

fun parseXml(command: String, body: ByteArray, expectedRoot: String): Element {
    val root = try {
        val builder = DocumentBuilderFactory.newInstance().newDocumentBuilder()
        builder.setErrorHandler(QuietErrors)   // report through our exception, not stderr
        builder.parse(body.inputStream()).documentElement
    } catch (e: Exception) {
        throw OpcProtocolException("$command: reply is not XML", e)
    }
    if (root.tagName != expectedRoot) {
        throw OpcProtocolException("$command: expected <$expectedRoot>, got <${root.tagName}>")
    }
    return root
}

private object QuietErrors : ErrorHandler {
    override fun warning(e: SAXParseException) {}
    override fun error(e: SAXParseException) { throw e }
    override fun fatalError(e: SAXParseException) { throw e }
}

/** Direct child elements, in document order. */
fun Element.childElements(): List<Element> {
    val out = ArrayList<Element>()
    var n: Node? = firstChild
    while (n != null) {
        if (n is Element) out += n
        n = n.nextSibling
    }
    return out
}

/** Trimmed text of the first direct child element called [name], or null. */
fun Element.childText(name: String): String? =
    childElements().firstOrNull { it.tagName == name }?.textContent?.trim()

/** All descendant elements (depth first), excluding this one. */
private fun Element.descendants(): Sequence<Element> = sequence {
    for (child in childElements()) {
        yield(child)
        yieldAll(child.descendants())
    }
}

// ---- get_caminfo.cgi --------------------------------------------------------

/**
 * Camera identity from get_caminfo.cgi. In the E-M10 Mark IV reply the serial
 * numbers sit inside <SerialNumberList>, so Serial1, Serial2, ... are collected
 * wherever they appear. Every other leaf element goes into [extras].
 */
data class CameraInfo(
    val model: String?,
    val serials: List<String>,
    val extras: Map<String, String>,
)

fun parseCamInfo(root: Element): CameraInfo {
    var model: String? = null
    val serials = ArrayList<Pair<Int, String>>()
    val extras = LinkedHashMap<String, String>()
    val serialRe = Regex("Serial(\\d+)")
    for (e in root.descendants()) {
        if (e.childElements().isNotEmpty()) continue        // only leaf elements
        val text = e.textContent.trim()
        val m = serialRe.matchEntire(e.tagName)
        when {
            e.tagName == "model" -> model = text
            m != null -> serials += m.groupValues[1].toInt() to text
            else -> extras[e.tagName] = text
        }
    }
    return CameraInfo(model, serials.sortedBy { it.first }.map { it.second }, extras)
}

// ---- get_connectmode.cgi ----------------------------------------------------

/** The text of <connectmode>, e.g. "private" or "OPC". */
fun parseConnectMode(root: Element): String = root.textContent.trim()

// ---- get_camprop.cgi?com=desc&propname=desclist -----------------------------

/**
 * One <desc> of the property description list.
 *
 * @param readOnly true for <attribute>get</attribute>; false for "getset"
 * @param value the current <value>, if present
 * @param values the <enum> values, in camera order (empty if there is no <enum>)
 */
data class PropDesc(
    val name: String,
    val readOnly: Boolean,
    val value: String?,
    val values: List<String>,
)

fun parseDescList(root: Element): Map<String, PropDesc> {
    val out = LinkedHashMap<String, PropDesc>()
    for (desc in root.childElements()) {
        if (desc.tagName != "desc") continue
        val name = desc.childText("propname") ?: continue
        val attribute = desc.childText("attribute").orEmpty()
        out[name] = PropDesc(
            name = name,
            readOnly = !attribute.contains("set"),
            value = desc.childText("value"),
            values = desc.childText("enum")?.split(Regex("\\s+"))?.filter { it.isNotEmpty() }.orEmpty(),
        )
    }
    return out
}

// ---- exec_takemisc.cgi?com=startliveview ------------------------------------

/** Names announced in <funcidlist>: the items carried in the RTP extension header. */
fun parseFuncIdList(root: Element): List<String> =
    root.childElements().filter { it.tagName == "funcid" }.map { it.getAttribute("name").trim() }
