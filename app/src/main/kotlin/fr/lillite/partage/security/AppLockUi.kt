package fr.lillite.partage.security

import android.os.Build
import android.view.ViewTreeObserver
import android.view.WindowManager
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_WEAK
import androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import fr.lillite.partage.R
import fr.lillite.partage.core.security.AppLock
import fr.lillite.partage.core.security.LockMode
import fr.lillite.partage.i18n.appText
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The app lock (CF-78) for the whole process: unlocked once, the app stays open until it has
 * been away (in the background) longer than the chosen delay.
 */
object LockState {
    // Elapsed time since boot, not the wall clock: setting the clock back never skips the question.
    @Volatile private var unlockedAt = 0L
    @Volatile private var awaySince = 0L
    private val _locked = MutableStateFlow(false)
    val locked: StateFlow<Boolean> = _locked.asStateFlow()

    private fun now() = android.os.SystemClock.elapsedRealtime().coerceAtLeast(1L)

    /** The activity comes back to the front. */
    fun onStart(mode: LockMode, delayS: Int) {
        _locked.value = AppLock.mustAsk(mode, unlockedAt, awaySince, delayS, now())
    }

    /** The activity leaves the front (home, another app, screen off); not for a mere rotation. */
    fun onStop() { awaySince = now() }

    fun unlocked() { unlockedAt = now(); awaySince = 0; _locked.value = false }

    /** Turned off in the settings: nothing to ask any more. */
    fun turnedOff() { _locked.value = false }

    /** Tests only: asks in place of Android's own question, on a device with no screen lock. */
    @androidx.annotation.VisibleForTesting
    @Volatile internal var questionForTests: ((onDone: (Boolean) -> Unit) -> Unit)? = null
}

/** Fingerprint, face, or the phone's PIN, pattern or password. */
private const val AUTHENTICATORS = BIOMETRIC_WEAK or DEVICE_CREDENTIAL

/** The activity behind a context (a dialog's context wraps it). */
tailrec fun android.content.Context.findActivity(): FragmentActivity? = when (this) {
    is FragmentActivity -> this
    is android.content.ContextWrapper -> baseContext.findActivity()
    else -> null
}

/**
 * Null when the lock can work; otherwise why not, in plain words. Only a phone with no screen
 * lock at all counts: a sensor busy for a moment, or an unknown answer from an old Android,
 * still asks (the phone's code is always there as a fallback).
 */
fun lockUnavailable(context: android.content.Context): String? {
    if (LockState.questionForTests != null) return null
    val secure = runCatching { context.getSystemService(android.app.KeyguardManager::class.java).isDeviceSecure }.getOrDefault(true)
    if (secure) return null
    return when (BiometricManager.from(context).canAuthenticate(AUTHENTICATORS)) {
        BiometricManager.BIOMETRIC_SUCCESS -> null
        BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED, BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE ->
            appText(R.string.ux_applockui_telephone_empreinte_visage)
        else -> null
    }
}

fun askUnlock(activity: FragmentActivity, onDone: (Boolean) -> Unit) {
    LockState.questionForTests?.let { ask ->
        ask { ok ->
            if (ok) LockState.unlocked()
            onDone(ok)
        }
        return
    }
    val prompt = BiometricPrompt(activity, ContextCompat.getMainExecutor(activity), object : BiometricPrompt.AuthenticationCallback() {
        override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) { LockState.unlocked(); onDone(true) }
        override fun onAuthenticationError(errorCode: Int, errString: CharSequence) { onDone(false) }
    })
    val info = BiometricPrompt.PromptInfo.Builder()
        .setTitle(appText(R.string.ux_applockui_partage_verrouillee))
        .setSubtitle(appText(R.string.ux_applockui_empreinte_visage_code))
        .setAllowedAuthenticators(AUTHENTICATORS)
        .build()
    runCatching { prompt.authenticate(info) }.onFailure { onDone(false) }
}

/** The lock's mode, given by the root of the app to every screen (messages included). */
val LocalLockMode = androidx.compose.runtime.staticCompositionLocalOf { LockMode.OFF }

/**
 * What the lock covers ([messages]: the messages only). While locked, an opaque screen is drawn
 * over the content, which stays composed underneath (tab, drafts and scroll are kept) but hidden
 * from accessibility services. The dialogs and menus opened over it are windows of their own: they
 * are hidden too, and come back as they were. The question opens by itself once, then from the button.
 */
