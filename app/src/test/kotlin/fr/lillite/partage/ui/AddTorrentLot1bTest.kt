package fr.lillite.partage.ui

import fr.lillite.partage.bittorrent.FilePriority
import fr.lillite.partage.bittorrent.PeerRow
import fr.lillite.partage.bittorrent.TorrentFileEntry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Lot 1b : limites de la fenêtre d'ajout (LB-5) et feuilles de l'arbre (LB-1). */
class AddTorrentLot1bTest {
    // lot L3: the lines are read from the strings files; the test checks the French ones
    @Before fun french() = fr.lillite.partage.i18n.SourceTexts.useFrench()

    @After fun done() {
        fr.lillite.partage.i18n.AppText.forTests = null
    }

    @Test
    fun lb5ChampsVidesGardentLeReglageGeneral() {
        val l = AddLimits()
        assertEquals(0, l.downKb())
        assertEquals(0, l.upKb())
        assertNull(l.connections())
        assertNull(l.uploads())
        assertNull(l.ratio())
        assertNull(l.seedMinutes())
    }

    @Test
    fun lb5ValeursSaisies() {
        val l = AddLimits(down = "500", up = "120", conns = "80", slots = "6", ratioText = "1,5", minutes = "90")
        assertEquals(500, l.downKb())
        assertEquals(120, l.upKb())
        assertEquals(80, l.connections())
        assertEquals(6, l.uploads())
        assertEquals(1.5f, l.ratio()!!, 0.0001f)
        assertEquals(90, l.seedMinutes())
        // zero means « general setting », never « nothing allowed »
        assertNull(AddLimits(conns = "0", ratioText = "0").connections())
        assertNull(AddLimits(ratioText = "0").ratio())
    }

    @Test
    fun lb1FeuillesSansFichiersDeBourrage() {
        val files = listOf(
            TorrentFileEntry(0, "a/1.mkv", 10, false),
            TorrentFileEntry(1, ".pad/123", 5, true),
            TorrentFileEntry(2, "a/2.mkv", 20, false),
        )
        val leaves = leavesOf(files, listOf(FilePriority.HIGH, FilePriority.SKIP, FilePriority.SKIP))
        assertEquals(listOf(0, 2), leaves.map { it.index })
        assertEquals(listOf(FilePriority.HIGH, FilePriority.SKIP), leaves.map { it.priority })
    }

    @Test
    fun lb19JamaisDeNomDHotePourUnPairI2p() {
        fun pair(adresse: String, connexion: String, drapeaux: String = "") = PeerRow(adresse, "qBittorrent", drapeaux, "DHT", connexion, "", 0.5f, 0, 0, 0, 0)
        assertTrue(canLookUpHost(pair("1.2.3.4:6881", "TCP")))
        assertTrue(canLookUpHost(pair("[2001:db8::1]:6881", "µTP percé")))
        assertFalse(canLookUpHost(pair("abcd.b32.i2p:0", "I2P")))
        assertFalse(canLookUpHost(pair("x:1", "TCP", "D 2")))
    }
}
