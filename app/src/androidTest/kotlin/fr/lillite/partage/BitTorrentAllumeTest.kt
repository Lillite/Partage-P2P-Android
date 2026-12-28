package fr.lillite.partage

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** DG-42 : BitTorrent allumé alors que les réseaux tournent déjà démarre aussitôt, sans les redémarrer. */
@RunWith(AndroidJUnit4::class)
class BitTorrentAllumeTest {
    private val app get() = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as PartageApp
    private val avant = app.prefs.settings.value

    @After
    fun remettre() {
        app.engines.stop()
        app.prefs.update { avant }
    }

    @Test
    fun allumerDemarreSansRelancerLesReseaux() {
        app.engines.stop()
        app.prefs.update { it.copy(bittorrent = false, ed2k = false, kad = false, vpnKillSwitch = false) }
        app.engines.start()
        assertTrue(app.engines.started)
        assertFalse(app.engines.torrent.isRunning)

        app.prefs.update { it.copy(bittorrent = true) }
        app.engines.applySettings()
        val etat = runBlocking { withTimeoutOrNull(60_000) { app.engines.torrentStatus.first { it.running } } }
        assertNotNull("BitTorrent n'a pas démarré : ${app.engines.torrentStatus.value}", etat)
        assertTrue(app.engines.torrent.isRunning)
    }
}
