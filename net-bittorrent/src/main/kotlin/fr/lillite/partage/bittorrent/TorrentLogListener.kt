package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.i18n.Texts
import org.libtorrent4j.AlertListener
import org.libtorrent4j.alerts.Alert
import org.libtorrent4j.alerts.AlertType
import org.libtorrent4j.alerts.FileErrorAlert
import org.libtorrent4j.alerts.FileRenameFailedAlert
import org.libtorrent4j.alerts.FileRenamedAlert
import org.libtorrent4j.alerts.HashFailedAlert
import org.libtorrent4j.alerts.MetadataFailedAlert
import org.libtorrent4j.alerts.PeerBanAlert
import org.libtorrent4j.alerts.PerformanceAlert
import org.libtorrent4j.alerts.StorageMovedAlert
import org.libtorrent4j.alerts.StorageMovedFailedAlert
import org.libtorrent4j.alerts.TorrentAlert
import org.libtorrent4j.alerts.TorrentErrorAlert
import org.libtorrent4j.alerts.TrackerErrorAlert
import org.libtorrent4j.alerts.TrackerReplyAlert
import org.libtorrent4j.alerts.TrackerWarningAlert

/**
 * Feeds each torrent's own log (LB-13) from libtorrent's alerts. Everything is read while the
 * alert is alive: the torrent id as hex, the texts as strings, never a native object kept.
 */
class TorrentLogListener(private val log: TorrentLog) : AlertListener {
    override fun types(): IntArray = listOf(
        AlertType.TORRENT_FINISHED, AlertType.TORRENT_PAUSED, AlertType.TORRENT_RESUMED, AlertType.TORRENT_CHECKED,
        AlertType.TORRENT_ERROR, AlertType.METADATA_RECEIVED, AlertType.METADATA_FAILED, AlertType.FILE_RENAMED,
        AlertType.FILE_RENAME_FAILED, AlertType.FILE_ERROR, AlertType.HASH_FAILED, AlertType.TRACKER_REPLY,
        AlertType.TRACKER_WARNING, AlertType.TRACKER_ERROR, AlertType.PERFORMANCE, AlertType.STORAGE_MOVED,
        AlertType.STORAGE_MOVED_FAILED, AlertType.PEER_BAN,
    ).map { it.swig() }.toIntArray()

    override fun alert(alert: Alert<*>) {
        val a = alert as? TorrentAlert<*> ?: return
        val id = runCatching { a.handle().swig().info_hashes().get_best().to_hex() }.getOrDefault("")
        if (id.isEmpty()) return
        val line = runCatching { lineOf(alert) }.getOrNull() ?: return
        log.add(id, line.second, line.first)
    }

    /** (error, text) for one alert, in the engine language (CF-62). */
    @Suppress("CyclomaticComplexMethod") // one branch per alert type
    private fun lineOf(alert: Alert<*>): Pair<Boolean, String>? = when (alert.type()) {
        AlertType.TORRENT_FINISHED -> false to Texts.get("bt.torrentLogListener.telechargementTermine")
        AlertType.TORRENT_PAUSED -> false to Texts.get("bt.torrentLogListener.misEnPause")
        AlertType.TORRENT_RESUMED -> false to Texts.get("bt.torrentLogListener.repris")
        AlertType.TORRENT_CHECKED -> false to Texts.get("bt.torrentLogListener.verificationFichiersTerminee")
        AlertType.METADATA_RECEIVED -> false to Texts.get("bt.torrentLogListener.listeFichiersRecue")
        AlertType.METADATA_FAILED -> true to Texts.get("bt.torrentLogListener.listeFichiersInvalide", (alert as MetadataFailedAlert).getError().message)
        AlertType.TORRENT_ERROR -> (alert as TorrentErrorAlert).let { true to Texts.get("bt.torrentLogListener.erreur", it.error().message, it.filename().takeIf(String::isNotBlank)?.let { f -> " ($f)" }.orEmpty()) }
        AlertType.FILE_ERROR -> (alert as FileErrorAlert).let { true to Texts.get("bt.torrentLogListener.erreurFichier", it.error().message, it.filename()) }
        AlertType.FILE_RENAMED -> (alert as FileRenamedAlert).let { false to Texts.get("bt.torrentLogListener.fichierRenomme", it.newName()) }
        AlertType.FILE_RENAME_FAILED -> (alert as FileRenameFailedAlert).let { true to Texts.get("bt.torrentLogListener.renommageImpossible", it.getError().message) }
        AlertType.HASH_FAILED -> (alert as HashFailedAlert).let { true to Texts.get("bt.torrentLogListener.pieceRejeteeEmpreinte", it.pieceIndex()) }
        AlertType.TRACKER_REPLY -> (alert as TrackerReplyAlert).let { false to Texts.get("bt.torrentLogListener.trackerPairs", host(it.trackerUrl()), it.numPeers().toString()) }
        AlertType.TRACKER_WARNING -> (alert as TrackerWarningAlert).let { true to Texts.get("bt.torrentLogListener.tracker", host(it.trackerUrl()), it.warningMessage()) }
        AlertType.TRACKER_ERROR -> (alert as TrackerErrorAlert).let { true to Texts.get("bt.torrentLogListener.tracker", host(it.trackerUrl()), it.errorMessage().ifBlank { it.error().message }) }
        AlertType.PERFORMANCE -> (alert as PerformanceAlert).let { true to Texts.get("bt.torrentLogListener.ralentissement", it.getWarningCode().name.lowercase().replace('_', ' ')) }
        AlertType.STORAGE_MOVED -> (alert as StorageMovedAlert).let { false to Texts.get("bt.torrentLogListener.fichiersDeplacesVers", it.storagePath()) }
        AlertType.STORAGE_MOVED_FAILED -> (alert as StorageMovedFailedAlert).let { true to Texts.get("bt.torrentLogListener.deplacementImpossible", it.error().message) }
        AlertType.PEER_BAN -> (alert as PeerBanAlert).let { true to Texts.get("bt.torrentLogListener.pairBanni", TorrentReport.maskAddress(runCatching { it.endpoint().toString() }.getOrDefault("?"))) }
        else -> null
    }

    /** The tracker's host only: its full URL may hold a private passkey. */
    private fun host(url: String): String = runCatching { java.net.URI(url).host }.getOrNull() ?: "?"
}
