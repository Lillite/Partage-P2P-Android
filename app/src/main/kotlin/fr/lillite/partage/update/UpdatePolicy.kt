package fr.lillite.partage.update

/**
 * The decisions of the update window, kept apart from Android so that each one is tested
 * (UpdatePolicyTest): when the window shows, when opening the app checks again, and when
 * « Télécharger et installer » goes on to the installation.
 */
object UpdatePolicy {
    /**
     * Whether the window shows [state]. [closed]: « Plus tard » or « Ignorer » pressed since the
     * app opened. [fromWindow]: the download was started from the window (its failures show
     * there). [offered]: whether the user did not ignore that version.
     */
    fun windowShown(state: Updater.State, closed: Boolean, fromWindow: Boolean, offered: (String) -> Boolean, lastOffer: String?): Boolean {
        if (closed) return false
        return when (state) {
            is Updater.State.Available -> offered(state.release.tag)
            is Updater.State.Downloading, is Updater.State.Ready, Updater.State.Installing -> fromWindow || lastOffer?.let(offered) == true
            is Updater.State.Failed -> fromWindow
            else -> false
        }
    }

    /**
     * Whether opening the app asks GitHub: only with the built-in update and the daily check on,
     * when nothing is known yet in this run, and when the daily check is due or a version was
     * already announced (the window needs the release again after the app was closed).
     */
    fun checkOnOpen(enabled: Boolean, dailyCheck: Boolean, idle: Boolean, due: Boolean, announced: Boolean): Boolean =
        enabled && dailyCheck && idle && (due || announced)

    /** versionCode of the APKs of a release tag: 1000 + the CI build number (see app/build.gradle.kts). */
    fun versionCode(tag: String): Long? = Regex("build\\.(\\d+)").find(tag)?.groupValues?.get(1)?.toLongOrNull()?.let { 1000 + it }

    /** Whether the version announced earlier ([tag]) is still newer than the installed one: once installed, no more check on opening. */
    fun announcedNewer(tag: String?, installed: Long): Boolean = tag?.let(::versionCode)?.let { it > installed } == true

    /** After the download: install now only when it is ready and Android lets the app install. */
    fun installNow(afterDownload: Updater.State, canInstall: Boolean): Boolean = afterDownload is Updater.State.Ready && canInstall
}
