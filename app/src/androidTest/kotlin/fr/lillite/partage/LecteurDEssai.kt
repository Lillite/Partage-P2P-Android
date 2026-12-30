package fr.lillite.partage

import android.accessibilityservice.AccessibilityService
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

/**
 * A reading service for the tests (PageWebLisibleTest): every second it goes through the app's
 * windows from the top and skips all that lies under an element declared invisible, as reading
 * services do. It runs in the test APK's own process, so what it reads is written to logcat ([TAG]),
 * one line per element: « mot de passe » or « texte », then the text.
 */
class LecteurDEssai : AccessibilityService() {
    private val handler = Handler(Looper.getMainLooper())
    private val pass = object : Runnable {
        override fun run() {
            windows.forEach { w -> w.root?.takeIf { it.packageName == APP }?.let { read(it, 0) } }
            handler.postDelayed(this, 1_000)
        }
    }

    private fun read(node: AccessibilityNodeInfo, depth: Int) {
        if (!node.isVisibleToUser || depth > MAX_DEPTH) return
        val text = listOfNotNull(node.text, node.contentDescription).joinToString(" ")
        if (text.isNotBlank() || node.isPassword) Log.i(TAG, (if (node.isPassword) MOT_DE_PASSE else TEXTE) + text)
        for (i in 0 until node.childCount) node.getChild(i)?.let { read(it, depth + 1) }
    }

    override fun onServiceConnected() {
        handler.post(pass)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent) = Unit

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        handler.removeCallbacks(pass)
        super.onDestroy()
    }

    companion object {
        const val TAG = "LecteurDEssai"
        const val TEXTE = "texte : "
        const val MOT_DE_PASSE = "mot de passe : "
        private const val APP = "fr.lillite.partage"
        private const val MAX_DEPTH = 60
    }
}
