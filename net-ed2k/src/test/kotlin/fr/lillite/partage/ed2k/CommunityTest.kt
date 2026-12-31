package fr.lillite.partage.ed2k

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
 * Friends, messages and shared-file listings between two of our own clients (ED-66, ED-67).
 * Addresses 10.77.0.2-3 on loopback, as the aMule tests.
 */
class CommunityTest {
    private lateinit var root: File
    private val engines = mutableListOf<Ed2kEngine>()

    private fun bindable(a: String) = runCatching { ServerSocket().use { it.bind(InetSocketAddress(a, 0)) } }.isSuccess
    private fun freeTcp(a: String): Int = ServerSocket().use { it.bind(InetSocketAddress(a, 0)); it.localPort }
    private fun freeUdp(a: String): Int = DatagramSocket(InetSocketAddress(a, 0)).use { it.localPort }

    @Before fun setUp() {
        assumeTrue("adresses 10.77.0.2-3 absentes : test ignoré", listOf(A, B).all { bindable(it) })
        root = Files.createTempDirectory("communaute").toFile()
    }

    @After fun tearDown() {
        engines.forEach { runCatching { it.close() } }
        if (::root.isInitialized) root.deleteTree()
    }

    private fun engine(name: String, address: String, share: File? = null): Pair<Ed2kEngine, Int> {
        val dir = File(root, name).apply { mkdirs() }
        val port = freeTcp(address)
        val e = Ed2kEngine(
            dataDir = File(dir, "data"),
            downloadDir = share ?: File(dir, "recus").apply { mkdirs() },
            serverList = ServerList(File(dir, "data/server.met"), { emptyList() }),
            bundledNodes = { null },
            options = Ed2kOptions(tcpPort = port, kadPort = freeUdp(address), kad = false, portMapping = false),
            bindAddress = { InetAddress.getByName(address) },
        )
        engines += e
        return e to port
    }

    private fun waitFor(what: String, timeoutMs: Long, ok: () -> Boolean) {
        val until = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < until) { if (ok()) return; Thread.sleep(200) }
        throw AssertionError("$what : délai dépassé")
    }

    @Test fun friendsTalkAndBrowse() {
        val shareDir = File(root, "partage-a").apply { mkdirs() }
        File(shareDir, "Carnet de voyage.txt").writeText("bonjour ".repeat(5000))
        val (a, portA) = engine("a", A, shareDir)
        val (b, portB) = engine("b", B)
        a.start(); b.start()
        waitFor("A partage son fichier", 60_000) { a.shared.files.value.isNotEmpty() }

        // a stranger's first message waits for a captcha (eMule 0.49+): B gets the picture
        b.community.sendMessage(A, portA, "A", "Salut, tu as d'autres carnets ?")
        waitFor("B reçoit un captcha", 30_000) { b.community.conversations.value.any { it.captcha != null } }
        assertTrue(a.community.conversations.value.none { c -> c.messages.any { it.incoming } })
        val img = b.community.conversations.value.single().captcha!!
        assertTrue(Captcha.acceptable(img))
        // B types what the picture shows (read here from A's side): the held message appears
        b.community.answerCaptcha(b.community.conversations.value.single().key, a.community.captchaTexts().single())
        waitFor("A reçoit le message", 30_000) { a.community.conversations.value.any { c -> c.messages.any { it.incoming } } }
        waitFor("B apprend que c'est réussi", 30_000) { b.community.conversations.value.single().captchaNote?.contains("réussi") == true }
        val conv = a.community.conversations.value.single()
        assertEquals(listOf("Salut, tu as d'autres carnets ?"), conv.messages.filter { it.incoming }.map { it.text })
        // a stranger's link is still spam until A answers
        b.community.sendMessage(A, portA, "A", "visite www.exemple.com")
        waitFor("lien filtré", 30_000) { a.community.spamBlocked == 1 }
        assertEquals(1, a.community.conversations.value.single().messages.count { it.incoming })
        // never thrown away: it waits in the Spam folder, with the reason
        assertTrue(a.community.spam.value.none { it.reason == Community.REASON_CAPTCHA_WAIT }) // released by the captcha
        val held = a.community.spam.value.single()
        assertEquals("visite www.exemple.com", held.text)
        assertTrue(held.reason, held.reason.contains("lien"))
        assertEquals(held.text, Community(File(root, "a/data"), { emptyList() }, { null }, { 0 }, { 0 }).spam.value.single().text) // kept on disk
        // "not spam": it joins the conversation and B is trusted from now on
        a.community.notSpam(held.key)
        assertTrue(a.community.spam.value.isEmpty())
        assertEquals(2, a.community.conversations.value.single().messages.count { it.incoming })
        b.community.sendMessage(A, portA, "A", "et www.exemple.org aussi")
        waitFor("lien d'un expéditeur de confiance montré", 30_000) { a.community.conversations.value.single().messages.count { it.incoming } == 3 }
        assertEquals(1, a.community.spamBlocked)

        // A answers: it goes back on the same conversation
        a.community.sendMessage(conv.host, portB, conv.name, "Oui, regarde ma liste")
        waitFor("B reçoit la réponse", 30_000) { b.community.conversations.value.any { c -> c.messages.any { it.incoming } } }

        // not a friend: A refuses its list (default: friends only)
        b.community.askShared(A, portA, "A")
        waitFor("A refuse sa liste", 30_000) { b.community.browse.value?.state == RemoteFiles.State.DENIED }

        // friends: the list comes
        a.community.addFriend("B", B, portB)
        b.community.askShared(A, portA, "A")
        waitFor("B reçoit la liste de A", 30_000) { b.community.browse.value?.state == RemoteFiles.State.DONE }
        val files = b.community.browse.value!!.files
        assertEquals(listOf("Carnet de voyage.txt"), files.map { it.name })
        assertEquals(40_000L, files.single().size)
        assertTrue(a.community.friends.value.single().userHash != null)

        // both met each other: the list shows B with its user hash, and a private note sticks to it
        waitFor("A note B dans les clients rencontrés", 5_000) { a.metClients.clients.value.any { it.host == B && it.key.length == 32 } }
        val met = a.metClients.clients.value.first { it.host == B }
        a.metClients.setNote(met.key, "Envoie vite\tet bien")
        assertEquals("Envoie vite et bien", a.metClients.noteFor(met.key, null, 0))
        assertEquals("Envoie vite et bien", MetClients(File(root, "a/data")).notes.value[met.key])
    }

    private companion object {
        const val A = "10.77.0.2"
        const val B = "10.77.0.3"
    }
}
