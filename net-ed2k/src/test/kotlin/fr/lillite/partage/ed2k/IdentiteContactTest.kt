package fr.lillite.partage.ed2k

import fr.lillite.partage.core.chat.MessageState
import fr.lillite.partage.core.files.deleteTree
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.nio.file.Files

/**
 * ED-94: what is meant for one contact goes to that contact, wherever it connects from, and to nobody
 * else, whatever its Hello says. Addresses 10.77.0.2-4 on loopback, as the aMule tests.
 */
class IdentiteContactTest {
    private lateinit var root: File
    private val engines = mutableListOf<Ed2kEngine>()

    private fun freeTcp(a: String): Int = ServerSocket(0, 1, InetAddress.getByName(a)).use { it.localPort }

    @Before fun setUp() {
        assumeTrue("adresses 10.77.0.2-4 absentes : test ignoré", listOf(A, B, C).all { runCatching { freeTcp(it) }.isSuccess })
        root = Files.createTempDirectory("identite-contact").toFile()
    }

    @After fun tearDown() {
        engines.forEach { runCatching { it.close() } }
        if (::root.isInitialized) root.deleteTree()
    }

    private fun engine(name: String, address: String, identity: String? = null, signs: Boolean = true, away: String = ""): Pair<Ed2kEngine, Int> {
        val dir = File(root, name).apply { mkdirs() }
        val port = freeTcp(address)
        val set = SecurityConfig(community = CommunityConfig(captcha = false, away = away.isNotEmpty(), awayText = away), secureIdent = signs)
        val e = Ed2kEngine(
            dataDir = File(dir, "data").apply { mkdirs() },
            downloadDir = File(dir, "recus").apply { mkdirs() },
            serverList = ServerList(File(dir, "data/server.met"), { emptyList() }),
            bundledNodes = { null },
            options = Ed2kOptions(tcpPort = port, kadPort = DatagramSocket(InetSocketAddress(address, 0)).use { it.localPort }, kad = false, portMapping = false),
            bindAddress = { InetAddress.getByName(address) },
            security = { set },
        )
        identity?.let { e.importIdentity("userhash=$it") }
        engines += e
        e.start()
        e.community.config = set.community
        return e to port
    }

    private fun stop(e: Ed2kEngine) {
        e.close()
        engines.remove(e)
    }

    private fun waitFor(what: String, timeoutMs: Long = 40_000, ok: () -> Boolean) {
        val until = System.currentTimeMillis() + timeoutMs
        while (!ok()) {
            if (System.currentTimeMillis() > until) throw AssertionError("$what : délai dépassé")
            Thread.sleep(200)
        }
    }

    private fun hashOf(e: Ed2kEngine) = e.exportIdentity().lines().first { it.startsWith("userhash=") }.substringAfter('=').lowercase()
    private fun got(e: Ed2kEngine, text: String) = e.community.conversations.value.any { c -> c.messages.any { it.incoming && it.text == text } }

    /** Somebody with the user hash of another client, for the time of [test]. */
    private fun thief(name: String, hash: String, signs: Boolean = true, test: (Ed2kEngine) -> Unit) {
        val (e, _) = engine(name, C, identity = hash, signs = signs)
        test(e)
        stop(e)
    }

    /** [thief] talks to A under a borrowed user hash: A sees the connection, and gives it nothing of B's. */
    private fun getsNothing(a: Ed2kEngine, portA: Int, thief: Ed2kEngine, secret: String) {
        thief.community.send(A, portA, "A", "c'est moi", emptyList())
        waitFor("A reçoit l'inconnu") { got(a, "c'est moi") || a.community.spam.value.any { "c'est moi" in it.text } }
        Thread.sleep(3_000)
        assertFalse(got(thief, secret))
        val waiting = a.community.conversations.value.flatMap { it.messages }.single { it.text == secret }
        assertEquals(MessageState.QUEUED, waiting.state)
    }

    @Test fun aWaitingMessageGoesToItsContactOnly() {
        val (a, portA) = engine("a", A)
        val (b, portB) = engine("b", B)
        b.community.send(A, portA, "A", "bonjour", emptyList())
        waitFor("A reçoit") { got(a, "bonjour") }
        a.community.send(B, portB, "B", "salut", emptyList())
        waitFor("B reçoit") { got(b, "salut") }
        val hash = hashOf(b)
        waitFor("A connaît la clé de B") { a.identity.state(hash) == IdentState.VERIFIED }
        stop(b)
        a.community.send(B, portB, "B", "pour B seulement", emptyList())

        // the same user hash with another key, then without any
        thief("c", hash) { getsNothing(a, portA, it, "pour B seulement") }
        thief("d", hash, signs = false) { getsNothing(a, portA, it, "pour B seulement") }

        // B itself, from another address: it signs, and gets its message
        val (b2, _) = engine("b", C)
        assertEquals(hash, hashOf(b2))
        b2.community.send(A, portA, "A", "me revoilà", emptyList())
        waitFor("B reçoit son message à sa nouvelle adresse", 60_000) { got(b2, "pour B seulement") }
    }

