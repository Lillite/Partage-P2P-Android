package fr.lillite.partage.core

import fr.lillite.partage.core.i18n.Texts
import java.security.MessageDigest

/**
 * LF-6, LF-7: editing an existing .torrent. Everything outside the info dictionary (trackers, web
 * seeds, DHT nodes, comment, creator, date) changes without touching the torrent's identity. The
 * private flag and the « source » tag live in the info dictionary: changing either gives a new
 * torrent, which [Result.identityChanged] says before anything is saved. Every key this editor does
 * not know is copied byte for byte, in and out of the info dictionary.
 */
object TorrentEditor {
    data class Fields(
        /** Trackers by tier (BEP 12), first tier first. */
        val tiers: List<List<String>> = emptyList(),
        /** BEP 19 web seeds. */
        val webSeeds: List<String> = emptyList(),
        /** BEP 5 DHT nodes, « host:port ». */
        val nodes: List<String> = emptyList(),
        val comment: String = "",
        val createdBy: String = "",
        /** Seconds since 1970, null = no date in the file. */
        val creationDate: Long? = null,
        val isPrivate: Boolean = false,
        val source: String = "",
    )

    data class Result(val bytes: ByteArray, val identityChanged: Boolean, val v1Hash: String?, val v2Hash: String?)

    fun read(bytes: ByteArray): Fields {
        val top = Bencoding.decodeSpanned(bytes)
        val info = top.values.bDict("info") ?: throw Bencoding.Malformed(Texts.get("torrent.file.noInfo"))
        val tiers = top.values.bList("announce-list")?.mapNotNull { t -> (t as? List<*>)?.mapNotNull { Bencoding.text(it)?.trim()?.takeIf(String::isNotEmpty) }?.takeIf { it.isNotEmpty() } }
            ?.takeIf { it.isNotEmpty() }
            ?: listOfNotNull(top.values.bText("announce")?.trim()?.takeIf { it.isNotEmpty() }?.let { listOf(it) })
        val seeds = when (val u = top.values["url-list"]) {
            is ByteArray -> listOfNotNull(Bencoding.text(u)?.takeIf { it.isNotBlank() })
            is List<*> -> u.mapNotNull { Bencoding.text(it)?.takeIf { s -> s.isNotBlank() } }
            else -> emptyList()
        }
        val nodes = top.values.bList("nodes")?.mapNotNull { n ->
            val l = n as? List<*> ?: return@mapNotNull null
            val host = Bencoding.text(l.getOrNull(0)) ?: return@mapNotNull null
            val port = l.getOrNull(1) as? Long ?: return@mapNotNull null
            if (':' in host) "[$host]:$port" else "$host:$port"
        }.orEmpty()
        return Fields(
            tiers = tiers,
            webSeeds = seeds,
            nodes = nodes,
            comment = top.values.bText("comment.utf-8") ?: top.values.bText("comment").orEmpty(),
            createdBy = top.values.bText("created by").orEmpty(),
            creationDate = top.values.bLong("creation date"),
            isPrivate = info.bLong("private") == 1L,
            source = info.bText("source").orEmpty().trim(),
        )
    }

    /** Writes [f] into [bytes]. A private torrent never keeps DHT nodes (BEP 27: no DHT for it). */
    fun apply(bytes: ByteArray, f: Fields): Result {
        val top = Bencoding.decodeSpanned(bytes)
        val before = read(bytes)
        val infoRaw = top.raw("info") ?: throw Bencoding.Malformed(Texts.get("torrent.file.noInfo"))
        val infoChanged = before.isPrivate != f.isPrivate || before.source != f.source.trim()
        val out = linkedMapOf<String, Any>()
        top.spans.keys.forEach { k -> out[k] = Bencoding.Raw(top.raw(k)!!) }
        out["info"] = if (infoChanged) Bencoding.Raw(newInfo(infoRaw, f)) else Bencoding.Raw(infoRaw)
        writeOuter(out, f)
        val bytesOut = Bencoding.encode(out)
        val info = (out["info"] as Bencoding.Raw).bytes
        val infoMap = Bencoding.decode(info) as Map<*, *>
        val v1 = if (infoMap.containsKey("pieces")) hex("SHA-1", info) else null
        val v2 = if ((infoMap["meta version"] as? Long) == 2L) hex("SHA-256", info) else null
        return Result(bytesOut, infoChanged, v1, v2)
    }

    /** The keys outside the info dictionary, each removed then written again from [f] when set. */
    private fun writeOuter(out: MutableMap<String, Any>, f: Fields) {
        val tiers = f.tiers.map { t -> t.map { it.trim() }.filter { it.isNotEmpty() }.distinct() }.filter { it.isNotEmpty() }
        out.remove("announce")
        out.remove("announce-list")
        if (tiers.isNotEmpty()) {
            out["announce"] = Bencoding.utf8(tiers.first().first())
            if (tiers.size > 1 || tiers.first().size > 1) out["announce-list"] = tiers.map { t -> t.map(Bencoding::utf8) }
        }
        val seeds = f.webSeeds.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        out.remove("url-list")
        if (seeds.isNotEmpty()) out["url-list"] = seeds.map(Bencoding::utf8)
        out.remove("nodes")
        val nodes = if (f.isPrivate) emptyList() else f.nodes.mapNotNull(::node)
        if (nodes.isNotEmpty()) out["nodes"] = nodes
        out.remove("comment")
        out.remove("comment.utf-8")
        if (f.comment.isNotBlank()) out["comment"] = Bencoding.utf8(f.comment.trim())
        out.remove("created by")
        if (f.createdBy.isNotBlank()) out["created by"] = Bencoding.utf8(f.createdBy.trim())
        out.remove("creation date")
        f.creationDate?.takeIf { it > 0 }?.let { out["creation date"] = it }
    }

    /** Only « private » and « source » change; each other entry of the info dictionary keeps its bytes. */
    private fun newInfo(infoRaw: ByteArray, f: Fields): ByteArray {
        val info = Bencoding.decodeSpanned(infoRaw)
        val out = linkedMapOf<String, Any>()
        info.spans.keys.forEach { k -> out[k] = Bencoding.Raw(info.raw(k)!!) }
        out.remove("private")
        if (f.isPrivate) out["private"] = 1L
        out.remove("source")
        f.source.trim().takeIf { it.isNotEmpty() }?.let { out["source"] = Bencoding.utf8(it) }
        return Bencoding.encode(out)
    }

    /** « host:port » (IPv6 in brackets) to the [host, port] list of BEP 5, or null. */
    fun node(line: String): List<Any>? {
        val m = NODE.matchEntire(line.trim()) ?: return null
        val host = m.groups[1]?.value ?: m.groups[2]!!.value
        val port = m.groups[3]!!.value.toLongOrNull()?.takeIf { it in 1..65535 } ?: return null
        return listOf(Bencoding.utf8(host), port)
    }

    /** « [IPv6]:port » or « host:port » (a host without « : » nor spaces). */
    private val NODE = Regex("""(?:\[([0-9A-Fa-f:.]+)]|([^\s:\[\]]+)):(\d{1,5})""")

    private fun hex(alg: String, b: ByteArray) = MessageDigest.getInstance(alg).digest(b).joinToString("") { "%02x".format(it) }
}
