package fr.lillite.partage.core.files

import fr.lillite.partage.core.files.PersonalFiles.Kind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** CM-3: personal files told apart from what one shares on purpose. */
class PersonalFilesTest {
    @Test fun `private papers, passwords, mails and photos are recognized`() {
        mapOf(
            "Déclaration.PDF" to Kind.DOCUMENT, "budget 2026.xlsx" to Kind.DOCUMENT, "lettre.odt" to Kind.DOCUMENT,
            "Carte d'identité recto.jpg" to Kind.PAPER, "RIB.png" to Kind.PAPER, "Fiche de paie mars.pdf" to Kind.PAPER,
            "coffre.kdbx" to Kind.SECRET, "wallet.dat" to Kind.SECRET, "id_rsa" to Kind.SECRET, "Mots de passe.txt" to Kind.SECRET,
            "archive.pst" to Kind.MAIL, "contacts.vcf" to Kind.MAIL, "msgstore.db.crypt15" to Kind.BACKUP,
            "IMG_20260714_101010.jpg" to Kind.PHOTO, "PXL_20260714_101010123.mp4" to Kind.PHOTO,
        ).forEach { (name, kind) -> assertEquals(name, kind, PersonalFiles.kindOf(name)) }
        assertEquals(Kind.PHOTO, PersonalFiles.kindOf("vacances.jpg", "/storage/emulated/0/DCIM/Camera"))
        assertEquals(Kind.PHOTO, PersonalFiles.kindOf("a.jpg", "WhatsApp Images"))
    }

    @Test fun `what is usually shared is left alone`() {
        listOf(
            "film.mkv", "chanson.mp3", "ubuntu.iso", "livre.epub", "bd.cbz", "cover.jpg", "lisezmoi.txt", "jeu.zip", "Caribbean.avi",
            "The Passport (1990).mkv", "Le permis de tuer.avi", "sous-titres.srt",
        ).forEach { assertNull(it, PersonalFiles.kindOf(it, "/storage/emulated/0/Download/eMule")) }
    }

    @Test fun `the examples keep the most serious file even after many photos`() {
        val files = (1000..1200).map { "IMG_$it.jpg" to "DCIM" } + ("coffre.kdbx" to "") + ("film.avi" to "")
        val found = PersonalFiles.find(files.asSequence())
        assertEquals(202, found.count)
        assertEquals(setOf(Kind.PHOTO, Kind.SECRET), found.kinds)
        assertEquals(4, found.examples.size)
        assertTrue("coffre.kdbx" in found.examples)
    }
}
