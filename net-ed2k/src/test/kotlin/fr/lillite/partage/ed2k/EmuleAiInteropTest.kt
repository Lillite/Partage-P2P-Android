package fr.lillite.partage.ed2k

import fr.lillite.partage.core.Links
import fr.lillite.partage.core.TransferState
import kotlinx.coroutines.runBlocking
import org.dkf.jed2k.protocol.Hash
import org.dkf.jed2k.protocol.kad.KadId
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.util.concurrent.TimeUnit

/**
 * P-7 against a real eMuleAI 1.6 (the project's own Docker image: eMuleAI.exe under Wine).
 *
 * eMuleAI sits behind a firewall that lets in only answers to what it sent (iptables conntrack
 * in its network namespace: a port-restricted cone NAT, the usual home router), so Kad finds it
 * firewalled and it takes our node B as its buddy. A (low ID, forced) finds eMuleAI's source in
 * Kad (type 3, buddy B), asks B for a rendezvous; B relays it over TCP; eMuleAI punches towards
 * A, A's uTP SYN gets through, and A downloads the file over uTP with eMuleAI's own libutp.
 *
 * The network uses 11.11.0.0/16: eMuleAI's Kad refuses private addresses. Needs Docker, sudo
 * (nsenter, iptables) and EMULEAI_INTEROP=1; DOCKER_CMD (default "docker") and EMULEAI_IMAGE
 * (default emuleai/emuleai:1.6.0) can be set.
 */
class EmuleAiInteropTest {
    private lateinit var root: File
    private val engines = java.util.concurrent.CopyOnWriteArrayList<Ed2kEngine>()
    private val docker = (System.getenv("DOCKER_CMD") ?: "docker").split(' ').filter { it.isNotBlank() }
    private val image = System.getenv("EMULEAI_IMAGE") ?: "emuleai/emuleai:1.6.0"

    private fun run(vararg cmd: String, timeoutS: Long = 120, check: Boolean = true): String {
        val p = ProcessBuilder(*cmd).redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readText()
        p.waitFor(timeoutS, TimeUnit.SECONDS)
        if (check && p.exitValue() != 0) throw AssertionError("${cmd.joinToString(" ")} : échec\n$out")
        return out.trim()
    }

    private fun docker(vararg args: String, check: Boolean = true) = run(*(docker + args).toTypedArray(), check = check)

    @Before fun setUp() {
        assumeTrue("EMULEAI_INTEROP absent : test eMuleAI ignoré", System.getenv("EMULEAI_INTEROP") == "1")
        root = Files.createTempDirectory("emuleai").toFile()
        cleanDocker()
        // No masquerading: Docker's NAT rule for the network would also rewrite the source of our
        // own host-to-host Kad packets (sent through lo) to another address of the machine, which
        // Kad then drops (B was never seen reachable). eMuleAI needs no Internet here.
        docker(
            "network", "create", "-o", "com.docker.network.bridge.enable_ip_masquerade=false",
            "--subnet", "$NET.0.0/16", "--gateway", HOST, NETWORK, check = false,
        )
        // A gets an address of its own: eMule keeps one Kad contact per IP and ignores an answer
        // that lists the sender's own IP, so with A behind B's address, B's answers to eMuleAI's
        // buddy search would be empty and dropped as invalid. A second Docker network gives the
        // host a second address (its gateway), reachable from eMuleAI through the host.
        docker(
            "network", "create", "-o", "com.docker.network.bridge.enable_ip_masquerade=false",
            "--subnet", "$NET_A.0.0/16", "--gateway", A_HOST, NETWORK_A, check = false,
        )
    }

    private fun cleanDocker() {
        docker("rm", "-f", CONTAINER, check = false)
        docker("network", "rm", NETWORK, check = false)
        docker("network", "rm", NETWORK_A, check = false)
    }

    @After fun tearDown() {
        engines.forEach { runCatching { it.close() } }
        if (!::root.isInitialized) return
        // eMuleAI's logs, for diagnosis (CI uploads the folder on failure)
        runCatching {
            val keep = File(System.getenv("EMULEAI_LOGS") ?: File(System.getProperty("java.io.tmpdir"), "emuleai-last").path).apply { deleteTree(this); mkdirs() }
            File(root, "eai/logs").listFiles()?.forEach { it.copyTo(File(keep, it.name), true) }
            File(keep, "docker.log").writeText(docker("logs", CONTAINER, check = false))
        }
        runCatching { cleanDocker() }
        deleteTree(root)
    }

