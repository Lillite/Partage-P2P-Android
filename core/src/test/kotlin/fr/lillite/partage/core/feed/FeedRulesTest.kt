package fr.lillite.partage.core.feed

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The automation of the Flux (lot 3, FX-18 to FX-23): one test per line of the cahier. */
class FeedRulesTest {
    @get:Rule val tmp = TemporaryFolder()
    private var now = 10_000_000_000L
    private var n = 0

    private fun item(title: String, size: Long = 2_000_000_000, at: Long = now, source: String = "a", category: String = "") =
        FeedItem(
            key = "t:" + (n++), network = FeedNetwork.TORRENT, title = title, size = size, published = at, category = category,
            magnet = "magnet:?xt=urn:btih:" + "%040x".format(n), seen = listOf(FeedSeen(source, "Flux $source", at)),
        )

    private fun book() = FeedRuleBook(tmp.root.resolve("regles.json")) { now }

    @Test fun fx18StructuredConditionsAndAcceptRefuseRequire() {
        val b = book()
        val r = b.save(FluxRule(0, "Série", accept = "the show", reject = listOf("cam"), require = listOf("french"),
            resolutions = setOf("1080p"), releaseSources = setOf("WEB-DL"), codecs = setOf("x265"), maxSize = 5_000_000_000, minYear = 0))
        assertTrue(b.evaluate(r, item("The.Show.S01E01.FRENCH.1080p.WEB-DL.x265-GRP")).take)
        val d = b.evaluate(r, item("The.Show.S01E01.FRENCH.720p.WEB-DL.x265-GRP"))
        assertFalse(d.take); assertTrue(d.reasons.single(), d.reasons.single().startsWith("résolution 720p"))
        assertTrue(b.evaluate(r, item("The.Show.S01E01.1080p.WEB-DL.x265-GRP")).reasons.any { it.startsWith("exigé absent") })
        assertTrue(b.evaluate(r, item("The.Show.S01E01.FRENCH.1080p.WEB-DL.x265.CAM-GRP")).reasons.any { it.contains("« cam »") })
        assertTrue(b.evaluate(r, item("The.Show.S01E01.FRENCH.1080p.WEB-DL.x265-GRP", size = 9_000_000_000)).reasons.contains("trop gros"))
        assertFalse("hors des mots : sans ligne au journal", b.evaluate(r, item("Autre.Serie.S01E01")).relevant)
        val hdr = b.save(FluxRule(0, "HDR", hdr = HdrWish.ONLY, groups = setOf("GRP"), languages = setOf("MULTi"), maxAgeHours = 2))
        assertTrue(b.evaluate(hdr, item("Film.2026.MULTi.2160p.HDR10.WEB-DL-GRP")).take)
        assertFalse(b.evaluate(hdr, item("Film.2026.MULTi.2160p.WEB-DL-GRP")).take)
        assertFalse(b.evaluate(hdr, item("Film.2026.MULTi.2160p.HDR10.WEB-DL-GRP", at = now - 3 * 3_600_000)).take)
    }

    @Test fun fx19ProfileUpgradesUntilCutoffAndProperReplaces() {
        val b = book()
        b.saveProfile(QualityProfile("P", listOf("2160p", "1080p", "720p"), cutoff = "1080p"))
        val r = b.save(FluxRule(0, "Show", accept = "show", profile = "P"))
        assertEquals(1, b.run(listOf(item("Show.S01E02.720p.WEB")), { emptyList() }).size)
        val up = b.run(listOf(item("Show.S01E02.1080p.WEB")), { emptyList() }).single()
        assertTrue("1080p remplace 720p", up.upgrade)
        assertTrue("plafond atteint : plus de mise à niveau", b.run(listOf(item("Show.S01E02.2160p.WEB")), { emptyList() }).isEmpty())
        assertTrue("PROPER de la même qualité", b.run(listOf(item("Show.S01E02.PROPER.1080p.WEB")), { emptyList() }).single().upgrade)
        assertTrue("une seule fois : la même PROPER vue ailleurs est refusée", b.run(listOf(item("Show S01E02 PROPER 1080p WEB")), { emptyList() }).isEmpty())
        b.removeProfile("P")
        assertTrue("profil supprimé : la règle ne s'élargit pas", b.evaluate(r, item("Show.S01E09.CAM")).reasons.any { it.contains("introuvable") })
        assertFalse("480p hors profil", b.evaluate(r, item("Show.S01E03.480p")).take)
    }

