package fr.lillite.partage.baselineprofile

import androidx.benchmark.macro.junit4.BaselineProfileRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Produit le profil de démarrage (Baseline Profile) : la liste du code utilisé au lancement et
 * dans les onglets. Android le compile à l'avance à l'installation, l'appli démarre et
 * s'affiche plus vite (effet seulement sur la version optimisée, pas sur l'APK de débogage).
 *
 * ./gradlew :app:generateBaselineProfile (émulateur Android 13 ou plus récent branché)
 */
@RunWith(AndroidJUnit4::class)
class ProfilDeDemarrage {
    @get:Rule
    val rule = BaselineProfileRule()

    @Test
    fun produire() = rule.collect(packageName = PAQUET, includeInStartupProfile = true) {
        accorderAutorisations()
        pressHome()
        startActivityAndWait()
        parcourirLesOnglets()
    }
}
