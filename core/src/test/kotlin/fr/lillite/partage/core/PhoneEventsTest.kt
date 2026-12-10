package fr.lillite.partage.core

import org.junit.Assert.assertEquals
import org.junit.Test

/** DG-12 : « Stockage presque plein » dit l'espace libre réel et s'il s'agit de l'état signalé au lancement. */
class PhoneEventsTest {
    /** DG-16 : le processus relancé par le service bien avant l'écran n'est pas un démarrage lent. */
    @Test fun firstScreenCountsFromTheScreenOpening() {
        val late = PhoneEvents.firstScreen(5568, 420)
        assertEquals("Premier écran affiché 5568 ms après le lancement, 420 ms après l'ouverture de l'écran", late.text)
        assertEquals(false, late.slow)
        assertEquals(true, PhoneEvents.firstScreen(7000, 6000).slow)
        assertEquals(true, PhoneEvents.firstScreen(7000, null).slow)
        assertEquals(false, PhoneEvents.firstScreen(1129, null).slow)
    }

    @Test fun storageLowText() {
        assertEquals("Stockage presque plein : 4755 Mio libres dans le dossier de téléchargement (état signalé par Android au lancement)",
            PhoneEvents.storageLow(4755, atLaunch = true))
        assertEquals("Stockage presque plein : 120 Mio libres dans le dossier de téléchargement", PhoneEvents.storageLow(120, atLaunch = false))
        assertEquals("Stockage presque plein", PhoneEvents.storageLow(null, atLaunch = false))
        assertEquals("Stockage presque plein : 120 Mio libres dans le dossier de téléchargement, 900 Mio en vidant les caches",
            PhoneEvents.storageLow(120, atLaunch = false, allocatableMio = 900))
    }
}
