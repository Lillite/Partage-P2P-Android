package fr.lillite.partage.bittorrent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** DG-47 : en données mobiles, l'état dit que le profil est automatique et rappelle celui de l'utilisateur. */
class ProfilAfficheTest {
    @Test
    fun leProfilChoisiEstRappeleQuandLaConnexionEnImposeUnAutre() {
        val texte = profileText(BtProfile.MOBILE_DATA, BtProfile.MAX_SPEED)
        assertTrue(texte, texte.startsWith("« ${BtProfile.MOBILE_DATA.label} »"))
        assertTrue(texte, texte.contains("automatique") && texte.contains("« ${BtProfile.MAX_SPEED.label} »"))
    }

    @Test
    fun leProfilChoisiEnServiceEstAfficheSeul() {
        assertEquals("« ${BtProfile.BATTERY.label} »", profileText(BtProfile.BATTERY, BtProfile.BATTERY))
    }
}
