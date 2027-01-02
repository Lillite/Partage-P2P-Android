package fr.lillite.partage.ed2k

import fr.lillite.partage.core.files.deleteTree
import org.dkf.jed2k.Session
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.DataInputStream
import java.io.File
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files

/**
 * « Voir ses fichiers » (cahier VF) : la liste d'un client arrive entière, la demande finit
 * toujours (reçue, refusée ou en échec avec sa raison), et elle passe par la connexion déjà
 * ouverte. Deux de nos moteurs sur 10.77.0.2-4, comme les tests aMule.
 */
class VueFichiersTest {
    private lateinit var root: File
    private val engines = mutableListOf<Ed2kEngine>()
    private val closers = mutableListOf<AutoCloseable>()

    private fun bindable(a: String) = runCatching { ServerSocket().use { it.bind(InetSocketAddress(a, 0)) } }.isSuccess
    private fun freeTcp(a: String): Int = ServerSocket().use { it.bind(InetSocketAddress(a, 0)); it.localPort }
    private fun freeUdp(a: String): Int = DatagramSocket(InetSocketAddress(a, 0)).use { it.localPort }

    @Before fun setUp() {
        assumeTrue("adresses $A, $B et $C absentes : test ignoré", listOf(A, B, C).all { bindable(it) })
        root = Files.createTempDirectory("vue-fichiers").toFile()
    }

    @After fun tearDown() {
        engines.forEach { runCatching { it.close() } }
        closers.forEach { runCatching { it.close() } }
        if (::root.isInitialized) root.deleteTree()
    }

    private fun engine(name: String, address: String, share: File? = null, security: SecurityConfig = SecurityConfig()): Pair<Ed2kEngine, Int> {
        val dir = File(root, name).apply { mkdirs() }
        val port = freeTcp(address)
        val e = Ed2kEngine(
            dataDir = File(dir, "data"),
            downloadDir = share ?: File(dir, "recus").apply { mkdirs() },
            serverList = ServerList(File(dir, "data/server.met"), { emptyList() }),
            bundledNodes = { null },
            options = Ed2kOptions(tcpPort = port, kadPort = freeUdp(address), kad = false, portMapping = false),
            bindAddress = { InetAddress.getByName(address) },
            security = { security },
        )
        engines += e
        return e to port
    }

