package fr.lillite.partage.diag

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/**
 * PF-D5 : un fichier d'état (empreinte d'utilisateur eMule, amis, pairs bannis, .torrent, ports,
 * corbeille…) n'est jamais écrit sur place. Un arrêt brutal pendant l'écriture (Android qui tue
 * l'appli, batterie vide, disque plein) laisserait sinon un fichier à moitié écrit, lu ensuite
 * comme vide ou faux. Chaque écriture passe par writeTextAtomically / writeBytesAtomically,
 * PrivateStore (déjà atomique) ou un fichier temporaire renommé.
 */
class EcrituresAtomiquesTest {
    /** Seule exception : l'effacement de la clé d'identité, réécrite en zéros sur place avant d'être supprimée. */
    private val permis = setOf("IdentityStore.kt:runCatching { f.writeBytes(ByteArray(f.length().toInt())) } // overwrite before delete")

    @Test fun aucuneEcritureSurPlace() {
        val racine = File("..").canonicalFile
        val dossiers = listOf("app", "core", "net-ed2k", "net-bittorrent", "net-i2p", "search").map { File(racine, "$it/src/main/kotlin") }
        val ecrit = Regex("""\.write(Text|Bytes)\(""")
        val trouves = dossiers.filter { it.isDirectory }.flatMap { d ->
            d.walkTopDown().filter { it.extension == "kt" }.flatMap { f ->
                f.readLines().map { it.trim() }.filter { l ->
                    ecrit.containsMatchIn(l) && !l.contains("Atomically") && !l.contains("PrivateStore.write") &&
                        !Regex("""\b(tmp|temp)\w*\.write""", RegexOption.IGNORE_CASE).containsMatchIn(l)
                }.map { "${f.name}:$it" }
            }
        }.filterNot { it in permis }
        assertEquals("écritures sur place : ces fichiers peuvent rester à moitié écrits", emptyList<String>(), trouves)
    }
}
