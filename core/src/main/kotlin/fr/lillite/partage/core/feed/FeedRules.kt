package fr.lillite.partage.core.feed

import fr.lillite.partage.core.files.decodeStored
import fr.lillite.partage.core.files.writeTextAtomically
import fr.lillite.partage.core.i18n.Texts
import fr.lillite.partage.core.normalize
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/**
 * The automation of the Flux (lot 3, FX-18 to FX-23): rules that look at every item the feeds
 * bring, quality profiles, quotas, anti-duplicate across networks, a live preview and the log
 * of every decision. It adds to the rules of the RSS screen (RssAutomation), which keep working
 * as they are. Nothing here downloads: the app executes the decisions, and a private tracker's
 * feed never downloads by itself unless the user allowed it feed by feed.
 */

/** What a rule does with an item it takes (FX-22). */
@Serializable
enum class RuleAction(private val key: String) {
    DOWNLOAD("feed.action.download"),
    DOWNLOAD_PAUSED("feed.action.downloadPaused"),
    NOTIFY("feed.action.notify"),
    FAVORITE("feed.action.favorite"),
    ;

    /** The words shown for it, in the user's language (CF-62). */
    val label: String get() = Texts.get(key)
}

/** The window of a quota (FX-20). */
@Serializable
enum class QuotaPeriod(private val key: String, val millis: Long) {
    DAY("feed.quota.day", 24 * 3_600_000L),
    WEEK("feed.quota.week", 7 * 24 * 3_600_000L),
    ;

    /** The words shown for it, in the user's language (CF-62). */
    val label: String get() = Texts.get(key)
}

/** HDR wanted, refused or either way (FX-18). */
@Serializable
enum class HdrWish(private val key: String) {
    ANY("feed.hdr.any"), ONLY("feed.hdr.only"), NONE("feed.hdr.none");

    /** The words shown for it, in the user's language (CF-62). */
    val label: String get() = Texts.get(key)
}

/**
 * A reusable quality profile (FX-19, after Sonarr and Flexget): the resolutions and sources
 * wanted, best first; upgrades until [cutoff]; PROPER / REPACK replace the same quality;
 * [waitHours] waits for a better version before taking the best one seen.
 */
@Serializable
data class QualityProfile(
    val name: String,
    /** Best first; an item of another resolution is refused. Empty: any resolution. */
    val resolutions: List<String> = listOf("2160p", "1080p", "720p"),
    /** Best first; an item of another source is refused. Empty: any source. */
    val sources: List<String> = emptyList(),
    /** Upgrades stop once a version this good is taken; null: the first version is kept. */
    val cutoff: String? = null,
    val properRepack: Boolean = true,
    val waitHours: Int = 0,
) {
    /** How good [info] is for this profile (0 is the best), or null when it is not wanted. */
    fun score(info: ReleaseInfo): Int? {
        val r = if (resolutions.isEmpty()) 0 else resolutions.indexOf(info.resolution).takeIf { it >= 0 } ?: return null
        val s = if (sources.isEmpty()) 0 else sources.indexOf(info.source).takeIf { it >= 0 } ?: return null
        return r * 100 + s
    }

    /** The score at which upgrades stop (resolution only), or null for no upgrade at all. */
    fun cutoffScore(): Int? = cutoff?.let { c -> resolutions.indexOf(c).takeIf { it >= 0 }?.let { it * 100 + 99 } }
}

