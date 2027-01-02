package fr.lillite.partage.diag

import android.content.Context
import android.net.Uri
import android.os.Build
import androidx.core.content.edit
import androidx.core.net.toUri
import fr.lillite.partage.BuildConfig
import fr.lillite.partage.PartageApp
import fr.lillite.partage.core.CrashSignature
import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.ReportScrubber
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File

/**
 * A bug report (JR-51 to 60). Built on the phone, cleaned by [ReportScrubber] (keys,
 * passwords, IP addresses, names, hashes, nicknames, friends, messages, personal paths),
 * shown in full before anything leaves, and sent only when the user says so: to the relay
 * (a ticket « rapport-auto » on the project), as a pre-filled ticket in the browser, or
 * privately through the share menu. Parts can be left out.
 */
class BugReport(private val app: PartageApp) {
    /** One section of the report; [included] is what the user leaves ticked. */
    data class Part(val id: String, val title: String, val text: String, val included: Boolean = true)

    @Serializable
    data class Payload(
        val v: Int = 1,
        val signature: String,
        val title: String,
        val kind: String,
        val category: String,
        val version: String,
        val device: String,
        val android: String,
        val body: String,
    )

    @Serializable
    data class Answer(val url: String = "", val number: Int = 0, val duplicate: Boolean = false, val error: String = "")

    /** Everything private the app knows of, to be replaced wherever it appears. */
    fun privateValues(): List<String> = if (app.rescue) rescueValues() else buildList {
        val e = app.engines
        runCatching { e.transfers.value.forEach { add(it.name) } }
        runCatching { e.ed2k.shared.files.value.forEach { add(it.known.name) } }
        runCatching {
            val c = e.ed2k.community
            c.friends.value.forEach { f -> add(f.name); add(f.alias); add(f.host); f.userHash?.let(::add); add(f.group) }
            c.conversations.value.forEach { add(it.name); add(it.host) }
            c.rooms.forEach(::add)
        }
        runCatching {
            val s = app.prefs.settings.value
            add(s.emule.nickname)
            s.indexers.forEach { add(runCatching { it.url.toUri().host }.getOrNull() ?: it.url); add(it.name) }
        }
        runCatching {
            // Sites with an account: their address says where the user has one.
            val st = e.sites.state.value
            st.sites.filter { it.id in st.config.keys }.forEach { site -> site.links.forEach { l -> runCatching { l.toUri().host }.getOrNull()?.let(::add) }; add(site.id); add(site.name) }
        }
        runCatching { e.savedSearches.list.value.forEach { add(it.text) } }
        addAll(forgottenNames(e))
        addAll(settingsValues())
    }.filter { it.isNotBlank() && it != "Partage P2P" }

    /** What the lists no longer show is still in the lines of the last days. */
    private fun forgottenNames(e: fr.lillite.partage.Engines): List<String> = listOf(
        { e.torrent.history.entries.value.map { it.name } },
        { e.ed2k.history.value.map { it.name } },
        { e.files.trash.items.value.map { it.name } },
    ).flatMap { names -> runCatching { names() }.getOrDefault(emptyList()) }

    /** The names and addresses the user typed in the settings. */
    private fun settingsValues(): List<String> = runCatching {
        val s = app.prefs.settings.value
        listOf(s.emule.ircNick, s.emule.directoryPseudo, s.emule.proxyUser, s.smtpUser, s.smtpHost, s.mailFrom, s.mailTo) +
            listOfNotNull(s.telegramChat.takeIf { it != 0L }?.toString()) +
            s.networkRules.map { it.match }.filter { it.startsWith("wifi:") }.map { it.removePrefix("wifi:") } +
            s.webPages.lightSites + s.webPages.ownZoomSites +
            s.remoteDevices.flatMap { listOf(it.name, runCatching { it.url.toUri().host }.getOrNull().orEmpty()) }
    }.getOrDefault(emptyList())

