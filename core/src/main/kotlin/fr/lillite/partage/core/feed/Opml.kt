package fr.lillite.partage.core.feed

import org.w3c.dom.Element
import java.io.StringReader
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory

/**
 * OPML, the file every RSS reader exchanges its feeds with (FX-14): import keeps the folders,
 * export writes them back. The parser refuses DOCTYPEs and external entities (no XXE).
 */
object Opml {
    data class Feed(val title: String, val url: String, val folder: String? = null)

    fun parse(text: String): List<Feed> {
        val factory = DocumentBuilderFactory.newInstance().apply {
            runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
            runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
            runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
            runCatching { setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true) }
            isExpandEntityReferences = false
            isNamespaceAware = false
        }
        val doc = factory.newDocumentBuilder().parse(org.xml.sax.InputSource(StringReader(text)))
        val out = ArrayList<Feed>()
        fun walk(e: Element, folder: String?) {
            val children = e.childNodes
            for (i in 0 until children.length) {
                val c = children.item(i) as? Element ?: continue
                if (!c.tagName.equals("outline", ignoreCase = true)) { walk(c, folder); continue }
                val url = c.getAttribute("xmlUrl").trim()
                val title = c.getAttribute("title").ifBlank { c.getAttribute("text") }.trim()
                if (url.isNotEmpty()) out += Feed(title.ifEmpty { url }, url, folder)
                else walk(c, title.ifEmpty { folder })
            }
        }
        doc.documentElement?.let { walk(it, null) }
        return out.distinctBy { it.url }
    }

    fun write(feeds: List<Feed>, title: String = "Partage P2P"): String = buildString {
        append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<opml version=\"2.0\">\n  <head><title>")
        append(escape(title)).append("</title></head>\n  <body>\n")
        feeds.filter { it.folder == null }.forEach { append("    ").append(outline(it)).append('\n') }
        feeds.mapNotNull { it.folder }.distinct().forEach { folder ->
            append("    <outline text=\"").append(escape(folder)).append("\" title=\"").append(escape(folder)).append("\">\n")
            feeds.filter { it.folder == folder }.forEach { append("      ").append(outline(it)).append('\n') }
            append("    </outline>\n")
        }
        append("  </body>\n</opml>\n")
    }

    private fun outline(f: Feed) =
        "<outline type=\"rss\" text=\"${escape(f.title)}\" title=\"${escape(f.title)}\" xmlUrl=\"${escape(f.url)}\"/>"

    private fun escape(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
}
