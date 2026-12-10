package fr.lillite.partage.search.seedbox

import okhttp3.Credentials
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.Base64

/**
 * rTorrent XML-RPC (the /RPC2 address that seedboxes with ruTorrent publish), Basic authentication.
 * load.raw_start / load.raw take the .torrent as base64 data, load.start / load.normal a magnet;
 * the target is always "" and the folder and ruTorrent label are post-load commands.
 */
internal class RtorrentClient(
    private val config: SeedboxConfig,
    private val base: HttpUrl,
    private val http: OkHttpClient,
) : SeedboxClient {

    /** One XML-RPC value: a string, or base64 data. */
    private sealed interface Param {
        class Str(val v: String) : Param
        class Data(val v: ByteArray) : Param
    }

    private suspend fun call(method: String, vararg params: Param): String {
        val xml = buildString {
            append("<?xml version=\"1.0\"?><methodCall><methodName>").append(esc(method)).append("</methodName><params>")
            params.forEach { p ->
                append("<param><value>")
                when (p) {
                    is Param.Str -> append("<string>").append(esc(p.v)).append("</string>")
                    is Param.Data -> append("<base64>").append(Base64.getEncoder().encodeToString(p.v)).append("</base64>")
                }
                append("</value></param>")
            }
            append("</params></methodCall>")
        }
        val b = Request.Builder().url(base).post(xml.toRequestBody("text/xml".toMediaType()))
        if (config.username.isNotEmpty() || config.secret.isNotEmpty()) b.header("Authorization", Credentials.basic(config.username, config.secret, Charsets.UTF_8))
        val (resp, text) = Seedboxes.call(http, b.build())
        when {
            resp.code == 401 -> throw SeedboxException("rTorrent refuse l'identifiant ou le mot de passe")
            resp.code == 404 -> throw SeedboxException("Pas de rTorrent à cette adresse : il faut l'adresse XML-RPC (souvent …/RPC2)")
            !resp.isSuccessful -> throw SeedboxException("rTorrent a répondu HTTP ${resp.code}")
        }
        if (!text.contains("<methodResponse")) throw SeedboxException("Réponse de rTorrent illisible : est-ce bien l'adresse XML-RPC ?")
        if (text.contains("<fault>")) {
            val msg = Regex("<name>faultString</name>\\s*<value>(?:<string>)?([^<]*)").find(text)?.groupValues?.get(1)
            throw SeedboxException("rTorrent a refusé : " + (msg?.let(::unesc) ?: "erreur"))
        }
        return Regex("<param>\\s*<value>\\s*(?:<(?:string|i4|i8|int)>)?([^<]*)").find(text)?.groupValues?.get(1)?.let(::unesc).orEmpty()
    }

    override suspend fun test(): SeedboxInfo {
        val version = call("system.client_version")
        val dir = runCatching { call("directory.default") }.getOrDefault("")
        return SeedboxInfo("rTorrent $version", dir, listOf(dir).filter { it.isNotBlank() })
    }

    private fun commands(options: SendOptions): Array<Param> = buildList<Param> {
        if (options.folder.isNotBlank()) add(Param.Str("d.directory.set=" + quote(options.folder.trim())))
        // ruTorrent keeps its label in custom1.
        if (options.label.isNotBlank()) add(Param.Str("d.custom1.set=" + quote(options.label.trim())))
    }.toTypedArray()

    override suspend fun sendTorrent(bytes: ByteArray, fileName: String, options: SendOptions): SendResult {
        call(if (options.paused) "load.raw" else "load.raw_start", Param.Str(""), Param.Data(bytes), *commands(options))
        return SendResult.Added
    }

    override suspend fun sendMagnet(magnet: String, options: SendOptions): SendResult {
        call(if (options.paused) "load.normal" else "load.start", Param.Str(""), Param.Str(magnet), *commands(options))
        return SendResult.Added
    }

    /**
     * A value inside an rTorrent command, between quotes: backslashes first, then quotes, so the value
     * can never close the quotes and add a command; control characters (newlines…) are refused.
     */
    private fun quote(v: String): String {
        if (v.any { it < ' ' }) throw SeedboxException("Dossier ou étiquette invalide : caractère de contrôle")
        return "\"" + v.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
    }

    private fun esc(s: String) = s.filter { it >= ' ' || it == '\t' }.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
    private fun unesc(s: String) = Regex("&(#x[0-9a-fA-F]+|#[0-9]+|lt|gt|quot|apos|amp);").replace(s) { m ->
        val e = m.groupValues[1]
        when {
            e.startsWith("#x") -> e.drop(2).toIntOrNull(16)?.let { String(Character.toChars(it)) } ?: m.value
            e.startsWith("#") -> e.drop(1).toIntOrNull()?.let { String(Character.toChars(it)) } ?: m.value
            e == "lt" -> "<"
            e == "gt" -> ">"
            e == "quot" -> "\""
            e == "apos" -> "'"
            else -> "&"
        }
    }
}