    @Test fun aContactNeverMetIsReachedAtItsAddressOnly() {
        val (b, portB) = engine("b", B)
        val hash = hashOf(b)
        stop(b)
        val (a, portA) = engine("a", A)
        a.community.addFriend("B", B, portB, hash)
        a.community.send(B, portB, "B", "premier message", emptyList())
        thief("c", hash) { getsNothing(a, portA, it, "premier message") }
        // the key of the impostor was not kept: B is still welcome
        val (b2, _) = engine("b", B)
        b2.community.send(A, portA, "A", "bonjour", emptyList())
        waitFor("B reçoit", 60_000) { got(b2, "premier message") }
    }

    /** Found in the directory, written to while away, back at another address before we ever met: still reached. */
    @Test fun aContactThatMovedBeforeTheFirstMeetingIsReached() {
        val (b, portB) = engine("b", B)
        val hash = hashOf(b)
        stop(b)
        val (a, portA) = engine("a", A)
        a.community.send(B, portB, "B", "premier message", emptyList(), hash)
        val (b2, portB2) = engine("b", C)
        a.community.members = { listOf(DirectoryEntry(hash, "B", C, portB2, fileCount = null, country = null, openList = false, firewalled = false)) }
        b2.community.send(A, portA, "A", "bonjour", emptyList())
        waitFor("B reçoit", 60_000) { got(b2, "premier message") }
        assertFalse("l'annuaire ne confirme aucune clé", a.identity.keys!!.has(hash))
        assertEquals("l'adresse choisie reste", B, a.community.conversations.value.single { it.key == hash }.host)
    }

    /** The answer the app sends by itself, and a message under the same user hash as another held one. */
    @Test fun onlyTheUserMakesAContact() {
        val (a, portA) = engine("a", A, away = "absent")
        val (b, _) = engine("b", B)
        val hash = hashOf(b)
        b.community.send(A, portA, "A", "bonjour", emptyList())
        waitFor("la réponse d'absence part") { got(b, "absent") }
        assertFalse(a.identity.keys!!.has(hash))
        val conv = a.community.conversations.value.single { it.key == hash }
        assertFalse(conv.answered)
        a.community.send(conv.host, conv.port, conv.name, "me voilà", emptyList(), conv.key)
        val key = a.identity.keys!!.of(hash)
        assertTrue(a.identity.keys!!.has(hash))

        // marked as spam, then taken back: still the same person
        a.community.markSpam(hash)
        assertEquals(listOf(key), a.community.spam.value.map { it.writerKey }.distinct())
        a.community.notSpam(hash)
        assertTrue(a.identity.keys!!.has(hash))
        assertEquals(key, a.identity.keys!!.of(hash))
    }

    /** Two people held in the Spam folder under one user hash: answering the first leaves the other there. */
    @Test fun answeringOneOfTwoWriters() {
        val hash = "0123456789abcdef0123456789abcdef"
        val dir = File(root, "spam").apply { mkdirs() }
        fun line(host: String, text: String, time: Long, key: String) = listOf(hash, "nom", host, 4662, text, time, "lien", key).joinToString("\t", postfix = "\n")
        File(dir, "spam.tsv").writeText(line(B, "du premier", 1, "aa") + line(C, "du second", 2, "bb"))
        val community = Community(dir, { emptyList() }, { null }, { 0 }, { 0 })
        community.replyToSpam(hash, "merci", community.spam.value.single { it.writerKey == "aa" })
        assertEquals("du second", community.spam.value.single().text)
        val conversation = community.conversations.value.single()
        assertEquals(B, conversation.host)
        assertEquals(listOf("du premier", "merci"), conversation.messages.map { it.text })
    }

