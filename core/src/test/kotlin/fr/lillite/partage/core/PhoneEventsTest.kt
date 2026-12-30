package fr.lillite.partage.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** DG-12 : « Stockage presque plein » dit l'espace libre réel et s'il s'agit de l'état signalé au lancement. */
class PhoneEventsTest {
    /** PF-B13 : l'état de compilation du profil de démarrage, en clair dans le Journal. */
    @Test fun profileStateIsReadable() {
        assertEquals("Profil de démarrage : appli compilée avec le profil", PhoneEvents.profileState(compiled = true, enqueued = false, code = 1))
        assertTrue(PhoneEvents.profileState(compiled = false, enqueued = true, code = 2).contains("en attente"))
        assertTrue(PhoneEvents.profileState(compiled = false, enqueued = false, code = 65536).contains("code 65536"))
    }

    /** PF-B14 : les temps réels du téléphone, en ms depuis le lancement ; absents = non écrits. */
    @Test fun startTimesFromAndroid() {
        val ms = 1_000_000L
        assertEquals("Démarrage mesuré par Android : appli liée 40 ms, Application.onCreate 95 ms, premier affichage 610 ms, affichage complet 880 ms",
            PhoneEvents.startTimes(1000 * ms, 1040 * ms, 1095 * ms, 1610 * ms, 1880 * ms))
        assertEquals("Démarrage mesuré par Android : premier affichage 610 ms", PhoneEvents.startTimes(1000 * ms, null, null, 1610 * ms, null))
        assertEquals(null, PhoneEvents.startTimes(null, 1, 2, 3, 4))
        assertEquals(null, PhoneEvents.startTimes(1000 * ms, null, null, null, null))
        // Un temps antérieur au lancement (horloge d'un autre démarrage) n'est pas affiché.
        assertEquals(null, PhoneEvents.startTimes(1000 * ms, 10, null, null, null))
    }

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

    /** Relecture : un lancement lent par l'icône (Application.onCreate compris) reste signalé. */
    @Test fun aSlowLaunchFromTheIconIsStillFlagged() {
        // The screen opened right after the process (slow app start): the whole time counts.
        val f = PhoneEvents.firstScreen(6500, 5200)
        assertEquals("Premier écran affiché 6500 ms après le lancement, 5200 ms après l'ouverture de l'écran", f.text)
        assertEquals(true, f.slow); assertEquals(6500L, f.ms)
        // Android 15+ says the process was started for the screen: whole time, whatever the gap.
        assertEquals(true, PhoneEvents.firstScreen(7000, 900, startedForScreen = true).slow)
        // Started by the service, screen opened later: only the screen time counts.
        assertEquals(false, PhoneEvents.firstScreen(7000, 900, startedForScreen = false).slow)
        assertEquals(900L, PhoneEvents.firstScreen(7000, 900, startedForScreen = false).ms)
    }

    /** DG-64 : écran ouvert des heures après un lancement en arrière-plan : le lancement ne dit rien de l'attente. */
    @Test fun screenOpenedLongAfterABackgroundStart() {
        val f = PhoneEvents.firstScreen(7_200_700, 700, startedForScreen = false)
        assertEquals("Premier écran affiché 700 ms après son ouverture (appli en arrière-plan depuis 7200 s)", f.text)
        assertEquals(false, f.slow)
    }
}
