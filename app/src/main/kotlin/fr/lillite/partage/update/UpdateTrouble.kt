package fr.lillite.partage.update

import android.content.pm.PackageInstaller
import fr.lillite.partage.R
import fr.lillite.partage.i18n.appText
import java.io.FileNotFoundException
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

/** What stopped an update, said in the app's language: Android and the network only answer in English, for developers. */
internal enum class UpdateTrouble(val text: Int) {
    OFFLINE(R.string.maj_sans_reseau), SLOW(R.string.maj_sans_reponse), SECURE(R.string.maj_connexion_non_sure),
    NO_ROOM(R.string.maj_sans_place), CLEARED(R.string.maj_fichier_efface), CUT(R.string.maj_coupee),
    CANCELLED(R.string.maj_annulee), BLOCKED(R.string.maj_bloquee), CONFLICT(R.string.maj_conflit),
    INVALID(R.string.maj_invalide), INCOMPATIBLE(R.string.maj_incompatible), TOO_LONG(R.string.maj_sans_suite),
    ;

    companion object {
        /** Null for a message of the app itself, already clear. */
        fun of(e: Throwable): UpdateTrouble? {
            val chain = generateSequence(e) { it.cause }.take(DEPTH).toList()
            // the first reason listed wins: an error of the storage is also one of the transfer
            return REASONS.firstOrNull { (_, isIt) -> chain.any(isIt) }?.first
        }

        private fun Throwable.says(vararg codes: String) = codes.any { it in message.orEmpty() }

        private val REASONS: List<Pair<UpdateTrouble, (Throwable) -> Boolean>> = listOf(
            NO_ROOM to { it.says("ENOSPC", "No space left") },
            CLEARED to { it is FileNotFoundException || it is java.nio.file.NoSuchFileException || it.says("ENOENT") },
            OFFLINE to { it is UnknownHostException || it is ConnectException || it is NoRouteToHostException },
            SLOW to { it is SocketTimeoutException || (it is IOException && it.says("timeout")) },
            SECURE to { it is SSLException },
            CUT to { it is IOException },
        )

        /** The answer of Android's installer. */
        fun of(status: Int): UpdateTrouble? = when (status) {
            PackageInstaller.STATUS_FAILURE_ABORTED -> CANCELLED
            PackageInstaller.STATUS_FAILURE_BLOCKED -> BLOCKED
            PackageInstaller.STATUS_FAILURE_CONFLICT -> CONFLICT
            PackageInstaller.STATUS_FAILURE_INVALID -> INVALID
            PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> INCOMPATIBLE
            PackageInstaller.STATUS_FAILURE_STORAGE -> NO_ROOM
            STATUS_FAILURE_TIMEOUT -> TOO_LONG
            else -> null
        }

        private const val DEPTH = 8

        /** PackageInstaller.STATUS_FAILURE_TIMEOUT, known from Android 14 on. */
        private const val STATUS_FAILURE_TIMEOUT = 8
    }
}

/** The installer's answer for the screens, or [raw] when it says nothing known. */
internal fun installerWords(status: Int, raw: String): String = UpdateTrouble.of(status)?.let { appText(it.text) } ?: raw

/** [e] for the screens; its own words go to the journal. */
internal fun updateWords(e: Throwable, otherwise: Int): String =
    UpdateTrouble.of(e)?.let { appText(it.text) } ?: e.message ?: appText(otherwise)
