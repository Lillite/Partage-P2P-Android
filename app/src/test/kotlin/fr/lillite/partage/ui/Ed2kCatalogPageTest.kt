package fr.lillite.partage.ui

import fr.lillite.partage.automation.Backups
import fr.lillite.partage.nav.PageRegistry
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** RS-105: the eMule catalogue's live base is never copied by the backup; its page is found by its words. */
class Ed2kCatalogPageTest {
    @Test fun rs105TheBackupNeverCopiesTheLiveCatalogue() {
        listOf("ed2k/catalogue-emule.db", "ed2k/catalogue-emule.db-wal", "ed2k/catalogue-emule.db-shm", "ed2k/catalogue-emule.db-journal")
            .forEach { assertTrue(it, Backups.CATALOG_FILES.matches(it)) }
        listOf("ed2k/index-emule.tsv", "ed2k/known.met", "autre/catalogue-emule.db").forEach { assertFalse(it, Backups.CATALOG_FILES.matches(it)) }
    }

    @Test fun rs137TheBackupNeverCopiesTheLiveEmuleIndexButKeepsItsJournal() {
        listOf("ed2k/index-emule.db", "ed2k/index-emule.db-wal", "ed2k/index-emule.db-shm", "ed2k/index-emule.db-journal")
            .forEach { assertTrue(it, Backups.EMULE_INDEX_FILES.matches(it)) }
        assertFalse(Backups.EMULE_INDEX_FILES.matches("ed2k/index-emule.tsv"))
    }

    @Test fun rs113TheImportPageIsFoundForDelugeAndTheCatalogue() {
        val words = PageRegistry.resolve("bt-import")!!.keywords
        listOf("deluge", "libtorrent", "fastresume", "catalogue").forEach { w -> assertTrue(w, w in words) }
    }
}
