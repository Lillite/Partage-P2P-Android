package fr.lillite.partage.diag

import org.junit.Assert.assertTrue
import java.io.File

/**
 * The main sources of every module, for the source checks (PF-D4, PF-D5). A missing folder fails
 * the check instead of passing it with nothing read.
 */
internal object SourcesDuDepot {
    private val modules = listOf(
        "app", "core", "net-ed2k", "net-bittorrent", "net-i2p", "net-tribler", "search",
        "extension-python", "extension-python-contrat", "extension-rar", "extension-rar-contrat",
    )

    /** The repository: the tests run from app/, the check finds it from wherever it runs. */
    val racine: File = generateSequence(File("").absoluteFile) { it.parentFile }
        .first { File(it, "settings.gradle.kts").isFile || it.parentFile == null }

    /** Every .kt and .java file of the main sources; at least [minimum] files, or the check fails. */
    fun fichiers(minimum: Int = 300): List<File> {
        val dossiers = modules.map { File(racine, "$it/src/main/kotlin") } + File(racine, "core/src/main/java")
        dossiers.forEach { assertTrue("dossier de sources introuvable : $it", it.isDirectory) }
        val tous = dossiers.flatMap { d -> d.walkTopDown().filter { it.extension == "kt" || it.extension == "java" }.toList() }
        assertTrue("seulement ${tous.size} fichiers lus (au moins $minimum attendus)", tous.size >= minimum)
        return tous
    }
}
