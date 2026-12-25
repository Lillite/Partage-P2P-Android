package fr.lillite.partage

import android.content.res.Configuration
import android.graphics.Bitmap
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.services.storage.TestStorage
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

/**
 * Lot 2 du site (cahier SI) : la vitrine du site public.
 *
 * SI-54 : chaque écran principal en clair et en sombre, rangé dans `vitrine/` des sorties de test
 * (connected_android_test_additional_output). Le robot vitrine.yml les reprend, les réduit et les garde
 * dans la branche « tableaux » ; le site en fait la galerie (SI-15) et illustre le guide (SI-36).
 * Le téléphone de l'émulateur est mis en français (attendre-android.sh) : les captures sont nommées « -fr ». Les captures
 * anglaises (AppLanguage.READY contient « en ») s'ajouteront sous le suffixe « -en ».
 *
 * SI-55 : le même parcours, lent et filmé (screenrecord) quand l'argument d'instrumentation
 * `vitrineVideo=1` est donné (robot vitrine.yml) ; sinon il est parcouru vite, pour que la navigation
 * filmée reste vérifiée à chaque PR. Le minutage de chaque étape (`vitrine/parcours.json`) donne les
 * sous-titres français et anglais de la vidéo. Le parcours suit l'ordre de [PARCOURS] : « reglages »
 * vient juste après « plus » (le panneau ouvert) et « tous-les-reseaux » juste après « reglages ».
 */
@RunWith(AndroidJUnit4::class)
class VitrineTest {
    private val compose = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain
        .outerRule(AutorisationsAccordees())
        .around(AssistantDejaVu())
        .around(compose)

    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val app get() = instrumentation.targetContext.applicationContext as PartageApp

    private fun onglet(nom: String): SemanticsNodeInteraction =
        compose.onNode(hasText(nom) and isSelectable() and hasAnyAncestor(hasTestTag("navigation")))

    private fun ouvrirOnglet(nom: String) {
        onglet(nom).performClick()
        compose.waitForIdle()
    }

    private fun ouvrirPlus() = ouvrirOnglet("Plus")

    private fun ouvrirTousLesReseaux() {
        compose.onNode(hasSetTextAction() and hasAnyAncestor(hasScrollToIndexAction())).performTextInput("i2pd")
        compose.waitForIdle()
        compose.onAllNodesWithText("Tous les réseaux").onLast().performClick()
        compose.waitForIdle()
    }

    private fun taperRecherche() {
        // Seule la page affichée est composée (KeptPages) : le premier champ est celui de la Recherche.
        compose.onAllNodes(hasSetTextAction()).onFirst().performTextInput(RECHERCHE)
        compose.waitForIdle()
    }

    /** OA-13, OA-16 : la Recherche n'est plus dans la barre par défaut ; l'Accueil l'ouvre. */
    private fun ouvrirRecherche() {
        ouvrirOnglet("Accueil")
        compose.onNode(hasTestTag("accueil-fichiers")).performClick()
        compose.waitForIdle()
        taperRecherche()
    }

    /**
     * Les écrans de la vitrine, dans l'ordre du parcours ; [ECRANS] en donne les noms. Pour « reglages »,
     * le panneau « Plus » (étape précédente) est la dernière fenêtre ouverte : sa tuile est le dernier
     * nœud de ce nom.
     */
    private fun ecran(nom: String) {
        when (nom) {
            "accueil" -> ouvrirOnglet("Accueil")
            "recherche" -> ouvrirRecherche()
            "flux" -> ouvrirOnglet("Flux")
            "torrents" -> ouvrirOnglet("Torrents")
            "emule" -> ouvrirOnglet("eMule")
            "plus" -> ouvrirPlus()
            "reglages" -> compose.onAllNodesWithText("Réglages").onLast().performClick()
            "tous-les-reseaux" -> ouvrirTousLesReseaux()
            else -> error("écran inconnu : $nom")
        }
        compose.waitForIdle()
    }

