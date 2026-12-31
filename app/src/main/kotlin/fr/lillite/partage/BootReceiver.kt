package fr.lillite.partage

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Starts the transfer service after a reboot when the user asked for it. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val app = context.applicationContext as PartageApp
        if (app.rescue || app.crashes.startMode == fr.lillite.partage.core.StartMode.OFFLINE) return
        if (app.prefs.settings.value.startOnBoot) TransferService.start(context)
    }
}
