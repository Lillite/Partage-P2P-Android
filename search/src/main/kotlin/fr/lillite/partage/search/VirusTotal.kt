package fr.lillite.partage.search

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import java.io.IOException

/**
 * Antivirus check by fingerprint (CF-52), with the user's own free VirusTotal key: only the
 * SHA-256 is sent, never the file. The free (« public ») API allows 4 requests a minute and
 * 500 a day, for personal, non-commercial use (docs.virustotal.com/reference/public-vs-premium-api):
 * requests are spaced and counted here so that the key is never blocked.
 */
class VirusTotal(private val key: () -> String?, private val client: OkHttpClient = Http.client) {
    sealed interface Verdict {
        /** Known to VirusTotal: [malicious] engines out of [total] call it dangerous. */
        data class Known(val malicious: Int, val suspicious: Int, val total: Int, val name: String?) : Verdict {
            val dangerous: Boolean get() = malicious >= 3
            val doubtful: Boolean get() = !dangerous && (malicious > 0 || suspicious > 1)
        }
        /** Never seen: no verdict either way (common for videos and new files). */
        data object Unknown : Verdict
        data class Failed(val reason: String) : Verdict
    }

    private val lock = Any()
    private var last = 0L
    private var day = 0L
    private var today = 0

    suspend fun check(sha256: String): Verdict {
        val k = key()?.trim().orEmpty()
        if (k.isEmpty()) return Verdict.Failed("aucune clé VirusTotal : ajoute la tienne dans les réglages")
        val wait = synchronized(lock) {
            val now = System.currentTimeMillis()
            if (now / 86_400_000 != day) { day = now / 86_400_000; today = 0 }
            if (today >= DAILY) return Verdict.Failed("limite gratuite de VirusTotal atteinte pour aujourd'hui ($DAILY contrôles)")
            today++
            val at = maxOf(now, last + SPACING)
            last = at
            at - now
        }
        if (wait > 0) kotlinx.coroutines.delay(wait)
        return try {
            val (body, _) = Http.fetch(client, "https://www.virustotal.com/api/v3/files/${sha256.lowercase()}", headers = mapOf("x-apikey" to k, "Accept" to "application/json"), userAgent = "PartageP2P")
            parse(body)
        } catch (e: IOException) {
            val m = e.message.orEmpty()
            when {
                m.startsWith("HTTP 404") -> Verdict.Unknown
                m.startsWith("HTTP 401") || m.startsWith("HTTP 403") -> Verdict.Failed("clé VirusTotal refusée : vérifie-la dans les réglages")
                m.startsWith("HTTP 429") -> Verdict.Failed("VirusTotal demande d'attendre (limite de la clé gratuite)")
                else -> Verdict.Failed("VirusTotal injoignable : $m")
            }
        }
    }

    companion object {
        /** 4 requests a minute: one every 15 s, with a margin. */
        const val SPACING = 16_000L
        const val DAILY = 480

        fun parse(body: String): Verdict = runCatching {
            val attrs = Json.parseToJsonElement(body).jsonObject["data"]!!.jsonObject["attributes"]!!.jsonObject
            val s = attrs["last_analysis_stats"]!!.jsonObject
            fun n(k: String) = s[k]?.jsonPrimitive?.intOrNull ?: 0
            val total = s.values.sumOf { it.jsonPrimitive.intOrNull ?: 0 }
            Verdict.Known(n("malicious"), n("suspicious"), total, attrs["meaningful_name"]?.jsonPrimitive?.content)
        }.getOrElse { Verdict.Failed("réponse de VirusTotal illisible") }
    }
}
