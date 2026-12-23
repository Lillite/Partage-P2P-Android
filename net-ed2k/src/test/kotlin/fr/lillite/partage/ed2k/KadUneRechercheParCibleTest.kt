package fr.lillite.partage.ed2k

import org.dkf.jed2k.exception.JED2KException
import org.dkf.jed2k.kad.DhtTracker
import org.dkf.jed2k.kad.Listener
import org.dkf.jed2k.kad.traversal.algorithm.FindNotes
import org.dkf.jed2k.kad.traversal.algorithm.FindSources
import org.dkf.jed2k.kad.traversal.algorithm.SearchNotes
import org.dkf.jed2k.kad.traversal.algorithm.SearchSources
import org.dkf.jed2k.kad.traversal.algorithm.Traversal
import org.dkf.jed2k.protocol.Endpoint
import org.dkf.jed2k.protocol.Hash
import org.dkf.jed2k.protocol.Serializable
import org.dkf.jed2k.protocol.kad.Kad2Req
import org.dkf.jed2k.protocol.kad.Kad2PublishSourcesReq
import org.dkf.jed2k.protocol.kad.KadId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetSocketAddress

/**
 * #235: Kad answers name only their target, so the notes and the sources of one file, searched
 * at the same time, took each other's answers (the buddy callback test then waited for nothing).
 * One search per target at a time: the next one waits, then starts once the target is free.
 */
class KadUneRechercheParCibleTest {
    /** A tracker that never opens a socket: it notes what the node sends. */
    private class Releve : DhtTracker(4665, moi, null) {
        val envois = mutableListOf<Serializable>()
        val adresses = mutableListOf<InetSocketAddress>()
        override fun write(packet: Serializable, ep: InetSocketAddress): Boolean {
            envois += packet
            adresses += ep
            return true
        }
    }

    private companion object {
        val moi = KadId(Hash.fromString("0102030405060708090A0B0C0D0E0F10"))
    }

    private val fichier = KadId(Hash.fromString("A1A2A3A4A5A6A7A8A9AAABACADAEAFB0"))
    private val autre = KadId(Hash.fromString("C1C2C3C4C5C6C7C8C9CACBCCCDCECFD0"))

    private fun noeud(): Pair<Releve, org.dkf.jed2k.kad.NodeImpl> {
        val t = Releve()
        val n = org.dkf.jed2k.kad.NodeImpl(t, moi, 4665, null)
        // a few live contacts, so that each search has someone to ask (and the pace limit stays far)
        for (i in 1..8) {
            val id = KadId(Hash.fromString("%032X".format(java.math.BigInteger.valueOf(0x1111L * i))))
            n.table.nodeSeen(id, Endpoint(0x5D0B0100 or i, 4672), 4662, 9.toByte())
        }
        return t to n
    }

    private fun lookups(t: Releve, cible: KadId) = t.envois.count { it is Kad2Req && it.target == cible }

    private fun enCours(n: org.dkf.jed2k.kad.NodeImpl, classe: Class<out Traversal>, cible: KadId) =
        n.runningRequests.firstOrNull { classe.isInstance(it) && it.target == cible }

    private class Fond(private val fond: Boolean) : Listener {
        var resultats: List<org.dkf.jed2k.protocol.kad.KadSearchEntry>? = null
        var attente = 0
        var depart = 0
        override fun process(data: MutableList<org.dkf.jed2k.protocol.kad.KadSearchEntry>?) { resultats = data.orEmpty() }
        override fun isBackground() = fond
        override fun waiting() { attente++ }
        override fun started() { depart++ }
    }

    @Test fun lesSourcesAttendentLaFinDesNotesDuMemeFichier() {
        val (t, n) = noeud()
        n.searchNotes(fichier, 1000L, Fond(true))
        val apresNotes = lookups(t, fichier)
        assertTrue("les notes partent", apresNotes > 0)

        n.searchSources(fichier, 1000L, Fond(false))
        assertEquals("rien ne part pour les sources tant que les notes cherchent", apresNotes, lookups(t, fichier))
        assertEquals(1, n.waitingSearchesCount())
        n.tick()
        assertEquals("toujours en attente", 1, n.waitingSearchesCount())

        // the notes lookup ends: its direct step follows at once, the sources still wait
        enCours(n, FindNotes::class.java, fichier)!!.done()
        val notes = enCours(n, SearchNotes::class.java, fichier)
        assertTrue("l'étape directe des notes suit sa recherche sans attendre", notes != null)
        n.tick()
        assertEquals(1, n.waitingSearchesCount())
        assertTrue(enCours(n, FindSources::class.java, fichier) == null)

        // the notes are done: the target is free, the sources start at the next tick
        notes!!.done()
        val avant = lookups(t, fichier)
        n.tick()
        assertEquals(0, n.waitingSearchesCount())
        assertTrue("les sources démarrent", enCours(n, FindSources::class.java, fichier) != null)
        assertTrue("et interrogent les nœuds", lookups(t, fichier) > avant)
    }

