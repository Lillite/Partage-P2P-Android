package fr.lillite.partage

import android.content.res.Configuration
import android.graphics.Bitmap
import android.os.SystemClock
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.services.storage.TestStorage
import fr.lillite.partage.i18n.AppLanguage
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import java.util.Locale

/**
 * Lot L9: the main screens replayed in English on the CI emulator (LG-1, LG-3). The emulator's phone stays
 * in French (attendre-android.sh): the app's own language is chosen in the test, as a user does it in
 * Réglages › Apparence (AppLanguage.choose: Android 13+ keeps it, before it is the app's), and « Automatique »
 * is put back at the end. Each page of the bar, the « Plus » panel and Réglages must show English names, and
 * no visible text or TalkBack label may be left in French. Captures light and dark (« -en ») go with the
 * CI reports.
 */
@RunWith(AndroidJUnit4::class)
class ParcoursAnglaisTest {
    private val compose = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain
        .outerRule(AutorisationsAccordees())
        .around(AssistantDejaVu())
        .around(FilsAuEchec())
        .around(compose)

    private val app get() = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as PartageApp
    private val ctx get() = compose.activity

    private fun langue(): String? = runCatching { compose.activity.resources.configuration.locales[0]?.language }.getOrNull()

    /** The app's language, chosen as in Réglages; the screen is rebuilt (a new activity), at most 15 s. */
    private fun choisir(tag: String, attendue: String) {
        compose.runOnUiThread { AppLanguage.choose(compose.activity, tag) }
        val limite = SystemClock.elapsedRealtime() + 15_000L
        while (SystemClock.elapsedRealtime() < limite && langue() != attendue) SystemClock.sleep(100L)
        assertTrue("langue de l'appli : ${langue()} au lieu de $attendue", langue() == attendue)
        compose.waitForIdle()
    }

    private fun capturer(nom: String) {
        compose.waitForIdle()
        val image = compose.onAllNodes(isRoot()).onLast().captureToImage().asAndroidBitmap()
        assertTrue("capture vide : $nom", image.width > 0 && image.height > 0)
        TestStorage().openOutputFile("captures/$nom.png").use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** Every text and TalkBack label of every window, as drawn. */
    private fun textes(): List<String> = compose.onAllNodes(isRoot(), useUnmergedTree = true).fetchSemanticsNodes().flatMap { racine ->
        val vus = mutableListOf<String>()
        fun parcourir(n: SemanticsNode) {
            n.config.getOrNull(SemanticsProperties.Text)?.forEach { vus += it.text }
            n.config.getOrNull(SemanticsProperties.ContentDescription)?.let { vus += it }
            n.children.forEach(::parcourir)
        }
        parcourir(racine)
        vus
    }

    /**
     * The app's own texts whose French differs from their English: a text shown on an English screen that is
     * exactly one of them was left in French. Read from the resources, so titles of feeds or torrents fetched
     * from the internet never count.
     */
    private val enFrancais: Set<String> by lazy {
        fun textesEn(locale: Locale) = ctx.createConfigurationContext(Configuration(ctx.resources.configuration).apply { setLocale(locale) }).resources
        val fr = textesEn(Locale.FRANCE)
        val anglais = textesEn(Locale.US)
        val paires = R.string::class.java.fields.mapNotNull { f ->
            val id = f.getInt(null)
            runCatching { fr.getString(id) to anglais.getString(id) }.getOrNull()
        }
        // a French text that is also an English one somewhere (« Type », « Date ») proves nothing
        val toutAnglais = paires.map { it.second }.toSet()
        paires.filter { (f, e) -> f != e && f.length >= 3 && f !in toutAnglais }.map { it.first }.toSet()
    }

    private fun francais(): List<String> = textes().map { it.trim() }.filter { it in enFrancais }.distinct()

    private fun bar(nom: String) = compose.onNode(hasText(nom) and isSelectable() and hasAnyAncestor(hasTestTag("navigation")))

    private fun parcours(theme: String, nom: String, restes: MutableMap<String, List<String>>) {
        app.prefs.update { it.copy(theme = theme) }
        compose.waitForIdle()
        val s = app.prefs.settings.value
        Tabs.bar(s.tabOrder, s.barSize).forEach { id ->
            // the bar speaks English: « Home », not « Accueil »
            bar(ctx.getString(Tabs.labelRes(id))).performClick()
            compose.waitForIdle()
            francais().takeIf { it.isNotEmpty() }?.let { restes["$id ($nom)"] = it }
            capturer("anglais-$id-$nom")
        }
        bar(ctx.getString(R.string.ux_pagebar_plus)).performClick()
        compose.waitForIdle()
        compose.onAllNodesWithText(ctx.getString(R.string.ux_pagebar_autres_pages)).onLast().assertExists()
        francais().takeIf { it.isNotEmpty() }?.let { restes["plus ($nom)"] = it }
        capturer("anglais-plus-$nom")
        // the « Plus » panel is the last window opened: its tile is the last node of that name
        compose.onAllNodesWithText(ctx.getString(Tabs.labelRes(Tabs.SETTINGS))).onLast().performClick()
        compose.waitForIdle()
        francais().takeIf { it.isNotEmpty() }?.let { restes["reglages ($nom)"] = it }
        capturer("anglais-reglages-$nom")
    }

    @Test
    fun lesEcransPrincipauxEnAnglais() {
        try {
            choisir("en", "en")
            assertTrue("textes anglais chargés", ctx.getString(Tabs.labelRes(Tabs.HOME)) == "Home")
            val restes = linkedMapOf<String, List<String>>()
            parcours("light", "clair", restes)
            parcours("dark", "sombre", restes)
            assertTrue(
                "textes encore en français à l'écran : " + restes.entries.joinToString(" ; ") { (ecran, t) -> "$ecran : ${t.take(20)}" },
                restes.isEmpty(),
            )
        } finally {
            app.prefs.update { it.copy(theme = "system") }
            // « Automatique » again: the emulator's phone is in French
            choisir("", "fr")
        }
    }
}
