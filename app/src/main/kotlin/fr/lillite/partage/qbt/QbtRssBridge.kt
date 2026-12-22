package fr.lillite.partage.qbt

import fr.lillite.partage.bittorrent.qbtapi.QbtRss
import fr.lillite.partage.bittorrent.qbtapi.QbtRssRules
import fr.lillite.partage.bittorrent.web.HttpError
import fr.lillite.partage.search.RssAutomation
import fr.lillite.partage.search.RssFeed
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.io.File
import java.util.UUID

/**
 * rss/ of the qBittorrent Web API on the app's own RSS (LE-23): the same feeds and rules as the
 * Flux tab and its RSS page, nothing kept apart. qBittorrent's folders are the « A\B » names of the
 * feeds (an empty folder is remembered in [stateDir]); what a client marked as read too.
 *
 * A private feed's address holds a key: it is never given out, only the reference the app keeps
 * for it (an opaque « sealed: » token, or the site's name), and the same reference is understood
 * back in a rule's affectedFeeds ([QbtRssRulesBridge]).
 */
class QbtRssBridge(
    private val rss: RssAutomation,
    stateDir: File,
    /** Reads the feeds now, as « Actualiser » does in the app. */
    private val refreshNow: (List<RssFeed>) -> Unit,
    checkFolder: (String) -> String = { it },
) : QbtRss, QbtRssRules by QbtRssRulesBridge(rss, checkFolder) {
    private val folders = LineSet(File(stateDir, "qbt-rss-dossiers.txt"))
    private val read = LineSet(File(stateDir, "qbt-rss-lus.txt"))

    private fun feedAt(path: String): RssFeed = rss.feeds.firstOrNull { it.name == normPath(path) } ?: conflict("Flux introuvable : $path")

    override fun items(withData: Boolean): JsonObject {
        val seen = if (withData) read.get() else emptySet()
        val root = LinkedHashMap<String, Any>()
        folders.get().forEach { folder -> treeNode(root, folder.split(SEP)) }
        rss.feeds.forEach { f ->
            val parts = f.name.split(SEP)
            treeNode(root, parts.dropLast(1))[parts.last()] = feedJson(rss, f, withData, seen)
        }
        return treeJson(root)
    }

    override fun addFeed(url: String, path: String) {
        if (rss.feeds.any { shownUrl(rss, it) == url || rss.realUrl(it) == url }) conflict("Ce flux existe déjà")
        // qBittorrent names a feed by its address: here by its site only, a private address holds a key
        val name = normPath(path).ifEmpty { freeName(RssAutomation.displayHost(url).ifEmpty { "Flux" }) }
        if (rss.feeds.any { it.name == name }) conflict("Ce nom est déjà pris : $name")
        rss.addFeed(url, name)
    }

    override fun addFolder(path: String) {
        val p = normPath(path).ifEmpty { throw HttpError(400, "path vide") }
        if (p in folders.get() || rss.feeds.any { it.name == p }) conflict("Ce dossier existe déjà")
        folders.put(folders.get() + p)
    }

    override fun removeItem(path: String) {
        val p = normPath(path)
        val gone = feedsAt(rss, p)
        val all = folders.get()
        val goneFolders = all.filter { inside(it, p) }.toSet()
        if (gone.isEmpty() && goneFolders.isEmpty()) conflict("Rien à cet endroit : $path")
        rss.setFeeds(rss.feeds - gone.toSet())
        if (goneFolders.isNotEmpty()) folders.put(all - goneFolders)
    }

    override fun moveItem(from: String, to: String) {
        val a = normPath(from)
        val b = normPath(to).ifEmpty { throw HttpError(400, "destPath vide") }
        val moved = feedsAt(rss, a)
        val all = folders.get()
        if (moved.isEmpty() && a !in all) conflict("Rien à cet endroit : $from")
        fun move(n: String) = if (n == a) b else b + n.removePrefix(a)
        val names = moved.map { move(it.name) }.toSet()
        if (rss.feeds.any { it !in moved && it.name in names }) conflict("Ce nom est déjà pris : $to")
        rss.setFeeds(rss.feeds.map { if (it in moved) it.copy(name = move(it.name)) else it })
        folders.put(all.map { if (inside(it, a)) move(it) else it }.toSet())
    }

    override fun refresh(path: String) {
        refreshNow(feedsAt(rss, path).ifEmpty { conflict("Rien à cet endroit : $path") })
    }

    override fun markAsRead(path: String, articleId: String?) {
        val ids = feedsAt(rss, path).flatMap { f -> rss.items[f.url].orEmpty().filter { articleId == null || it.guid == articleId }.map { readKey(f, it.guid) } }
        read.put(read.get() + ids)
    }

    override fun setFeedUrl(path: String, url: String) {
        val f = feedAt(path)
        val u = url.trim().ifEmpty { throw HttpError(400, "url vide") }
        when {
            // a private feed keeps its sealed reference, only the address behind it changes
            f.url.startsWith(RssAutomation.SEALED) -> rss.setAddress(f, u)

            f.url.startsWith(RssAutomation.SITE) -> conflict("Flux d'un site connecté : son adresse se règle dans l'appli")

            // a public feed given an address with a key: added again, so that the address is sealed
            RssAutomation.looksPrivate(u) -> {
                rss.setFeeds(rss.feeds - f)
                rss.addFeed(u, f.name)
            }

            else -> rss.setFeeds(rss.feeds.map { if (it == f) it.copy(url = u) else it })
        }
    }

    private fun freeName(base: String): String =
        generateSequence(1) { it + 1 }.map { if (it == 1) base else "$base ($it)" }.first { n -> rss.feeds.none { it.name == n } }

    private companion object {
        const val SEP = "\\"
    }
}

