package fr.lillite.partage.ed2k

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SdcDlpTest {
    @Test fun common_clients_and_mods_pass() {
        for (client in listOf("eMule v0.50a", "eMule v0.70b", "aMule 2.3.3", "eMule v0.60d")) {
            assertNull(client, SdcDlp.judge("http://emule-project.net", "", client))
        }
        for (mod in listOf("MorphXT 12.7", "Xtreme 9.1", "ScarAngel 4.1", "eMuleAI 1.6", "Partage P2P", "beba 2.72")) {
            assertNull(mod, SdcDlp.judge("bob", mod, "eMule v0.50a"))
        }
        for (nick in listOf("http://emule-project.net", "http://www.aMule.org", "Partage P2P")) {
            assertNull(nick, SdcDlp.judge(nick, "", "eMule v0.50a"))
        }
    }

    @Test fun catches_listed_leechers() {
        assertNotNull(SdcDlp.judge("x", "FX eMule 1.0", ""))
        assertNotNull(SdcDlp.judge("x", "", "eMule Compat v0.40"))
        assertNotNull(SdcDlp.judge("[PPMule] user", "", ""))
        // the DLL's StrStrI: case ignored where it is
        assertNotNull(SdcDlp.judge("x", "speedload 2", ""))
    }

    @Test fun known_spam_adverts() {
        assertTrue(SdcDlp.isSpam("Get eMule PRO Ultra now"))
        assertFalse(SdcDlp.isSpam("Salut, tu aurais la suite de ce fichier ?"))
    }

    @Test fun off_by_default_and_only_through_the_setting() {
        assertFalse(AntiLeechConfig().sdcLists)
    }
}
