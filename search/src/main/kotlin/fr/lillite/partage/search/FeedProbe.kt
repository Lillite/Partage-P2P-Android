package fr.lillite.partage.search

import fr.lillite.partage.core.i18n.Texts
import fr.lillite.partage.core.replaceClosed

/**
 * FX-13: what kind of feed an address gives, read from its first bytes: plain RSS or Atom, a
 * Torznab feed (Jackett, Prowlarr, trackers with an API) or a Newznab one (Usenet indexers).
 */
object FeedProbe {
    /** [text] is the label, or the key of a translated one when [translated]. */
    enum class Kind(private val text: String, private val translated: Boolean = false) {
        RSS("RSS"),
        ATOM("Atom"),
        TORZNAB("Torznab (Jackett, Prowlarr…)"),
        NEWZNAB("Newznab (Usenet, NZB)"),
        NOT_A_FEED("search.feed.notFeed", translated = true),
        ;

        val label: String get() = if (translated) Texts.get(text) else text
    }

    fun kind(xml: String): Kind {
        val head = xml.take(64_000)
        return when {
            Regex("(?i)xmlns:torznab=|<torznab:attr").containsMatchIn(head) -> Kind.TORZNAB
            Regex("(?i)xmlns:newznab=|<newznab:attr|application/x-nzb").containsMatchIn(head) -> Kind.NEWZNAB
            Regex("(?i)<rss[\\s>]|<rdf:RDF").containsMatchIn(head) -> Kind.RSS
            Regex("""(?i)<feed[^<>]*xmlns="http://www\.w3\.org/2005/Atom"""").containsMatchIn(head) -> Kind.ATOM
            else -> Kind.NOT_A_FEED
        }
    }

    /** The feed's own title (channel or Atom feed), for the name proposed by default. */
    fun title(xml: String): String? {
        val head = xml.take(64_000)
        val channel = between(head, CHANNEL, ITEM) ?: head
        return between(channel, TITLE, TITLE_END)
            ?.let { CDATA.replaceClosed(it, "]]>", "$1") }?.let { TAG.replaceClosed(it, ">", "") }
            ?.replace("&amp;", "&")?.replace("&lt;", "<")?.replace("&gt;", ">")?.replace("&quot;", "\"")?.replace("&#39;", "'")
            ?.trim()?.takeIf { it.isNotEmpty() }?.take(120)
    }

    /** What stands between the first [open] and the [close] that follows it. */
    private fun between(text: String, open: Regex, close: Regex): String? {
        val start = open.find(text)?.range?.last?.plus(1) ?: return null
        return close.find(text, start)?.let { text.substring(start, it.range.first) }
    }

    private val CHANNEL = Regex("(?i)<(?:channel|feed)\\b[^<>]*>")
    private val ITEM = Regex("(?i)<(?:item|entry)\\b")
    private val TITLE = Regex("(?i)<title[^<>]*>")
    private val TITLE_END = Regex("(?i)</title>")
    private val CDATA = Regex("(?s)<!\\[CDATA\\[(.*?)]]>")
    private val TAG = Regex("<[^>]+>")
}
