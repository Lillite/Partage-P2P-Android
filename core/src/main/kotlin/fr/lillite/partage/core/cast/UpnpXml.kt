package fr.lillite.partage.core.cast

import org.w3c.dom.Element
import org.w3c.dom.Node

/**
 * LG-12: the XML of UPnP devices, read safely: a document with a DOCTYPE is refused before
 * parsing (no entities, no outside files), names are compared without their namespace prefix.
 */
internal object UpnpXml {
    fun parse(text: String): Element {
        require(!text.contains("<!DOCTYPE", ignoreCase = true)) { "XML avec DOCTYPE refusé" }
        val f = javax.xml.parsers.DocumentBuilderFactory.newInstance()
        f.isNamespaceAware = true
        f.isExpandEntityReferences = false
        runCatching { f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
        runCatching { f.setFeature(javax.xml.XMLConstants.FEATURE_SECURE_PROCESSING, true) }
        return f.newDocumentBuilder().parse(org.xml.sax.InputSource(java.io.StringReader(text))).documentElement
    }

    fun children(e: Element, name: String): List<Element> {
        val out = ArrayList<Element>()
        val n = e.childNodes
        for (i in 0 until n.length) {
            val c = n.item(i)
            if (c.nodeType == Node.ELEMENT_NODE && local(c) == name) out += c as Element
        }
        return out
    }

    fun child(e: Element, name: String): Element? = children(e, name).firstOrNull()

    fun text(e: Element, name: String): String? = child(e, name)?.textContent?.trim()

    /** The first element named [name] anywhere under [e]. */
    fun find(e: Element, name: String): Element? {
        if (local(e) == name) return e
        val n = e.childNodes
        for (i in 0 until n.length) {
            val c = n.item(i)
            if (c.nodeType == Node.ELEMENT_NODE) find(c as Element, name)?.let { return it }
        }
        return null
    }

    private fun local(n: Node): String = n.localName ?: n.nodeName.substringAfter(':')

    fun escape(s: String): String = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&apos;")
}