    @Test fun deuxFichiersDifferentsCherchentEnMemeTemps() {
        val (t, n) = noeud()
        n.searchNotes(fichier, 1000L, Fond(true))
        n.searchSources(autre, 1000L, Fond(false))
        assertEquals(0, n.waitingSearchesCount())
        assertTrue(lookups(t, autre) > 0)
    }

    @Test fun uneRechercheDeLUtilisateurPasseAvantLaMoisson() {
        val (_, n) = noeud()
        n.searchSources(fichier, 1000L, Fond(true))
        // background notes wait first, then a publish of our source (not background) arrives
        n.searchNotes(fichier, 1000L, Fond(true))
        n.publish(fichier, Kad2PublishSourcesReq(), null)
        assertEquals(2, n.waitingSearchesCount())
        enCours(n, FindSources::class.java, fichier)!!.done()
        enCours(n, SearchSources::class.java, fichier)!!.done()
        n.tick()
        // the publish (a user's action, not background) went ahead of the background notes
        assertTrue(n.runningRequests.any { it.target == fichier && it.javaClass.simpleName == "FindPublish" })
        assertTrue(enCours(n, FindNotes::class.java, fichier) == null)
    }

    /** The application counts its delay from the real start: it hears when the search waits, then starts. */
    @Test fun lApplicationSaitQuandLaRechercheAttendPuisDemarre() {
        val (_, n) = noeud()
        val notes = Fond(true)
        n.searchNotes(fichier, 1000L, notes)
        assertEquals("une recherche partie tout de suite n'attend pas", 0, notes.attente)
        val sources = Fond(false)
        n.searchSources(fichier, 1000L, sources)
        assertEquals(1, sources.attente)
        assertEquals(0, sources.depart)
        enCours(n, FindNotes::class.java, fichier)!!.done()
        enCours(n, SearchNotes::class.java, fichier)!!.done()
        n.tick()
        assertEquals(1, sources.depart)
    }

    /** A user's search of a file the harvest already queued takes its place instead of being refused. */
    @Test fun laRechercheDeLUtilisateurRemplaceLaMoissonEnAttente() {
        val (_, n) = noeud()
        n.searchSources(fichier, 1000L, Fond(true))
        val moisson = Fond(true)
        n.searchNotes(fichier, 1000L, moisson)
        val utilisateur = Fond(false)
        n.searchNotes(fichier, 1000L, utilisateur)
        assertEquals("une seule recherche des notes attend", 1, n.waitingSearchesCount())
        assertEquals("la moisson remplacée finit sans résultat", emptyList<Any>(), moisson.resultats)
        assertEquals(1, utilisateur.attente)
        // a second user's copy is refused, as before
        var refusee = false
        try { n.searchNotes(fichier, 1000L, Fond(false)) } catch (e: JED2KException) { refusee = true }
        assertTrue(refusee)
    }

    /** A search that waited starts from the nodes known when it starts, not when it was queued. */
    @Test fun uneRechercheQuiAAttenduPartDesNoeudsDuMoment() {
        val (t, n) = noeud()
        n.searchNotes(fichier, 1000L, Fond(true))
        n.searchSources(fichier, 1000L, Fond(false))
        // a node right on the target, learnt while the sources waited
        // (another /24: the routing table takes only a few contacts of one subnet)
        val proche = Endpoint(0x5E0C0201, 4672)
        n.table.nodeSeen(fichier, proche, 4662, 9.toByte())
        assertEquals("le nœud proche est connu", 9, n.table.size.left)
        enCours(n, FindNotes::class.java, fichier)!!.done()
        enCours(n, SearchNotes::class.java, fichier)!!.done()
        t.envois.clear()
        t.adresses.clear()
        n.tick()
        assertTrue("le nœud appris pendant l'attente est interrogé", t.adresses.any { it.port == 4672 && Endpoint.fromInet(it).ip == proche.ip })
    }

    @Test fun uneDeuxiemeCopieDUneRechercheEnAttenteEstRefusee() {
        val (_, n) = noeud()
        n.searchNotes(fichier, 1000L, Fond(true))
        n.searchSources(fichier, 1000L, Fond(false))
        var refusee = false
        try {
            n.searchSources(fichier, 1000L, Fond(false))
        } catch (e: JED2KException) {
            refusee = true
        }
        assertTrue(refusee)
        assertEquals(1, n.waitingSearchesCount())
    }
}
