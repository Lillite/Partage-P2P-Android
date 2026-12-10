package fr.lillite.partage

import fr.lillite.partage.bittorrent.BtSettings
import fr.lillite.partage.core.SealedFields
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * DG-13 : clés Torznab, mots de passe de proxy (eMule, BitTorrent) et de l'interface web sont
 * scellés dans le document de réglages enregistré ; DG-14 : la lecture d'un .torrent quitte le fil principal.
 */
class SealedSettingsTest {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val seal: (ByteArray) -> ByteArray = { b -> b.reversedArray() + 1 }
    private val open: (ByteArray) -> ByteArray = { b -> b.copyOf(b.size - 1).reversedArray() }

    private val settings = UserSettings(
        indexers = listOf(Indexer("Indexeur test", "https://indexeur.example/api", "cle-torznab-42")),
        webUiPassword = "mdp-web-42", webUiGuestPassword = "mdp-invite-42",
        emule = EmuleSettings(proxy = "192.0.2.4:1080", proxyUser = "u", proxyPassword = "mdp-proxy-emule-42"),
        bt = BtSettings(proxyPassword = "mdp-proxy-bt-42"),
    )

    @Test fun everySecretOfTheSettingsIsSealedAndComesBack() {
        val plain = json.encodeToString(UserSettings.serializer(), settings)
        val stored = SealedFields.seal(plain, seal)
        for (s in listOf("cle-torznab-42", "mdp-web-42", "mdp-invite-42", "mdp-proxy-emule-42", "mdp-proxy-bt-42")) assertFalse(s, stored.contains(s))
        assertEquals(settings, json.decodeFromString(UserSettings.serializer(), SealedFields.open(stored, open)))
    }

    @Test fun settingsSavedBeforeAreReadAsIs() {
        val plain = json.encodeToString(UserSettings.serializer(), settings)
        assertTrue(SealedFields.hasPlain(plain))
        assertEquals(settings, json.decodeFromString(UserSettings.serializer(), SealedFields.open(plain, open)))
    }

    @Test fun addingATorrentFileReadsItOffTheMainThread() {
        val src = File("src/main/kotlin/fr/lillite/partage/MainViewModel.kt").readText()
        val body = src.substringAfter("fun openAddFile(").substringBefore("\n    fun ")
        val launch = body.indexOf("viewModelScope.launch(kotlinx.coroutines.Dispatchers.Default)")
        assertTrue(body, launch >= 0)
        assertTrue("preview hors de la coroutine", body.indexOf("engines.torrent.preview(") > launch)
        assertTrue(src.contains("previewJob?.cancel()"))
    }

    /** Relecture : un résultat en retard (fichier ou magnet précédent) ne remplace jamais la feuille d'un autre ajout. */
    @Test fun aLateResultNeverLandsOnAnotherSheet() {
        val src = File("src/main/kotlin/fr/lillite/partage/MainViewModel.kt").readText()
        val file = src.substringAfter("fun openAddFile(").substringBefore("\n    fun ")
        assertTrue(file.contains("addTokens.incrementAndGet()") && file.contains("updateAdd(token)"))
        assertTrue("le magnet en cours doit être annulé", file.contains("metadataJob?.cancel()"))
        assertTrue("égalité de data class", !file.contains("compareAndSet"))
        val link = src.substringAfter("metadataJob = viewModelScope.launch {").substringBefore("\n    fun ")
        assertTrue(link.contains("updateAdd(token)") && !link.contains("_addRequest.value?.copy"))
        assertTrue(src.contains("cur.token == token"))
    }
}