    /** Somebody took the user hash of B before we knew B: its key gives it nothing, and B is welcome. */
    @Test fun aKeyGivenBeforeTheContactWasOneIsNoProof() {
        val (b, portB) = engine("b", B)
        val hash = hashOf(b)
        stop(b)
        val (a, portA) = engine("a", A)
        thief("c", hash) {
            it.community.send(A, portA, "A", "c'est moi", emptyList())
            waitFor("A garde sa clé") { a.identity.state(hash) == IdentState.VERIFIED && got(a, "c'est moi") }
        }
        a.community.addFriend("B", B, portB, hash)
        a.community.send(B, portB, "B", "pour B seulement", emptyList(), hash)
        thief("c", hash) { getsNothing(a, portA, it, "pour B seulement") }
        val (b2, _) = engine("b", B)
        b2.community.send(A, portA, "A", "bonjour", emptyList())
        waitFor("B reçoit", 60_000) { got(b2, "pour B seulement") }
    }

    /** B does not sign: a key shown by somebody else before B was a friend stops counting once B is met. */
    @Test fun aKeySomebodyShowedIsNotThatOfAContactWhoDoesNotSign() {
        val (b, portB) = engine("b", B, signs = false)
        val hash = hashOf(b)
        stop(b)
        val (a, portA) = engine("a", A)
        thief("c", hash) {
            it.community.send(A, portA, "A", "c'est moi", emptyList())
            waitFor("A garde sa clé") { a.identity.keys!!.of(hash) != null && got(a, "c'est moi") }
        }
        a.community.addFriend("B", B, portB)
        engine("b", B, signs = false).first.let { b2 ->
            b2.community.send(A, portA, "A", "bonjour", emptyList())
            waitFor("A reçoit B", 60_000) { got(a, "bonjour") }
            waitFor("A oublie l'autre clé") { a.identity.keys!!.of(hash) == null }
            stop(b2)
        }
        a.community.send(B, portB, "B", "pour B seulement", emptyList(), hash)
        thief("c", hash) { getsNothing(a, portA, it, "pour B seulement") }
    }

    /** What waits for the check is read later: a packet that cannot be read stops neither the others nor the engine. */
    @Test fun anUnreadableWaitingPacketStopsNothing() {
        var t = 1_000L
        val key = RsaKey.generate()
        val identity = Ed2kIdentity({ key }, Credits(File(root, "clients.met")), { 0 }, { t })
        val session = org.dkf.jed2k.Session(org.dkf.jed2k.Settings())
        session.javaClass.getDeclaredField("selector").apply { isAccessible = true }.set(session, java.nio.channels.Selector.open())
        val c = org.dkf.jed2k.PeerConnection.make(session, org.dkf.jed2k.protocol.Endpoint.fromString("10.77.0.9", 4662), null, null)
        val misc = c.remote().javaClass.getField("misc1").get(c.remote())
        misc.javaClass.getMethod("assign", Int::class.java).apply { isAccessible = true }.invoke(misc, 3 shl 16)
        identity.onHelloDone(c)
        val read = mutableListOf<Int>()
        identity.whenSettled(c) { throw java.nio.BufferUnderflowException() }
        identity.whenSettled(c) { read += 1 }
        identity.tick()
        assertTrue("la vérification est en cours", read.isEmpty())
        t += 60_000
        identity.tick()
        assertEquals(listOf(1), read)
        t = 1_000
        identity.whenSettled(c) { throw java.nio.BufferUnderflowException() }
        identity.whenSettled(c) { read += 2 }
        identity.onDisconnect(c)
        assertEquals(listOf(1, 2), read)
        assertNull(c.extTag)
    }

    @Test fun theKeysOfOurContacts() {
        val f = File(root, "cles.tsv")
        val k = ContactKeys(f)
        k.heard("b", "01")
        k.heard("b", "02")
        assertFalse("la personne n'a pas eu de réponse", k.has("b"))
        assertTrue("un second auteur n'est pas le premier", k.differs("b", "02"))
        k.answered("b")
        assertTrue(ContactKeys(f).has("b"))
        assertFalse(ContactKeys(f).differs("b", "01"))
        k.forget("b", all = false)
        assertTrue(k.has("b"))
        k.confirm("b", "03")
        assertFalse("l'utilisateur en décide", ContactKeys(f).differs("b", "03"))
        k.forget("b", all = true)
        assertFalse(ContactKeys(f).has("b"))
    }

    /** A signed message held as spam, then somebody else under the same user hash: « not spam » is for the first one. */
    @Test fun notSpamIsForThePersonWhoWrote() {
        val (a, portA) = engine("a", A)
        val (b, _) = engine("b", B)
        val hash = hashOf(b)
        b.community.send(A, portA, "A", "regarde https://exemple.example/x", emptyList())
        waitFor("A retient le message") { a.community.spam.value.any { it.key == hash && it.writerKey.isNotEmpty() } }
        val key = a.community.spam.value.first().writerKey
        stop(b)
        // it connects and signs, without a word
        thief("c", hash) {
            it.community.askShared(A, portA, "A")
            Thread.sleep(5_000)
        }
        a.community.notSpam(hash)
        val keys = a.identity.keys!!
        assertTrue(keys.has(hash))
        assertFalse(keys.differs(hash, key))
    }