/** A rule of the Flux (FX-18): every condition set must hold. */
@Serializable
data class FluxRule(
    val id: Long,
    val name: String,
    val enabled: Boolean = true,
    /** Accept: the words the title must match, as in the search of the Flux ("phrase", -word, joker*). */
    val accept: String = "",
    /** Refuse: any of these words or phrases in the title refuses the item. */
    val reject: List<String> = emptyList(),
    /** Require: every one of these words or phrases must be in the title. */
    val require: List<String> = emptyList(),
    val networks: Set<FeedNetwork> = emptySet(),
    /** Feeds it reads (ids); empty: every feed. */
    val sources: Set<String> = emptySet(),
    val categories: Set<String> = emptySet(),
    /** Bytes; 0: no bound. An item of unknown size passes. */
    val minSize: Long = 0,
    val maxSize: Long = 0,
    val resolutions: Set<String> = emptySet(),
    val releaseSources: Set<String> = emptySet(),
    val codecs: Set<String> = emptySet(),
    val hdr: HdrWish = HdrWish.ANY,
    /** At least one of these languages. */
    val languages: Set<String> = emptySet(),
    /** Only these release groups. */
    val groups: Set<String> = emptySet(),
    /** Never these release groups. */
    val rejectGroups: Set<String> = emptySet(),
    val minYear: Int = 0,
    val maxYear: Int = 0,
    /** Items published more than this many hours ago are refused; 0: any age. */
    val maxAgeHours: Int = 0,
    /** Name of a [QualityProfile]. */
    val profile: String? = null,
    /** At most this many items taken per [quotaPeriod]; 0: no limit. */
    val quota: Int = 0,
    val quotaPeriod: QuotaPeriod = QuotaPeriod.DAY,
    /** Never take the same work (episode, film) twice, here or on another network. */
    val skipDuplicates: Boolean = true,
    val action: RuleAction = RuleAction.DOWNLOAD,
    /** Folder chosen with the picker; empty: the default folder. */
    val folder: String = "",
    val category: String = "",
    val created: Long = 0,
)

/** Why a rule takes or leaves an item (FX-21, FX-23). */
data class RuleDecision(
    val take: Boolean,
    val reasons: List<String>,
    /** The item matched the rule's words (otherwise it is not worth a line in the log). */
    val relevant: Boolean = true,
    /** Taken later, once the wait of the profile is over (the best version seen by then). */
    val waitUntil: Long = 0,
    val upgrade: Boolean = false,
    val score: Int? = null,
)

/** A line of the decision log (FX-23). */
@Serializable
data class DecisionEntry(
    val at: Long,
    val itemKey: String,
    val title: String,
    val ruleId: Long,
    val ruleName: String,
    val taken: Boolean,
    val reasons: List<String>,
    val action: RuleAction? = null,
    val work: String? = null,
    val score: Int? = null,
    /** Kept aside while its profile waits for a better version. */
    val waiting: Boolean = false,
)

/** What the app must do: [action] on [item], for [rule]. */
data class RuleTake(
    val rule: FluxRule,
    val item: FeedItem,
    val action: RuleAction,
    val upgrade: Boolean,
    val reasons: List<String>,
    /** Turned into a notification because the feed may not download by itself (private feed, unchecked network). */
    val manualOnly: Boolean = false,
)

@Serializable
data class RuleSettings(
    val rules: List<FluxRule> = emptyList(),
    val profiles: List<QualityProfile> = listOf(
        QualityProfile("4K d'abord", listOf("2160p", "1080p", "720p"), cutoff = "2160p"),
        QualityProfile("1080p", listOf("1080p", "720p"), cutoff = "1080p"),
        QualityProfile("Léger (720p)", listOf("720p", "480p"), cutoff = "720p"),
    ),
    /** Works waiting for a better version (FX-19): rule id, work, until. */
    val waiting: List<Waiting> = emptyList(),
    /**
     * Every work really taken (FX-20), apart from the log so that clearing or filling the log
     * never makes a rule take an episode again nor resets a quota. The latest [MAX_TAKEN] kept.
     */
    val taken: List<Taken> = emptyList(),
    val nextId: Long = 1,
) {
    @Serializable
    data class Waiting(val ruleId: Long, val work: String, val until: Long)

    @Serializable
    data class Taken(
        val work: String,
        val ruleId: Long,
        val at: Long,
        val itemKey: String,
        val score: Int? = null,
        /** The profile the score belongs to: scores of two profiles do not compare. */
        val profile: String? = null,
        val properOrRepack: Boolean = false,
    )

    companion object { const val MAX_TAKEN = 20_000 }
}

/**
 * The rules, profiles and log of the Flux, kept in [file] (settings) and « file.journal »
 * (the log, JSON Lines, the latest [MAX_LOG] lines kept).
 */
