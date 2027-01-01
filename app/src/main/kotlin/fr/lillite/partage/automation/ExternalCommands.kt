package fr.lillite.partage.automation

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import fr.lillite.partage.KeystoreSealer
import fr.lillite.partage.PartageApp
import fr.lillite.partage.core.BackgroundErrors
import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.TransferState
import fr.lillite.partage.core.files.writeAtomically
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * CF-87: commands from Tasker, Automate, MacroDroid… by a broadcast intent.
 *
 * Off by default. Android does not let another app ask for a permission that we declare unless
 * that app lists it in its own manifest, which Tasker and Automate cannot do: each command must
 * carry instead a secret code shown in Réglages › Outils › Commande externe (sealed by the
 * keystore, compared in constant time). The state sent back holds counts and speeds only,
 * never a file name; the words of an unexpected error go only to the app that sent the command.
 *
 * Action `fr.lillite.partage.COMMANDE`, extras `code`, `commande` (pause, reprise, lien,
 * profil, etat) and `valeur` (the link, or the profile's name). The state is broadcast as
 * `fr.lillite.partage.ETAT` and also put in the result of an ordered broadcast.
 */
class ExternalCommands : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION || fr.lillite.partage.Rescue.active(context)) return
        val app = context.applicationContext as? PartageApp ?: return
        if (!app.prefs.settings.value.externalCommands) { Journal.w(TAG, "Commande refusée : la commande externe est coupée"); return }
        val expected = code(context)
        val given = intent.getStringExtra("code").orEmpty()
        if (expected == null || !MessageDigest.isEqual(expected.toByteArray(), given.trim().toByteArray())) {
            // One line a minute at most: an app that tries codes in a loop cannot flood the journal.
            val now = System.currentTimeMillis()
            if (now - lastRefusalLog > 60_000) { lastRefusalLog = now; Journal.w(TAG, "Commande refusée : code absent ou faux") }
            return
        }
        val command = intent.getStringExtra("commande").orEmpty().trim().lowercase()
        val value = intent.getStringExtra("valeur").orEmpty().trim()
        val pending = goAsync()
        scope.launch {
            try {
                val done = runCatching { run(app, command, value) }
                val result = done.getOrElse { "erreur : " + (it.message ?: it.javaClass.simpleName) }
                Journal.i(TAG, "Commande « $command » : $result")
                val state = state(app)
                runCatching { pending.setResultData(result); pending.setResultExtras(state) }
                context.sendBroadcast(Intent(ACTION_STATE).putExtras(state).putExtra("resultat", resultForAll(done)).putExtra("commande", commandForAll(command)))
            } finally {
                pending.finish()
            }
        }
    }

    private suspend fun run(app: PartageApp, command: String, value: String): String {
        val engines = app.engines
        return when (command) {
            "pause" -> {
                engines.transfers.value.filter { it.state != TransferState.PAUSED && it.state != TransferState.FINISHED && it.state != TransferState.SEEDING }
                    .forEach { t -> runCatching { engines.engineFor(t).pause(t.id) } }
                "ok"
            }

            "reprise" -> {
                engines.transfers.value.filter { it.state == TransferState.PAUSED }.forEach { t -> runCatching { engines.engineFor(t).resume(t.id) } }
                "ok"
            }

            "lien" -> {
                checkLink(value)
                runCatching { fr.lillite.partage.TransferService.start(app) }
                engines.download(value)
                "ajouté"
            }

            "profil" -> {
                val p = app.prefs.settings.value.profiles.firstOrNull { it.name.equals(value, ignoreCase = true) || it.id == value } ?: refuse("profil inconnu")
                engines.automation.applyProfile(p.id, "commande externe")
                "ok"
            }

            "etat" -> "ok"

            else -> refuse("commande inconnue")
        }
    }

    private fun checkLink(value: String) {
        if (LINKS.none { value.startsWith(it, ignoreCase = true) }) refuse("lien magnet ou ed2k attendu")
    }

    private fun refuse(why: String): Nothing = throw Refused(why)

    /** A command that cannot be done, in our own words: they name no file, link nor path. */
    internal class Refused(why: String) : Exception(why)

    companion object {
        /** What every app may read: the message of any other error could hold a name, a link or a path. */
        internal fun resultForAll(done: Result<String>): String =
            done.getOrElse { "erreur : " + (it.message.takeIf { _ -> it is Refused } ?: it.javaClass.simpleName) }

        /** The command as every app may read it: a text that is none of ours stays with its sender. */
        internal fun commandForAll(command: String): String = command.takeIf { it in COMMANDS } ?: "inconnue"

        const val ACTION = "fr.lillite.partage.COMMANDE"
        const val ACTION_STATE = "fr.lillite.partage.ETAT"
        private const val TAG = "Commande externe"
        private val COMMANDS = setOf("pause", "reprise", "lien", "profil", "etat")
        private val LINKS = listOf("magnet:", "ed2k://")

        @Volatile private var lastRefusalLog = 0L
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + BackgroundErrors.handler("Commande externe"))
        private val sealer by lazy { KeystoreSealer("partage-commande") }
        private fun file(context: Context) = File(context.filesDir, "commande-code.bin")

        /** The receiver exists for Android only while the setting is on. */
        fun setEnabled(context: Context, on: Boolean) = runCatching {
            context.packageManager.setComponentEnabledSetting(
                android.content.ComponentName(context, ExternalCommands::class.java),
                if (on) android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_ENABLED else android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                android.content.pm.PackageManager.DONT_KILL_APP,
            )
        }

        /** A code was made, even if the phone's safe does not open it for now: it is not replaced unasked. */
        fun hasCode(context: Context): Boolean = file(context).isFile

        /** The secret code, or null when none was made yet (or when the safe does not open it for now). */
        fun code(context: Context): String? = runCatching { file(context).takeIf { it.isFile }?.let { String(sealer.open(it.readBytes())) } }.getOrNull()

        /** Makes a new code (the old one stops working at once). */
        fun newCode(context: Context): String {
            val alphabet = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
            val r = SecureRandom()
            val c = (1..16).map { alphabet[r.nextInt(alphabet.length)] }.joinToString("").chunked(4).joinToString("-")
            val sealed = sealer.seal(c.toByteArray())
            file(context).writeAtomically(verify = { new -> check(String(sealer.open(new.readBytes())) == c) { new.name } }) { it.write(sealed) }
            return c
        }

        /** Counts and speeds only: what an automation needs, nothing about the files themselves. */
        fun state(app: PartageApp): android.os.Bundle {
            val list = app.engines.transfers.value
            return android.os.Bundle().apply {
                putInt("actifs", list.count { it.state == TransferState.DOWNLOADING || it.state == TransferState.METADATA || it.state == TransferState.STALLED || it.state == TransferState.QUEUED || it.state == TransferState.CHECKING })
                putInt("en_pause", list.count { it.state == TransferState.PAUSED })
                putInt("termines", list.count { it.state == TransferState.FINISHED || it.state == TransferState.SEEDING })
                putLong("recu_octets_s", list.sumOf { it.downRate })
                putLong("envoye_octets_s", list.sumOf { it.upRate })
            }
        }
    }
}
