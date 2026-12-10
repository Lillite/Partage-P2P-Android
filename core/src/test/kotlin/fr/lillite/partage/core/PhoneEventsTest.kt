package fr.lillite.partage.core

import org.junit.Assert.assertEquals
import org.junit.Test

/** DG-12 : « Stockage presque plein » dit l'espace libre réel et s'il s'agit de l'état signalé au lancement. */
class PhoneEventsTest {
    @Test fun storageLowText() {
        assertEquals("Stockage presque plein : 4755 Mio libres dans le dossier de téléchargement (état signalé par Android au lancement)",
            PhoneEvents.storageLow(4755, atLaunch = true))
        assertEquals("Stockage presque plein : 120 Mio libres dans le dossier de téléchargement", PhoneEvents.storageLow(120, atLaunch = false))
        assertEquals("Stockage presque plein", PhoneEvents.storageLow(null, atLaunch = false))
        assertEquals("Stockage presque plein : 120 Mio libres dans le dossier de téléchargement, 900 Mio en vidant les caches",
            PhoneEvents.storageLow(120, atLaunch = false, allocatableMio = 900))
    }
}
