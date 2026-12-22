package fr.lillite.partage.baselineprofile

import androidx.benchmark.macro.MacrobenchmarkScope
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.Until

const val PAQUET = "fr.lillite.partage"
private const val ATTENTE_MS = 5_000L
private const val ATTENTE_ASSISTANT_MS = 2_000L

/** Autorisations accordées d'avance : la fenêtre système ne doit pas cacher l'appli. */
fun MacrobenchmarkScope.accorderAutorisations() {
    listOf(
        "android.permission.POST_NOTIFICATIONS",
        "android.permission.ACCESS_LOCAL_NETWORK",
        "android.permission.WRITE_EXTERNAL_STORAGE",
    ).forEach {
        device.executeShellCommand("pm grant $PAQUET $it")
    }
}

/**
 * Ferme l'assistant de premier lancement s'il est affiché (« Passer », comme un utilisateur),
 * pour que la barre d'onglets soit accessible. Sans effet aux lancements suivants.
 */
fun MacrobenchmarkScope.passerLAssistant() {
    device.wait(Until.findObject(By.text("Passer")), ATTENTE_ASSISTANT_MS)?.click()
    device.waitForIdle()
}

/**
 * Parcours habituel : chaque page de la barre du bas, les Réglages par le bouton « Plus »,
 * en faisant défiler chaque page vers le bas puis vers le haut,
 * puis la recherche, ouverte depuis l'Accueil (cahier PF-B11, OA-16).
 */
fun MacrobenchmarkScope.parcourirLesOnglets() {
    passerLAssistant()
    // Réglages par « Plus » d'abord : BitTorrent et eMule ont aussi un sous-onglet « Réglages » (OA-19, OA-20)
    listOf("Accueil", "Plus", "Réglages", "Flux", "Torrents", "eMule", "Accueil").forEach { nom ->
        device.wait(Until.findObject(By.text(nom)), ATTENTE_MS)?.click()
        device.waitForIdle()
        faireDefiler()
    }
    // OA-16 : la Recherche s'ouvre par le bouton « Recherche de fichiers » de l'Accueil (texte
    // français ou anglais, selon la langue du téléphone)
    (device.wait(Until.findObject(By.text("Recherche de fichiers")), ATTENTE_MS) ?: device.findObject(By.text("File search")))?.click()
    device.waitForIdle()
    faireDefiler()
}

/** Fait défiler la plus grande zone défilante de la page, s'il y en a une, aller et retour. */
fun MacrobenchmarkScope.faireDefiler() {
    val zone = device.findObjects(By.scrollable(true)).maxByOrNull { it.visibleBounds.height() } ?: return
    runCatching {
        zone.setGestureMargin(device.displayWidth / 10)
        zone.fling(Direction.DOWN)
        device.waitForIdle()
        zone.fling(Direction.UP)
        device.waitForIdle()
    }
}
