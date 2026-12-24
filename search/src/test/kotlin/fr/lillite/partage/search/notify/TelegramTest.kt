package fr.lillite.partage.search.notify

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections

/** LE-47, LE-48: the Bot API against a fake server; commands only from the saved conversation. */
class TelegramTest {
    private val token = "123456789:AAEhBP0av28ZcYGeJeZb0G9CMhhBJS1UkdA"

    /** A fake Bot API: answers getMe, records sendMessage, gives [updates] to getUpdates. */
    private class FakeApi(val updates: String = "[]") : Dispatcher() {
        val sent: MutableList<String> = Collections.synchronizedList(ArrayList())
        val paths: MutableList<String> = Collections.synchronizedList(ArrayList())

        override fun dispatch(request: RecordedRequest): MockResponse {
            val path = request.url.encodedPath
            paths += path
            val body = request.body?.utf8().orEmpty()
            val result = when {
                path.endsWith("/getMe") -> """{"id":1,"is_bot":true,"username":"mon_partage_bot"}"""

                path.endsWith("/sendMessage") -> {
                    sent += body
                    """{"message_id":7}"""
                }

                path.endsWith("/getUpdates") -> updates

                else -> return MockResponse.Builder().code(404).body("""{"ok":false,"error_code":404,"description":"Not Found"}""").build()
            }
            if (path.contains("bot000")) return MockResponse.Builder().code(401).body("""{"ok":false,"error_code":401,"description":"Unauthorized"}""").build()
            return MockResponse.Builder().body("""{"ok":true,"result":$result}""").build()
        }
    }

    private fun serve(d: Dispatcher) = MockWebServer().apply {
        dispatcher = d
        start()
    }

    private fun bot(s: MockWebServer, t: String = token) = TelegramBot(t, s.url("/").toString().trimEnd('/'))

    @Test fun le47MeTestMessageAndFindingTheConversation() = runBlocking {
        // runBlocking on the test's own thread
        val updates = """[{"update_id":10,"message":{"chat":{"id":555,"first_name":"Moi"},"from":{"username":"moi"},"text":"bonjour"}},
            {"update_id":11,"message":{"chat":{"id":-100,"title":"Groupe"},"from":{"first_name":"Autre"},"text":"salut"}}]"""
        val api = FakeApi(updates)
        serve(api).use { s ->
            val b = bot(s)
            assertEquals("mon_partage_bot", b.me())
            b.send(555, "essai")
            val sent = Json.parseToJsonElement(api.sent.single()).jsonObject
            assertEquals("555", sent["chat_id"]!!.jsonPrimitive.content)
            assertEquals("essai", sent["text"]!!.jsonPrimitive.content)
            // private conversations only (a group's members could all command), newest first
            assertEquals(listOf(555L to "Moi"), b.chats().map { it.chat to it.chatTitle })
        }
    }

    @Test fun le47TheTokenIsNeverInAnError() = runBlocking {
        // runBlocking on the test's own thread
        serve(FakeApi()).use { s ->
            val bad = "000000000:AAEhBP0av28ZcYGeJeZb0G9CMhhBJS1UkdA"
            val e = runCatching { bot(s, bad).me() }.exceptionOrNull()!!
            assertTrue(e.message, e.message!!.contains("401"))
            assertFalse(e.message!!.contains("AAEhBP0av28"))
            assertFalse(bot(s).toString().contains("AAEhBP0av28"))
        }
        assertTrue(runCatching { TelegramBot("pas-un-jeton") }.isFailure)
    }

    private class Host : BotHost {
        val done = ArrayList<String>()
        var turtle = false
        override fun list() = listOf("1. Ubuntu — 42 % — en cours")
        override fun speeds() = "↓ 1 Mo/s ↑ 200 Ko/s"
        override fun pause(which: Int?): Int = which?.let { 1 }.also { done += "pause $which" } ?: 3

        override fun resume(which: Int?): Int = 1.also { done += "reprise $which" }

        override fun turtle(): Boolean = (!turtle).also { turtle = it }

        override suspend fun add(magnet: String): String = "Debian".also { done += "ajout" }
    }

    private fun u(chat: Long, text: String) = TelegramBot.Update(1, chat, "", "x", text)

