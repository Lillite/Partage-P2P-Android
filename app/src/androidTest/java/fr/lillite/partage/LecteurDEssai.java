package fr.lillite.partage;

import android.accessibilityservice.AccessibilityService;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;

/**
 * A reading service for the tests (PageWebLisibleTest): every second it goes through the app's
 * windows from the top and skips all that lies under an element declared invisible, as reading
 * services may do. What it reads is written to logcat ({@link #TAG}), one line per element, and
 * {@link #FIN} closes each pass.
 *
 * <p>In Java on purpose: it runs in the test APK's own process, where Kotlin's library is missing
 * (Gradle leaves it out of the test APK, since the app already carries it).
 */
public final class LecteurDEssai extends AccessibilityService {
    static final String TAG = "LecteurDEssai";
    static final String TEXTE = "texte : ";
    static final String MOT_DE_PASSE = "mot de passe : ";
    static final String FIN = "fin de passe";
    private static final String APP = "fr.lillite.partage";
    private static final int MAX_DEPTH = 60;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable pass = new Runnable() {
        @Override
        public void run() {
            for (AccessibilityWindowInfo window : getWindows()) {
                AccessibilityNodeInfo root = window.getRoot();
                if (root != null && root.getPackageName() != null && APP.contentEquals(root.getPackageName())) read(root, 0);
            }
            Log.i(TAG, FIN);
            handler.postDelayed(this, 1_000);
        }
    };

    private void read(AccessibilityNodeInfo node, int depth) {
        if (!node.isVisibleToUser() || depth > MAX_DEPTH) return;
        String text = (node.getText() == null ? "" : node.getText().toString())
                + (node.getContentDescription() == null ? "" : " " + node.getContentDescription());
        if (!text.trim().isEmpty() || node.isPassword()) Log.i(TAG, (node.isPassword() ? MOT_DE_PASSE : TEXTE) + text);
        for (int i = 0; i < node.getChildCount(); i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) read(child, depth + 1);
        }
    }

    @Override
    protected void onServiceConnected() {
        handler.post(pass);
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        // the whole screen is read every second instead
    }

    @Override
    public void onInterrupt() {
        // nothing is spoken
    }

    @Override
    public void onDestroy() {
        handler.removeCallbacks(pass);
        super.onDestroy();
    }
}
