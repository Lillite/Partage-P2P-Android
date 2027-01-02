package fr.lillite.partage.ed2k

import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.files.writeTextAtomically
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/** A banned client: by user hash, by address, or both. [until] 0 = for good. */
data class Ban(
    val userHash: String?,
    val address: String?,
    val name: String,
    val reason: String,
    val since: Long,
    val until: Long,
    /**
     * Anti-leecher bans: we refuse to upload to the client, but still download from it. A
     * leecher mod often shares rare files; only the ones that send bad data are cut entirely.
     */
    val uploadOnly: Boolean = false,
) {
    val key: String get() = userHash ?: ("ip:" + address.orEmpty())
    fun active(now: Long) = until == 0L || now < until
}

/**
 * Banned clients (Clients › Bannis, and bans from the upload/download code), saved in
 * bans.tsv. eMule bans by user hash; we add the address so a client that changes its
 * hash on the same address stays out for the ban's duration.
 */
class Bans(
    private val dir: File,
    /** Runs a write: the engine does it aside, a flush to the disk must not hold the network's thread. */
    private val aside: (() -> Unit) -> Unit = { it() },
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val byKey = ConcurrentHashMap<String, Ban>()
    private val byAddress = ConcurrentHashMap<String, Ban>()
    private val file get() = File(dir, "bans.tsv")

    /** A backup was put back: its list, not the one of before. */
    @Synchronized fun reload() {
        byKey.clear()
        byAddress.clear()
        load()
    }

    fun load() {
        runCatching {
            if (!file.isFile) return
            file.readLines().forEach { l ->
                val p = l.split('\t')
                if (p.size < 6) return@forEach
                val b = Ban(p[0].ifEmpty { null }, p[1].ifEmpty { null }, unesc(p[2]), unesc(p[3]), p[4].toLongOrNull() ?: 0, p[5].toLongOrNull() ?: 0,
                    uploadOnly = p.getOrNull(6) == "envoi")
                if (b.active(now())) put(b)
            }
        }.onFailure { Journal.w(TAG, "Liste des bannis illisible", it) }
    }

    private val asked = AtomicBoolean()

    /** Several bans in a row are written once. */
    private fun saveAside() {
        if (asked.compareAndSet(false, true)) aside {
            asked.set(false)
            save()
        }
    }

    @Synchronized fun save() {
        runCatching {
            dir.mkdirs()
            val t = now()
            val text = byKey.values.filter { it.active(t) }.joinToString("") {
                listOf(it.userHash.orEmpty(), it.address.orEmpty(), esc(it.name), esc(it.reason), it.since.toString(), it.until.toString(), if (it.uploadOnly) "envoi" else "tout").joinToString("\t") + "\n"
            }
            file.writeTextAtomically(text)
        }.onFailure { Journal.w(TAG, "Enregistrement des bannis impossible", it) }
    }

    private fun put(b: Ban) {
        byKey[b.key] = b
        b.address?.let { byAddress[it] = b }
    }

    /** Bans for [durationMs] (0 = for good). */
    fun ban(userHash: String?, address: String?, name: String, reason: String, durationMs: Long, uploadOnly: Boolean = false) {
        require(userHash != null || address != null)
        val t = now()
        // An upload-only ban never softens a full one already there.
        val old = userHash?.let { byKey[it.lowercase()] } ?: address?.let { byAddress[it] }
        val only = uploadOnly && (old == null || !old.active(t) || old.uploadOnly)
        put(Ban(userHash?.lowercase(), address, name, reason, t, if (durationMs <= 0) 0 else t + durationMs, only))
        Journal.i(TAG, "Client banni : ${Journal.hidden(name)} ($reason)")
        saveAside()
    }

    fun unban(key: String) {
        drop(key)
        saveAside()
    }

    private fun drop(key: String) {
        byKey.remove(key)?.let { b -> b.address?.let { a -> byAddress.remove(a, b) } }
    }

    fun clear() {
        byKey.clear()
        byAddress.clear()
        saveAside()
    }

    /**
     * The active ban for this client, if any (expired ones are dropped on the way). Upload-only
     * bans count only when [forUpload]: they never stop a download nor a connection.
     */
    fun find(userHash: String?, address: String?, forUpload: Boolean = false): Ban? {
        val t = now()
        val b = userHash?.let { byKey[it.lowercase()] } ?: address?.let { byAddress[it] } ?: return null
        if (b.active(t)) return b.takeIf { forUpload || !it.uploadOnly }
        drop(b.key) // not worth a write: an expired ban is left out of the next one, and of a load
        return null
    }

    fun list(): List<Ban> { val t = now(); return byKey.values.filter { it.active(t) }.sortedByDescending { it.since } }

    private companion object {
        const val TAG = "eMule sécurité"
        fun esc(s: String) = s.replace('\t', ' ').replace('\n', ' ')
        fun unesc(s: String) = s
    }
}

/** Réglages › eMule › Sécurité, as the engine needs them. */
data class SecurityConfig(
    val ipFilter: Boolean = true,
    /** eMule's filter level: ranges whose level is below it are blocked. */
    val ipFilterLevel: Int = IpFilter.DEFAULT_LEVEL,
    val filterServers: Boolean = true,
    /** eMule's secure identification (protects credits). */
    val secureIdent: Boolean = true,
    /** Protocol obfuscation: 0 off, 1 supported, 2 requested (eMule's default), 3 required. */
    val obfuscation: Int = 2,
    /** AICH: answer other clients and repair corrupt downloads block by block. */
    val aich: Boolean = true,
    /** Hours a client that sent corrupt data stays banned (0: never banned). */
    val corruptBanHours: Int = 3,
    val antiLeech: AntiLeechConfig = AntiLeechConfig(),
    val community: CommunityConfig = CommunityConfig(),
    val directory: DirectoryConfig = DirectoryConfig(),
    /** Addresses never filtered nor banned by address (ScarAngel's white list). */
    val whitelist: List<String> = emptyList(),
    /** Ranges always blocked, on top of ipfilter.dat (static filter). */
    val staticBlock: List<String> = emptyList(),
)
