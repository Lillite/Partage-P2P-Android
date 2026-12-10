package fr.lillite.partage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** EM-1 to EM-5 and EM-9: the eMule profile chosen by the app, and the user's choice respected. */
class EmuleAutoTest {
    private val recent = DeviceClass(memoryMb = 16_384, cores = 8)
    private val small = DeviceClass(memoryMb = 2_048, cores = 8)
    private val fewCores = DeviceClass(memoryMb = 6_144, cores = 2)

    /** EM-1: a new install is automatic, and starts from the factory profile. */
    @Test fun newInstallIsAutomatic() {
        val e = EmuleSettings()
        assertTrue(e.profileAuto)
        assertEquals(EmuleAuto.FACTORY.name, e.profile)
        assertTrue("le profil d'usine est exactement les valeurs par défaut", EmuleAuto.matchesProfile(e))
    }

    /** EM-2: everything at full, on Wi-Fi as on mobile data; only a small phone gets eMule's own values. */
    @Test fun choiceTable() {
        assertEquals(EmuleProfile.MAX_SPEED, EmuleAuto.choose(recent, mobile = false).profile)
        assertEquals(EmuleProfile.MAX_SPEED, EmuleAuto.choose(recent, mobile = true).profile)
        assertEquals(EmuleProfile.BALANCED, EmuleAuto.choose(small, mobile = false).profile)
        assertEquals(EmuleProfile.BALANCED, EmuleAuto.choose(fewCores, mobile = true).profile)
        // unknown values (0) never lower anything
        assertEquals(EmuleProfile.MAX_SPEED, EmuleAuto.choose(DeviceClass(0, 0), mobile = false).profile)
        // no automatic choice ever limits sources
        for (d in listOf(recent, small, fewCores)) {
            for (m in listOf(false, true)) {
                val s = EmuleAuto.choose(d, m).profile.applyTo(EmuleSettings())
                assertEquals(0, s.maxSourcesPerFile)
                assertEquals(0, s.maxSourcesTotal)
            }
        }
    }

    /** EM-1, EM-2: the automatic profile is applied, and follows the phone. */
    @Test fun appliesTheChoice() {
        val first = EmuleAuto.reconcile(EmuleSettings(), EmuleAuto.choose(small, false))
        assertEquals(EmuleProfile.BALANCED.name, first.profile)
        assertTrue(first.profileAuto)
        assertEquals(300, first.maxConnections)
        // a small phone gets fewer connections, never fewer Kad searches
        assertEquals(EmuleProfile.MAX_SPEED.applyTo(EmuleSettings()).kadParallel, first.kadParallel)
        val back = EmuleAuto.reconcile(first, EmuleAuto.choose(recent, false))
        assertEquals(EmuleProfile.MAX_SPEED.name, back.profile)
        assertEquals(2_000, back.maxConnections)
        // the same choice again changes nothing
        assertEquals(back, EmuleAuto.reconcile(back, EmuleAuto.choose(recent, true)))
    }

    /** EM-3: the user's privacy choices (shared list, messages) never change with the automatic profile. */
    @Test fun privacyChoicesKept() {
        val mine = EmuleAuto.reconcile(EmuleSettings(), EmuleAuto.choose(recent, false)).copy(showShared = 0, messagesFriendsOnly = false, spamFilter = false)
        val moved = EmuleAuto.reconcile(mine, EmuleAuto.choose(small, false))
        assertTrue("un choix de confidentialité ne coupe pas l'automatique", moved.profileAuto)
        assertEquals(EmuleProfile.BALANCED.name, moved.profile)
        assertEquals(0, moved.showShared)
        assertFalse(moved.messagesFriendsOnly)
        assertFalse(moved.spamFilter)
    }

