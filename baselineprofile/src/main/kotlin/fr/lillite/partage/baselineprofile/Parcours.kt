package fr.lillite.partage.baselineprofile

import androidx.benchmark.macro.MacrobenchmarkScope
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.Until

const val PAQUET = "fr.lillite.partage"
private const val ATTENTE_MS = 5_000L
private const val ATTENTE_ASSISTANT_MS = 2_000L
private const val FENETRES_MAX = 4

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
 * Ferme les fenêtres du lancement s'il y en a, comme un utilisateur, pour que la barre d'onglets
 * soit accessible : celle d'un arrêt de l'extérieur (« Plus tard », CF-76), celle d'un plantage
 * (« Non merci », JR-34), puis l'assistant de premier lancement (« Passer »). Macrobenchmark
 * arrête l'appli de force entre deux passages, d'où ces fenêtres à chaque lancement ; elles
 * peuvent s'empiler. Sans effet quand aucune n'est affichée. Appelée au lancement, sur l'Accueil :
 * la puce « Plus tard » du Flux n'est pas à l'écran.
 */
fun MacrobenchmarkScope.passerLAssistant() {
    val boutons = java.util.regex.Pattern.compile("Plus tard|Non merci|Passer")
    var fermees = 0
    while (fermees++ < FENETRES_MAX) {
        if (!toucher(By.text(boutons), ATTENTE_ASSISTANT_MS)) break
        device.waitForIdle()
    }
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
        toucher(By.text(nom))
        device.waitForIdle()
        faireDefiler()
    }
    // OA-16 : la Recherche s'ouvre par le bouton « Recherche de fichiers » de l'Accueil, ou par son
    // onglet si on l'a mis dans la barre ; depuis l'Accueil, pour ne pas toucher la catégorie
    // « Recherche » des Réglages. Absente : échec nommé, jamais une mesure vide.
    if (!toucher(By.text(RECHERCHE))) error("Recherche introuvable ; à l'écran : ${texteALEcran()}")
    device.waitForIdle()
    faireDefiler()
}

/** L'onglet « Recherche », ou le bouton « Recherche de fichiers » de l'Accueil (« File search » en anglais). */
private val RECHERCHE = java.util.regex.Pattern.compile("Recherche|Recherche de fichiers|File search|Search")

/**
 * Touche l'élément dès qu'il apparaît (au plus [attente] ms) ; faux s'il n'apparaît pas. Un élément
 * recomposé entre sa recherche et le toucher (StaleObjectException) est cherché à nouveau, une fois.
 */
fun MacrobenchmarkScope.toucher(selecteur: androidx.test.uiautomator.BySelector, attente: Long = ATTENTE_MS): Boolean {
    repeat(2) {
        val objet = device.wait(Until.findObject(selecteur), attente) ?: return false
        try {
            objet.click()
            return true
        } catch (_: androidx.test.uiautomator.StaleObjectException) {
            // recomposé : cherché à nouveau
        }
    }
    return false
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
    // La page peut se recomposer entre la recherche de la zone et le geste (StaleObjectException) :
    // sans zone, pas de défilement, le parcours continue.
    runCatching {
        val zone = device.findObjects(By.scrollable(true)).maxByOrNull { it.visibleBounds.height() } ?: return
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
        // Libellés masqués (réglage d'affichage) : le nom lu par TalkBack.
        if (!toucher(By.text(nom)) && !toucher(By.desc(nom), 0)) error("Onglet « $nom » introuvable dans la barre ; à l'écran : ${texteALEcran()}")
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
    // Une mesure sans recherche aurait l'air valable : l'absence de la page est un échec nommé.
    if (!toucher(By.text(RECHERCHE))) error("Recherche introuvable ; à l'écran : ${texteALEcran()}")
    device.waitForIdle()
    val champ = device.wait(Until.findObject(By.clazz("android.widget.EditText")), ATTENTE_MS)
        ?: error("Champ de recherche introuvable ; à l'écran : ${texteALEcran()}")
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
