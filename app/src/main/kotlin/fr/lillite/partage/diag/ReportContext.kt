package fr.lillite.partage.diag

import android.app.ActivityManager
import android.app.LocaleManager
import android.content.pm.ApplicationInfo
import android.content.res.Resources
import android.os.Build
import android.os.Debug
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import fr.lillite.partage.PartageApp
import fr.lillite.partage.UserSettings
import fr.lillite.partage.core.Journal
import fr.lillite.partage.i18n.AppLanguage
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.util.Locale

/**
 * The state of the app at a given moment (JR-33), joined to every crash and bug report:
 * enough to reproduce without asking. Settings appear only as the names of the ones changed
 * (with the value when it is a number or a switch), never a text the user typed.
 */
object ReportContext {
    /**
     * Which kind of APK made the report (cahier PF-A7). For the optimized one, the R8 mapping file
     * of the same build number (CI artefact « r8-correspondance ») turns its stack traces back into
     * the source's names; the app's own class names are kept as they are anyway (proguard-rules.pro).
     */
    fun buildKind(debuggable: Boolean, optimized: Boolean, versionCode: Long): String = when {
        debuggable -> "débogage"
        optimized -> "publiée, optimisée R8 (correspondance : build $versionCode)"
        else -> "publiée"
    }

    /**
     * CF-62 (LG-9): the language the app speaks, the choice that led to it and the phone's own
     * language, so a report about a text can be read in the right language at once.
     */
    fun languageLine(chosen: String, active: Locale, phone: Locale): String =
        "${active.toLanguageTag()} (choix : ${chosen.ifEmpty { "automatique" }}, téléphone : ${phone.toLanguageTag()})"

    fun build(app: PartageApp): String = buildString {
        fun line(k: String, v: Any?) { append(k).append(" : ").append(v).append('\n') }
        runCatching {
            val pi = app.packageManager.getPackageInfo(app.packageName, 0)
            val code = pi.longVersionCode
            line("Version", "${pi.versionName} ($code) · " +
                buildKind(app.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0, fr.lillite.partage.BuildConfig.OPTIMISEE, code))
        }
        line("Appareil", "${Build.MANUFACTURER} ${Build.MODEL}")
        line("Android", "${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
        line("ABI", Build.SUPPORTED_ABIS.joinToString())
        runCatching {
            // the phone's own language: Locale.getDefault() follows the app's choice, and on Android 13 and
            // later the system resources of the app's process do too, so ask the locale service there
            val system = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) app.getSystemService(LocaleManager::class.java)?.systemLocales?.get(0) else null
            val phone = system ?: Resources.getSystem().configuration.locales[0] ?: Locale.getDefault()
            val chosen = AppLanguage.chosen(app)
            line("Langue", languageLine(chosen, AppLanguage.resolve(chosen, phone), phone))
        }
        line("Session du journal", Journal.session)
        line("Lancée depuis", "${(SystemClock.uptimeMillis() - Process.getStartUptimeMillis()) / 60_000} min")
        runCatching {
            val e = app.engines
            line("Connexion", "${app.link.value} · VPN ${e.vpnUp()}")
            line("BitTorrent", if (e.torrentStatus.value.running) "en marche" else "arrêté")
            line("eMule", if (e.ed2kStatus.value.running) "en marche" else "arrêté")
            val byState = e.transfers.value.groupingBy { it.state.name.lowercase() }.eachCount()
            line("Transferts", if (byState.isEmpty()) "aucun" else byState.entries.joinToString { "${it.value} ${it.key}" })
        }
        runCatching {
            val rt = Runtime.getRuntime()
            val mi = ActivityManager.MemoryInfo().also { app.getSystemService(ActivityManager::class.java).getMemoryInfo(it) }
            line("Mémoire", "tas ${(rt.totalMemory() - rt.freeMemory()) / 1048576}/${rt.maxMemory() / 1048576} Mio · natif ${Debug.getNativeHeapAllocatedSize() / 1048576} Mio · " +
                "téléphone ${mi.availMem / 1048576}/${mi.totalMem / 1048576} Mio libres" + if (mi.lowMemory) " (manque de mémoire)" else "")
        }
        runCatching {
            val pm = app.getSystemService(PowerManager::class.java)
            line("Batterie", "${AppWatch.battery(app)} % · économie ${pm.isPowerSaveMode} · veille profonde ${pm.isDeviceIdleMode}")
        }
        @android.annotation.SuppressLint("UsableSpace") // space downloads can really use, not clearable caches
        val free = runCatching { app.engines.downloadRoot.usableSpace / 1048576 }.getOrNull()
        free?.let { line("Stockage libre", "$it Mio") }
        // CX-25: how long each connection step took at the last start and network change.
        runCatching { fr.lillite.partage.core.Chrono.summary().takeIf { it.isNotBlank() }?.lineSequence()?.forEach { line("Chrono", it) } }
        runCatching { line("Réglages modifiés", changedSettings(app).ifEmpty { listOf("aucun") }.joinToString()) }
        Journal.levels().takeIf { it.isNotEmpty() }?.let { m -> line("Journal en détail", m.entries.joinToString { "${it.key.label} ${it.value.first}" }) }
    }

    private val json = Json { encodeDefaults = true }

    /** Settings that differ from a fresh install: the name, and the value only for numbers and switches. */
    fun changedSettings(app: PartageApp): List<String> = diff(fr.lillite.partage.freshSettings(), app.prefs.settings.value)
        .filterNot { it.startsWith("testVersionsUntilStable=") } // RL-36: changed by the app itself, never by the user

    /** What changed between two versions of the settings (JR-21): « name=old→new » for numbers and switches, the name alone otherwise. */
    private fun public(path: String, v: JsonPrimitive) = fr.lillite.partage.core.automation.PublicSettings.publicValue(path, null, v).content

    fun diff(before: UserSettings, after: UserSettings): List<String> {
        val a0 = json.encodeToJsonElement(UserSettings.serializer(), before)
        val b0 = json.encodeToJsonElement(UserSettings.serializer(), after)
        val out = ArrayList<String>()
        fun walk(path: String, a: JsonElement?, b: JsonElement?) {
            if (a == b) return
            if (a is JsonObject && b is JsonObject) { (a.keys + b.keys).forEach { k -> walk(if (path.isEmpty()) k else "$path.$k", a[k], b[k]) }; return }
            val pa = a as? JsonPrimitive
            val pb = b as? JsonPrimitive
            out += if (pa != null && pb != null && !pa.isString && !pb.isString) "$path=${public(path, pa)}→${public(path, pb)}" else path
        }
        walk("", a0, b0)
        return out.take(200)
    }
}
