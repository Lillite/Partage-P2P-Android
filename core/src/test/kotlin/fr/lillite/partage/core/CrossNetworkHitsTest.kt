package fr.lillite.partage.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** RS-15, RS-16, RS-36: one file seen on BitTorrent and on eMule. */
class CrossNetworkHitsTest {
    private val btih = "%040x".format(7)
    private val md4 = "0123456789abcdef0123456789abcdef"
    private val aich = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"
    private val size = 700L shl 20
    private val multi = "magnet:?xt=urn:btih:$btih&xt=urn:ed2k:$md4&dn=Sintel"

    private fun bt(sources: Int, link: String = "magnet:?xt=urn:btih:$btih&dn=Sintel", origin: String = "Un site", title: String = "Sintel 2010 1080p") =
        SearchHit(title, size, link, NetworkId.BITTORRENT, origin, Links.btih(btih), sources = sources)

    private fun ed2k(
        sources: Int,
        network: NetworkId = NetworkId.ED2K,
        origin: String = "Serveur",
        hash: String = md4,
        title: String = "Sintel 2010 1080p.mkv",
    ) = SearchHit(title, size, "ed2k://|file|Sintel.mkv|$size|$hash|/", network, origin, ContentId.Ed2kHash(hash), sources = sources)

    private fun merger() = Merger(SearchQuery("sintel"), 100)

    @Test fun rs15AMultiHashMagnetIsRead() {
        val m = Links.parseMagnet("$multi&xt=urn:aich:$aich")!!
        assertEquals(btih, m.infoHash!!.hex)
        assertEquals(md4, m.ed2k!!.hex)
        assertEquals(aich, m.aich)
        // urn:ed2khash: too, and a malformed one is ignored, not a failure
        assertEquals(md4, Links.parseMagnet("magnet:?xt=urn:btih:$btih&xt=urn:ed2khash:${md4.uppercase()}")!!.ed2k!!.hex)
        assertNull(Links.parseMagnet("magnet:?xt=urn:btih:$btih&xt=urn:ed2k:1234")!!.ed2k)
        // the eD2k-only magnet is still read as before
        assertEquals(md4, Links.parseEd2kMagnet("magnet:?xt=urn:ed2k:$md4&xl=5&dn=a")!!.hash.hex)
    }

    @Test fun rs15ProvenReportsAreOneResultWhateverTheOrder() {
        val orders = listOf(
            listOf(ed2k(4), bt(10, multi), bt(6)),
            listOf(bt(6), bt(10, multi), ed2k(4)),
            // two results listed apart, then joined by the proof
            listOf(bt(6), ed2k(4), bt(10, multi)),
        )
        for (o in orders) {
            val m = merger()
            o.forEach { m.add(it) }
            val all = m.sorted()
            assertEquals(o.toString(), 1, all.size)
            val h = all.single()
            assertEquals(setOf(NetworkId.BITTORRENT, NetworkId.ED2K), h.networks)
            // two swarms: the best BitTorrent report plus the best eMule one
            assertEquals(14, h.sources)
            assertEquals(mapOf(NetworkId.BITTORRENT to 10, NetworkId.ED2K to 4), h.sourcesBySwarm)
        }
    }

    @Test fun rs15LaterReportsOfEitherHashJoinTheProvenResult() {
        val m = merger()
        m.add(bt(10, multi))
        m.add(ed2k(4))
        m.add(ed2k(9, NetworkId.KAD, origin = "Kad"))
        m.add(bt(3, origin = "Autre site"))
        val h = m.sorted().single()
        assertEquals(4, h.links.size)
        // eD2k servers and Kad are one eMule swarm: the best of the two, not their sum
        assertEquals(mapOf(NetworkId.BITTORRENT to 10, NetworkId.ED2K to 9), h.sourcesBySwarm)
        assertEquals(19, h.sources)
    }

    @Test fun rs15AnAichRootIsAProofToo() {
        val m = merger()
        m.add(ed2k(4).copy(link = "ed2k://|file|Sintel.mkv|$size|$md4|h=$aich|/"))
        m.add(bt(10, "magnet:?xt=urn:btih:$btih&xt=urn:aich:$aich"))
        assertEquals(1, m.sorted().size)
    }

    @Test fun rs15WithoutAProofNothingIsFused() {
        val m = merger()
        m.add(bt(10))
        m.add(ed2k(4))
        val all = m.sorted()
        assertEquals(2, all.size)
        assertTrue(all.all { it.sourcesBySwarm.isEmpty() })
        // eD2k and Kad copies of one hash stay one swarm: not added up
        val k = merger()
        k.add(ed2k(4))
        k.add(ed2k(9, NetworkId.KAD, origin = "Kad"))
        assertEquals(9, k.sorted().single().sources)
    }

