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
 * Ferme la fenêtre d'arrêt de l'extérieur et l'assistant de premier lancement s'ils sont affichés,
 * pour que la barre d'onglets soit accessible. Sans effet aux lancements suivants.
 */
fun MacrobenchmarkScope.passerLAssistant() {
    // Macrobenchmark arrête l'appli de force entre deux passages : à chaque lancement, l'appli
    // l'explique (fenêtre « L'appli a été arrêtée », CF-76), qui cache la barre. « Plus tard »,
    // comme un utilisateur.
    device.wait(Until.findObject(By.text("Plus tard")), ATTENTE_ASSISTANT_MS)?.click()
    device.wait(Until.findObject(By.text("Passer")), ATTENTE_ASSISTANT_MS)?.click()
    device.waitForIdle()
}

/**
 * Parcours habituel : chaque page de la barre du bas, les Réglages par le bouton « Plus »,
 * en faisant défiler chaque page vers le bas puis vers le haut,
 * puis retour à la recherche (cahier PF-B11).
 */
fun MacrobenchmarkScope.parcourirLesOnglets() {
    passerLAssistant()
    listOf("Accueil", "Flux", "Torrents", "eMule", "Plus", "Réglages", "Recherche").forEach { nom ->
        device.wait(Until.findObject(By.text(nom)), ATTENTE_MS)?.click()
        device.waitForIdle()
        faireDefiler()
    }
}

/** Ce qu'affiche l'écran (paquet au premier plan, textes et descriptions), pour nommer un échec du parcours. */
fun MacrobenchmarkScope.texteALEcran(): String {
    val textes = device.findObjects(By.text(java.util.regex.Pattern.compile(".+"))).mapNotNull { it.text }
    val descriptions = device.findObjects(By.desc(java.util.regex.Pattern.compile(".+"))).mapNotNull { it.contentDescription }
    return "paquet ${device.currentPackageName}, textes ${textes.take(TEXTES_MAX)}, descriptions ${descriptions.take(TEXTES_MAX)}"
}

private const val TEXTES_MAX = 30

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

/** Touche chaque page de la barre du bas l'une après l'autre, sans défiler (cahier PF-C12). */
fun MacrobenchmarkScope.changerDOnglet() {
    passerLAssistant()
    // Les pages de la barre par défaut, avant comme après le lot 2 OA (Recherche hors de la barre).
    listOf("Accueil", "Flux", "Torrents", "eMule", "Accueil").forEach { nom ->
        // Un onglet introuvable ferait une mesure sans changement d'onglet : l'échec le nomme.
        val onglet = device.wait(Until.findObject(By.text(nom)), ATTENTE_MS)
            ?: device.findObject(By.desc(nom)) // libellés masqués (réglage d'affichage) : nom lu par TalkBack
            ?: error("Onglet « $nom » introuvable dans la barre ; à l'écran : ${texteALEcran()}")
        onglet.click()
        device.waitForIdle()
    }
}

/**
 * Une recherche comme un utilisateur (cahier PF-C14) : saisie lettre par lettre (suggestions de
 * l'historique à chaque lettre), lancement, arrivée des résultats pendant quelques secondes, défilement.
 */
fun MacrobenchmarkScope.chercher() {
    passerLAssistant()
    // L'onglet « Recherche » de la barre, ou, quand il n'y est pas (barre par défaut du lot 2 OA),
    // le bouton de l'Accueil.
    device.wait(Until.findObject(By.text(java.util.regex.Pattern.compile("Recherche|Recherche de fichiers|File search"))), ATTENTE_MS)?.click()
    device.waitForIdle()
    val champ = device.wait(Until.findObject(By.clazz("android.widget.EditText")), ATTENTE_MS) ?: return
    champ.click()
    "ubuntu iso".forEach { lettre ->
        device.executeShellCommand(if (lettre == ' ') "input keyevent 62" else "input text $lettre")
    }
    device.pressEnter()
    device.wait(Until.hasObject(By.textContains("résultats")), ATTENTE_MS)
    Thread.sleep(ARRIVEE_RESULTATS_MS)
    faireDefiler()
}

private const val ARRIVEE_RESULTATS_MS = 6_000L
