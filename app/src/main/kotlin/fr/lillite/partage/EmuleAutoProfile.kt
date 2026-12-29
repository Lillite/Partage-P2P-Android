package fr.lillite.partage

import fr.lillite.partage.core.BackgroundErrors
import fr.lillite.partage.core.Journal
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach

/**
 * EM-1: keeps the automatic eMule profile in step with this phone and the active network. The
 * choice itself is [EmuleAuto] (plain Kotlin); this only reads the phone and applies it.
 */
object EmuleAutoProfile {
    @Volatile private var cached: DeviceClass? = null

    /** The phone's memory and cores, read once (they do not change while the app runs). */
    fun device(app: android.app.Application): DeviceClass = cached ?: run {
        val am = app.getSystemService(android.app.ActivityManager::class.java)
        val info = android.app.ActivityManager.MemoryInfo().also { runCatching { am?.getMemoryInfo(it) } }
        DeviceClass(memoryMb = info.totalMem / (1024 * 1024), cores = Runtime.getRuntime().availableProcessors())
            .also { if (it.memoryMb > 0) cached = it }
    }

    /** The choice for now, for the screens (EM-5). */
    fun choice(app: PartageApp): EmuleAuto.Choice = EmuleAuto.choose(device(app), app.link.value == Link.MOBILE)

    fun install(app: PartageApp) {
        val device = device(app)
        combine(app.link, app.prefs.settings.map { it.emule }.distinctUntilChanged()) { link, _ -> link }
            .onEach { link -> BackgroundErrors.guarded("eMule", "profil automatique") { apply(app, EmuleAuto.choose(device, link == Link.MOBILE)) } }
            .launchIn(app.io)
    }

    /** Applies [choice] when the automatic profile is on; also turns it off after a change by hand. */
    fun apply(app: PartageApp, choice: EmuleAuto.Choice) {
        val before = app.prefs.settings.value.emule
        val newInstall = !app.prefs.settings.value.onboardingDone
        val after = EmuleAuto.reconcile(before, choice, newInstall)
        if (after == before) return
        app.prefs.update { it.copy(emule = EmuleAuto.reconcile(it.emule, choice, newInstall)) }
        when {
            before.profileAuto && !after.profileAuto -> Journal.i("eMule", "Profil automatique arrêté : réglage changé à la main")
            after.profile != before.profile -> Journal.i("eMule", "Profil automatique : ${EmuleProfile.of(after.profile).label} (${choice.reason})")
        }
        // before the networks start, the engines read the new values when they start: applying now
        // would only take their locks during the app's start (seen as frozen screens on slow phones)
        if (after.profile != before.profile && app.engines.started) runCatching { app.engines.applySettings() }
    }
}
