package fr.lillite.partage.baselineprofile

import androidx.benchmark.macro.MacrobenchmarkScope
import androidx.test.uiautomator.By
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

/** Parcours habituel : chaque onglet de la barre du bas, puis retour à la recherche. */
fun MacrobenchmarkScope.parcourirLesOnglets() {
    passerLAssistant()
    listOf("Accueil", "Torrents", "eMule", "Réglages", "Recherche").forEach { nom ->
        device.wait(Until.findObject(By.text(nom)), ATTENTE_MS)?.click()
        device.waitForIdle()
    }
}
