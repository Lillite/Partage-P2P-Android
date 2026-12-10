package fr.lillite.partage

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
    fun device(app: android.app.Application): DeviceClass {
        val am = app.getSystemService(android.app.ActivityManager::class.java)
        val info = android.app.ActivityManager.MemoryInfo().also { runCatching { am?.getMemoryInfo(it) } }
        return DeviceClass(memoryMb = info.totalMem / (1024 * 1024), cores = Runtime.getRuntime().availableProcessors())
    }

    /** The choice for now, for the screens (EM-5). */
    fun choice(app: PartageApp): EmuleAuto.Choice = EmuleAuto.choose(device(app), app.link.value == Link.MOBILE)

    fun install(app: PartageApp) {
        val device = device(app)
        combine(app.link, app.prefs.settings.map { it.emule }.distinctUntilChanged()) { link, _ -> link }
            .onEach { link -> apply(app, EmuleAuto.choose(device, link == Link.MOBILE)) }
            .launchIn(app.io)
    }

    /** Applies [choice] when the automatic profile is on; also turns it off after a change by hand. */
    fun apply(app: PartageApp, choice: EmuleAuto.Choice) {
        val before = app.prefs.settings.value.emule
        val after = EmuleAuto.reconcile(before, choice)
        if (after == before) return
        app.prefs.update { it.copy(emule = EmuleAuto.reconcile(it.emule, choice)) }
        when {
            before.profileAuto && !after.profileAuto -> Journal.i("eMule", "Profil automatique arrêté : réglage changé à la main")
            after.profile != before.profile -> Journal.i("eMule", "Profil automatique : ${EmuleProfile.of(after.profile).label} (${choice.reason})")
        }
        if (after.profile != before.profile) runCatching { app.engines.applySettings() }
    }
}
