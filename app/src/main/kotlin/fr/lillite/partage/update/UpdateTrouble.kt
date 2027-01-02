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
import java.security.cert.CertificateException
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException

/** What stopped an update, said in the app's language: Android and the network only answer in English, for developers. */
internal enum class UpdateTrouble(val text: Int) {
    OFFLINE(R.string.maj_sans_reseau), SLOW(R.string.maj_sans_reponse), SECURE(R.string.maj_connexion_non_sure),
    NO_ROOM(R.string.maj_sans_place), CLEARED(R.string.maj_fichier_efface), CUT(R.string.maj_coupee),
    CANCELLED(R.string.maj_annulee), BLOCKED(R.string.maj_bloquee), CONFLICT(R.string.maj_conflit),
    INVALID(R.string.maj_invalide), INCOMPATIBLE(R.string.maj_incompatible), TOO_LONG(R.string.maj_sans_suite),
    CHECKED(R.string.maj_verifiee), OLDER(R.string.maj_plus_ancienne),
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
            // the last ones: Android's installer, which has no error of its own for it
            NO_ROOM to { it.says("ENOSPC", "No space left", "no room on", "No suitable internal storage", "Failed to allocate", "Not enough space") },
            CLEARED to { it is FileNotFoundException || it is java.nio.file.NoSuchFileException || it.says("ENOENT") },
            OFFLINE to { it is UnknownHostException || it is ConnectException || it is NoRouteToHostException },
            SLOW to { it is SocketTimeoutException || (it is IOException && it.says("timeout")) },
            // a network lost in the middle of a download is an SSLException too
            SECURE to { (it is SSLHandshakeException || it is SSLPeerUnverifiedException || it is CertificateException) && !it.says("reset", "closed", "abort") },
            CUT to { it is IOException },
        )

        /** The code at the start of the installer's message: one status covers several reasons. */
        fun codeOf(raw: String): String? = Regex("^INSTALL_[A-Z_]+").find(raw)?.value

        /** The answer of Android's installer. */
        fun of(status: Int, raw: String = ""): UpdateTrouble? = CODES[codeOf(raw)] ?: when (status) {
            PackageInstaller.STATUS_FAILURE_ABORTED -> CANCELLED
            PackageInstaller.STATUS_FAILURE_BLOCKED -> BLOCKED
            PackageInstaller.STATUS_FAILURE_CONFLICT -> CONFLICT
            PackageInstaller.STATUS_FAILURE_INVALID -> INVALID
            PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> INCOMPATIBLE
            PackageInstaller.STATUS_FAILURE_STORAGE -> NO_ROOM
            STATUS_FAILURE_TIMEOUT -> TOO_LONG
            else -> null
        }

        private val CODES = mapOf(
            "INSTALL_FAILED_ABORTED" to CANCELLED,
            "INSTALL_FAILED_VERIFICATION_FAILURE" to CHECKED,
            "INSTALL_FAILED_VERIFICATION_TIMEOUT" to CHECKED,
            "INSTALL_FAILED_USER_RESTRICTED" to BLOCKED,
            "INSTALL_FAILED_VERSION_DOWNGRADE" to OLDER,
            "INSTALL_FAILED_UPDATE_INCOMPATIBLE" to CONFLICT,
            "INSTALL_FAILED_INSUFFICIENT_STORAGE" to NO_ROOM,
        )

        private const val DEPTH = 8

        /** PackageInstaller.STATUS_FAILURE_TIMEOUT, known from Android 14 on. */
        private const val STATUS_FAILURE_TIMEOUT = 8
    }
}

/** The installer's answer for the screens, with its code for whoever is asked for help; [raw] when it says nothing known. */
internal fun installerWords(status: Int, raw: String): String {
    val trouble = UpdateTrouble.of(status, raw) ?: return raw
    val code = UpdateTrouble.codeOf(raw)?.takeIf { trouble != UpdateTrouble.CANCELLED }
    return appText(trouble.text) + code?.let { " ($it)" }.orEmpty()
}

/** [e] for the screens; its own words go to the journal. [installing]: nothing is being transferred, so nothing was cut. */
internal fun updateWords(e: Throwable, otherwise: Int, installing: Boolean = false): String =
    UpdateTrouble.of(e)?.takeUnless { installing && it == UpdateTrouble.CUT }?.let { appText(it.text) } ?: e.message ?: appText(otherwise)
