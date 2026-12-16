package fr.lillite.partage.files

import android.content.Context
import android.util.Base64
import androidx.core.content.edit
import fr.lillite.partage.KeystoreSealer
import fr.lillite.partage.core.Journal

/** The user's VirusTotal key (CF-52), sealed by the phone's keystore: never in the settings file; only inside the password-encrypted full backup (CF-63). */
class FileKeys(context: Context) {
    private val prefs = context.getSharedPreferences("cles-fichiers", Context.MODE_PRIVATE)
    private val sealer = runCatching { KeystoreSealer("partage-cle-virustotal") }.getOrNull()
    @Volatile private var cached: String? = null

    var virusTotal: String?
        get() = cached ?: runCatching {
            prefs.getString("virustotal", null)?.let { String(sealer!!.open(Base64.decode(it, Base64.NO_WRAP))) }
        }.onFailure { Journal.w("Fichiers", "Clé VirusTotal illisible", it) }.getOrNull().also { cached = it }
        set(v) {
            cached = v?.trim()?.takeIf { it.isNotEmpty() }
            val k = cached
            if (k == null || sealer == null) prefs.edit { remove("virustotal") }
            else prefs.edit { putString("virustotal", Base64.encodeToString(sealer.seal(k.toByteArray()), Base64.NO_WRAP)) }
        }
}
