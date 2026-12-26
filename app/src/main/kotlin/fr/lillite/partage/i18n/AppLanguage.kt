package fr.lillite.partage.i18n

import android.app.Activity
import android.app.LocaleManager
import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.os.Build
import android.os.LocaleList
import androidx.annotation.RequiresApi
import androidx.core.content.edit
import fr.lillite.partage.core.i18n.Texts
import java.io.File
import java.util.Locale

/**
 * CF-62 (LG-1, LG-2): the language of the app alone, whatever the phone's.
 *
 * Android 13 and later keep the choice themselves (Réglages d'Android › Applis › Langue, declared by
 * `locales_config.xml`); before, it is kept here and applied by [wrap] to the app and to every screen.
 * « Automatique » follows the phone into a language whose translation is complete ([READY]). A phone in
 * any other language keeps French, the language of `res/values`: the parts of the app Android draws
 * itself (services, tiles, shortcuts, the manifest's labels) read the phone's language, so English
 * there would mix two languages on screen. A language added later and not yet complete stays out of [READY].
 *
 * The screens change at once. Texts written by the app's background parts (notifications, widgets) take the
 * new language at the next start of the app: their context is made once, when the app starts.
 */
object AppLanguage {
    /** Languages whose every text is translated: « Automatique » goes only to these. */
    val READY: Set<String> = setOf("fr", "en")

    /** The choices of the picker: language tag (empty = follow the phone) and its name, in its own language. */
    val CHOICES: List<Pair<String, String>> = listOf(
        "" to "Automatique",
        "fr" to "Français",
        "en" to "English",
    )

    private const val FILE = "langue"
    private const val KEY = "langue"

    /** The tag chosen by the user, empty for « Automatique ». */
    fun chosen(context: Context): String {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return keptHere(context)
        val manager = context.getSystemService(LocaleManager::class.java) ?: return keptHere(context)
        val system = manager.applicationLocales.takeIf { !it.isEmpty }?.get(0)?.language.orEmpty()
        // DG-37: this runs on the main thread before the first screen. Android knows the choice, and our
        // own file only exists on a phone that chose a language before Android 13: not read otherwise.
        // Looked at once per process (the application asks first, before any screen).
        if (system.isNotEmpty() || handedOver) return system
        handedOver = true
        return handOver(context, manager)
    }

    /** A choice made before the phone moved to Android 13: handed over to Android once. Empty when there is none. */
    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun handOver(context: Context, manager: LocaleManager): String {
        if (!File(context.dataDir, "shared_prefs/$FILE.xml").exists()) return ""
        val saved = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        val kept = saved.getString(KEY, "").orEmpty()
        if (kept.isNotEmpty()) {
            manager.applicationLocales = LocaleList.forLanguageTags(kept)
            saved.edit { remove(KEY) }
        }
        return kept
    }

    /** Whether a choice older than Android 13 was already looked for in this process. */
    @Volatile private var handedOver = false

    private fun keptHere(context: Context): String =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getString(KEY, "").orEmpty()

    /** The language the app really speaks for [chosen] and the phone's [system] language. */
    fun resolve(chosen: String, system: Locale): Locale = when {
        chosen.isNotEmpty() -> Locale.forLanguageTag(chosen)
        system.language in READY -> system
        else -> Locale.FRANCE
    }

    /** Saves the choice and shows the app in that language at once (the screen is rebuilt). */
    fun choose(activity: Activity, tag: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            // Android keeps it and rebuilds the screens itself.
            activity.getSystemService(LocaleManager::class.java)?.applicationLocales =
                if (tag.isEmpty()) LocaleList.getEmptyLocaleList() else LocaleList.forLanguageTags(tag)
        } else {
            // apply() changes the value in memory at once: the rebuilt screen already reads it.
            activity.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit { putString(KEY, tag) }
            activity.recreate()
        }
    }

    /**
     * The phone's own language, before any choice of the app. Read from the system's resources: the process's
     * default list follows [applyToEngines] (Locale.setDefault), so after English was chosen it would answer
     * English, and « Automatique » chosen again on Android 9 to 12 would stay English (lot L9, seen on the
     * CI emulator by ParcoursAnglaisTest).
     */
    private fun systemLocale(): Locale = Resources.getSystem().configuration.locales[0] ?: Locale.FRANCE

    /**
     * [base] in the language of the app: called by the application and the activity before they read any text.
     * Nothing to do when the phone's language already is the one to show.
     */
    fun wrap(base: Context): Context {
        val choice = chosen(base)
        // Android 13+ already applied an explicit choice to the resources.
        if (choice.isNotEmpty() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) return base
        val target = resolve(choice, systemLocale())
        val current = base.resources.configuration.locales[0]
        if (current != null && current.language == target.language) return base
        // A blank configuration overrides the language only: dark mode, font size, density still follow the phone.
        val config = Configuration()
        config.setLocales(LocaleList(target))
        return base.createConfigurationContext(config)
    }

    /**
     * Gives the engines (sizes, durations, their messages) the language of [context], and makes it the process's
     * default: dates and relative times built by Android (DateUtils, DateFormat) then follow the app's language too,
     * instead of the phone's ("Searched 5 minutes ago", not "Searched il y a 5 minutes"). Android 13+ already does
     * this for a language chosen in the app; before 13, nothing else would.
     */
    fun applyToEngines(context: Context) {
        val locale = context.resources.configuration.locales[0] ?: Locale.FRANCE
        Texts.locale = locale
        if (Locale.getDefault() != locale) Locale.setDefault(locale)
    }
}