    @Test fun rs15APrivateResultIsNeverFused() {
        // a site with an account
        val m = merger()
        m.add(bt(10, multi), private = true)
        m.add(ed2k(4))
        assertEquals(2, m.sorted().size)
        // a public proof fuses the public reports; the private one, listed first, stays apart
        val n = merger()
        n.add(bt(5, origin = "Site privé"), private = true)
        n.add(ed2k(4))
        n.add(bt(10, multi))
        val all = n.sorted()
        assertEquals(2, all.size)
        val fused = all.single { it.networks.size > 1 }
        assertTrue("Site privé" !in fused.origins)
        assertEquals(14, fused.sources)
        assertEquals(setOf("Site privé"), all.single { it.key != fused.key }.origins)
        // a magnet naming a private tracker proves nothing
        val p = merger()
        p.add(ed2k(4))
        val tracker = java.net.URLEncoder.encode("https://tracker.example/announce?passkey=0123456789abcdef0123456789abcdef", "UTF-8")
        p.add(bt(10, "$multi&tr=$tracker"))
        assertEquals(2, p.sorted().size)
    }

    @Test fun rs15ALinkThatContradictsItsResultProvesNothing() {
        val other = "%040x".format(8)
        // the site's id says one torrent, its magnet another: neither hash is vouched for
        val m = merger()
        m.add(ed2k(4))
        m.add(bt(10, "magnet:?xt=urn:btih:$other&xt=urn:ed2k:$md4"))
        assertEquals(2, m.sorted().size)
        // a result without an id: its source did not vouch for the link
        val n = merger()
        n.add(ed2k(4))
        n.add(bt(10, multi).copy(id = null))
        assertEquals(2, n.sorted().size)
    }

    @Test fun rs15APrivateTrackerMagnetIsKeptApartAndNeverHinted() {
        val tracker = java.net.URLEncoder.encode("https://tracker.example/announce?passkey=0123456789abcdef0123456789abcdef", "UTF-8")
        val m = merger()
        // a public site giving a private tracker's torrent, then the same hash proven public with eMule
        m.add(bt(5, "magnet:?xt=urn:btih:$btih&tr=$tracker"))
        m.add(ed2k(4))
        m.add(bt(10, multi, origin = "Autre site"))
        val all = m.sorted()
        val fused = all.single { it.networks.size > 1 }
        // the private tracker's copy is never inside the fused result, nor hinted
        assertTrue(fused.links.none { "passkey" in it.link })
        val apart = all.single { it.key != fused.key }
        assertTrue(apart.links.all { "passkey" in it.link })
        assertNull(apart.maybeAlso)
    }

    @Test fun rs15APrivateResultNeverEntersAFusedResult() {
        val m = merger()
        m.add(bt(10, multi))
        m.add(ed2k(4))
        // after the fusion: a site with an account reports either hash
        m.add(bt(7, origin = "Site privé"), private = true)
        m.add(ed2k(3, origin = "Site privé"), private = true)
        // and the public reports still join the fused result
        m.add(bt(2, origin = "Autre site"))
        val all = m.sorted()
        val fused = all.single { it.networks.size > 1 }
        assertTrue(fused.origins.none { it == "Site privé" })
        assertEquals(3, fused.links.size)
        val others = all.filter { it.key != fused.key }
        assertEquals(2, others.size)
        assertTrue(others.all { it.origins == setOf("Site privé") && it.maybeAlso == null })
    }

    @Test fun rs15AVersionGroupMovedKeepsItsMarks() {
        // RS-62: a private report of version O, then the index groups O under G
        val m = merger()
        val g = Links.btih("%040x".format(9))!!.key
        m.add(bt(5, origin = "Site privé"), private = true)
        m.add(bt(6, origin = "Index DHT local").copy(groupKey = g))
        m.add(ed2k(4))
        m.add(bt(10, multi, origin = "Autre site"))
        val all = m.sorted()
        // the private report, now in the group of versions, is never fused nor hinted
        val withPrivate = all.single { "Site privé" in it.origins }
        assertEquals(setOf(NetworkId.BITTORRENT), withPrivate.networks)
        assertEquals(setOf("Site privé"), withPrivate.origins)
        assertNull(withPrivate.maybeAlso)
    }

    @Test fun rs15ARenamedGroupIsFoundByItsProofs() {
        val m = merger()
        m.add(bt(10, multi))
        m.add(ed2k(4))
        // RS-62 then names the content's group: the fused result moves under it
        val g = Links.btih("%040x".format(9))!!.key
        m.add(bt(6, origin = "Index DHT local").copy(groupKey = g))
        // a later eMule report of the proven hash finds the moved result, not a new one
        m.add(ed2k(8, NetworkId.KAD, origin = "Kad"))
        assertEquals(1, m.sorted().size)
    }

    @Test fun rs15AGroupOfSeveralVersionsIsNotFused() {
        // RS-62: two versions (two hashes) of one content, one of them proven on eMule
        val g = Links.btih(btih)!!.key
        val v2 = "%040x".format(9)
        val m = merger()
        m.add(bt(6, origin = "Index DHT local").copy(groupKey = g))
        m.add(SearchHit("Sintel 2010 720p", size, "magnet:?xt=urn:btih:$v2", NetworkId.BITTORRENT, "Index DHT local", Links.btih(v2), sources = 3, groupKey = g))
        m.add(ed2k(4))
        m.add(bt(10, multi, origin = "Autre site"))
        // its sources are not one file's: the eMule result stays apart
        assertEquals(2, m.sorted().size)
    }

