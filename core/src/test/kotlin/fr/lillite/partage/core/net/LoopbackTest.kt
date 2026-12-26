package fr.lillite.partage.core.net

import java.io.File
import java.net.Inet4Address
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** DG-34 : les liaisons internes de l'appli passent par 127.0.0.1, jamais par l'adresse « ::1 » qu'Android rend. */
class LoopbackTest {
    @Test fun ipv4Loopback() {
        assertTrue(Loopback.IPV4 is Inet4Address)
        assertEquals("127.0.0.1", Loopback.IPV4.hostAddress)
    }

    /** getLoopbackAddress() rend 127.0.0.1 ici mais ::1 sur Android : aucun test JVM ne verrait la panne, d'où ce contrôle du code. */
    @Test fun nobodyAsksTheSystem() {
        val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "settings.gradle.kts").isFile }
        val modules = (root.listFiles()!!.asList() + File(root, "third-party").listFiles()!!).filter { File(it, "src/main").isDirectory }
        assertTrue(modules.size > 5)
        val guilty = modules.flatMap { m ->
            File(m, "src/main").walkTopDown().filter { it.extension == "kt" || it.extension == "java" }
                .filter { f -> f.name != "Loopback.kt" && "getLoopbackAddress" in f.readText() }.map { it.name }.toList()
        }
        assertEquals("employer Loopback.IPV4", emptyList<String>(), guilty)
    }
}
