package fr.lillite.partage.core

/**
 * DG-62: when to write why a service looked at every few seconds does not run. Once per reason, and
 * for one that may only be the app still starting (« BitTorrent arrêté » before BitTorrent is up),
 * from the second look in a row that finds it.
 */
class StopNotice {
    private var last: String? = null
    private var told: String? = null

    /** True when [reason] (null: it runs) is to be written now. */
    @Synchronized
    fun say(reason: String?, mayPass: Boolean): Boolean {
        val first = reason != last
        last = reason
        val due = reason != told && !(first && mayPass)
        if (due || reason == null) told = reason
        return due && reason != null
    }
}