    @Test fun rs15APrivateReportAfterTheFusionKeepsItFused() {
        val m = merger()
        m.add(bt(10, multi))
        m.add(ed2k(4))
        m.add(bt(20, origin = "Site privé"), private = true)
        val all = m.sorted()
        val fused = all.single { it.networks.size > 1 }
        assertEquals(14, fused.sources)
        assertEquals(2, all.size)
    }

    @Test fun rs15AProofBetweenFilesOfAnotherSizeIsIgnored() {
        // a magnet naming a popular eMule file's hash on another torrent: not one file
        val m = merger()
        m.add(ed2k(40).copy(size = size + 1))
        m.add(bt(10, multi))
        assertEquals(2, m.sorted().size)
    }

    @Test fun rs15TwoTorrentsOfOneFileAreNeverOneResult() {
        val other = "%040x".format(8)
        val m = merger()
        m.add(bt(10, multi))
        m.add(SearchHit("Sintel 2010 1080p", size, "magnet:?xt=urn:btih:$other&xt=urn:ed2k:$md4", NetworkId.BITTORRENT, "Autre site", Links.btih(other), sources = 3))
        m.add(ed2k(4))
        val all = m.sorted()
        // eMule joins the first torrent; the second, another swarm, stays apart
        assertEquals(2, all.size)
        assertEquals(14, all.single { it.networks.size > 1 }.sources)
    }

    @Test fun rs15TheFusedResultKeepsTheKeyOfTheEarliest() {
        val m = merger()
        m.add(ed2k(4))
        val first = m.sorted().single().key
        m.add(bt(10, multi))
        m.add(bt(3, origin = "Autre site"))
        repeat(3) { assertEquals(first, m.sorted().single().key) }
    }

    @Test fun rs16SameSizeAndCloseNameIsAHintNotAMerge() {
        val m = merger()
        m.add(bt(10))
        m.add(ed2k(4))
        val all = m.sorted()
        assertEquals(2, all.size)
        val b = all.single { NetworkId.BITTORRENT in it.networks }
        val e = all.single { NetworkId.ED2K in it.networks }
        assertEquals(MaybeAlso(e.key, NetworkId.ED2K), b.maybeAlso)
        assertEquals(MaybeAlso(b.key, NetworkId.BITTORRENT), e.maybeAlso)
        // no source is added from the other: each keeps its own
        assertEquals(10, b.sources)
        assertEquals(4, e.sources)
    }

    @Test fun rs16NoHintWithoutTheConditions() {
        fun hinted(vararg add: Pair<SearchHit, Boolean>): Boolean {
            val m = merger()
            add.forEach { (h, private) -> m.add(h, private = private) }
            return m.sorted().any { it.maybeAlso != null }
        }
        // another size by a single byte
        assertFalse(hinted(bt(10) to false, ed2k(4).copy(size = size + 1) to false))
        // names too far apart
        assertFalse(hinted(bt(10) to false, ed2k(4, title = "Big Buck Bunny 2008.avi") to false))
        // a small file (equal sizes by chance)
        assertFalse(hinted(bt(10).copy(size = 1000) to false, ed2k(4).copy(size = 1000) to false))
        // a private result
        assertFalse(hinted(bt(10) to true, ed2k(4) to false))
        // one network only
        assertFalse(hinted(ed2k(4) to false, ed2k(5, hash = "f".repeat(32)) to false))
        // already proven (one result with both networks)
        assertFalse(hinted(bt(10, multi) to false, ed2k(4) to false))
    }

    @Test fun rs36AProvenResultDownloadsThroughEitherNetwork() {
        val m = merger()
        m.add(bt(10, multi))
        m.add(ed2k(4))
        val h = m.sorted().single()
        assertEquals(NetworkId.BITTORRENT, h.best.network)
        val e = SearchProofs.onSwarm(h, NetworkId.ED2K)
        assertEquals(setOf(NetworkId.ED2K), e.networks)
        assertEquals(NetworkId.ED2K, e.best.network)
        assertEquals(4, e.sources)
        assertTrue(e.sourcesBySwarm.isEmpty())
        val b = SearchProofs.onSwarm(h, NetworkId.BITTORRENT)
        assertEquals(multi, b.best.link)
        assertEquals(10, b.sources)
        // a network the result is not on: the result as it is
        val only = h.copy(links = listOf(bt(1)))
        assertSame(only, SearchProofs.onSwarm(only, NetworkId.ED2K))
    }

    @Test fun rs16WordsAndSimilarity() {
        assertEquals(setOf("sintel", "2010", "1080p"), CrossHints.words("Sintel.2010.1080p.mkv"))
        assertEquals(1.0, CrossHints.similarity(setOf("a1", "b2"), setOf("b2", "a1")), 0.0)
        assertEquals(0.0, CrossHints.similarity(emptySet(), setOf("x1")), 0.0)
    }
}
