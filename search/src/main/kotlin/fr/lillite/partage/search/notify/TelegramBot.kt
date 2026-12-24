package fr.lillite.partage.search.notify

import fr.lillite.partage.core.i18n.Texts
import fr.lillite.partage.search.Http
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resumeWithException

/**
 * LE-47, LE-48: a private Telegram bot, through the official Bot API (https://core.telegram.org/bots/api).
 * Its token is the user's; it never appears in an error nor in the log (it is part of every
 * address). Requests go through the app's client, so the kill switch holds (LE-50).
 */
class TelegramBot(
    private val token: String,
    private val base: String = "https://api.telegram.org",
    client: OkHttpClient = Http.client,
) {
    /** The long call of getUpdates waits up to [LONG_POLL_S]: its own timeouts, a little longer. */
    private val http = client.newBuilder()
        .readTimeout(LONG_POLL_S + MARGIN_S, TimeUnit.SECONDS)
        .callTimeout(LONG_POLL_S + 2 * MARGIN_S, TimeUnit.SECONDS)
        .build()

    /** A message to the bot: its number (for the next offset), its conversation and its words. */
    data class Update(val id: Long, val chat: Long, val chatTitle: String, val from: String, val text: String)

    init {
        require(TOKEN.matches(token)) { Texts.get("search.notify.telegram.badToken") }
    }

    /** The bot's own name (« @nom »), to check the token. */
    suspend fun me(): String = call("getMe", buildJsonObject {}).jsonObject["username"]?.jsonPrimitive?.contentOrNull.orEmpty()

    suspend fun send(chat: Long, text: String) {
        call("sendMessage", buildJsonObject {
            put("chat_id", chat)
            put("text", text.take(MAX_TEXT))
            put("disable_web_page_preview", true)
        })
    }

    /** Messages after [offset]; waits up to [waitS] seconds for one (0 = answer at once). */
    suspend fun updates(offset: Long, waitS: Int): List<Update> {
        val r = call("getUpdates", buildJsonObject {
            put("offset", offset)
            put("timeout", waitS)
            put("allowed_updates", JsonArray(listOf(kotlinx.serialization.json.JsonPrimitive("message"))))
        })
        return r.jsonArray.mapNotNull { u -> update(u.jsonObject) }
    }

    /**
     * LE-47 « trouver ma conversation »: the private conversations that wrote to the bot lately,
     * newest first. Groups are left out: every member of one could command the bot.
     */
    suspend fun chats(): List<Update> = updates(0, 0).filter { it.chat > 0 }.reversed().distinctBy { it.chat }

    private fun update(u: JsonObject): Update? {
        val id = u["update_id"]?.jsonPrimitive?.longOrNull ?: return null
        val m = u["message"]?.jsonObject ?: return Update(id, 0, "", "", "")
        val chat = m["chat"]?.jsonObject
        val from = m["from"]?.jsonObject
        fun s(o: JsonObject?, k: String) = o?.get(k)?.jsonPrimitive?.contentOrNull.orEmpty()
        val title = s(chat, "title").ifEmpty { listOf(s(chat, "first_name"), s(chat, "last_name")).filter { it.isNotEmpty() }.joinToString(" ") }
        return Update(
            id = id,
            chat = chat?.get("id")?.jsonPrimitive?.longOrNull ?: 0,
            chatTitle = title,
            from = s(from, "username").ifEmpty { s(from, "first_name") },
            text = s(m, "text"),
        )
    }

    private suspend fun call(method: String, body: JsonObject): kotlinx.serialization.json.JsonElement = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url("$base/bot$token/$method")
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .build()
        // the address holds the token: an error of the connection itself is said without it
        val res = try {
            execute(req)
        } catch (@Suppress("SwallowedException") e: IOException) {
            // its message and cause may hold the address, so the token: only the kind of failure is kept
            throw IOException(Texts.get("search.notify.telegram.unreachable", e.javaClass.simpleName), null)
        }
        res.use {
            val source = it.body.source()
            source.request(MAX_ANSWER + 1L)
            val text = source.buffer.readUtf8(minOf(source.buffer.size, MAX_ANSWER.toLong()))
            val o = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull()
                ?: throw IOException(Texts.get("search.notify.telegram.http", it.code))
            if (o["ok"]?.jsonPrimitive?.booleanOrNull != true) {
                val why = o["description"]?.jsonPrimitive?.contentOrNull?.let(NotifyText::scrub).orEmpty()
                throw IOException(Texts.get("search.notify.telegram.refused", it.code, why))
            }
            o["result"] ?: JsonObject(emptyMap())
        }
    }

    /** Cancellable: a bot stopped or restarted ends its long call at once, not 50 s later. */
    private suspend fun execute(req: Request): Response {
        val call = http.newCall(req)
        return suspendCancellableCoroutine { cont ->
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) = cont.resumeWithException(e)
                override fun onResponse(call: Call, response: Response) = cont.resume(response) { _, r, _ -> r.close() }
            })
        }
    }

    override fun toString(): String = "TelegramBot(***)"

    companion object {
        /** « 123456789:AA… » as @BotFather gives it. */
        val TOKEN = Regex("""\d{5,15}:[A-Za-z0-9_-]{30,64}""")
        const val LONG_POLL_S = 50L
        private const val MARGIN_S = 15L
        private const val MAX_TEXT = 4000
        private const val MAX_ANSWER = 1 shl 20
        private val json = Json { ignoreUnknownKeys = true }
    }
}