class FeedRuleBook(private val file: File, private val clock: () -> Long = System::currentTimeMillis) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val logFile = File(file.path + ".journal")

    @Volatile var settings: RuleSettings = load()
        private set

    private val log = ArrayDeque<DecisionEntry>()
    private var logLines = 0

    init {
        runCatching {
            if (logFile.exists()) logFile.forEachLine { l ->
                if (l.isNotBlank()) runCatching { json.decodeFromString(DecisionEntry.serializer(), l) }.getOrNull()?.let { log.addLast(it); logLines++ }
            }
            while (log.size > MAX_LOG) log.removeFirst()
        }
    }

    private fun load(): RuleSettings {
        val lost = ArrayList<String>()
        val read = runCatching { file.takeIf { it.isFile }?.let { json.decodeStored(RuleSettings.serializer(), it.readText(), it) { p -> lost += p } } }.getOrNull()
            ?: return RuleSettings()
        // A rule that lost one of its conditions would accept too much: it waits, turned off, for the user.
        val gone = lost.mapNotNull { Regex("^rules\\[(\\d+)]$").find(it)?.groupValues?.get(1)?.toInt() }.toSet()
        val cut = lost.mapNotNull { Regex("^rules\\[(\\d+)][.]").find(it)?.groupValues?.get(1)?.toInt() }.map { i -> i - gone.count { it < i } }.toSet()
        return if (cut.isEmpty()) read else read.copy(rules = read.rules.mapIndexed { i, r -> if (i in cut) r.copy(enabled = false) else r })
    }

    @Synchronized fun update(f: (RuleSettings) -> RuleSettings) {
        settings = f(settings)
        runCatching { file.writeTextAtomically(json.encodeToString(RuleSettings.serializer(), settings)) }
    }

    @Synchronized fun save(rule: FluxRule): FluxRule {
        var saved = rule
        update { s ->
            if (rule.id == 0L || s.rules.none { it.id == rule.id }) {
                saved = rule.copy(id = s.nextId, created = clock())
                s.copy(rules = s.rules + saved, nextId = s.nextId + 1)
            } else s.copy(rules = s.rules.map { if (it.id == rule.id) rule else it })
        }
        return saved
    }

    fun remove(id: Long) = update { s -> s.copy(rules = s.rules.filterNot { it.id == id }, waiting = s.waiting.filterNot { it.ruleId == id }) }

    fun saveProfile(p: QualityProfile) = update { s -> s.copy(profiles = s.profiles.filterNot { it.name == p.name } + p) }
    fun removeProfile(name: String) = update { s -> s.copy(profiles = s.profiles.filterNot { it.name == name }) }

    /** The log, newest first (FX-23). */
    @Synchronized fun journal(ruleId: Long? = null, limit: Int = 500): List<DecisionEntry> =
        log.asReversed().asSequence().filter { ruleId == null || it.ruleId == ruleId }.take(limit).toList()

    @Synchronized fun clearJournal() { log.clear(); logLines = 0; runCatching { logFile.delete() } }

    @Synchronized private fun record(e: DecisionEntry) {
        log.addLast(e)
        while (log.size > MAX_LOG) log.removeFirst()
        runCatching {
            if (logLines > MAX_LOG * 2) {
                logFile.writeTextAtomically(log.joinToString("") { json.encodeToString(DecisionEntry.serializer(), it) + "\n" })
                logLines = log.size
            } else {
                logFile.appendText(json.encodeToString(DecisionEntry.serializer(), e) + "\n")
                logLines++
            }
        }
    }

    /** What a rule took, by work. */
    private fun takenByWork(): Map<String, List<RuleSettings.Taken>> = settings.taken.groupBy { it.work }

    private fun takenCount(ruleId: Long, since: Long): Int = settings.taken.count { it.ruleId == ruleId && it.at >= since }

    /** Remembers that [item] was really taken by [rule] (download, favourite or a notification the user asked for). */
    private fun remember(rule: FluxRule, item: FeedItem, d: RuleDecision, now: Long) {
        val info = ReleaseInfo.parse(item.title)
        update { s ->
            s.copy(taken = (s.taken + RuleSettings.Taken(workKey(item.title), rule.id, now, item.key, d.score, rule.profile, info.proper || info.repack))
                .takeLast(RuleSettings.MAX_TAKEN))
        }
    }

    /**
     * Forgets a take that did not happen (no torrent link, add failed): a later copy of the same
     * work may be taken. Called by the app.
     */
    fun untake(itemKey: String, ruleId: Long) = update { s -> s.copy(taken = s.taken.filterNot { it.itemKey == itemKey && it.ruleId == ruleId }) }

    /**
     * Whether [rule] takes [item] (FX-18 to FX-20), with every reason. [have] says whether a
     * work is already downloaded or downloading on any network (anti-duplicate).
     */
    fun evaluate(
        rule: FluxRule,
        item: FeedItem,
        have: (String) -> Boolean = { false },
        now: Long = clock(),
        taken: Map<String, List<RuleSettings.Taken>> = takenByWork(),
        /** The preview: a profile's wait is shown as over (it says what would be taken in the end). */
        ignoreWait: Boolean = false,
    ): RuleDecision {
        val title = item.title
        val words = FeedSearch.parse(rule.accept)
        if (!FeedSearch.matches(words, item)) return RuleDecision(false, listOf(Texts.get("feed.why.noWords")), relevant = false)
        val why = ArrayList<String>()
        val n = normalize(title)
        if (rule.networks.isNotEmpty() && item.network !in rule.networks) why += Texts.get("feed.why.network", item.network.label)
        if (rule.sources.isNotEmpty() && item.sourceIds.none { it in rule.sources }) why += Texts.get("feed.why.feed")
        if (rule.categories.isNotEmpty() && rule.categories.none { it.equals(item.category, ignoreCase = true) }) why += Texts.get("feed.why.category", item.category)
        rule.reject.map { it.trim() }.filter { it.isNotEmpty() }.firstOrNull { normalize(it) in n }?.let { why += Texts.get("feed.why.rejected", it) }
        rule.require.map { it.trim() }.filter { it.isNotEmpty() }.filter { normalize(it) !in n }.takeIf { it.isNotEmpty() }?.let { why += Texts.get("feed.why.required", it.joinToString { w -> Texts.get("feed.quoted", w) }) }
        if (item.size > 0 && rule.minSize > 0 && item.size < rule.minSize) why += Texts.get("feed.why.tooSmall")
        if (item.size > 0 && rule.maxSize > 0 && item.size > rule.maxSize) why += Texts.get("feed.why.tooBig")
        val info = ReleaseInfo.parse(title)
        if (rule.resolutions.isNotEmpty() && info.resolution !in rule.resolutions) why += Texts.get("feed.why.resolution", info.resolution ?: Texts.get("feed.unknownF"))
        if (rule.releaseSources.isNotEmpty() && info.source !in rule.releaseSources) why += Texts.get("feed.why.source", info.source ?: Texts.get("feed.unknownF"))
        if (rule.codecs.isNotEmpty() && info.codec !in rule.codecs) why += Texts.get("feed.why.codec", info.codec ?: Texts.get("feed.unknownM"))
        when (rule.hdr) {
            HdrWish.ONLY -> if (info.hdr == null) why += Texts.get("feed.why.noHdr")
            HdrWish.NONE -> if (info.hdr != null) why += Texts.get("feed.why.hdrRefused", info.hdr)
            HdrWish.ANY -> Unit
        }
        if (rule.languages.isNotEmpty() && info.languages.none { it in rule.languages }) why += Texts.get("feed.why.language")
        if (rule.groups.isNotEmpty() && rule.groups.none { it.equals(info.group, ignoreCase = true) }) why += Texts.get("feed.why.group", info.group ?: Texts.get("feed.unknownF"))
        if (info.group != null && rule.rejectGroups.any { it.equals(info.group, ignoreCase = true) }) why += Texts.get("feed.why.groupRefused", info.group)
        if (rule.minYear > 0 && (info.year ?: 0) < rule.minYear) why += Texts.get("feed.why.tooOld", info.year ?: Texts.get("feed.unknownF"))
        if (rule.maxYear > 0 && info.year != null && info.year > rule.maxYear) why += Texts.get("feed.why.tooRecent", info.year)
        if (rule.maxAgeHours > 0 && now - item.published > rule.maxAgeHours * 3_600_000L) why += Texts.get("feed.why.age", rule.maxAgeHours)
        val profile = rule.profile?.let { p -> settings.profiles.firstOrNull { it.name == p } }
        // a deleted profile never widens the rule to any quality
        if (rule.profile != null && profile == null) why += Texts.get("feed.why.noProfile", rule.profile)
        val score = profile?.score(info)
        if (profile != null && score == null) why += Texts.get("feed.why.outOfProfile", profile.name)
        if (why.isNotEmpty()) return RuleDecision(false, why, score = score)

        // FX-20: anti-duplicate and upgrades (FX-19)
        val work = workKey(title)
        var upgrade = false
        if (rule.skipDuplicates) {
            val before = taken[work].orEmpty()
            // scores compare within one profile only
            val same = before.filter { profile != null && it.profile == profile.name && it.score != null }
            val previous = same.minOfOrNull { it.score!! }
            when {
                before.isNotEmpty() && profile != null && score != null && previous != null -> {
                    val cut = profile.cutoffScore()
                    val better = cut != null && previous > cut && score < previous
                    // one PROPER / REPACK replaces a version of the same quality, once
                    val fix = profile.properRepack && (info.proper || info.repack) && score <= previous && same.none { it.score == previous && it.properOrRepack }
                    if (better || fix) upgrade = true
                    else return RuleDecision(false, listOf(if (cut == null || previous <= cut) Texts.get("feed.why.wantedQuality") else Texts.get("feed.why.equalOrBetter")), score = score)
                }
                before.isNotEmpty() -> return RuleDecision(false, listOf(Texts.get("feed.why.taken")), score = score)
                have(work) -> return RuleDecision(false, listOf(Texts.get("feed.why.have")), score = score)
            }
        }
        if (rule.quota > 0 && takenCount(rule.id, now - rule.quotaPeriod.millis) >= rule.quota) {
            return RuleDecision(false, listOf(Texts.get("feed.why.quota", rule.quota, rule.quotaPeriod.label)), score = score)
        }
        val reasons = listOfNotNull(
            Texts.get("feed.why.met"),
            score?.let { Texts.get("feed.why.inProfile", (info.resolution ?: "?") + (info.source?.let { s -> " $s" } ?: ""), profile?.name) },
            if (upgrade) Texts.get("feed.why.better") else null,
        )
        // FX-19: wait for a better version, only for a work not taken yet
        if (profile != null && profile.waitHours > 0 && !upgrade && !ignoreWait) {
            val until = settings.waiting.firstOrNull { it.ruleId == rule.id && it.work == work }?.until ?: (now + profile.waitHours * 3_600_000L)
            if (now < until) return RuleDecision(false, reasons + Texts.get("feed.why.waiting"), waitUntil = until, score = score)
        }
        return RuleDecision(true, reasons, upgrade = upgrade, score = score)
    }

    /**
     * FX-21: what [rule] would do with [items] (already received), most recent first. The log is
     * left alone; [active] false stops the work (the user typed again).
     */
    fun preview(rule: FluxRule, items: List<FeedItem>, have: (String) -> Boolean = { false }, now: Long = clock(), active: () -> Boolean = { true }): List<Pair<FeedItem, RuleDecision>> {
        val taken = takenByWork()
        val out = ArrayList<Pair<FeedItem, RuleDecision>>()
        for (it in items) {
            if (!active()) break
            val d = evaluate(rule, it, have, now, taken, ignoreWait = true)
            if (d.relevant) out += it to d
        }
        return out
    }

    /** A download rule with no condition at all would take everything: it only notifies. */
    private fun unbounded(rule: FluxRule): Boolean = rule.accept.isBlank() && rule.require.isEmpty() && rule.sources.isEmpty() &&
        rule.categories.isEmpty() && rule.groups.isEmpty() && rule.resolutions.isEmpty() && rule.profile == null

    /**
     * Runs every enabled rule on the [fresh] items, then on the works whose wait is over (the
     * best version received by then, read from [all]). Logs each decision; returns what to do.
     * [mayDownload] says whether the item may download by itself (no private feed unless
     * allowed): otherwise a download becomes a notification.
     */
    @Synchronized
    fun run(
        fresh: List<FeedItem>,
        // PF-E7: the Flux read by pages, walked again for each work whose wait is over
        all: () -> Iterable<FeedItem>,
        have: (String) -> Boolean = { false },
        mayDownload: (FeedItem) -> Boolean = { true },
        now: Long = clock(),
    ): List<RuleTake> {
        val out = ArrayList<RuleTake>()
        val rules = settings.rules.filter { it.enabled }
        if (rules.isEmpty()) return out
        // PF-E7: the works already taken, grouped once and again only after a take (not for each item and rule)
        var taken: Map<String, List<RuleSettings.Taken>>? = null
        fun takenNow() = taken ?: takenByWork().also { taken = it }
        fun take(rule: FluxRule, item: FeedItem, d: RuleDecision) {
            val downloads = rule.action == RuleAction.DOWNLOAD || rule.action == RuleAction.DOWNLOAD_PAUSED
            val why = when {
                !downloads -> null
                unbounded(rule) -> Texts.get("feed.why.unbounded")
                !mayDownload(item) -> Texts.get("feed.why.notAuto")
                else -> null
            }
            val action = if (why != null) RuleAction.NOTIFY else rule.action
            val reasons = d.reasons + listOfNotNull(why)
            record(DecisionEntry(now, item.key, item.title, rule.id, rule.name, true, reasons, action, workKey(item.title), d.score))
            // a take turned into a mere notification does not count: a copy the rule may download stays welcome
            if (why == null) {
                remember(rule, item, d, now)
                // what is taken changed: grouped again, so that a copy of it later in this pass is seen
                taken = null
            }
            out += RuleTake(rule, item, action, d.upgrade, reasons, manualOnly = downloads && !unbounded(rule) && !mayDownload(item))
        }
        for (item in fresh) for (rule in rules) {
            if (out.any { it.item.key == item.key }) break
            val d = evaluate(rule, item, have, now, takenNow())
            when {
                !d.relevant -> Unit
                d.take -> take(rule, item, d)
                d.waitUntil > 0 -> {
                    val work = workKey(item.title)
                    if (settings.waiting.none { it.ruleId == rule.id && it.work == work }) {
                        update { s -> s.copy(waiting = s.waiting + RuleSettings.Waiting(rule.id, work, d.waitUntil)) }
                    }
                    record(DecisionEntry(now, item.key, item.title, rule.id, rule.name, false, d.reasons, work = work, score = d.score, waiting = true))
                }
                else -> record(DecisionEntry(now, item.key, item.title, rule.id, rule.name, false, d.reasons, work = workKey(item.title), score = d.score))
            }
        }
        // FX-19: the works whose wait is over: the best version received meanwhile
        val due = settings.waiting.filter { it.until <= now }
        if (due.isNotEmpty()) {
            // PF-E7: one walk of the Flux for every work whose wait is over, its items kept by work
            val works = due.mapTo(HashSet()) { it.work }
            val byWork = HashMap<String, MutableList<FeedItem>>()
            for (it in all()) {
                val work = workKey(it.title)
                if (work in works) byWork.getOrPut(work) { ArrayList() } += it
            }
            for (w in due) {
                val rule = rules.firstOrNull { it.id == w.ruleId } ?: continue
                val best = byWork[w.work].orEmpty().asSequence()
                    .map { it to evaluate(rule, it, have, now, takenNow()) }
                    .filter { it.second.take }
                    .minByOrNull { it.second.score ?: Int.MAX_VALUE }
                if (best != null) take(rule, best.first, best.second.copy(reasons = best.second.reasons + Texts.get("feed.why.betterDuringWait")))
            }
            update { s -> s.copy(waiting = s.waiting.filterNot { it.until <= now }) }
        }
        return out
    }

    companion object {
        const val MAX_LOG = 5_000

        /**
         * The work a title is about, to spot the same episode or film under another name or on
         * another network (FX-20): the name before its episode, year or quality, plus the episode
         * (or season, or year).
         */
        fun workKey(title: String): String {
            val info = ReleaseInfo.parse(title)
            val t = title.replace(Regex("[._]"), " ").replace(Regex("^\\s*\\[[^\\]]*\\]\\s*"), "")
            val cut = Regex("(?i)\\b(S\\d{1,2}E\\d{1,3}|S\\d{1,2}\\b|\\d{1,2}x\\d{2,3}|19\\d{2}|20\\d{2}|2160p|1080[pi]|720p|480p|complete|integrale|saison|season|multi|truefrench|french|vostfr)\\b").find(t)?.range?.first
            val base = normalize(if (cut != null && cut > 0) t.substring(0, cut) else t).trim()
            val tag = info.episodeTag ?: info.season?.let { "S%02d".format(it) } ?: info.year?.toString() ?: ""
            return "$base|$tag"
        }
    }
}
