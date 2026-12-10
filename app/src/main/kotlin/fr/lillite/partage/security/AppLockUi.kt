package fr.lillite.partage.security

import android.os.Build
import android.view.WindowManager
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_WEAK
import androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import fr.lillite.partage.core.security.AppLock
import fr.lillite.partage.core.security.LockMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The app lock (CF-78) for the whole process: unlocked once, the app stays open until it has
 * been away (in the background) longer than the chosen delay.
 */
object LockState {
    @Volatile private var unlockedAt = 0L
    @Volatile private var awaySince = 0L
    private val _locked = MutableStateFlow(false)
    val locked: StateFlow<Boolean> = _locked.asStateFlow()

    /** The activity comes back to the front. */
    fun onStart(mode: LockMode, delayS: Int, now: Long = System.currentTimeMillis()) {
        _locked.value = AppLock.mustAsk(mode, unlockedAt, awaySince, delayS, now)
    }

    /** The activity leaves the front (home, another app, screen off). */
    fun onStop(now: Long = System.currentTimeMillis()) { awaySince = now }

    fun unlocked(now: Long = System.currentTimeMillis()) { unlockedAt = now; awaySince = 0; _locked.value = false }

    /** Turned off in the settings: nothing to ask any more. */
    fun turnedOff() { _locked.value = false }
}

/** Fingerprint, face, or the phone's PIN, pattern or password. */
private const val AUTHENTICATORS = BIOMETRIC_WEAK or DEVICE_CREDENTIAL

/** Null when the lock can work; otherwise why not, in plain words (no screen lock on the phone…). */
fun lockUnavailable(activity: android.content.Context): String? = when (BiometricManager.from(activity).canAuthenticate(AUTHENTICATORS)) {
    BiometricManager.BIOMETRIC_SUCCESS -> null
    BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED -> "Le téléphone n'a ni empreinte, ni visage, ni code de verrouillage : ajoute-en un dans les réglages d'Android."
    BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE, BiometricManager.BIOMETRIC_ERROR_HW_UNAVAILABLE -> "Ce téléphone ne propose pas de vérification d'identité aux applis."
    else -> "La vérification d'identité n'est pas disponible pour l'instant."
}

fun askUnlock(activity: FragmentActivity, onDone: (Boolean) -> Unit) {
    val prompt = BiometricPrompt(activity, ContextCompat.getMainExecutor(activity), object : BiometricPrompt.AuthenticationCallback() {
        override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) { LockState.unlocked(); onDone(true) }
        override fun onAuthenticationError(errorCode: Int, errString: CharSequence) { onDone(false) }
    })
    val info = BiometricPrompt.PromptInfo.Builder()
        .setTitle("Partage P2P est verrouillée")
        .setSubtitle("Empreinte, visage ou code du téléphone")
        .setAllowedAuthenticators(AUTHENTICATORS)
        .build()
    runCatching { prompt.authenticate(info) }.onFailure { onDone(false) }
}

/** The lock's mode, given by the root of the app to every screen (messages included). */
val LocalLockMode = androidx.compose.runtime.staticCompositionLocalOf { LockMode.OFF }

/**
 * What the lock covers ([messages]: the messages only), drawn instead of the content while the
 * app is locked. The question opens by itself once, then from the button.
 */
@Composable
fun LockGate(messages: Boolean, mode: LockMode = LocalLockMode.current, content: @Composable () -> Unit) {
    val locked by LockState.locked.collectAsState()
    if (!locked || !AppLock.covers(mode, messages)) { content(); return }
    val activity = LocalContext.current as? FragmentActivity
    // No way to check (no screen lock any more): the app is not kept closed for good.
    val why = activity?.let { lockUnavailable(it) }
    LaunchedEffect(Unit) { if (activity != null && why == null) askUnlock(activity) {} else LockState.unlocked() }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize().padding(32.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(Icons.Default.Lock, null, Modifier.size(56.dp), tint = MaterialTheme.colorScheme.primary)
            Text(if (messages) "Messages verrouillés" else "Partage P2P est verrouillée", Modifier.padding(top = 16.dp), style = MaterialTheme.typography.titleLarge)
            Text("Les transferts continuent en arrière-plan.", Modifier.padding(top = 8.dp), textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyMedium)
            Button({ activity?.let { a -> askUnlock(a) {} } }, Modifier.padding(top = 24.dp)) { Text("Déverrouiller") }
        }
    }
}

/**
 * Protected screen (CF-79): 2 = screenshots and screen recording blocked, preview hidden in the
 * recent apps; 1 = preview hidden only (Android 13 and later; before, Android offers only the
 * full protection, used then).
 */
fun applySecureScreen(activity: android.app.Activity, level: Int) {
    val full = level >= 2 || (level == 1 && Build.VERSION.SDK_INT < 33)
    if (full) activity.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE) else activity.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
    if (Build.VERSION.SDK_INT >= 33) activity.setRecentsScreenshotEnabled(level == 0)
}
