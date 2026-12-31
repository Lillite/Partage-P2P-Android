package fr.lillite.partage.security

import android.annotation.SuppressLint
import android.os.Build
import android.view.View
import android.view.WindowManager
import android.view.inspector.WindowInspector
import androidx.core.view.isInvisible
import androidx.core.view.isVisible
import androidx.fragment.app.DialogFragment
import fr.lillite.partage.core.Journal

/**
 * The app's other windows (dialogs, menus, panels) opened over the one [view] is in. The lock's
 * screen (CF-78) is drawn inside one window; these have their own and would stay above it. They are
 * hidden, never closed: what was typed or asked in them comes back with [show].
 */
internal class CoveredWindows(private val view: View) {
    private val hidden = ArrayList<View>()

    /** Hides every such window shown now; called again while locked, for one opened since. */
    fun hide() {
        val own = view.rootView
        val token = (own.layoutParams as? WindowManager.LayoutParams)?.token ?: return
        val roots = roots()
        val at = roots.indexOf(own)
        if (at < 0) return
        // the unlock question itself, on a phone where androidx draws it in the app (Android 9)
        val question = view.context.findActivity()?.supportFragmentManager?.fragments.orEmpty()
            .filterIsInstance<DialogFragment>().mapNotNull { it.dialog?.window?.decorView }
        // a dialog carries its activity's token, a menu that of the window it hangs from
        val tokens = hashSetOf(token)
        own.windowToken?.let(tokens::add)
        for (w in roots.drop(at + 1)) {
            if ((w.layoutParams as? WindowManager.LayoutParams)?.token !in tokens || w in question) continue
            w.windowToken?.let(tokens::add)
            if (w.isVisible) {
                w.isInvisible = true
                hidden += w
            }
        }
        hidden.removeAll { !it.isAttachedToWindow && it !in roots }
    }

    fun show() {
        hidden.forEach { it.isVisible = true }
        hidden.clear()
    }

    companion object {
        /** Every window of the app, in the order they were opened. */
        @SuppressLint("PrivateApi", "DiscouragedPrivateApi")
        fun roots(): List<View> = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            WindowInspector.getGlobalWindowViews()
        } else {
            // Android 9 has no public way: the list WindowInspector gives since Android 10
            runCatching {
                val global = Class.forName("android.view.WindowManagerGlobal")
                val views = global.getDeclaredField("mViews").apply { isAccessible = true }.get(global.getMethod("getInstance").invoke(null))
                (views as List<*>).filterIsInstance<View>()
            }.onFailure { Journal.w("Interface", "Fenêtres de l'appli illisibles", it) }.getOrDefault(emptyList())
        }
    }
}
