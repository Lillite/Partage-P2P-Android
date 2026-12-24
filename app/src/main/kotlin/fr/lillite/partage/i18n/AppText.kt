package fr.lillite.partage.i18n

import android.app.Activity
import android.app.Application
import android.content.res.Resources
import android.os.Bundle
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes

/**
 * CF-62 (lot L3): the texts of the app's screens, read from the strings files of res/values and res/values-en,
 * in the language of the app.
 *
 * [appText] can be called from anywhere (a composable, a click, a helper that builds a label), so a screen moved to
 * resources keeps its shape. It reads the resources of the last screen created, put in the app's language by
 * [AppLanguage.wrap]; a change of language rebuilds the screen, which hands over the new resources.
 * Before any screen exists (a notification or the icon's shortcuts at start), the application's resources are used,
 * put in the app's language too.
 *
 * [appText] is not a Compose state: a screen shows a new language because Android rebuilds the activity when the
 * language changes (the manifest declares no `configChanges` for the locale). Adding `locale` to `configChanges`
 * would leave the texts in the old language until the next start.
 */
object AppText {
    @Volatile
    private var resources: Resources? = null

    /** Called once by the application: its resources first, then those of each screen as it is created. */
    fun install(app: Application) {
        if (resources == null) resources = AppLanguage.wrap(app).resources
        app.registerActivityLifecycleCallbacks(
            object : Application.ActivityLifecycleCallbacks {
                override fun onActivityCreated(activity: Activity, state: Bundle?) {
                    // A small screen that does not wrap itself (share, shortcut) still gives the app's language.
                    resources = AppLanguage.wrap(activity).resources
                }

                override fun onActivityStarted(activity: Activity) = Unit

                override fun onActivityResumed(activity: Activity) = Unit

                override fun onActivityPaused(activity: Activity) = Unit

                override fun onActivityStopped(activity: Activity) = Unit

                override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit

                override fun onActivityDestroyed(activity: Activity) = Unit
            },
        )
    }

    /**
     * For the JVM unit tests only, which have no Android resources: the text of an id (SourceTexts.useFrench puts
     * the French of res/values here). Null in the app.
     */
    @Volatile
    @androidx.annotation.VisibleForTesting
    internal var forTests: ((Int, Array<out Any?>) -> String)? = null

    /** Like [forTests], for the plurals: (id, count, values). Null in the app. */
    @Volatile
    @androidx.annotation.VisibleForTesting
    internal var pluralsForTests: ((Int, Int, Array<out Any?>) -> String)? = null

    /** The text [id], with its values put in (`%1$s`…), in the language of the app. */
    fun get(@StringRes id: Int, vararg args: Any?): String {
        forTests?.let { return it(id, args) }
        val res = checkNotNull(resources) { "AppText.install n'a pas été appelé" }
        return if (args.isEmpty()) res.getString(id) else res.getString(id, *args)
    }

    /**
     * The text [id] for [count] (one, other…, by the rules of the app's language), with its values put in. With no
     * [args], [count] is the only value (`%1$d`).
     */
    fun plural(@PluralsRes id: Int, count: Int, vararg args: Any?): String {
        pluralsForTests?.let { return it(id, count, args) }
        val res = checkNotNull(resources) { "AppText.install n'a pas été appelé" }
        return if (args.isEmpty()) res.getQuantityString(id, count, count) else res.getQuantityString(id, count, *args)
    }
}

/** Short form of [AppText.get], for the screens. */
fun appText(@StringRes id: Int, vararg args: Any?): String = AppText.get(id, *args)

/** Short form of [AppText.plural], for the screens. */
fun appPlural(@PluralsRes id: Int, count: Int, vararg args: Any?): String = AppText.plural(id, count, *args)