    private fun waitFor(what: String, timeoutMs: Long, ok: () -> Boolean) {
        val until = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < until) {
            if (ok()) return
            Thread.sleep(100)
        }
        throw AssertionError("$what : délai dépassé" + (engines.firstOrNull()?.let { " (${it.shared.files.value.size} fichier(s) partagé(s) par le premier moteur)" } ?: ""))
    }

    private fun session(e: Ed2kEngine): Session =
        Ed2kEngine::class.java.getDeclaredField("session").apply { isAccessible = true }.get(e) as Session

    private fun userHashOf(e: Ed2kEngine): String =
        Ed2kEngine::class.java.getDeclaredMethod("userHash").apply { isAccessible = true }.invoke(e).toString().lowercase()

    /** Peer connections of [e], counted on its session thread. */
    private fun connections(e: Ed2kEngine): Int {
        val s = session(e)
        val got = java.util.concurrent.CompletableFuture<Int>()
        s.post { got.complete(s.peerConnectionCount()) }
        return got.get(10, java.util.concurrent.TimeUnit.SECONDS)
    }

    private val everybody = SecurityConfig(community = CommunityConfig(showShared = 2))

    /** VF-1, VF-2 : 2 500 fichiers aux noms longs (environ 330 Ko de liste, plus d'un bloc de 190 Ko) arrivent tous. */
    @Test fun aLargeListArrivesWhole() {
        val share = File(root, "partage-a").apply { mkdirs() }
        val count = 2_500
        repeat(count) { i -> File(share, "Fichier numero %04d d une tres longue liste de partage, avec un nom long comme on en voit souvent.txt".format(i)).writeText("contenu $i") }
        val (a, portA) = engine("a", A, share, everybody)
        val (b, _) = engine("b", B)
        a.start(); b.start()
        // every file hashed (one may be left aside by the scanner: the count is what A shares)
        waitFor("A partage ses $count fichiers", 240_000) { a.shared.files.value.size >= count - 5 && a.shared.hashing.value == null }
        val shared = a.shared.files.value.size
        b.community.askShared(A, portA, "A")
        waitFor("B reçoit la liste", 60_000) { b.community.browse.value?.state != RemoteFiles.State.ASKING }
        val got = b.community.browse.value!!
        assertEquals(got.reason, RemoteFiles.State.DONE, got.state)
        assertEquals(shared, got.files.size)
        assertTrue(got.files.size > 2_000)
        assertEquals(0, got.unreadable)
        assertTrue(got.files.first().name, got.files.any { it.name.startsWith("Fichier numero 0000 ") })
        assertTrue(got.receivedAt > 0)
    }

    /** VF-7 : moteur arrêté, port invalide, adresse introuvable : l'échec est immédiat et expliqué. */
    @Test fun aRequestThatCannotStartFailsAtOnce() {
        val alone = Community(File(root, "seul").apply { mkdirs() }, { emptyList() }, { null }, { 0 }, { 0 })
        alone.askShared(A, 4662, "A")
        assertEquals(RemoteFiles.State.FAILED, alone.browse.value!!.state)
        assertEquals("eMule n'est pas démarré", alone.browse.value!!.reason)

        val (b, _) = engine("b", B)
        b.start()
        waitFor("B démarre", 30_000) { runCatching { session(b) }.isSuccess }
        b.community.askShared(A, 0, "A")
        assertEquals(RemoteFiles.State.FAILED, b.community.browse.value!!.state)
        assertTrue(b.community.browse.value!!.reason!!.startsWith("Port invalide"))
        // a low ID without user hash cannot be dialled
        b.community.askShared("0.0.12.0", 4662, "basse")
        waitFor("ID basse refusée", 5_000) { b.community.browse.value?.state == RemoteFiles.State.FAILED }
        assertEquals(Community.LOW_ID_UNREACHABLE, b.community.browse.value!!.reason)
        // CF-62: the screen reads the flag, the reason follows the language
        assertTrue(b.community.browse.value!!.unreachable)
        fr.lillite.partage.core.i18n.Texts.locale = java.util.Locale.ENGLISH
        try {
            // 0.0.13.0 is a low ID too (eD2k reads the address backwards: 0x000D0000 < 2^24); 0.0.12.1 would not be
            b.community.askShared("0.0.13.0", 4662, "basse")
            waitFor("ID basse refusée en anglais", 5_000) { b.community.browse.value?.let { it.state == RemoteFiles.State.FAILED && it.name == "basse" && it.reason != Community.LOW_ID_UNREACHABLE } == true }
            assertTrue(b.community.browse.value!!.reason!!.startsWith("Low ID"))
            assertTrue(b.community.browse.value!!.unreachable)
        } finally { fr.lillite.partage.core.i18n.Texts.locale = java.util.Locale.FRANCE }
    }

    /** VF-6 : personne n'écoute à cette adresse : échec rapide, sans attendre le délai. */
    @Test fun aRefusedConnectionEndsTheRequest() {
        val (b, _) = engine("b", B)
        b.start()
        waitFor("B démarre", 30_000) { runCatching { session(b) }.isSuccess }
        val nobody = freeTcp(C)
        b.community.askShared(C, nobody, "personne")
        waitFor("échec de connexion", 20_000) { b.community.browse.value?.state == RemoteFiles.State.FAILED }
        assertTrue(b.community.browse.value!!.reason!!, b.community.browse.value!!.reason!!.startsWith("Client injoignable"))
    }

    /** VF-4 : une adresse qui accepte sans jamais répondre au Hello finit en échec au bout du délai. */
    @Test fun aSilentAddressTimesOut() {
        val (b, _) = engine("b", B)
        b.start()
        waitFor("B démarre", 30_000) { runCatching { session(b) }.isSuccess }
        b.community.connectWait = 3_000
        val mute = ServerSocket().apply { bind(InetSocketAddress(C, 0)) }
        closers += mute
        val held = java.util.concurrent.CopyOnWriteArrayList<Socket>()
        Thread { runCatching { while (true) held += mute.accept() } }.apply { isDaemon = true }.start()
        closers += AutoCloseable { held.forEach { runCatching { it.close() } } }
        b.community.askShared(C, mute.localPort, "muet")
        assertEquals(RemoteFiles.Phase.CONNECTING, b.community.browse.value!!.phase)
        waitFor("délai de connexion", 20_000) { b.community.browse.value?.state == RemoteFiles.State.FAILED }
        assertTrue(b.community.browse.value!!.reason!!.contains("connexion non établie"))
    }

    /**
     * A client that answers the Hello, then (VF-5) never sends its list, or (VF-6) cuts the
     * connection: the request ends with the reason, and (VF-9) a list sent by another client
     * meanwhile never replaces it.
     */
    @Test fun aClientThatDoesNotAnswerOrCutsEndsTheRequest() {
        val (b, _) = engine("b", B)
        b.start()
        waitFor("B démarre", 30_000) { runCatching { session(b) }.isSuccess }
        b.community.answerWait = 3_000

        val silent = FakePeer(C, cutOnRequest = false).also { closers += it }
        b.community.askShared(C, silent.port, "silencieux")
        waitFor("demande envoyée", 20_000) { b.community.browse.value?.phase == RemoteFiles.Phase.ASKED }
        waitFor("délai de réponse", 20_000) { b.community.browse.value?.state == RemoteFiles.State.FAILED }
        assertTrue(b.community.browse.value!!.reason!!.startsWith("Pas de réponse"))

        val cutter = FakePeer(C, cutOnRequest = true).also { closers += it }
        b.community.answerWait = 60_000
        b.community.askShared(C, cutter.port, "coupeur")
        waitFor("coupure vue", 20_000) { b.community.browse.value?.state == RemoteFiles.State.FAILED }
        assertEquals("Connexion coupée par le client avant sa réponse", b.community.browse.value!!.reason)
    }

    /** VF-4 : eMule s'arrête pendant la demande : elle finit, avec la raison. */
    @Test fun stoppingEmuleEndsTheRequest() {
        val (b, _) = engine("b", B)
        b.start()
        waitFor("B démarre", 30_000) { runCatching { session(b) }.isSuccess }
        val silent = FakePeer(C, cutOnRequest = false).also { closers += it }
        b.community.askShared(C, silent.port, "silencieux")
        waitFor("demande envoyée", 20_000) { b.community.browse.value?.phase == RemoteFiles.Phase.ASKED }
        b.stop()
        assertEquals(RemoteFiles.State.FAILED, b.community.browse.value!!.state)
        assertEquals("eMule arrêté", b.community.browse.value!!.reason)
        assertTrue(!b.community.browse.value!!.unreachable)
    }

    /**
     * VF-1 : 2 Mo seulement pour la liste qu'on a demandée. Un client qui nous envoie de
     * lui-même une « liste » de 300 Ko est coupé ; une petite reste sans effet.
     */
    @Test fun anUnaskedLargeListIsRefused() {
        val (b, portB) = engine("b", B)
        b.start()
        awaitListening(B, portB) // the session exists before it listens (#156)
        fun client(): Socket = Socket().apply {
            bind(InetSocketAddress(C, 0)); connect(InetSocketAddress(B, portB), 5_000); soTimeout = 10_000
            val hello = ByteBuffer.allocate(1 + 1 + 16 + 6 + 4 + 6).order(ByteOrder.LITTLE_ENDIAN)
                .put(0x01).put(16).put(ByteArray(16) { (it + 7).toByte() }).putInt(0x0100007F).putShort(4662).putInt(0).putInt(0).putShort(0).array()
            getOutputStream().write(frame(hello)); getOutputStream().flush()
            val input = DataInputStream(getInputStream())
            input.readUnsignedByte(); val size = Integer.reverseBytes(input.readInt()); input.readFully(ByteArray(size)) // its Hello answer
        }
        fun list(size: Int) = ByteArray(1 + size).also { it[0] = 0x4B }
        fun closedWithin(s: Socket, ms: Int): Boolean {
            s.soTimeout = ms
            return try { s.getInputStream().read() == -1 } catch (_: java.net.SocketTimeoutException) { false } catch (_: java.io.IOException) { true }
        }
        client().use { small ->
            small.getOutputStream().write(frame(list(100_000))); small.getOutputStream().flush()
            assertTrue("une petite liste non demandée ne coupe pas", !closedWithin(small, 3_000))
        }
        client().use { large ->
            runCatching { large.getOutputStream().write(frame(list(300_000))); large.getOutputStream().flush() }
            assertTrue("300 Ko non demandés : connexion coupée", closedWithin(large, 10_000))
        }
    }

    private fun frame(body: ByteArray): ByteArray =
        ByteBuffer.allocate(5 + body.size).order(ByteOrder.LITTLE_ENDIAN).put(0xE3.toByte()).putInt(body.size).put(body).array()

    /** VF-9 : la liste d'un ami surveillé arrive pendant une autre demande : elle ne la remplace pas. */
    @Test fun anotherClientsListDoesNotReplaceTheOneAsked() {
        val share = File(root, "partage-a").apply { mkdirs() }
        File(share, "Carnet.txt").writeText("carnet ".repeat(100))
        val (a, portA) = engine("a", A, share, everybody)
        val (b, _) = engine("b", B)
        a.start(); b.start()
        waitFor("A partage", 60_000) { a.shared.files.value.isNotEmpty() }
        b.community.addFriend("A", A, portA)
        b.community.editFriend(b.community.friends.value.single().key) { it.copy(watchFiles = true) }
        val silent = FakePeer(C, cutOnRequest = false).also { closers += it }
        b.community.askShared(C, silent.port, "silencieux")
        waitFor("demande envoyée", 20_000) { b.community.browse.value?.phase == RemoteFiles.Phase.ASKED }
        b.community.tick() // asks the watched friend's list in the background
        waitFor("liste de l'ami surveillé reçue", 30_000) { File(root, "b/data/fichiers-amis.tsv").isFile }
        val shown = b.community.browse.value!!
        assertEquals("silencieux", shown.name)
        assertEquals(RemoteFiles.State.ASKING, shown.state)
        assertTrue(shown.files.isEmpty())
    }

    /** VF-10 : A nous a écrit (connexion entrante chez B) : la demande passe par elle, sans nouvelle connexion. */
    @Test fun theRequestUsesTheConnectionAlreadyOpen() {
        val share = File(root, "partage-a").apply { mkdirs() }
        File(share, "Carnet.txt").writeText("carnet ".repeat(100))
        val (a, portA) = engine("a", A, share, everybody)
        val (b, portB) = engine("b", B)
        a.start(); b.start()
        waitFor("A partage", 60_000) { a.shared.files.value.isNotEmpty() }
        // A writes to B: B only has the connection A opened
        a.community.sendMessage(B, portB, "B", "bonjour")
        waitFor("B voit A", 30_000) { b.metClients.clients.value.any { it.host == A } }
        assertEquals(1, connections(b))
        b.community.askShared(A, portA, "A")
        waitFor("B reçoit la liste de A", 30_000) { b.community.browse.value?.state == RemoteFiles.State.DONE }
        assertEquals(listOf("Carnet.txt"), b.community.browse.value!!.files.map { it.name })
        assertEquals("aucune nouvelle connexion", 1, connections(b))
    }

    /** VF-12 : A n'accepte que les connexions chiffrées ; connaissant son empreinte, B réessaie chiffré. */
    @Test fun anEncryptedOnlyClientIsReachedWithItsHash() {
        val share = File(root, "partage-a").apply { mkdirs() }
        File(share, "Carnet.txt").writeText("carnet ".repeat(100))
        val (a, portA) = engine("a", A, share, SecurityConfig(obfuscation = 3, community = CommunityConfig(showShared = 2)))
        val (b, _) = engine("b", B)
        a.start(); b.start()
        waitFor("A partage", 60_000) { a.shared.files.value.isNotEmpty() }
        b.community.askShared(A, portA, "A", userHashOf(a))
        waitFor("B reçoit la liste de A", 40_000) { b.community.browse.value?.state != RemoteFiles.State.ASKING }
        assertEquals(b.community.browse.value!!.reason, RemoteFiles.State.DONE, b.community.browse.value!!.state)
        assertEquals(listOf("Carnet.txt"), b.community.browse.value!!.files.map { it.name })
    }

    /** VF-13, VF-15 : la liste reçue revient tout de suite à la réouverture, puis se met à jour ; Réessayer redemande. */
    @Test fun aListSeenLatelyShowsAtOnce() {
        val share = File(root, "partage-a").apply { mkdirs() }
        File(share, "Carnet.txt").writeText("carnet ".repeat(100))
        val (a, portA) = engine("a", A, share, everybody)
        val (b, _) = engine("b", B)
        a.start(); b.start()
        waitFor("A partage", 60_000) { a.shared.files.value.isNotEmpty() }
        b.community.askShared(A, portA, "A")
        waitFor("première liste", 30_000) { b.community.browse.value?.state == RemoteFiles.State.DONE }
        b.community.clearBrowse()
        b.community.askShared(A, portA, "A")
        val again = b.community.browse.value!!
        assertTrue("liste gardée affichée aussitôt", again.refreshing && again.files.map { it.name } == listOf("Carnet.txt"))
        assertEquals(RemoteFiles.State.ASKING, again.state)
        waitFor("mise à jour", 30_000) { b.community.browse.value?.state == RemoteFiles.State.DONE }
        assertTrue(!b.community.browse.value!!.refreshing)
        b.community.retryBrowse()
        assertEquals(RemoteFiles.State.ASKING, b.community.browse.value!!.state)
        waitFor("nouvel essai", 30_000) { b.community.browse.value?.state == RemoteFiles.State.DONE }
    }

    /** VF-8 : une entrée illisible garde les entrées lues avant elle. */
    @Test fun anUnreadableEntryKeepsTheOthers() {
        val c = Community(File(root, "lecture").apply { mkdirs() }, { emptyList() }, { null }, { 0 }, { 0 })
        val good1 = entry("0123456789abcdef0123456789abcdef", "un.txt", 10)
        val good2 = entry("fedcba9876543210fedcba9876543210", "deux.txt", 20)
        // a tag of an unknown type, then garbage
        val bad = ByteBuffer.allocate(16 + 6 + 4 + 3).order(ByteOrder.LITTLE_ENDIAN)
            .put(ByteArray(16)).putInt(0).putShort(0).putInt(1).put(0x7F).put(0x7F).put(0x7F).array()
        val body = ByteBuffer.allocate(4 + good1.size + good2.size + bad.size).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(3).put(good1).put(good2).put(bad).array()
        val (files, unreadable) = c.parseSharedList(body)
        assertEquals(listOf("un.txt", "deux.txt"), files.map { it.name })
        assertEquals(listOf(10L, 20L), files.map { it.size })
        assertEquals(1, unreadable)
    }

    /** Le filtre de protection des noms vaut aussi pour la liste d'un autre client. */
    @Test fun aFilteredNameIsNeverShownInAnotherClientsList() {
        val c = Community(File(root, "filtre").apply { mkdirs() }, { emptyList() }, { null }, { 0 }, { 0 })
        // the same name the classifier's own test refuses
        val refused = entry("0123456789abcdef0123456789abcdef", "something pthc something.avi", 10)
        val good = entry("fedcba9876543210fedcba9876543210", "deux.txt", 20)
        val body = ByteBuffer.allocate(4 + refused.size + good.size).order(ByteOrder.LITTLE_ENDIAN).putInt(2).put(refused).put(good).array()
        val (files, unreadable) = c.parseSharedList(body)
        assertEquals(listOf("deux.txt"), files.map { it.name })
        assertEquals(0, unreadable)
    }

    /** VF-3 : notre liste s'arrête avant 2 000 000 octets, la limite d'eMule et d'aMule. */
    @Test fun ourListFitsInOnePacketEmuleAccepts() {
        val parts = List(30) { ByteArray(100_000) }
        val fit = Community.fitList(parts)
        assertEquals(19, fit.size) // 4 + 19 × 100 000 ≤ 2 000 000 < 4 + 20 × 100 000
        assertEquals(parts.size, Community.fitList(List(30) { ByteArray(100) }).size)
        assertEquals(org.dkf.jed2k.PeerConnection.MAX_LIST_PACKET, 2_000_000)
    }

    private fun entry(md4: String, name: String, size: Int): ByteArray {
        val n = name.toByteArray(Charsets.UTF_8)
        return ByteBuffer.allocate(16 + 4 + 2 + 4 + (1 + 2 + 1 + 2 + n.size) + (1 + 2 + 1 + 4)).order(ByteOrder.LITTLE_ENDIAN).apply {
            put(ByteArray(16) { md4.substring(it * 2, it * 2 + 2).toInt(16).toByte() }).putInt(0).putShort(0).putInt(2)
            put(0x02).putShort(1).put(0x01).putShort(n.size.toShort()).put(n)
            put(0x03).putShort(1).put(0x02).putInt(size)
        }.array()
    }

    /**
     * The smallest eD2k client: answers the Hello, then either stays silent or cuts the
     * connection when asked for its list.
     */
    private class FakePeer(address: String, private val cutOnRequest: Boolean) : AutoCloseable {
        private val server = ServerSocket().apply { bind(InetSocketAddress(address, 0)) }
        val port: Int get() = server.localPort
        private val open = java.util.concurrent.CopyOnWriteArrayList<Socket>()

        init {
            Thread {
                runCatching {
                    while (true) {
                        val s = server.accept()
                        open += s
                        Thread { runCatching { serve(s) } }.apply { isDaemon = true }.start()
                    }
                }
            }.apply { isDaemon = true }.start()
        }

        private fun serve(s: Socket) {
            val input = DataInputStream(s.getInputStream())
            while (true) {
                val proto = input.readUnsignedByte()
                val size = Integer.reverseBytes(input.readInt())
                val body = ByteArray(size).also { input.readFully(it) }
                val opcode = body[0]
                if (proto == 0xE3 && opcode == 0x01.toByte()) { // OP_HELLO
                    val answer = ByteBuffer.allocate(1 + 16 + 6 + 4 + 6).order(ByteOrder.LITTLE_ENDIAN)
                        .put(0x4C).put(ByteArray(16) { (it + 1).toByte() }).putInt(0x0100007F).putShort(port.toShort()).putInt(0).putInt(0).putShort(0).array()
                    val out = ByteBuffer.allocate(5 + answer.size).order(ByteOrder.LITTLE_ENDIAN).put(0xE3.toByte()).putInt(answer.size).put(answer).array()
                    s.getOutputStream().write(out); s.getOutputStream().flush()
                }
                if (proto == 0xE3 && opcode == 0x4A.toByte() && cutOnRequest) { s.close(); return }
            }
        }

        override fun close() {
            runCatching { server.close() }
            open.forEach { runCatching { it.close() } }
        }
    }

    private companion object {
        val A: String = System.getProperty("vf.a", "10.77.0.2")
        val B: String = System.getProperty("vf.b", "10.77.0.3")
        val C: String = System.getProperty("vf.c", "10.77.0.4")
    }
}
