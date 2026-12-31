package fr.lillite.partage

import android.content.Context
import android.content.Intent
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import fr.lillite.partage.ed2k.Conversation
import fr.lillite.partage.i18n.appText

/**
 * Shortcuts of the app icon (CF-74): a long press shows Search, Torrents, eMule and the last
 * conversations. In discreet mode (CF-71) conversations are not listed, since the icon can be
 * long-pressed with the phone locked on some launchers.
 */
object Shortcuts {
    private const val MAX_CHATS = 3

    /**
     * AF-25: the « Affichage par défaut » shortcut puts the display settings back to their defaults.
     * It goes through [BtShortcutActivity], which only the app's own shortcuts start. Sent straight to
     * MainActivity (by another app, or by a shortcut made before), the request is confirmed first.
     */
    const val EXTRA_DEFAULT_DISPLAY = "affichage-par-defaut"

    private val displayAsked = java.util.concurrent.atomic.AtomicBoolean()

    fun displayAsked() = displayAsked.set(true)

    /** Whether the icon's own shortcut asked for it, once. */
    fun takeDisplayAsked(): Boolean = displayAsked.getAndSet(false)

    /** OA-36: opens « Rechercher partout ». */
    const val EXTRA_FIND = "rechercher-partout"

    /** Opens the « Créer un torrent » window (CT-5). */
    const val EXTRA_CREATE = "creer-torrent"

    private fun tab(context: Context, id: String, label: String, icon: Int) = ShortcutInfoCompat.Builder(context, "onglet-$id")
        .setShortLabel(label)
        .setIcon(IconCompat.createWithResource(context, icon))
        .setIntent(Intent(context, MainActivity::class.java).setAction(Intent.ACTION_VIEW).putExtra(TransferNotifications.EXTRA_TAB, id))
        .build()

    private fun btAction(context: Context, id: String, label: String, action: String, icon: Int) = ShortcutInfoCompat.Builder(context, id)
        .setShortLabel(label)
        .setLongLabel(appText(R.string.raccourci_bt_long, label))
        .setIcon(IconCompat.createWithResource(context, icon))
        .setIntent(Intent(context, BtShortcutActivity::class.java).setAction(action))
        .build()

    @Volatile private var last: List<String> = emptyList()

    /**
     * [customDisplay]: Réglages › Apparence differs from the defaults; « Affichage par défaut »
     * then comes first, the place every launcher shows, in case the app became hard to read (AF-25).
     */
    fun update(context: Context, conversations: List<Conversation>, discreet: Boolean, customDisplay: Boolean = false) {
        val chats = if (discreet) emptyList() else conversations.filter { it.messages.isNotEmpty() }
            .sortedByDescending { it.messages.last().time }.take(MAX_CHATS)
        // lot L3: the language too, so that the labels follow a change of language
        val signature = chats.map { it.key + it.name } + "discret=$discreet" + "affichage=$customDisplay" + "langue=" + appText(R.string.raccourci_rechercher)
        if (signature == last) return
        last = signature
        val list = buildList {
            if (customDisplay) {
                add(
                    ShortcutInfoCompat.Builder(context, "affichage-par-defaut")
                        .setShortLabel(appText(R.string.raccourci_affichage))
                        .setLongLabel(appText(R.string.raccourci_affichage_long))
                        .setIcon(IconCompat.createWithResource(context, android.R.drawable.ic_menu_revert))
                        .setIntent(Intent(context, BtShortcutActivity::class.java).setAction(BtShortcutActivity.ACTION_DISPLAY))
                        .build(),
                )
            }
            add(tab(context, Tabs.SEARCH, appText(R.string.raccourci_rechercher), android.R.drawable.ic_menu_search))
            add(tab(context, Tabs.TORRENTS, "Torrents", android.R.drawable.stat_sys_download))
            add(tab(context, Tabs.EMULE, "eMule", android.R.drawable.stat_sys_download_done))
            add(tab(context, Tabs.FEED, appText(R.string.raccourci_flux), android.R.drawable.ic_menu_agenda)) // FX-25
            chats.forEach { c ->
                add(
                    ShortcutInfoCompat.Builder(context, "conversation-${c.key.hashCode()}")
                        .setShortLabel(c.name.take(24).ifBlank { appText(R.string.raccourci_conversation) })
                        .setLongLabel(appText(R.string.raccourci_ecrire, c.name).take(40))
                        .setIcon(IconCompat.createWithResource(context, android.R.drawable.stat_notify_chat))
                        .setLongLived(true)
                        .setIntent(Intent(context, MainActivity::class.java).setAction(Intent.ACTION_VIEW).putExtra(MessageActions.EXTRA_CHAT, c.key))
                        .build(),
                )
            }
            // CT-5: after the others, so that none of them is pushed out on launchers with few places
            add(
                ShortcutInfoCompat.Builder(context, "creer-torrent")
                    // lot L3: CreateTorrentWindow.Entry.ICON_SHORTCUT.label, in the app's language
                    .setShortLabel(appText(R.string.raccourci_creer_torrent))
                    .setIcon(IconCompat.createWithResource(context, android.R.drawable.ic_menu_add))
                    .setIntent(Intent(context, MainActivity::class.java).setAction(Intent.ACTION_VIEW).putExtra(EXTRA_CREATE, true))
                    .build(),
            )
            // OA-36: the whole app, after the existing ones (none of them pushed out), before the BitTorrent actions
            add(
                ShortcutInfoCompat.Builder(context, "rechercher-partout")
                    .setShortLabel(context.getString(R.string.find_shortcut))
                    .setLongLabel(context.getString(R.string.find_shortcut_long))
                    .setIcon(IconCompat.createWithResource(context, android.R.drawable.ic_menu_search))
                    .setIntent(Intent(context, MainActivity::class.java).setAction(Intent.ACTION_VIEW).putExtra(EXTRA_FIND, true))
                    .build(),
            )
            // LA-20: last, so that they never push out the ones above
            add(btAction(context, "bt-magnet", appText(R.string.raccourci_bt_magnet), BtShortcutActivity.ACTION_MAGNET, android.R.drawable.ic_menu_add))
            add(btAction(context, "bt-pause", appText(R.string.raccourci_bt_pause), BtShortcutActivity.ACTION_PAUSE, android.R.drawable.ic_media_pause))
            add(btAction(context, "bt-reprendre", appText(R.string.raccourci_bt_reprendre), BtShortcutActivity.ACTION_RESUME, android.R.drawable.ic_media_play))
        }.take(ShortcutManagerCompat.getMaxShortcutCountPerActivity(context).coerceAtLeast(4))
        runCatching { ShortcutManagerCompat.setDynamicShortcuts(context, list) }
            .onFailure { fr.lillite.partage.core.Journal.w("Interface", "Raccourcis de l'icône non mis à jour : ${it.message}") }
    }
}