/** A set of lines kept in one file, written whole and atomically. */
internal class LineSet(private val f: File) {
    @Synchronized fun get(): Set<String> = if (f.isFile) f.readLines().filter { it.isNotBlank() }.toSet() else emptySet()

    @Synchronized fun put(set: Set<String>) {
        f.parentFile?.mkdirs()
        val tmp = File(f.path + ".tmp")
        tmp.writeText(set.sorted().joinToString("\n"))
        if (!tmp.renameTo(f)) {
            f.delete()
            tmp.renameTo(f)
        }
    }
}

internal fun conflict(message: String): Nothing = throw HttpError(409, message)

internal fun normPath(p: String) = p.trim().trim('\\')

/** [name] is [path] itself or inside it (the root, « », holds everything). */
private fun inside(name: String, path: String) = path.isEmpty() || name == path || name.startsWith(path + "\\")

/** How a feed's address is shown outside the app (a private one never in clear). */
internal fun shownUrl(rss: RssAutomation, f: RssFeed): String = if (rss.isPrivate(f)) {
    if (f.url.startsWith("http")) "privé:" + RssAutomation.displayHost(f.url) else f.url
} else {
    rss.realUrl(f) ?: f.url
}

private fun feedsAt(rss: RssAutomation, path: String): List<RssFeed> {
    val p = normPath(path)
    return rss.feeds.filter { inside(it.name, p) }
}

/** One line per article read: the feed and the guid, line breaks taken out. */
private fun readKey(f: RssFeed, guid: String) = (f.url + "\u0001" + guid).replace('\n', ' ').replace('\r', ' ')

private fun uid(f: RssFeed) = "{" + UUID.nameUUIDFromBytes(f.url.toByteArray()) + "}"

@Suppress("UNCHECKED_CAST")
private fun treeNode(root: MutableMap<String, Any>, parts: List<String>): MutableMap<String, Any> =
    parts.filter { it.isNotEmpty() }.fold(root) { m, p -> m.getOrPut(p) { LinkedHashMap<String, Any>() } as? MutableMap<String, Any> ?: m }

@Suppress("UNCHECKED_CAST")
private fun treeJson(m: Map<String, Any>): JsonObject = JsonObject(m.mapValues { (_, v) -> v as? JsonObject ?: treeJson(v as Map<String, Any>) })

private fun feedJson(rss: RssAutomation, f: RssFeed, withData: Boolean, read: Set<String>): JsonObject = buildJsonObject {
    put("uid", uid(f))
    put("url", shownUrl(rss, f))
    if (!withData) return@buildJsonObject
    put("title", f.name.substringAfterLast('\\'))
    put("lastBuildDate", rss.lastRead(f).takeIf { it > 0 }?.let { java.util.Date(it).toString() }.orEmpty())
    put("isLoading", false)
    put("hasError", rss.health(f).failures > 0)
    putJsonArray("articles") {
        rss.items[f.url].orEmpty().forEach { i ->
            add(
                buildJsonObject {
                    put("id", i.guid)
                    put("date", i.published.orEmpty())
                    put("title", i.title)
                    put("author", "")
                    put("description", "")
                    put("torrentURL", (i.magnet ?: i.torrentUrl).orEmpty())
                    put("link", i.page.orEmpty())
                    put("isRead", readKey(f, i.guid) in read)
                },
            )
        }
    }
}