    /** PN-21: the same without opening the engines: the files of the download folders, the settings and the sites. */
    private fun rescueValues(): List<String> = buildList {
        val s = app.prefs.settings.value
        val downloads = android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS)
        (listOf(s.btFolder, s.emuleFolder).filter { it.isNotBlank() }.map { java.io.File(it) } + downloads).distinct().forEach { d ->
            runCatching { d.walkTopDown().maxDepth(2).drop(1).take(MAX_NAMES).forEach { add(it.name) } }
        }
        add(s.emule.nickname)
        addAll(settingsValues())
        addAll(DiagnosticExport(app).trackerValues())
    }.filter { it.length > 3 && it != "Partage P2P" && it != "eMule" }

    /**
     * The report, already cleaned. [crash] is the crash report file the user wants to send (the
     * last one when it comes from the banner shown after a crash).
     */
    fun build(description: String, crash: File? = null, withLog: Boolean = true): List<Part> {
        Journal.flush()
        val crashText = crash?.takeIf { it.isFile }?.readText()?.take(300_000)
        // DG-4: the app's own words stay readable (report kinds, anomaly kinds).
        val publicWords = fr.lillite.partage.CrashReports.KINDS + listOfNotNull(crashText?.let { fr.lillite.partage.CrashReports.kindOf(it) }) +
            Journal.anomalies.value.map { it.kind } + "StrictMode"
        val s = ReportScrubber(privateValues(), publicWords)
        val parts = ArrayList<Part>()
        if (description.isNotBlank()) parts += Part("description", "Ce que tu as constaté", s.scrub(description.trim()))
        crashText?.let { parts += Part("plantage", "Rapport de plantage", s.scrub(it)) }
        parts += Part("contexte", "État de l'appli", s.scrub(ReportContext.build(app)))
        Journal.anomalies.value.takeIf { it.isNotEmpty() }?.let { list ->
            parts += Part("anomalies", "Anomalies détectées", s.scrub(list.joinToString("\n") { "${it.kind} · ${it.count} fois · ${it.detail}" }))
        }
        parts += Part("actions", "Derniers gestes (écrans et boutons)", s.scrub(Journal.actions().takeLast(50).joinToString("\n")))
        val spans = Journal.spans()
        if (spans.isNotEmpty()) parts += Part("durees", "Durées mesurées", spans.joinToString("\n") { "${it.name} : ${it.count} fois, max ${it.maxMs} ms, ${it.slow} lentes" })
        if (withLog) {
            val lines = Journal.ring().takeLast(1_500).joinToString("\n") { s.scrub(it) }
            parts += Part("journal", "Dernières lignes du journal", lines)
        }
        return parts
    }

    fun text(parts: List<Part>): String = parts.filter { it.included }.joinToString("\n\n") { "## ${it.title}\n\n${it.text}" }

    /** The crash signature when the report carries a crash, else one made of the description's first anomaly. */
    fun signature(parts: List<Part>): String {
        val crash = parts.firstOrNull { it.id == "plantage" && it.included }?.text
        return crash?.let { Regex("Signature : ([0-9a-f]{12})").find(it)?.groupValues?.get(1) ?: CrashSignature.of(it) }
            ?: ("s" + Integer.toHexString(text(parts).hashCode()).padStart(8, '0')).take(12)
    }

    fun title(parts: List<Part>): String {
        val crash = parts.firstOrNull { it.id == "plantage" && it.included }?.text
        val base = crash?.let { c -> Regex("Signature : [0-9a-f]{12} · (.+)").find(c)?.groupValues?.get(1) ?: CrashSignature.title(c) }
            ?: parts.firstOrNull { it.id == "description" }?.text?.lineSequence()?.firstOrNull()?.take(70)
            ?: "Signalement"
        return "[rapport-auto] $base"
    }

    private fun kind(parts: List<Part>) = when {
        parts.any { it.id == "plantage" && it.included } -> "plantage"
        parts.any { it.id == "description" } -> "signalement"
        else -> "anomalie"
    }

    fun relayAvailable(): Boolean = BuildConfig.RELAIS_URL.startsWith("https://")

    /** Sends to the relay. Only after the user saw the report and said yes. */
    suspend fun send(parts: List<Part>): Result<Answer> = withContext(Dispatchers.IO) {
        runCatching {
            check(relayAvailable()) { "Le relais des rapports n'est pas encore en place" }
            val body = text(parts).take(900_000)
            val payload = Payload(
                signature = signature(parts), title = title(parts), kind = kind(parts),
                category = parts.firstOrNull { it.id == "plantage" }?.let { "plantage" } ?: "general",
                version = runCatching { app.packageManager.getPackageInfo(app.packageName, 0).versionName }.getOrNull() ?: "?",
                device = "${Build.MANUFACTURER} ${Build.MODEL}", android = Build.VERSION.RELEASE, body = body,
            )
            val req = Request.Builder().url(BuildConfig.RELAIS_URL.trimEnd('/') + "/rapport")
                .post(json.encodeToString(Payload.serializer(), payload).toRequestBody("application/json".toMediaType()))
                .header("User-Agent", "PartageP2P")
                .build()
            fr.lillite.partage.search.Http.client.newCall(req).execute().use { r ->
                val a = runCatching { json.decodeFromString(Answer.serializer(), r.body.string()) }.getOrDefault(Answer(error = "HTTP ${r.code}"))
                check(r.isSuccessful && a.number > 0) { a.error.ifBlank { "Le relais a répondu HTTP ${r.code}" } }
                remember(a.number, payload.signature)
                Journal.i("Rapports", "Rapport envoyé : ticket ${a.number}" + if (a.duplicate) " (déjà connu, compté)" else "")
                a
            }
        }
    }

    /** A pre-filled ticket on GitHub, for whoever has an account (JR-59). Kept short: addresses have a length limit. */
    fun githubIssueUri(parts: List<Part>): Uri {
        val body = text(parts).let { if (it.length > 6_000) it.take(6_000) + "\n\n(rapport coupé : le rapport complet peut être joint en fichier)" else it }
        return "https://github.com/${BuildConfig.DEPOT}/issues/new".toUri().buildUpon()
            .appendQueryParameter("title", title(parts))
            .appendQueryParameter("labels", "rapport-auto")
            .appendQueryParameter("body", body)
            .build()
    }

    /** The report as a file, for the share menu (JR-59). */
    fun file(parts: List<Part>): File {
        val dir = File(app.cacheDir, "partage").apply { mkdirs() }
        return File(dir, "rapport-partage-p2p.txt").apply { writeText(text(parts)) }
    }

    // ---- Follow-up (JR-60): tickets sent from this phone, and whether a version says it fixed them ----

    private val prefs get() = app.getSharedPreferences("rapports", Context.MODE_PRIVATE)

    private fun remember(number: Int, signature: String) = prefs.edit {
        putStringSet("tickets", (prefs.getStringSet("tickets", emptySet()).orEmpty() + "$number:$signature"))
    }

    /** Ticket numbers sent from here. */
    fun tickets(): List<Int> = prefs.getStringSet("tickets", emptySet()).orEmpty().mapNotNull { it.substringBefore(':').toIntOrNull() }.sorted()

    /** Tickets of this phone that release [notes] say are fixed (« #12 », « corrige #12 »). */
    fun fixedIn(notes: String): List<Int> = tickets().filter { n -> Regex("#$n\\b").containsMatchIn(notes) }

    companion object {
        private const val MAX_NAMES = 2_000
        private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    }
}