    @Test fun aFileForFriendsGoesToFriendsOnly() {
        val (a, portA) = engine("a", A)
        val (b, _) = engine("b", B)
        val hash = hashOf(b)
        b.community.send(A, portA, "A", "bonjour", emptyList())
        waitFor("A connaît la clé de B") { a.identity.state(hash) == IdentState.VERIFIED }
        stop(b)
        a.community.addFriend("B", B, 4662, hash)
        File(root, "a/recus/vacances.bin").writeBytes(ByteArray(300_000) { (it * 31).toByte() })
        runBlocking { a.shared.rescan() }
        waitFor("A partage le fichier") { a.shared.files.value.any { it.known.name == "vacances.bin" } }
        val f = a.shared.files.value.single { it.known.name == "vacances.bin" }.known
        a.setFriendsOnly(f.md4Hex, true)
        fun ask(e: Ed2kEngine) = runBlocking { e.downloadAttachment(A, portA, fr.lillite.partage.core.chat.Attachment(f.name, f.size, f.md4Hex, "")) }

        val (c, _) = engine("c", C, identity = hash)
        ask(c)
        Thread.sleep(12_000)
        assertFalse(c.downloads.value.any { it.finished || it.done > 0 })
        stop(c)

        val (b2, _) = engine("b", C)
        ask(b2)
        waitFor("l'ami reçoit le fichier depuis une autre adresse", 120_000) { b2.downloads.value.any { it.finished } }
    }

    @Test fun aUdpQuestionNeverOpensARestrictedFile() {
        val gate = UploadGate(byUser = { u, _ -> u == "ami" }, restricted = { it == "prive" })
        assertTrue(gate.byUdp(null, null, "public"))
        assertFalse(gate.byUdp(null, null, "prive"))
        assertFalse("il attendait un autre fichier", gate.byUdp("ami", "public", "prive"))
        assertFalse("plus autorisé", gate.byUdp("autre", "prive", "prive"))
        assertTrue(gate.byUdp("ami", "prive", "prive"))
    }

    @Test fun whereAContactIsKnown() {
        val friend = Friend("B", "10.0.0.2", 4662, "b".repeat(32))
        val named = Friend("D", "maison.example", 4662, "d".repeat(32))
        val k = KnownContacts({ listOf(friend, named) }, { emptyList() }, { emptyList() }, { emptyList() }, { it == "e".repeat(32) })
        assertEquals(KnownContacts.Place.CHOSEN, k.at("b".repeat(32), "10.0.0.2"))
        assertEquals(KnownContacts.Place.ELSEWHERE, k.at("b".repeat(32), "10.0.0.9"))
        assertEquals(KnownContacts.Place.ELSEWHERE, k.at("b".repeat(32), null))
        assertEquals(KnownContacts.Place.ELSEWHERE, k.at("d".repeat(32), "10.0.0.4"))
        k.remember("maison.example", InetAddress.getByName("10.0.0.4"))
        assertEquals(KnownContacts.Place.CHOSEN, k.at("d".repeat(32), "10.0.0.4"))
        assertEquals("un fichier lui est réservé", KnownContacts.Place.ELSEWHERE, k.at("e".repeat(32), "10.0.0.5"))
        assertNull(k.at("f".repeat(32), "10.0.0.5"))
        // the directory: for a contact never met only, and it is told apart
        val published = listOf("b", "f").map { DirectoryEntry(it.repeat(32), it, "10.0.0.7", 4662, null, null, openList = false, firewalled = false) }
        fun known(f: Friend) = KnownContacts({ listOf(f) }, { emptyList() }, { emptyList() }, { published }, { false })
        assertEquals(KnownContacts.Place.DIRECTORY, known(friend).at("b".repeat(32), "10.0.0.7"))
        assertEquals(KnownContacts.Place.ELSEWHERE, known(friend.copy(lastSeen = 5)).at("b".repeat(32), "10.0.0.7"))
        assertNull("un inconnu de l'annuaire reste un inconnu", known(friend).at("f".repeat(32), "10.0.0.7"))
    }

    private companion object {
        const val A = "10.77.0.2"
        const val B = "10.77.0.3"
        const val C = "10.77.0.4"
    }
}
