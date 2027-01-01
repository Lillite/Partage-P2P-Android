package fr.lillite.partage.ed2k

import fr.lillite.partage.core.files.deleteTree
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.dkf.jed2k.kad.DhtTracker
import org.dkf.jed2k.protocol.Hash
import org.dkf.jed2k.protocol.kad.KadId
import org.dkf.jed2k.protocol.kad.KadSearchEntry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files

/** L'annuaire Partage P2P plus rapide (cahier VF, lignes VF-20 à VF-27). */
class AnnuaireRapideTest {
    private val root: File = Files.createTempDirectory("annuaire").toFile()
    private var engine: Ed2kEngine? = null

    @After fun tearDown() {
        runCatching { engine?.close() }
        root.deleteTree()
    }

    private fun profile(hash: String, pseudo: String, host: String = "203.0.113.7", port: Int = 4662): KadSearchEntry {
        val me = DirectoryMe(Hash.fromString(hash), host, port, 3, false)
        val e = Directory.entryOf(DirectoryConfig(enabled = true, pseudo = pseudo), me)
        // through the wire format, as a Kad node returns it
        val b = ByteBuffer.allocate(e.bytesCount()).order(ByteOrder.LITTLE_ENDIAN)
        e.put(b); b.flip()
        return KadSearchEntry().also { it.get(b) }
    }

    private fun key(hash: String) = KadId(Hash.fromString(hash)).toString().lowercase()

    /** VF-20, VF-24 : les membres d'un premier nœud s'affichent avant la fin de la recherche. */
    @Test fun membersShowAsNodesAnswer() = runBlocking {
        val d = Directory({ null }, { null })
        val first = profile(H1, "Alice")
        val second = profile(H2, "Bruno")
        val release = CompletableDeferred<Unit>()
        val job = async {
            d.refreshLive({ _, partial ->
                partial(listOf(first))
                release.await()
                listOf(first, second)
            }, null)
        }
        withTimeout(5_000) { while (d.members.value.isEmpty()) kotlinx.coroutines.delay(10) }
        assertEquals(listOf("Alice"), d.members.value.map { it.pseudo })
        assertTrue("toujours en cours", d.state.value.searching)
        assertEquals(1, d.state.value.found)
        release.complete(Unit)
        val all = job.await()
        assertEquals(setOf("Alice", "Bruno"), all.map { it.pseudo }.toSet())
        assertEquals(2, d.state.value.found)
        assertFalse(d.state.value.searching)
        assertTrue(all.all { it.lastSeen > 0 })
    }

    /** VF-21, VF-25, VF-27 : gardé sur le téléphone, oublié après 7 jours, adresse la plus récente. */
    @Test fun membersAreKeptOnThePhone() = runBlocking {
        var now = 1_000_000_000_000L
        val file = File(root, "annuaire.tsv")
        val d = Directory({ null }, { null }, { now }, file)
        d.refreshLive({ _, _ -> listOf(profile(H1, "Alice\tqui\nvoyage"), profile(H2, "Bruno")) }, null)
        // later, Alice comes back from a new address; Bruno is not found this time
        now += 3_600_000L
        d.refreshLive({ _, _ -> listOf(profile(H1, "Alice", host = "198.51.100.9", port = 5000)) }, null)
        val again = Directory({ null }, { null }, { now }, file)
        assertTrue("lu en arrière-plan, pas à la construction", again.members.value.isEmpty())
        again.loadSaved()
        val alice = again.members.value.first { it.userHash == key(H1) }
        assertEquals("198.51.100.9" to 5000, alice.host to alice.port)
        assertEquals(now, alice.lastSeen)
        assertEquals(1_000_000_000_000L, again.members.value.first { it.userHash == key(H2) }.lastSeen)
        assertEquals("la plus récente d'abord", key(H1), again.members.value.first().userHash)
        // a week without being seen: Bruno is forgotten, Alice (seen an hour later) too a little after
        now += Directory.KEEP_MS - 1_800_000L
        assertEquals(listOf(key(H1)), Directory({ null }, { null }, { now }, file).apply { loadSaved() }.members.value.map { it.userHash })
        now += 3_600_000L
        assertTrue(Directory({ null }, { null }, { now }, file).apply { loadSaved() }.members.value.isEmpty())
    }