    @Test fun le48CommandsFromTheSavedConversationOnly() = runBlocking {
        // runBlocking on the test's own thread
        val host = Host()
        val strangers = ArrayList<Long>()
        val c = TelegramCommands(555, host) { strangers += it.chat }
        assertEquals("1. Ubuntu — 42 % — en cours", c.answer(u(555, "/liste")))
        assertTrue(c.answer(u(555, "/vitesse@mon_partage_bot"))!!.contains("Mo/s"))
        assertTrue(c.answer(u(555, "/pause tous"))!!.contains("3"))
        assertTrue(c.answer(u(555, "/reprise 2"))!!.contains("1"))
        assertTrue(c.answer(u(555, "/tortue"))!!.isNotEmpty() && host.turtle)
        assertTrue(c.answer(u(555, "/ajouter magnet:?xt=urn:btih:aa"))!!.contains("Debian"))
        assertTrue(c.answer(u(555, "/ajouter pas-un-aimant"))!!.contains("magnet"))
        assertTrue(c.answer(u(555, "/aide"))!!.contains("/liste"))
        assertNull("simple texte ignoré", c.answer(u(555, "bonjour")))
        // anyone else: nothing done, nothing answered, said to the log
        assertNull(c.answer(u(666, "/pause tous")))
        assertEquals(listOf(666L), strangers)
        assertEquals(listOf("pause null", "reprise 2", "ajout"), host.done)
        // not set up yet: obeys nobody
        assertNull(TelegramCommands(0, host).answer(u(0, "/liste")))
        // a group chosen by hand (negative id): obeys nobody either
        assertNull(TelegramCommands(-100, host).answer(u(-100, "/liste")))
    }

    @Test fun le47UnreachableSaysNoToken() = runBlocking {
        // runBlocking on the test's own thread
        val s = MockWebServer().apply { start() }
        val base = s.url("/").toString().trimEnd('/')
        s.close()
        val e = runCatching { TelegramBot(token, base).me() }.exceptionOrNull()!!
        assertFalse(e.message, e.message.orEmpty().contains("AAEhBP0av28") || e.cause?.message.orEmpty().contains("AAEhBP0av28"))
    }

    /** getUpdates: the first call (offset -1) fails twice, then gives an old message; then a new one. */
    private class ListenApi : Dispatcher() {
        val offsets: MutableList<String> = Collections.synchronizedList(ArrayList())
        val sent: MutableList<String> = Collections.synchronizedList(ArrayList())
        private var skipFails = 2

        override fun dispatch(request: RecordedRequest): MockResponse {
            val body = request.body?.utf8().orEmpty()
            val path = request.url.encodedPath
            if (path.endsWith("/sendMessage")) {
                sent += body
                return MockResponse.Builder().body("""{"ok":true,"result":{}}""").build()
            }
            val offset = Json.parseToJsonElement(body).jsonObject["offset"]!!.jsonPrimitive.content
            offsets += offset
            val result = when {
                offset == "-1" && skipFails-- > 0 -> return MockResponse.Builder().code(502).body("bad gateway").build()
                offset == "-1" -> """[{"update_id":40,"message":{"chat":{"id":555},"from":{"username":"moi"},"text":"/pause tous"}}]"""
                offset == "41" -> """[{"update_id":41,"message":{"chat":{"id":555},"from":{"username":"moi"},"text":"/liste"}}]"""
                else -> "[]"
            }
            return MockResponse.Builder().body("""{"ok":true,"result":$result}""").build()
        }
    }

    @Test fun le48OldMessagesNeverObeyedEvenAfterAFailedStart() = runBlocking {
        // runBlocking on the test's own thread
        val api = ListenApi()
        serve(api).use { s ->
            val host = Host()
            val c = TelegramCommands(555, host)
            var calls = 0
            kotlinx.coroutines.withTimeout(60_000) {
                bot(s).listen(c, on = { api.offsets.count { it == "42" } == 0 && calls++ < 1_000 }, firstPauseMs = 10)
            }
            assertTrue("l'ancien /pause n'est jamais exécuté", host.done.none { it.startsWith("pause") })
            assertEquals(listOf("-1", "-1", "-1", "41", "42"), api.offsets.take(5))
            assertEquals("seul /liste a reçu une réponse", 1, api.sent.size)
        }
    }
}