@Composable
fun LockGate(messages: Boolean, mode: LockMode = LocalLockMode.current, content: @Composable () -> Unit) {
    val lockedNow by LockState.locked.collectAsState()
    val covered = lockedNow && AppLock.covers(mode, messages)
    Box(Modifier.fillMaxSize()) {
        Box(if (covered) Modifier.fillMaxSize().clearAndSetSemantics { } else Modifier.fillMaxSize()) { content() }
        if (covered) {
            CoverWindows()
            LockScreen(messages)
        }
    }
}

/** While shown: the windows opened over this one are hidden, those already there and those to come. */
@Composable
private fun CoverWindows() {
    val view = LocalView.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(view, lifecycle) {
        val windows = CoveredWindows(view)
        // a window that opens takes the focus; the regular look covers one opened behind Android's own question
        val onFocus = ViewTreeObserver.OnWindowFocusChangeListener { windows.hide() }
        val look = object : Runnable {
            override fun run() {
                windows.hide()
                view.postDelayed(this, LOOK_MS)
            }
        }
        view.viewTreeObserver.addOnWindowFocusChangeListener(onFocus)
        // no regular look while the app is away
        val onVisible = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> look.run()
                Lifecycle.Event.ON_STOP -> view.removeCallbacks(look)
                else -> Unit
            }
        }
        lifecycle.addObserver(onVisible)
        onDispose {
            lifecycle.removeObserver(onVisible)
            view.removeCallbacks(look)
            view.viewTreeObserver.removeOnWindowFocusChangeListener(onFocus)
            windows.show()
        }
    }
}

private const val LOOK_MS = 250L

/**
 * [value], what a window is asked to show; null while the whole app is locked, unless that window was
 * already open: a request that arrives meanwhile (link, shared file) waits, and opens once unlocked.
 * [key] says which window it is, for a value that changes while its window is open.
 */
@Composable
fun <T : Any> heldWhileLocked(value: T?, key: (T) -> Any = { it }): T? {
    val lockedNow by LockState.locked.collectAsState()
    val covered = lockedNow && AppLock.covers(LocalLockMode.current, messagesScreen = false)
    val asked = value?.let(key)
    var open by remember { mutableStateOf<Any?>(null) }
    SideEffect { if (!covered) open = asked }
    return value.takeIf { !covered || asked == open }
}

/** In place of a small window that shows friends or messages, while these are locked. */
@Composable
fun MessagesLockedDialog(close: () -> Unit) {
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }
    // as on the lock's own screen: a phone without any screen lock left has nothing to ask
    LaunchedEffect(Unit) { if (lockUnavailable(context) != null) LockState.unlocked() }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(appText(R.string.em_emuleclientstab_messages_verrouilles)) },
        text = { Text(appText(R.string.em_emuleclientstab_deverrouille_ton_empreinte)) },
        confirmButton = { TextButton({ activity?.let { a -> askUnlock(a) {} } }) { Text(appText(R.string.em_emuleclientstab_deverrouiller)) } },
        dismissButton = { TextButton(close) { Text(appText(R.string.em_emuledownloads_fermer)) } },
    )
}

@Composable
private fun LockScreen(messages: Boolean) {
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }
    // Only a phone without any screen lock left: the app is not kept closed for good.
    val why = remember(context) { lockUnavailable(context) }
    LaunchedEffect(Unit) { if (why != null) LockState.unlocked() else activity?.let { askUnlock(it) {} } }
    Surface(
        Modifier.fillMaxSize().pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } },
        color = MaterialTheme.colorScheme.background,
    ) {
        Column(Modifier.fillMaxSize().padding(32.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(Icons.Default.Lock, null, Modifier.size(56.dp), tint = MaterialTheme.colorScheme.primary)
            Text(if (messages) appText(R.string.ux_applockui_messages_verrouilles) else appText(R.string.ux_applockui_partage_verrouillee), Modifier.padding(top = 16.dp), style = MaterialTheme.typography.titleLarge)
            Text(appText(R.string.ux_applockui_transferts_continuent_arriere), Modifier.padding(top = 8.dp), textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyMedium)
            Button({ activity?.let { a -> askUnlock(a) {} } }, Modifier.padding(top = 24.dp), enabled = activity != null) { Text(appText(R.string.ux_applockui_deverrouiller)) }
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
