package fr.lillite.partage

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.result.ActivityResultLauncher

/** The permissions asked when the app opens, or when the first-launch assistant closes (AL-2). */
object LaunchPermissions {
    /** Asks for those the app does not have yet, but for [answered] ones; nothing shows when it has them all. */
    fun ask(ctx: Context, launcher: ActivityResultLauncher<Array<String>>, answered: Set<String>) {
        val wanted = wanted(Build.VERSION.SDK_INT, LocalNetwork.required())
            .filter { it !in answered && ctx.checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (wanted.isNotEmpty()) launcher.launch(wanted.toTypedArray())
    }

    internal fun wanted(sdk: Int, localNetwork: Boolean): List<String> = buildList {
        if (sdk >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
        if (localNetwork) add(LocalNetwork.PERMISSION)
        // Android 9 and 10: writing to the public Download folder needs this permission
        if (sdk < 30) add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
    }

    /**
     * AL-3: whether Android will not show its window again after a « no ». [before] and [after]: does
     * it advise to explain (shouldShowRequestPermissionRationale) before and after the request. Closing
     * the window without answering looks the same as a final refusal the first time: only a second
     * silent « no » ([silentBefore]) counts.
     */
    internal fun blocked(before: Boolean, after: Boolean, silentBefore: Boolean): Boolean = !after && (before || silentBefore)
}
