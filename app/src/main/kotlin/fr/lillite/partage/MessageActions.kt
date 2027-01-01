package fr.lillite.partage

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.Person
import androidx.core.app.RemoteInput
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import fr.lillite.partage.core.Journal
import fr.lillite.partage.ed2k.Conversation

/**
 * Buttons of a message notification (CF-5): "Répondre" sends the typed answer without opening
 * the app, "Marquer comme lu" clears the conversation's unread count (and tells another
 * Partage P2P it was read). Also the conversation shortcuts Android shows for messages.
 */
class MessageActions : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val key = intent.getStringExtra(EXTRA_CHAT) ?: return
        val app = context.applicationContext as? PartageApp ?: return
        if (app.rescue) return
        val community = runCatching { app.engines.ed2k.community }.getOrNull() ?: return
        val pending = goAsync()
        Thread {
            try {
                when (intent.action) {
                    ACTION_REPLY -> {
                        val text = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(KEY_REPLY)?.toString()?.trim().orEmpty()
                        val c = community.conversations.value.firstOrNull { it.key == key }
                        if (text.isNotEmpty() && c != null) {
                            if (c.room) community.sendToRoom(c.key.removePrefix(fr.lillite.partage.ed2k.Community.ROOM), text) else community.sendMessage(c.host, c.port, c.name, text, c.key)
                            community.markRead(key)
                            // shows the answer in the notification, as Android asks, then lets it go
                            community.conversations.value.firstOrNull { it.key == key }?.let { app.engines.notifyMessage(it, text) }
                        }
                        cancel(context, key)
                    }
                    ACTION_READ -> { community.markRead(key); cancel(context, key) }
                }
            } catch (e: Exception) {
                Journal.w("Messages", "Action de notification : ${e.message}")
            } finally {
                pending.finish()
            }
        }.start()
    }

    companion object {
        const val ACTION_REPLY = "fr.lillite.partage.message.REPONDRE"
        const val ACTION_READ = "fr.lillite.partage.message.LU"
        const val EXTRA_CHAT = "conversation"
        const val KEY_REPLY = "reponse"

        fun notificationId(key: String) = 5000 + (key.hashCode() and 0x3FF) * 2

        fun intent(context: Context, action: String, key: String): Intent =
            Intent(context, MessageActions::class.java).setAction(action).putExtra(EXTRA_CHAT, key).setPackage(context.packageName)

        fun cancel(context: Context, key: String) =
            context.getSystemService(android.app.NotificationManager::class.java).cancel(notificationId(key))

        /** A long-lived shortcut for [c]: Android lists the notification with the conversations. */
        fun pushShortcut(context: Context, c: Conversation): String? = runCatching {
            val id = "chat-" + c.key.hashCode().toUInt().toString(16)
            val open = Intent(context, MainActivity::class.java).setAction(Intent.ACTION_VIEW).putExtra(EXTRA_CHAT, c.key)
            val info = ShortcutInfoCompat.Builder(context, id)
                .setShortLabel(c.name.take(24).ifBlank { "Conversation" })
                .setLongLived(true)
                .setPerson(Person.Builder().setName(c.name).setKey(c.key).build())
                .setIntent(open)
                .setIcon(androidx.core.graphics.drawable.IconCompat.createWithResource(context, android.R.drawable.stat_notify_chat))
                .setCategories(setOf("android.shortcut.conversation"))
                .build()
            ShortcutManagerCompat.pushDynamicShortcut(context, info)
            id
        }.getOrNull()
    }
}
