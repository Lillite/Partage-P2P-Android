package fr.lillite.partage.diag

import fr.lillite.partage.Engines
import fr.lillite.partage.bittorrent.OriginCount
import fr.lillite.partage.ed2k.SourceAge
import fr.lillite.partage.ed2k.SourceTally

/** BD-13, AE-6: who found the people, and how long eMule sources keep answering; numbers only. */
internal fun writeOrigins(e: Engines, w: (String) -> Unit) {
    val sources = e.ed2k.downloads.value.filter { !it.finished }.flatMap { e.ed2k.sources(it.id) }
    originLines(e.torrent.peerFinds.total(), SourceTally.of(sources), e.ed2k.sourceAges()).forEach(w)
}

internal fun originLines(peers: List<OriginCount>, sources: List<SourceTally>, ages: List<SourceAge>): List<String> = buildList {
    fun line(name: String, found: Int, reached: String, alone: Int, aloneReached: String) =
        add("    $name : $found trouvés, $reached joints ; elle seule : $alone trouvés, $aloneReached joints")
    if (peers.isNotEmpty()) add("Pairs BitTorrent par origine, depuis l'ouverture de l'appli (un pair de deux torrents compte deux fois) :")
    peers.forEach { o ->
        fun known(n: Int) = if (o.origin.reachKnown) "$n" else "?"
        line(o.origin.label, o.found, known(o.reached), o.alone, known(o.aloneReached))
    }
    if (sources.isNotEmpty()) add("Sources eMule par origine, en ce moment :")
    sources.forEach { line(it.origin.label, it.found, "${it.reached}", it.alone, "${it.aloneReached}") }
    val counted = ages.filter { it.asked > 0 }
    if (counted.isNotEmpty()) {
        add(
            "Sources eMule qui répondent encore après un silence : " +
                counted.joinToString(" · ") { "${it.days} j : ${it.back} sur ${it.asked}" + if (it.minimum) " (minimum)" else "" } +
                ". Minimum : l'appli ne recontacte pas elle-même toutes ces sources",
        )
    }
}