    private fun capturer(nom: String) {
        compose.waitForIdle()
        SystemClock.sleep(600L) // dernière image dessinée (fin d'animation de la fenêtre)
        // L'écran entier (barre d'état comprise) : le panneau « Plus » est une fenêtre à part,
        // qu'une capture de la racine de l'activité ne montrerait pas.
        val image = instrumentation.uiAutomation.takeScreenshot()
            ?: compose.onAllNodes(isRoot()).onLast().captureToImage().asAndroidBitmap()
        assertTrue("capture vide : $nom", image.width > 0 && image.height > 0)
        TestStorage().openOutputFile("vitrine/$nom.png").use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /**
     * Le mode nuit du système suit le thème capturé : la barre d'état et la barre de navigation
     * prennent alors des icônes claires sur fond sombre (enableEdgeToEdge suit le système), au lieu
     * d'une heure noire sur fond noir. Le mode jour est remis à la fin.
     */
    private fun modeNuit(actif: Boolean) {
        val voulu = if (actif) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
        fun atteint() = compose.activity.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == voulu
        if (atteint()) return
        shellAttendre("cmd uimode night " + if (actif) "yes" else "no")
        // L'activité est recréée (aucun configChanges) : on attend la nouvelle, au plus 10 s.
        val limite = SystemClock.elapsedRealtime() + 10_000L
        while (SystemClock.elapsedRealtime() < limite && !atteint()) SystemClock.sleep(100L)
        compose.waitForIdle()
        SystemClock.sleep(500L) // barres système redessinées avec leurs nouvelles icônes
    }

    private fun captures(theme: String, suffixe: String) {
        modeNuit(theme == "dark")
        try {
            app.prefs.update { it.copy(theme = theme) }
            compose.waitForIdle()
            ECRANS.forEach { nom ->
                ecran(nom)
                capturer("$nom-$suffixe-fr")
            }
        } finally {
            if (theme == "dark") modeNuit(false)
        }
    }

    @Test
    fun capturesClaires() = captures("light", "clair")

    @Test
    fun capturesSombres() = captures("dark", "sombre")

    // ------------------------------------------------------------------ SI-55 parcours filmé

    private fun shell(commande: String): ParcelFileDescriptor = instrumentation.uiAutomation.executeShellCommand(commande)

    /** Lance une commande et attend sa fin (sa sortie est lue jusqu'au bout). */
    private fun shellAttendre(commande: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(shell(commande)).use { it.readBytes().decodeToString() }

    private fun taille(): Long? = shellAttendre("stat -c %s $VIDEO").trim().toLongOrNull()

    @Test
    fun parcoursFilme() {
        val filmer = InstrumentationRegistry.getArguments().getString("vitrineVideo") == "1"
        val pause = if (filmer) PAUSE_MS else 0L
        app.prefs.update { it.copy(theme = "light") }
        compose.waitForIdle()
        var enregistrement: ParcelFileDescriptor? = null
        if (filmer) {
            shellAttendre("rm -f $VIDEO")
            // 720 × 1600 : même rapport que l'écran 1080 × 2400, sous la limite de l'encodeur logiciel.
            enregistrement = shell("screenrecord --size 720x1600 --time-limit 170 --bit-rate 4000000 $VIDEO")
            // Le minutage part de la première image écrite (5 s au plus) : sous-titres à l'heure.
            val limite = SystemClock.elapsedRealtime() + 5_000L
            while (SystemClock.elapsedRealtime() < limite && (taille() ?: 0L) <= 0L) SystemClock.sleep(100L)
        }
        val debut = SystemClock.elapsedRealtime()
        SystemClock.sleep(if (filmer) 1_500L else 0L)
        val etapes = JSONArray()
        PARCOURS.forEach { (nom, fr, en) ->
            val t = SystemClock.elapsedRealtime() - debut
            ecran(nom)
            SystemClock.sleep(pause)
            compose.waitForIdle()
            etapes.put(JSONObject().put("ecran", nom).put("debut_ms", t).put("fin_ms", SystemClock.elapsedRealtime() - debut)
                .put("fr", fr).put("en", en))
        }
        var octets = 0L
        if (filmer) {
            // SIGINT : screenrecord termine proprement le fichier MP4 (index compris).
            shellAttendre("pkill -2 screenrecord")
            SystemClock.sleep(3_000L)
            enregistrement?.close()
            octets = taille() ?: 0L
        }
        // Sans vidéo (screenrecord absent ou en échec), les captures restent publiables : le test le
        // note dans parcours.json au lieu d'échouer, et vitrine.py publie alors sans vidéo.
        val filme = filmer && octets > 10_000L
        val parcours = JSONObject().put("filme", filme).put("video", if (filme) VIDEO else JSONObject.NULL)
            .put("octets", octets).put("etapes", etapes)
        TestStorage().openOutputFile("vitrine/parcours.json").use { it.write(parcours.toString(2).toByteArray()) }
        assertEquals(PARCOURS.size, etapes.length())
    }

    companion object {
        /** Mots tapés dans la recherche (sans la lancer : l'émulateur est en mode avion). */
        const val RECHERCHE = "ubuntu"

        /** Écrans capturés, dans cet ordre (vitrine.py et site.py lisent cette liste). */
        val ECRANS = listOf("accueil", "recherche", "flux", "torrents", "emule", "plus", "reglages", "tous-les-reseaux")

        /** Durée de chaque étape filmée. */
        const val PAUSE_MS = 4_000L

        /** Fichier vidéo sur l'émulateur, récupéré par vitrine-emulateur.sh (adb pull). */
        const val VIDEO = "/data/local/tmp/vitrine.mp4"

        /** Parcours filmé : écran, sous-titre français, sous-titre anglais. */
        val PARCOURS = listOf(
            Triple(
                "accueil",
                "L'accueil : l'état de chaque réseau, les transferts et les débits",
                "Home: each network's state, transfers and speeds",
            ),
            Triple(
                "recherche",
                "Une seule recherche pour eMule, Kad, BitTorrent et les sites publics",
                "One search across eMule, Kad, BitTorrent and public sites",
            ),
            Triple("torrents", "Les torrents : le client BitTorrent complet", "Torrents: the full BitTorrent client"),
            Triple("emule", "eMule : serveurs, Kad, transferts et partages", "eMule: servers, Kad, transfers and shares"),
            Triple("flux", "Les flux RSS, lus et filtrés automatiquement", "RSS feeds, read and filtered automatically"),
            Triple("plus", "Toutes les autres pages, à portée de main", "Every other page, one tap away"),
            Triple("reglages", "Des réglages au maximum par défaut, tous modifiables", "Settings at their maximum by default, all adjustable"),
            Triple("tous-les-reseaux", "Chaque réseau, son état réel et un test", "Each network, its real state and a test"),
        )
    }
}