    /**
     * Deletes [dir] WITHOUT following symbolic links. eMuleAI's Wine prefix lives in its data
     * folder, and Wine's dosdevices/z: points to "/": File.deleteRecursively() follows it and
     * would erase the whole machine. Links are removed as links, never entered.
     */
    private fun deleteTree(dir: File) {
        val start = dir.toPath()
        if (!Files.exists(start, java.nio.file.LinkOption.NOFOLLOW_LINKS)) return
        Files.walkFileTree(start, object : java.nio.file.SimpleFileVisitor<java.nio.file.Path>() {
            override fun visitFile(f: java.nio.file.Path, a: java.nio.file.attribute.BasicFileAttributes): java.nio.file.FileVisitResult {
                runCatching { Files.deleteIfExists(f) }; return java.nio.file.FileVisitResult.CONTINUE
            }
            override fun visitFileFailed(f: java.nio.file.Path, e: java.io.IOException): java.nio.file.FileVisitResult {
                runCatching { Files.deleteIfExists(f) }; return java.nio.file.FileVisitResult.CONTINUE
            }
            override fun postVisitDirectory(d: java.nio.file.Path, e: java.io.IOException?): java.nio.file.FileVisitResult {
                runCatching { Files.deleteIfExists(d) }; return java.nio.file.FileVisitResult.CONTINUE
            }
        })
    }

    private fun freeTcp(): Int = ServerSocket(0).use { it.localPort }
    private fun freeUdp(): Int = DatagramSocket(0).use { it.localPort }

    private fun engine(name: String, host: String = HOST): Ed2kEngine {
        val dir = File(root, name).apply { mkdirs() }
        val e = Ed2kEngine(
            dataDir = File(dir, "data"),
            downloadDir = File(dir, "recus").apply { mkdirs() },
            serverList = ServerList(File(dir, "data/server.met"), { emptyList() }),
            bundledNodes = { null },
            options = Ed2kOptions(tcpPort = freeTcp(), kadPort = freeUdp(), kad = true, portMapping = false),
            linksConfig = { LinksConfig(ipv6 = false, natTraversal = true, stunServers = emptyList()) },
            // Bound to the test network's address: without it the system may send from another of
            // its addresses (a TEST-NET 192.0.2.x one in some sandboxes), which Kad refuses as bogus
            // and which never matches the address the other side wrote to.
            bindAddress = { InetAddress.getByName(host) },
        )
        engines += e
        return e
    }

