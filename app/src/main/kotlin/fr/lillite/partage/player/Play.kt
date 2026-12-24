package fr.lillite.partage.player

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import fr.lillite.partage.core.media.ExternalPlayers
import java.io.File

/** LG-7: how the app opens a media file: the built-in player, VLC or the choice, as the settings say. */
object Play {
    /** Opens [items] from [start] in [PlayerActivity], which follows « Lecteur par défaut ». */
    fun open(context: Context, items: List<PlayItem>, start: Int = 0, forceBuiltIn: Boolean = false, tv: Boolean = false) {
        if (items.isEmpty()) return
        PlayerSaver.preload(context)
        // LG-15: « Lire sur la télé » opens the built-in player with the list of TVs, whatever the default player
        val ticket = PlayRequests.put(PlayRequests.Request(items, start.coerceIn(0, items.size - 1), forceBuiltIn || tv, tv))
        context.startActivity(
            Intent(context, PlayerActivity::class.java).putExtra(PlayerActivity.EXTRA_TICKET, ticket)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }

    /** True when [packageName] is installed (VLC, mpv, MX Player in the « Ouvrir avec » menu). */
    fun installed(context: Context, packageName: String): Boolean =
        runCatching {
            context.packageManager.getPackageInfo(packageName, 0)
            true
        }.getOrDefault(false)

    /**
     * LG-7: the Intent for an outside player: [packageName] null = the system's choice. A file of
     * the app goes through its FileProvider with a read grant; the local stream as it is.
     */
    fun external(context: Context, item: PlayItem, packageName: String?, positionMs: Long, durationMs: Long, subtitle: SubFile?): Intent {
        val uri = shareable(context, item.uri)
        val subs = listOfNotNull(subtitle?.let { shareable(context, it.uri).toString() })
        val l = ExternalPlayers.launch(packageName, item.title, positionMs, durationMs, subs)
        val i = Intent(Intent.ACTION_VIEW).setDataAndType(uri, item.mime ?: fr.lillite.partage.FinishedFiles.mime(item.title))
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        l.packageName?.let { i.setPackage(it) }
        // VLC gives the position back only from its video activity (its « Android Player Intents » page)
        val mime = item.mime ?: fr.lillite.partage.FinishedFiles.mime(item.title)
        if (mime.startsWith("video/")) l.component?.let { c -> android.content.ComponentName.unflattenFromString(c)?.let { i.component = it } }
        extras(i, l.extras)
        // the grant must reach the subtitle file too
        if (subs.isNotEmpty()) i.clipData = android.content.ClipData.newRawUri("", uri).apply { subs.forEach { addItem(android.content.ClipData.Item(Uri.parse(it))) } }
        return i
    }

    /** The extras of [ExternalPlayers.Launch] as Intent extras (lists of addresses as Parcelable[] of Uri). */
    private fun extras(i: Intent, extras: Map<String, Any>) {
        for ((k, v) in extras) {
            when (v) {
                is String -> i.putExtra(k, v)
                is Long -> i.putExtra(k, v)
                is Int -> i.putExtra(k, v)
                is Boolean -> i.putExtra(k, v)
                is List<*> -> i.putExtra(k, v.map { Uri.parse(it.toString()) as android.os.Parcelable }.toTypedArray())
            }
        }
    }

    private fun shareable(context: Context, uri: String): Uri {
        val u = Uri.parse(uri)
        if (u.scheme != "file") return u
        val f = File(u.path ?: return u)
        return runCatching { FileProvider.getUriForFile(context, context.packageName + ".fichiers", f) }.getOrDefault(u)
    }
}
