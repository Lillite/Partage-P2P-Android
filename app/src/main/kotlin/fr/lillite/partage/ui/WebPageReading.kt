package fr.lillite.partage.ui

import android.graphics.Rect
import android.view.View
import android.webkit.WebView
import androidx.core.view.AccessibilityDelegateCompat
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat

/**
 * DG-69: lets reading services such as « Sélectionner pour prononcer » (Select to Speak) reach the
 * text of a web page shown by Compose's AndroidView.
 *
 * As soon as such a service is on, Compose declares the box it puts around the page « not visible to
 * the user » (AndroidComposeView.addAndroidView), so that TalkBack never stops on that empty box. A
 * service that skips everything under an invisible element then never sees the page. Here the box says
 * what it really is; it still has no text and cannot be focused, so TalkBack has nothing to stop on.
 *
 * Nothing else changes: the page's own elements were already offered to these services, and a
 * password field stays marked as one; as long as the site hides it, the page's engine gives only dots.
 */
internal fun WebView.readableByServices() {
    addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
        // Compose sets its own delegate right after attaching the page, and again at each new
        // attachment: ours goes around it once that is done.
        override fun onViewAttachedToWindow(v: View) {
            v.post { (v.parent as? View)?.let(::showBoxAsItIs) }
        }

        override fun onViewDetachedFromWindow(v: View) = Unit
    })
}

private fun showBoxAsItIs(box: View) {
    val compose = ViewCompat.getAccessibilityDelegate(box)
    if (compose == null || compose is VisibleBox) return
    ViewCompat.setAccessibilityDelegate(box, VisibleBox(compose))
}

/** Compose's own description of the box (its place in the screen, the reading order), with its real visibility. */
private class VisibleBox(private val compose: AccessibilityDelegateCompat) : AccessibilityDelegateCompat() {
    override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfoCompat) {
        compose.onInitializeAccessibilityNodeInfo(host, info)
        info.isVisibleToUser = host.isShown && host.getGlobalVisibleRect(Rect())
    }
}
