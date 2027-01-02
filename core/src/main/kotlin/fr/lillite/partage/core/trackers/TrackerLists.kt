package fr.lillite.partage.core.trackers

import fr.lillite.partage.core.replaceClosed

/** Reads the files of [TrackerSources]: plain lists, aria2 lists, blacklists and HTML pages. */
object TrackerLists {
    /** Largest list accepted (the biggest real one, adysec « all », is about 110 KB). */
    const val MAX_BYTES = 1 shl 20

    private val ADDRESS = Regex("""(?i)\b(?:udp|https?|wss?)://[^\s"'<>`,;]+""")
    private val TAG = Regex("<[^>]+>")

    /** Addresses of a plain or aria2 (comma separated) list. Comments and junk lines are skipped. */
    fun parseLines(text: String): List<String> = text
        .removePrefix("﻿")
        .lineSequence()
        .flatMap { line -> line.substringBefore(" #").substringBefore("\t#").split(',').asSequence() }
        .map { it.trim() }
        .filter { it.isNotEmpty() && !it.startsWith("#") }
        .toList()

    /** Addresses found anywhere in an HTML page (entities decoded first). */
    fun parseHtml(html: String): List<String> {
        val plain = html
            .replace("&amp;", "&").replace("&#58;", ":").replace("&#47;", "/").replace("&colon;", ":").replace("&sol;", "/")
        val text = TAG.replaceClosed(plain, ">", " ")
        val decoded = html.replace("&amp;", "&").replace("&#58;", ":").replace("&#47;", "/")
        // Text first (in reading order), then addresses only found in attributes (links).
        return (ADDRESS.findAll(text) + ADDRESS.findAll(decoded)).map { it.value.trimEnd('.', ')', ']', '}') }.distinct().toList()
    }

    /** Why a blacklist keeps an address out. */
    enum class Verdict {
        /** Another spelling of a tracker listed elsewhere ([Listed.aliasOf] when known). */
        ALIAS,
        /** Only accepts the torrents registered on its own site. */
        REGISTERED_ONLY,
        /** Hands out fake peers or seeds, or flagged by antivirus software: harmful. */
        HARMFUL,
        /** Its operator asked to be left out of the lists, or retired it. */
        OPT_OUT,
        /** Broken or failing when listed: our own test decides. */
        BROKEN,
        /** Listed without a usable reason: our own test decides. */
        OTHER,
    }

    data class Listed(val address: String, val verdict: Verdict, val reason: String, val aliasOf: String? = null)

    fun verdictOf(reason: String): Verdict {
        val r = reason.lowercase()
        return when {
            "duplicate" in r || "repeat" in r || "重复" in r -> Verdict.ALIAS
            "registered" in r -> Verdict.REGISTERED_ONLY
            "fake" in r || "antivirus" in r || "suspicious" in r || "malicious" in r || "恶意" in r -> Verdict.HARMFUL
            "requested by" in r || "deprecated by owner" in r || "sysadmin" in r || "owner" in r -> Verdict.OPT_OUT
            "malfunction" in r || "error" in r || "故障" in r || "dead" in r || "bad" in r -> Verdict.BROKEN
            else -> Verdict.OTHER
        }
    }

    /**
     * A blacklist: « address # reason » lines (ngosang), or « # Reason » headers followed by bare
     * addresses (XIU2), or bare addresses only (DeSireFire AT_bad, reason [defaultReason]).
     */
    fun parseBlacklist(text: String, defaultReason: String): List<Listed> {
        var section: String? = null
        val out = ArrayList<Listed>()
        text.removePrefix("﻿").lineSequence().forEach { raw ->
            val line = raw.trim()
            if (line.isEmpty()) return@forEach
            if (line.startsWith("#")) {
                section = line.removePrefix("#").trim().takeIf { it.isNotEmpty() }
                return@forEach
            }
            val address = line.substringBefore('#').trim().substringBefore(' ')
            if (address.isEmpty()) return@forEach
            val reason = line.substringAfter('#', "").trim().ifEmpty { section ?: defaultReason }
            val verdict = verdictOf(reason)
            val aliasOf = if (verdict == Verdict.ALIAS) ADDRESS.find(reason)?.value else null
            out += Listed(address, verdict, reason, aliasOf)
        }
        return out
    }
}
