package fr.lillite.partage

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.net.InetAddress
import java.net.ServerSocket

/** DG-49 : le chat IRC d'eMule suit son interrupteur, sans passer par le bouton « Se reconnecter ». */
@RunWith(AndroidJUnit4::class)
class ChatIrcEmuleTest {
    private val app get() = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as PartageApp
    private val avant = app.prefs.settings.value
    private val serveur = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).apply { soTimeout = 30_000 }

    @After
    fun remettre() {
        app.engines.stop()
        app.prefs.update { avant }
        serveur.close()
    }

    @Test
    fun allumePuisCoupeAussitotLeChatNeRestePasConnecte() {
        preparer()
        app.prefs.update { it.copy(emule = it.emule.copy(ircEnabled = true)) }
        app.engines.applySettings()
        app.prefs.update { it.copy(emule = it.emule.copy(ircEnabled = false)) }
        app.engines.applySettings()
        serveur.soTimeout = 5_000
        // jamais connecté, ou connecté puis fermé : dans les deux cas rien ne reste ouvert
        runCatching { serveur.accept() }.getOrNull()?.use { client ->
            client.soTimeout = 30_000
            val lignes = client.getInputStream().bufferedReader()
            generateSequence { lignes.readLine() }.forEach { _ -> }
        }
    }

    private fun preparer() {
        app.engines.stop()
        app.prefs.update {
            it.copy(
                bittorrent = false, ed2k = false, kad = false, vpnKillSwitch = false,
                emule = it.emule.copy(ircEnabled = false, ircServer = "127.0.0.1", ircPort = serveur.localPort, ircTls = false),
            )
        }
        app.engines.start()
    }

    @Test
    fun leChatSeConnecteEtSeCoupeAvecSonInterrupteur() {
        preparer()

        app.prefs.update { it.copy(emule = it.emule.copy(ircEnabled = true)) }
        app.engines.applySettings()
        serveur.accept().use { client -> // échoue au bout de 30 s si rien ne se connecte
            client.soTimeout = 30_000
            val lignes = client.getInputStream().bufferedReader()
            assertTrue(generateSequence { lignes.readLine() }.any { it.startsWith("NICK ") })

            app.prefs.update { it.copy(emule = it.emule.copy(ircEnabled = false)) }
            app.engines.applySettings()
            // la fin du flux, ou l'expiration du délai si le chat reste connecté
            generateSequence { lignes.readLine() }.forEach { _ -> }
        }
    }
}
