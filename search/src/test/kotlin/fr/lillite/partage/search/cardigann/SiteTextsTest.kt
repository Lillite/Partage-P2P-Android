package fr.lillite.partage.search.cardigann

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.yaml.snakeyaml.Yaml

/** RS-203 to RS-206 (cahier RS lot 20f): the texts of the site definitions in French, at display only. */
class SiteTextsTest {
    @Test fun rs205NamesChoicesAndNotesOfTheSettingsAreInFrench() {
        assertEquals("Tri demandé au site", SiteTexts.label("Sort requested from site"))
        assertEquals("Ordre demandé au site", SiteTexts.label("Order requested from site"))
        // a name of the site inside the text is kept, the rest is French
        assertEquals("Tri demandé à Exemple", SiteTexts.label("Sort requested from Exemple"))
        assertEquals("date d'ajout", SiteTexts.option("created"))
        assertEquals("décroissant", SiteTexts.option("desc"))
        assertEquals(
            "Pour de meilleurs résultats, règle <b>Torrents pro Seite:</b> sur <b>100</b> dans la page <b>UserCP</b> de ton compte. Par défaut : <i>15</i>.",
            SiteTexts.text("For best results, change the <b>Torrents pro Seite:</b> setting to <b>100</b> on your <b>UserCP</b> page. The default is <i>15</i>."),
        )
    }

    @Test fun rs205OnlyWhatIsShownChangesNeverTheKeyKeptAndSent() {
        val options = linkedMapOf("created" to "created", "seeders" to "seeders", "FRENCH" to "FRENCH")
        val fr = SiteTexts.choices(options, french = true)
        assertEquals(listOf("created", "seeders", "FRENCH"), fr.map { it.first })
        assertEquals(listOf("date d'ajout", "sources", "FRENCH"), fr.map { it.second })
        // the app in English keeps the definition's English
        assertEquals(listOf("created", "seeders", "FRENCH"), SiteTexts.choices(options, french = false).map { it.second })
        assertEquals("Sort requested from site", SiteTexts.shown("Sort requested from site", french = false, of = SiteTexts::label))
    }

    @Test fun rs203TheWholeDescriptionIsTranslatedOrKeptAsItIs() {
        assertEquals(
            "Exemple est un tracker privé chinois de torrents : films, séries, général.",
            SiteTexts.description("Exemple is a CHINESE Private Torrent Tracker for MOVIES / TV / GENERAL"),
        )
        assertEquals(
            "Exemple est un site public : anime. Ce site donne des liens magnet.",
            SiteTexts.description("Exemple is a Public site for ANIME. This indexer uses magnet links."),
        )
        // one part not known: nothing is guessed, the description is shown whole as the site wrote it
        val unknown = "Exemple is a Public site for ANIME and a thing never seen"
        assertNull(SiteTexts.description(unknown))
        assertEquals(unknown, SiteTexts.shown(unknown, french = true, of = SiteTexts::description))
        assertNull(SiteTexts.description("A site of its own kind, said its own way."))
        assertNull(SiteTexts.label("A setting never seen"))
    }

    @Test fun rs204WhatTheSiteHoldsComesFromItsDescription() {
        val d = "Exemple is a CHINESE Private Torrent Tracker for MOVIES / TV / GENERAL"
        assertEquals(listOf("films", "séries", "général"), SiteTexts.contents(d, french = true))
        assertEquals(listOf("movies", "tv", "general"), SiteTexts.contents(d, french = false))
        assertEquals(emptyList<String>(), SiteTexts.contents("Something else", french = true))
    }

    /** The replacements of the patterns only use « $1 »… : a « $ » or « \\ » of their own would break Regex.replace. */
    @Test fun thePatternsOfTheTableAreSafeToReplaceWith() {
        val text = javaClass.getResourceAsStream("textes-sites-fr.json")!!.use { String(it.readBytes(), Charsets.UTF_8) }
        val table = kotlinx.serialization.json.Json.parseToJsonElement(text) as kotlinx.serialization.json.JsonObject
        for (key in listOf("motifsLibelles", "motifsTextes")) {
            for (pair in table[key] as kotlinx.serialization.json.JsonArray) {
                val to = ((pair as kotlinx.serialization.json.JsonArray)[1] as kotlinx.serialization.json.JsonPrimitive).content
                assertTrue(to, '\\' !in to && Regex("\\$(?!\\d)").find(to) == null)
                Regex(pair[0].let { (it as kotlinx.serialization.json.JsonPrimitive).content })
            }
        }
    }

    /** RS-206: the definitions shipped in the app, every name and choice of their settings known. */
    @Test fun rs206TheDefinitionsShippedAreCovered() {
        val missing = mutableListOf<String>()
        for (id in listOf("academictorrents", "audiobookbay", "dodi", "fitgirl", "rutracker-org", "subsplease")) {
            val text = javaClass.getResourceAsStream("/cardigann/$id.yml")!!.use { String(it.readBytes(), Charsets.UTF_8) }
            val def = Yaml().load<Map<String, Any?>>(text)
            for (s in (def["settings"] as? List<*>).orEmpty().filterIsInstance<Map<*, *>>()) {
                val type = s["type"]?.toString()?.lowercase().orEmpty()
                if (type.startsWith("info")) continue
                val label = (s["label"] ?: s["name"]).toString()
                if (SiteTexts.label(label) == null) missing += "$id: $label"
                (s["options"] as? Map<*, *>)?.values?.map { it.toString() }
                    ?.filter { v -> v.any(Char::isLetter) && v != v.uppercase() && SiteTexts.option(v) == null }
                    ?.forEach { missing += "$id: $it" }
            }
        }
        assertTrue("sans français : $missing", missing.isEmpty())
    }
}