    @Test fun fx19WaitsAndTakesTheBestVersionSeen() {
        val b = book()
        b.saveProfile(QualityProfile("Attente", listOf("2160p", "1080p", "720p"), cutoff = "2160p", waitHours = 4))
        b.save(FluxRule(0, "Film", accept = "film", profile = "Attente"))
        val low = item("Film.2026.720p.WEB")
        assertTrue(b.run(listOf(low), { emptyList() }).isEmpty())
        now += 3_600_000
        val high = item("Film.2026.2160p.WEB")
        assertTrue(b.run(listOf(high), { emptyList() }).isEmpty())
        now += 4 * 3_600_000
        val took = b.run(emptyList(), { listOf(low, high) }).single()
        assertEquals(high.key, took.item.key)
        assertTrue(b.settings.waiting.isEmpty())
        val rule = b.settings.rules.single()
        assertTrue("l'aperçu montre ce qui sera pris au bout de l'attente", b.preview(rule.copy(id = 99), listOf(item("Film.2027.1080p"))).single().second.take)
    }

    @Test fun fx20QuotaAndDuplicatesAcrossNetworks() {
        val b = book()
        val r = b.save(FluxRule(0, "Épisodes 1", accept = "s01e01", quota = 2, quotaPeriod = QuotaPeriod.DAY))
        val took = b.run(listOf(item("A.S01E01"), item("B.S01E01"), item("C.S01E01")), { emptyList() })
        assertEquals(2, took.size)
        assertTrue(b.journal().first().reasons.single().startsWith("quota atteint"))
        now += 25 * 3_600_000
        assertTrue("quota renouvelé le lendemain", b.evaluate(r, item("C.S01E01")).take)
        assertFalse("même épisode, autre nom", b.evaluate(r, item("A S01E01 1080p")).take)
        assertFalse("déjà en cours sur eMule", b.evaluate(r, item("D.S01E01"), have = { it == FeedRuleBook.workKey("D S01E01 x264") }).take)
        assertEquals(FeedRuleBook.workKey("The.Show.S02E05.1080p.WEB-DL-GRP"), FeedRuleBook.workKey("[Team] The Show - S02E05 720p"))
    }

    @Test fun fx21PreviewShowsWhatTheRuleWouldTakeAndWhy() {
        val b = book()
        val rule = FluxRule(0, "Brouillon", accept = "show", resolutions = setOf("1080p"))
        val p = b.preview(rule, listOf(item("Show.S01E01.1080p"), item("Show.S01E02.720p"), item("Autre")))
        assertEquals(2, p.size)
        assertEquals(listOf(true, false), p.map { it.second.take })
        assertTrue(p[1].second.reasons.single().contains("720p"))
        assertTrue("l'aperçu n'écrit rien au journal", b.journal().isEmpty())
    }

    @Test fun fx22ActionsAndPrivateFeedsNeverDownloadByThemselves() {
        val b = book()
        b.save(FluxRule(0, "Pause", accept = "pause", action = RuleAction.DOWNLOAD_PAUSED))
        b.save(FluxRule(0, "Fav", accept = "fav", action = RuleAction.FAVORITE))
        val out = b.run(listOf(item("pause.S01E01"), item("fav.S01E01"), item("pause.S01E02", source = "prive")), { emptyList() }, mayDownload = { i -> i.sourceIds.none { it == "prive" } })
        assertEquals(listOf(RuleAction.DOWNLOAD_PAUSED, RuleAction.FAVORITE, RuleAction.NOTIFY), out.map { it.action })
        assertTrue(out[2].reasons.last().startsWith("flux privé"))
        // the notification reads a flag, not the text of the reason (which follows the language)
        assertEquals(listOf(false, false, true), out.map { it.manualOnly })
        assertTrue("une simple notification ne compte pas comme prise", b.evaluate(b.settings.rules.first(), item("pause S01E02 1080p"), now = now).take)
        val all = b.save(FluxRule(0, "Tout", action = RuleAction.DOWNLOAD))
        val unbounded = b.run(listOf(item("Quoi.Que.Ce.Soit")), { emptyList() }).single { it.rule.id == all.id }
        assertEquals("sans condition : jamais de téléchargement", RuleAction.NOTIFY, unbounded.action)
        assertFalse("une règle sans condition n'est pas un flux privé", unbounded.manualOnly)
    }

    @Test fun fx23DecisionLogIsKeptAndReloaded() {
        val b = book()
        b.save(FluxRule(0, "R", accept = "show", resolutions = setOf("1080p")))
        b.run(listOf(item("Show.S01E01.1080p"), item("Show.S01E02.720p"), item("Nothing")), { emptyList() })
        val again = book()
        val j = again.journal()
        assertEquals(2, j.size)
        assertEquals(listOf(false, true), j.map { it.taken })
        assertEquals("R", j.first().ruleName)
        again.clearJournal()
        assertTrue(book().journal().isEmpty())
        assertFalse("effacer le journal n'oublie pas ce qui a été pris", book().evaluate(again.settings.rules.single(), item("Show.S01E01.1080p")).take)
        again.untake(j.last().itemKey, j.last().ruleId)
        assertTrue("un ajout raté est oublié", book().evaluate(again.settings.rules.single(), item("Show.S01E01.1080p")).take)
    }
}
