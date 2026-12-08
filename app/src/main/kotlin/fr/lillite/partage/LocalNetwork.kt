package fr.lillite.partage

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build

/**
 * Android 17 asks the user before an app talks to the home network. Without it the router's
 * port is not opened (UPnP, NAT-PMP), peers on the same Wi-Fi and local discovery are cut, and
 * the web interface cannot be reached from a computer. Internet traffic is not affected.
 */
object LocalNetwork {
    const val PERMISSION = "android.permission.ACCESS_LOCAL_NETWORK"

    fun required(): Boolean = Build.VERSION.SDK_INT >= 37

    fun granted(ctx: Context): Boolean =
        !required() || ctx.checkSelfPermission(PERMISSION) == PackageManager.PERMISSION_GRANTED
}