    /** EM-3: a setting a profile sets, changed by hand, ends the automatic mode and is kept. */
    @Test fun handChangeStopsAutomatic() {
        val auto = EmuleAuto.reconcile(EmuleSettings(), EmuleAuto.choose(recent, false))
        val mine = auto.copy(maxConnections = 500)
        val after = EmuleAuto.reconcile(mine, EmuleAuto.choose(small, false))
        assertFalse(after.profileAuto)
        assertEquals(500, after.maxConnections)
        // a personal setting (not set by profiles) keeps the automatic mode
        val folders = auto.copy(shareSubfolders = !auto.shareSubfolders)
        assertTrue(EmuleAuto.reconcile(folders, EmuleAuto.choose(recent, false)).profileAuto)
        // picking « Automatique » again: reconcile applies it from a matching state
        val again = EmuleProfile.MAX_SPEED.applyTo(after).copy(profileAuto = true)
        assertEquals(EmuleProfile.BALANCED.name, EmuleAuto.reconcile(again, EmuleAuto.choose(small, false)).profile)
    }

    /** EM-3: a profile picked by hand is never replaced. */
    @Test fun pickedProfileStays() {
        val picked = EmuleProfile.DISCREET.applyTo(EmuleSettings()).copy(profileAuto = false, profileAutoChecked = true)
        assertEquals(picked, EmuleAuto.reconcile(picked, EmuleAuto.choose(recent, false)))
    }

    /** EM-4: an older install becomes automatic only if it kept the factory values. */
    @Test fun olderInstalls() {
        val untouched = EmuleSettings(profileAutoChecked = false)
        assertTrue(EmuleAuto.reconcile(untouched, EmuleAuto.choose(recent, false), newInstall = false).profileAuto)
        // a small phone that already ran « Vitesse maximale » keeps it: nothing lowered behind its back
        val smallKept = EmuleAuto.reconcile(untouched, EmuleAuto.choose(small, false), newInstall = false)
        assertFalse(smallKept.profileAuto)
        assertEquals(EmuleProfile.MAX_SPEED.name, smallKept.profile)
        assertEquals(2_000, smallKept.maxConnections)
        // a new install on the same phone gets the automatic choice
        assertEquals(EmuleProfile.BALANCED.name, EmuleAuto.reconcile(untouched, EmuleAuto.choose(small, false), newInstall = true).profile)
        val tuned = EmuleSettings(profileAutoChecked = false, maxConnections = 800)
        val kept = EmuleAuto.reconcile(tuned, EmuleAuto.choose(small, false), newInstall = false)
        assertFalse(kept.profileAuto)
        assertEquals(800, kept.maxConnections)
        val otherProfile = EmuleProfile.BALANCED.applyTo(EmuleSettings(profileAutoChecked = false))
        val stays = EmuleAuto.reconcile(otherProfile, EmuleAuto.choose(recent, false), newInstall = false)
        assertFalse(stays.profileAuto)
        assertEquals(EmuleProfile.BALANCED.name, stays.profile)
    }

    /** EM-5: the reason is said in plain words, with the phone's figures when they matter. */
    @Test fun reasons() {
        assertEquals("Téléphone récent en Wi-Fi : tout au maximum", EmuleAuto.choose(recent, false).reason)
        assertEquals("Téléphone récent en données mobiles : tout au maximum", EmuleAuto.choose(recent, true).reason)
        val r = EmuleAuto.choose(small, false).reason
        assertTrue(r, r.startsWith("Téléphone à 2 Go de mémoire et 8 cœurs"))
        assertTrue(r, r.contains("illimitées"))
    }

    /** EM-9: with the factory settings nothing holds eMule back. */
    @Test fun nothingBlockedByDefault() {
        val e = EmuleSettings()
        assertTrue(e.onMobile)
        assertTrue(e.runsOnMobile())
        assertTrue(e.servers)
        assertTrue(e.autoConnect)
        assertTrue(e.portMapping)
        assertTrue(e.globalSearch)
        assertTrue(e.udpSources)
        assertTrue(e.updateListOnStart)
        assertEquals(0, e.maxSourcesPerFile)
        assertEquals(0, e.maxSourcesTotal)
        val u = UserSettings()
        assertTrue(u.ed2k)
        assertTrue(u.kad)
    }
}
