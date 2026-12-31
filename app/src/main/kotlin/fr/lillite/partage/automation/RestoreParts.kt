package fr.lillite.partage.automation

import fr.lillite.partage.Engines
import fr.lillite.partage.KeystoreSealer
import fr.lillite.partage.bittorrent.MovedTorrents
import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.backup.BackupContent
import fr.lillite.partage.core.backup.StagedRestore
import fr.lillite.partage.core.security.PrivateStore

/** What the downloads of this phone keep of their own (PN-16). */
internal class OwnDownloads(engines: Engines, names: Set<String>, keep: Boolean) {
    val torrents = if (keep) engines.torrent.ownTorrents() else emptySet()
    val states = if (keep) Restores.ownStates(names, engines.ed2k.ownDownloads(), torrents) else emptySet()
}

/** Writes each part of a backup beside the files in use, as it will be on this phone. [seals]: its Keystore works. */
internal class RestoreParts(private val staged: StagedRestore, private val content: BackupContent, private val seals: Boolean, private val ownTorrents: Set<String>) {
    /** Only what the phone cannot do (no room, Keystore) fails the whole; what this version cannot read is told at the end. */
    fun stage(name: String) {
        fun bytes() = content.parts[name] ?: content.files.getValue(name).readBytes()
        val rel = name.substringAfter('/')
        when {
            name == Backups.INDEX_PART -> Unit

            // saved by an older version: such a mark would put aside the healthy base of this phone
            Backups.DAMAGED.containsMatchIn(rel) -> Unit

            name in Restores.KEPT -> staged.keep(name, bytes())

            name in Backups.FLUX_PARTS -> damaged(name) { staged.file(rel.removeSuffix(".gz")) { unpack(name, it) } }

            // an older backup may hold a file sealed by another phone's key: put back only if this phone opens it
            name.startsWith("fichiers/") && opensHere(rel, bytes()) -> damaged(name) { ownKept(rel, bytes()).let { b -> staged.file(rel) { it.write(b) } } }

            name.startsWith("prives/") -> sealing(name) { PrivateStore.sealed(bytes()) }

            name.startsWith("scelles/") && rel in Backups.SEALED -> sealing(name) { KeystoreSealer(Backups.SEALED.getValue(rel)).seal(bytes()) }

            else -> {
                Journal.w(TAG, "Élément d'un autre téléphone ou d'une autre version : $name")
                staged.miss(name)
            }
        }
    }

    private fun unpack(name: String, out: java.io.OutputStream) =
        content.open(name)!!.use { packed -> java.util.zip.GZIPInputStream(packed).use { it.copyTo(out) } }

    private fun opensHere(rel: String, bytes: ByteArray): Boolean {
        val alias = Backups.SEALED[rel] ?: return true
        return runCatching { KeystoreSealer(alias).open(bytes) }.isSuccess
    }

    /** Without a Keystore that works ([seals]), what cannot be written sealed is left out and told, as the rest goes on. */
    private fun sealing(name: String, sealed: () -> ByteArray) {
        val bytes = runCatching(sealed).getOrElse { if (seals) throw it else null }
        if (bytes == null) staged.miss(name) else damaged(name) { staged.file(name.substringAfter('/')) { it.write(bytes) } }
    }

    /** What tells something of every torrent at once keeps what this phone says of its own. */
    private fun ownKept(rel: String, saved: ByteArray): ByteArray {
        val name = rel.removePrefix("bittorrent/")
        val shared = name != rel && name in MovedTorrents.SHARED && ownTorrents.isNotEmpty()
        return if (shared) MovedTorrents.keepOwn(name, saved, staged.target(rel), ownTorrents) else saved
    }

    /** A part damaged, or with a name that is refused, does not stop the others. */
    private fun damaged(name: String, stage: () -> Unit) {
        val e = runCatching(stage).exceptionOrNull() ?: return
        if (e !is IllegalArgumentException && e !is java.util.zip.ZipException && e !is java.io.EOFException) throw e
        Journal.w(TAG, "Élément abîmé : $name", e)
        staged.miss(name)
    }

    private companion object {
        const val TAG = "Sauvegarde"
    }
}