    private fun waitFor(what: String, timeoutMs: Long, detail: () -> String = { "" }, ok: () -> Boolean) {
        val until = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < until) {
            if (ok()) return
            Thread.sleep(1_000)
        }
        throw AssertionError("$what : délai dépassé. ${detail()}")
    }

    /** eMule's nodes.dat (version 1): B as the only contact, so that eMuleAI joins our Kad. */
    private fun nodesDat(id: KadId, port: Int, tcp: Int): ByteArray {
        val b = ByteBuffer.allocate(12 + 25).order(ByteOrder.LITTLE_ENDIAN)
        b.putInt(0).putInt(1).putInt(1)
        id.put(b)
        val ip = InetAddress.getByName(HOST).address
        b.putInt(((ip[0].toInt() and 0xFF) shl 24) or ((ip[1].toInt() and 0xFF) shl 16) or ((ip[2].toInt() and 0xFF) shl 8) or (ip[3].toInt() and 0xFF))
        // the Kad version our node announces: eMule never lets an answer of a lower version update a
        // contact (« do not let Kad1 responses overwrite Kad2 ones »), so a higher one here would
        // leave B unrefreshed, then dead, and eMuleAI without anyone to ask for a buddy
        b.putShort(port.toShort()).putShort(tcp.toShort()).put(org.dkf.jed2k.protocol.kad.PacketCombiner.KADEMLIA_VERSION)
        return b.array()
    }

    /**
     * eMuleAI's Kad id (preferencesKad.dat: IPv4, 0, id, no tags): the exact opposite of B's. A
     * firewalled eMule looks for its buddy around the opposite of its own id and only asks nodes
     * whose distance to it fits in eMule's search tolerance (first byte equal): in the real
     * network there are always some, in a two-node test B has to be placed there.
     */
    private fun kadPrefs(b: KadId): ByteArray {
        val id = ByteBuffer.allocate(16)
        b.put(id)
        val opposite = id.array().map { (it.toInt() xor 0xFF).toByte() }.toByteArray()
        return ByteBuffer.allocate(4 + 2 + 16 + 1).order(ByteOrder.LITTLE_ENDIAN).putInt(0).putShort(0).put(opposite).put(0).array()
    }

    /**
     * eMuleAI's data folder: its default config, our settings, B in nodes.dat, a shared file.
     * BindAddr: without it eMuleAI opens dual-stack IPv6 sockets, which fail where the kernel
     * or the container has no IPv6 (error 10047, no port at all). ConnectionChecker: it pings
     * google.com, unreachable from the test network.
     */
    private fun prepareEmuleAi(b: Ed2kEngine, bTcp: Int, data: ByteArray) {
        val dir = File(root, "eai").apply { mkdirs() }
        val seed = "pp-eai-seed"
        docker("rm", "-f", seed, check = false)
        docker("create", "--name", seed, image)
        docker("cp", "$seed:/opt/emuleai/config", dir.path)
        docker("rm", "-f", seed)
        val cfg = File(dir, "config")
        File(cfg, "preferences.ini").writeText(
            """
            [eMule]
            AppVersion=1.6.0
            Nick=eMuleAI-interop
            Port=$EAI_TCP
            UDPPort=$EAI_UDP
            RandomizePortsOnStartup=0
            IncomingDir=Z:\data\Incoming
            TempDir=Z:\data\Temp
            MigrationWizardHandled=1
            MigrationWizardRunOnNextStart=0
            Autoconnect=1
            Reconnect=1
            NetworkKademlia=1
            NetworkED2K=0
            FilterBadIPs=1
            MaxUpload=10000
            MaxDownload=10000
            CheckDiskspace=0
            Verbose=1
            FullVerbose=1
            SaveLogToDisk=1
            SaveDebugToDisk=1
            LogNatTraversalEvents=1
            EnableNatTraversal=1
            ConnectionChecker=0
            ConnectionCheckerServer=
            BindAddr=$EAI
            [UPnP]
            EnableUPnP=0
            [eMuleAI]
            LogNatTraversalEvents=1
            ConnectionChecker=0
            ConnectionCheckerServer=
            """.trimIndent().replace("\n", "\r\n") + "\r\n",
        )
        File(cfg, "nodes.dat").writeBytes(nodesDat(b.kadSelfId!!, b.kadUdpPort, bTcp))
        File(cfg, "preferencesKad.dat").writeBytes(kadPrefs(b.kadSelfId!!))
        File(dir, "Incoming").mkdirs()
        File(dir, "Temp").mkdirs()
        File(dir, "logs").mkdirs()
        File(dir, "Incoming/$FILE").writeBytes(data)
    }

    private fun startEmuleAi() {
        // The image re-executes itself as PUID and its own files belong to 1000: any other uid
        // cannot replace its configuration and the container stops (GitHub runners are 1001).
        // So always 1000, with /data open to it (no symlink is followed: plain files we wrote).
        val uid = "1000"
        val gid = "1000"
        Files.walk(File(root, "eai").toPath()).use { paths ->
            paths.filter { !Files.isSymbolicLink(it) }.forEach { p ->
                val f = p.toFile()
                f.setReadable(true, false); f.setWritable(true, false)
                if (Files.isDirectory(p, java.nio.file.LinkOption.NOFOLLOW_LINKS)) f.setExecutable(true, false)
            }
        }
        docker(
            "run", "-d", "--name", CONTAINER, "--network", NETWORK, "--ip", EAI,
            "-e", "DISPLAY_MODE=novnc", "-e", "PUID=$uid", "-e", "PGID=$gid",
            "-e", "EMULE_TCP_PORT=$EAI_TCP", "-e", "EMULE_UDP_PORT=$EAI_UDP",
            "-v", "${File(root, "eai").path}:/data", image,
        )
        // The firewall, before Wine has even started eMuleAI: answers only.
        val pid = docker("inspect", "-f", "{{.State.Pid}}", CONTAINER)
        val ns = listOf("sudo", "-n", "nsenter", "-t", pid, "-n", "iptables")
        for (rule in listOf(
            listOf("-A", "INPUT", "-i", "lo", "-j", "ACCEPT"),
            listOf("-A", "INPUT", "-m", "conntrack", "--ctstate", "ESTABLISHED,RELATED", "-j", "ACCEPT"),
            listOf("-A", "INPUT", "-p", "icmp", "-j", "ACCEPT"),
            listOf("-A", "INPUT", "-j", "DROP"),
        )) run(*(ns + rule).toTypedArray())
    }

    private fun eaiLog(): String = runCatching {
        File(root, "eai/logs").listFiles()?.sortedBy { it.lastModified() }?.joinToString("\n") { f ->
            "--- ${f.name}\n" + f.readText(Charsets.UTF_16LE).lines().filter { it.contains("NAT", true) || it.contains("Kad", true) || it.contains("uTP", true) || it.contains("buddy", true) }.takeLast(60).joinToString("\n")
        } ?: ""
    }.getOrDefault("")

    @Test fun downloadsFromALowIdEmuleAiThroughRendezvousAndUtp() = runBlocking {
        fr.lillite.partage.core.Journal.level = fr.lillite.partage.core.Journal.Level.DEBUG
        val a = engine("a", A_HOST)
        val b = engine("b")
        b.start()
        a.start()
        waitFor("Kad démarré", 30_000) { b.kadSelfId != null && a.kadSelfId != null }
        // A and B know each other (two addresses of the host on the test network)
        assertTrue(a.kadBootstrap(HOST, b.kadUdpPort))
        assertTrue(b.kadBootstrap(A_HOST, a.kadUdpPort))

        val data = ByteArray(4_000_000).also { java.util.Random(23).nextBytes(it) }
        val bTcp = b.runningTcpPort
        prepareEmuleAi(b, bTcp, data)
        startEmuleAi()

        waitFor("B joignable (test de pare-feu Kad)", 240_000, { "B ${b.kadTcpFirewalled}" }) { b.kadTcpFirewalled == false }
        // On a two-node Kad, eMuleAI asks B for a firewall check about 60 s before its first buddy
        // search (2 min after start) and then refuses B for 180 s ("Kad firewall check collision");
        // its NAT would drop a later answer, so B is taken at the next search, 20 minutes on.
        waitFor("eMuleAI prend B comme buddy", 1_560_000, { b.buddy.state().toString() + "\n" + eaiLog() }) {
            b.buddy.state().servedClient?.startsWith(EAI) == true
        }
        // Only now is A made low ID: a Kad node serves one buddy, and B must be eMuleAI's (earlier,
        // A would have taken B for itself and eMuleAI's request would go unanswered).
        a.kadForceFirewalled(true)
        val md4 = File(root, "eai/Incoming/$FILE").let { f -> java.io.RandomAccessFile(f, "r").use { Ed2kHasher.hash(it.channel, f.length()) } }.md4Hex
        a.add(Links.parse("ed2k://|file|$FILE|${data.size}|$md4|/")!!)
        val got = File(root, "a/recus/$FILE")
        // eMuleAI publishes itself as a Kad source only on nodes whose answers list other contacts
        // (an empty or self-only KADEMLIA2_RES is an invalid response to it): a two-node Kad cannot
        // give A that source. A is therefore handed what the Kad source entry would carry (the
        // source, its buddy and buddy ID); everything after that is the real exchange: rendezvous
        // relayed by B, eMuleAI's punching, uTP, then the eD2k download.
        Thread.sleep(10_000)
        if (a.emuleAiNatT.state().requested == 0) {
            val (eaiHash, buddyId) = b.buddy.servedClient() ?: error("B ne sert plus eMuleAI")
            assertTrue("rendez-vous lancé", a.emuleAiNatT.rendezvous(
                eaiHash, Hash.fromString(md4), InetSocketAddress(EAI, EAI_UDP),
                InetSocketAddress(HOST, b.kadUdpPort), buddyId,
            ))
        }
        waitFor("téléchargement depuis eMuleAI par rendez-vous et uTP", 900_000, {
            "A ${a.transfers.value} ${a.emuleAiNatT.state()} B ${b.buddy.state()} relayés ${b.buddy.reasksRelayed}\n" +
                "JOURNAL\n" + fr.lillite.partage.core.Journal.recent().takeLast(120).joinToString("\n") + "\n" + eaiLog()
        }) { a.transfers.value.firstOrNull()?.state == TransferState.FINISHED }
        assertArrayEquals(data, got.readBytes())
        assertTrue("rendez-vous demandé par A : ${a.emuleAiNatT.state()}", a.emuleAiNatT.state().requested >= 1)
        assertTrue("relayé par B", b.buddy.reasksRelayed >= 1)
        assertTrue("flux uTP ouvert", a.emuleAiNatT.state().opened >= 1)
    }

    private companion object {
        const val NETWORK = "pp-eai-net"
        const val CONTAINER = "pp-eai"
        const val NET = "11.11"
        const val HOST = "11.11.0.1"
        const val NETWORK_A = "pp-eai-net-a"
        const val NET_A = "11.12"
        const val A_HOST = "11.12.0.1"
        const val EAI = "11.11.0.2"
        const val EAI_TCP = 4662
        const val EAI_UDP = 4672
        const val FILE = "partage-natt-emuleai.bin"
    }
}
