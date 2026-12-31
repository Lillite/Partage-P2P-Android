package fr.lillite.partage.diag

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * PF-D5 : un fichier d'état (empreinte d'utilisateur eMule, amis, pairs bannis, .torrent, ports,
 * corbeille…) n'est jamais écrit sur place. Un arrêt brutal pendant l'écriture (Android qui tue
 * l'appli, batterie vide, disque plein) laisserait sinon un fichier à moitié écrit, lu ensuite
 * comme vide ou faux. Chaque écriture passe par writeTextAtomically / writeBytesAtomically,
 * PrivateStore (déjà atomique) ou un fichier temporaire renommé.
 */
class EcrituresAtomiquesTest {
    /**
     * Exceptions, chacune justifiée : la clé d'identité réécrite en zéros sur place avant d'être
     * supprimée, et trois fichiers à partager ou à envoyer (export, diagnostic, rapport de bug),
     * écrits juste avant d'être donnés et jamais relus par l'appli. PrivateStore est lui-même
     * l'écriture atomique chiffrée (ses fonctions writeText / writeBytes).
     */
    private val permis = setOf(
        "IdentityStore.kt:runCatching { f.writeBytes(ByteArray(f.length().toInt())) } // overwrite before delete",
        "TorrentFilesModel.kt", "Diagnostic.kt", "BugReport.kt", "PrivateStore.kt",
    )

    /** Un appel d'écriture entière, avec ou sans receveur (`f.writeText(…)`, `apply { writeText(…) }`). */
    private val ecrit = Regex("""(^|[^\w])write(Text|Bytes)\(""")
    private val temporaire = Regex("""\b(tmp|temp)\w*\.write(Text|Bytes)\(""", RegexOption.IGNORE_CASE)

    @Test fun aucuneEcritureSurPlace() {
        val trouves = SourcesDuDepot.fichiers().filter { it.extension == "kt" }.flatMap { f ->
            f.readLines().map { it.trim() }.filterNot { it.startsWith("//") || it.startsWith("*") }.filter { l ->
                // Chaque appel de la ligne est jugé seul : une écriture atomique ne couvre pas une autre écriture à côté.
                ecrit.findAll(l).any { m ->
                    val avant = l.substring(0, m.range.first + 1)
                    !avant.endsWith("PrivateStore.") && !avant.endsWith("fun ") &&
                        !temporaire.containsMatchIn(l.substring(maxOf(0, m.range.first - 24), m.range.last + 1)) &&
                        // un fichier temporaire écrit puis renommé sur la même ligne (`File(d, "x.tmp").apply { writeBytes(b); renameTo(f) }`)
                        !(".tmp\"" in l && "renameTo(" in l)
                }
            }.map { "${f.name}:$it" }
        }.filterNot { t -> t in permis || permis.any { !it.contains(':') && t.startsWith("$it:") } }
        assertEquals("écritures sur place : ces fichiers peuvent rester à moitié écrits", emptyList<String>(), trouves)
    }

    /** Le contrôle voit bien une écriture sur place, avec ou sans receveur (sinon il passerait sans rien vérifier). */
    @Test fun leControleVoitLesEcrituresSurPlace() {
        assertEquals(true, ecrit.containsMatchIn("file.writeText(json)"))
        assertEquals(true, ecrit.containsMatchIn("File(dir, n).apply { writeBytes(b) }"))
        assertEquals(false, ecrit.containsMatchIn("file.writeTextAtomically(json)"))
        assertEquals(true, ecrit.containsMatchIn("a.writeTextAtomically(x); b.writeText(y)"))
    }

    /**
     * PN-9 : un fichier temporaire renommé à la main n'est pas vidé sur le disque : une coupure de
     * courant laisse un fichier vide. Exceptions, chacune justifiée : l'écriture sûre elle-même ; la
     * reprise des deux moteurs, qui vide le fichier avant de renommer ; la base du Flux, écrite par
     * SQLite ; quatre grandes listes téléchargées, prises de nouveau si elles manquent.
     */
    private val renommes = setOf(
        "AtomicWrite.kt", "ResumeWriter.kt", "Ed2kEngine.kt", "FeedDb.kt",
        "IpFilter.kt", "GeoIp.kt", "MediaOffline.kt", "ImdbDataset.kt",
    )

    @Test fun aucunRenommageALaMain() {
        val renomme = Regex("""\b(tmp|temp)\w*\.renameTo\(""", RegexOption.IGNORE_CASE)
        val trouves = SourcesDuDepot.fichiers().filter { it.extension == "kt" && it.name !in renommes }
            .flatMap { f -> f.readLines().filter { renomme.containsMatchIn(it) }.map { "${f.name}:${it.trim()}" } }
        assertEquals("écris par writeTextAtomically, writeBytesAtomically ou writeAtomically", emptyList<String>(), trouves)
    }
}
