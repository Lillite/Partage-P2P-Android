package fr.lillite.partage.ed2k

import fr.lillite.partage.core.chat.MessageState
import fr.lillite.partage.core.files.deleteTree
import org.junit.After
import org.junit.Assert.assertEquals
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
 * Instant messaging between two Partage P2P (lot M): receipts, history kept on disk, messages
 * waiting for a contact who is away, blocking, "this is spam", attachments.
 * Addresses 10.77.0.2-3 on loopback, as the aMule tests.
 */
class MessagingTest {
    private lateinit var root: File
    private val engines = mutableListOf<Ed2kEngine>()

    private fun bindable(a: String) = runCatching { ServerSocket().use { it.bind(InetSocketAddress(a, 0)) } }.isSuccess
    private fun freeTcp(a: String): Int = ServerSocket().use { it.bind(InetSocketAddress(a, 0)); it.localPort }
    private fun freeUdp(a: String): Int = DatagramSocket(InetSocketAddress(a, 0)).use { it.localPort }

    @Before fun setUp() {
        assumeTrue("adresses 10.77.0.2-3 absentes : test ignoré", listOf(A, B).all { bindable(it) })
        root = Files.createTempDirectory("messagerie").toFile()
    }

    @After fun tearDown() {
        engines.forEach { runCatching { it.close() } }
        if (::root.isInitialized) root.deleteTree()
    }

    /** Captcha off: these tests are about delivery, the filters have their own tests. */
    private val open = SecurityConfig(community = CommunityConfig(captcha = false))

    private fun engine(name: String, address: String, port: Int = freeTcp(address)): Pair<Ed2kEngine, Int> {
        val dir = File(root, name).apply { mkdirs() }
        val e = Ed2kEngine(
            dataDir = File(dir, "data"),
            downloadDir = File(dir, "recus").apply { mkdirs() },
            serverList = ServerList(File(dir, "data/server.met"), { emptyList() }),
            bundledNodes = { null },
            options = Ed2kOptions(tcpPort = port, kadPort = freeUdp(address), kad = false, portMapping = false),
            bindAddress = { InetAddress.getByName(address) },
            security = { open },
        )
        engines += e
        return e to port
    }

    private fun waitFor(what: String, timeoutMs: Long, ok: () -> Boolean) {
        val until = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < until) { if (ok()) return; Thread.sleep(200) }
        throw AssertionError("$what : délai dépassé")
    }

    @Test fun receiptsHistoryAndOutbox() {
        val (a, portA) = engine("a", A)
        val (b, portB) = engine("b", B)
        a.start(); b.start()
        a.community.config = open.community; b.community.config = open.community
        val id = b.community.send(A, portA, "A", "Bonjour A", emptyList())
        waitFor("A reçoit", 30_000) { a.community.conversations.value.any { c -> c.messages.any { it.incoming && it.id == id } } }
        val conv = a.community.conversations.value.single()
        assertTrue("A sait que B est Partage P2P", conv.partage)
        waitFor("B voit « reçu »", 30_000) { b.community.conversations.value.single().messages.single().state == MessageState.RECEIVED }
        a.community.markRead(conv.key)
        waitFor("B voit « lu »", 30_000) { b.community.conversations.value.single().messages.single().state == MessageState.READ }

        // A stops: B's next message waits, then arrives once A is back (same port, same identity)
        a.close(); engines.remove(a)
        val id2 = b.community.send(A, portA, "A", "Tu es là ?", emptyList())
        Thread.sleep(3_000)
        assertEquals(MessageState.QUEUED, b.community.conversations.value.single().messages.last { it.id == id2 }.state)
        val (a2, _) = engine("a", A, portA)
        a2.start(); a2.community.config = open.community
        // the history came back from the disk
        assertTrue(a2.community.conversations.value.single().messages.any { it.id == id && it.text == "Bonjour A" })
        waitFor("le message en attente arrive", 120_000) { a2.community.conversations.value.single().messages.any { it.id == id2 } }
        waitFor("B voit « reçu »", 30_000) { b.community.conversations.value.single().messages.last().state == MessageState.RECEIVED }
        // a message sent twice (receipt lost) shows once
        assertEquals(1, a2.community.conversations.value.single().messages.count { it.id == id2 })
        assertTrue(portB > 0)
    }

    @Test fun blockAndMarkSpam() {
        val (a, portA) = engine("a", A)
        val (b, _) = engine("b", B)
        a.start(); b.start()
        a.community.config = open.community; b.community.config = open.community
        b.community.send(A, portA, "A", "premier message", emptyList())
        waitFor("A reçoit", 30_000) { a.community.conversations.value.isNotEmpty() }
        val key = a.community.conversations.value.single().key
        a.community.markSpam(key)
        assertTrue(a.community.conversations.value.isEmpty())
        assertTrue(key in a.community.blocked.value)
        assertEquals(Community.REASON_MARKED, a.community.spam.value.single().reason)
        b.community.send(A, portA, "A", "encore moi", emptyList())
        waitFor("le message du bloqué part au Spam", 30_000) { a.community.spam.value.any { it.reason == Community.REASON_BLOCKED } }
        assertTrue(a.community.conversations.value.isEmpty())
        // "not spam" lifts the block and brings everything back
        a.community.notSpam(key)
        assertTrue(key !in a.community.blocked.value)
        assertEquals(2, a.community.conversations.value.single().messages.count { it.incoming })
    }

    @Test fun attachmentFromAFriend() {
        val (a, portA) = engine("a", A)
        val (b, portB) = engine("b", B)
        a.start(); b.start()
        a.community.config = open.community; b.community.config = open.community
        // B is A's friend: its attachments download on their own
        a.community.addFriend("B", B, portB)
        b.attachmentDir.mkdirs()
        val f = File(b.attachmentDir, "photo.jpg").apply { writeBytes(ByteArray(300_000) { (it * 31).toByte() }) }
        kotlinx.coroutines.runBlocking { b.sendWithFiles(A, portA, "A", "regarde", listOf(f)) }
        val md4 = b.community.conversations.value.single().messages.single().attachments.single().hash
        assertTrue("pièce jointe privée", b.community.privateFiles.isPrivate(md4))
        waitFor("A reçoit la pièce jointe", 30_000) { a.community.conversations.value.any { c -> c.messages.any { it.attachments.isNotEmpty() } } }
        waitFor("B partage la pièce jointe", 60_000) { b.shared.files.value.any { it.known.md4Hex == md4 } }
        waitFor("A l'a téléchargée", 120_000) { a.downloads.value.any { it.id.equals(md4, true) && it.finished } }
        assertTrue("reçue pour soi : ni publiée ni donnée à d'autres", a.community.privateFiles.isPrivate(md4))
        assertTrue("gardé d'un lancement à l'autre", PrivateFiles(File(root, "a/data/fichiers-prives.tsv")).isPrivate(md4))
    }

    private companion object {
        const val A = "10.77.0.2"
        const val B = "10.77.0.3"
    }
}