    /** VF-20 : un nœud qui répond après la fin de la recherche ne change plus rien. */
    @Test fun anAnswerAfterTheEndIsIgnored() = runBlocking {
        val d = Directory({ null }, { null })
        var late: ((List<KadSearchEntry>) -> Unit)? = null
        d.refreshLive({ _, partial -> late = partial; listOf(profile(H1, "Alice")) }, null)
        late!!(listOf(profile(H2, "Bruno")))
        assertEquals(listOf("Alice"), d.members.value.map { it.pseudo })
        assertEquals(1, d.state.value.found)
        assertFalse(d.state.value.searching)
    }

    @Test fun aKeptLineSurvivesTabsNewLinesAndBadLines() {
        val e = DirectoryEntry(key(H1), "Al\tice", "203.0.113.7", 4662, 12, "FR", true, false, 3, "bio\nsur deux lignes", listOf("films"), listOf("salon"), emptyList(), 42)
        val back = DirectoryLine.decode(DirectoryLine.encode(e))!!
        assertEquals("Alice", back.pseudo)
        assertEquals("bio\nsur deux lignes", back.bio)
        assertEquals(e.copy(pseudo = back.pseudo), back)
        assertEquals(null, DirectoryLine.decode("pas une ligne"))
        assertEquals(null, DirectoryLine.decode(DirectoryLine.encode(e).replace("203.0.113.7", "pas.une.ip")))
        // LF-14: the key of the member's list of torrents is kept; a line of an older version (14 fields) still reads
        val k = e.copy(pseudo = "Alice", torrentList = "cd".repeat(32), ed2kEntries = 5_000)
        assertEquals(k, DirectoryLine.decode(DirectoryLine.encode(k)))
        assertEquals("", DirectoryLine.decode(DirectoryLine.encode(k).substringBeforeLast('\t').substringBeforeLast('\t'))!!.torrentList)
        // RS-143: a line written before the shared eMule index (15 fields) keeps its list, with no index
        val before = DirectoryLine.decode(DirectoryLine.encode(k).substringBeforeLast('\t'))!!
        assertEquals(k.torrentList, before.torrentList)
        assertEquals(0, before.ed2kEntries)
    }

    /** VF-23 : une seule recherche de fond, quand on est inscrit et que Kad est prêt. */
    @Test fun oneBackgroundSearchWhenKadIsReady() {
        val tracker = DhtTracker(4672, KadId(Hash.fromString(H1)), null)
        val d = Directory({ tracker }, { null })
        d.minContacts = 0
        assertFalse("pas inscrit", d.autoRefreshDue())
        d.config = DirectoryConfig(enabled = true, pseudo = "moi")
        assertTrue(d.autoRefreshDue())
        assertFalse("une seule fois", d.autoRefreshDue())
        val none = Directory({ null }, { null }).apply { config = DirectoryConfig(enabled = true) }
        assertFalse("Kad absent", none.autoRefreshDue())
    }

    /** VF-22 : toutes les places de recherche Kad prises, l'annuaire part quand même. */
    @Test fun theDirectoryDoesNotQueueBehindBackgroundSearches() = runBlocking {
        val port = ServerSocket(0).use { it.localPort }
        val kadPort = java.net.DatagramSocket(0).use { it.localPort }
        val e = Ed2kEngine(
            dataDir = File(root, "data"),
            downloadDir = File(root, "recus").apply { mkdirs() },
            serverList = ServerList(File(root, "data/server.met"), { emptyList() }),
            bundledNodes = { null },
            options = Ed2kOptions(tcpPort = port, kadPort = kadPort, kad = true, portMapping = false),
            bindAddress = { InetAddress.getLoopbackAddress() },
        )
        engine = e
        e.start()
        // every slot taken by background searches
        var taken = 0
        while (e.kadSearchSlots.tryAcquire()) taken++
        assertTrue(taken > 0)
        val members = withTimeout(45_000) { e.directoryRefresh() }
        assertTrue(members.isEmpty())
        repeat(taken) { e.kadSearchSlots.release() }
    }

    private companion object {
        const val H1 = "0123456789ABCDEF0123456789ABCDEF"
        const val H2 = "FEDCBA9876543210FEDCBA9876543210"
    }
}
