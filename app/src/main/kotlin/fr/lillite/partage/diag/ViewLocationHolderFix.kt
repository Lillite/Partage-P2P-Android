package fr.lillite.partage.diag

import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.FrameLayout

/**
 * PF-E4 : fuite d'Android 9 seulement (corrigée par Android 10). Le tri des vues pour
 * l'accessibilité (ViewGroup.ChildListForAccessibility) prend des ViewLocationHolder dans un
 * réservoir statique de 32 places ; en les rendant, Android 9 vide leur vue mais garde leur
 * mRoot, la racine de l'écran. Après une rotation, l'ancien écran (MainActivity entière) reste
 * donc retenu par ce réservoir jusqu'au prochain tri. Vu par le contrôle de fuite de la CI
 * (NavigationTest.chaquePageEstLibereeApresUneRotation, page Réglages, Android 9) :
 * MainActivity ← ComposeViewContext ← AndroidComposeView ← ViewLocationHolder.mRoot ← Pools$SynchronizedPool.
 *
 * Remède sans réflexion ni API cachée : à chaque écran détruit, un tri fait sur un groupe de
 * 32 vues vides, rattaché à l'appli (jamais à un écran), reprend toutes les places du réservoir
 * et les rend avec ce groupe pour racine. Rien d'autre ne change ; sur Android 10 et plus, rien.
 */
object ViewLocationHolderFix {
    /** Taille du réservoir d'Android 9 (ViewLocationHolder.MAX_POOL_SIZE). */
    internal const val POOL_SIZE = 32

    fun install(app: Application) {
        if (Build.VERSION.SDK_INT != Build.VERSION_CODES.P) return
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityDestroyed(activity: Activity) {
                flush(app)
                // l'ancien écran est encore attaché pendant onDestroy (retiré juste après) : une
                // seconde passe au tour suivant couvre un tri fait entre-temps
                android.os.Handler(android.os.Looper.getMainLooper()).post { flush(app) }
            }
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivityStarted(activity: Activity) = Unit
            override fun onActivityResumed(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivityStopped(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
        })
    }

    /** Fait passer toutes les places du réservoir par un groupe qui ne tient aucun écran. */
    fun flush(context: Context) {
        runCatching {
            val app = context.applicationContext
            val group = FrameLayout(app)
            repeat(POOL_SIZE) { group.addView(View(app)) }
            group.addChildrenForAccessibility(ArrayList())
            group.removeAllViews()
        }.onFailure { fr.lillite.partage.core.Journal.w("Mémoire", "réservoir d'accessibilité d'Android 9 non vidé : $it") }
    }
}
