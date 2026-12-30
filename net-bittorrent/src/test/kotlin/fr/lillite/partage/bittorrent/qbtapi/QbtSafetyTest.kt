package fr.lillite.partage.bittorrent.qbtapi

import fr.lillite.partage.bittorrent.web.HttpError
import fr.lillite.partage.bittorrent.web.HttpResponse
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** What the independent review of lot 4a asked for: no path leaves its place, no secret reaches a read-only caller (LE-5, LE-19..LE-23). */
class QbtSafetyTest {
    private val root = Files.createTempDirectory("qbt").toFile()
    private val data = File(root, "data/fr.lillite.partage").apply { mkdirs() }
    private val open = File(data, "files/telechargements").apply { mkdirs() }
    private val downloads = File(root, "Download").apply { mkdirs() }

    private fun code(block: () -> Unit): Int = (runCatching(block).exceptionOrNull() as? HttpError)?.code ?: 0

    @Test fun foldersOutsideTheAppDataOnly() {
        val private = listOf(data)
        assertEquals(downloads.path, QbtPaths.folder(downloads.path, private))
        assertEquals(403, code { QbtPaths.folder(File(data, "shared_prefs").path, private) })
        // « .. » cannot climb back into the app's data
        assertEquals(403, code { QbtPaths.folder("${downloads.path}/../data/fr.lillite.partage/files", private) })
        // the app's own download folder, inside its data, stays usable
        assertEquals(open.path, QbtPaths.folder(open.path, private, openDirs = listOf(open)))
        // relative like qBittorrent: from the default save path
        assertEquals(File(downloads, "Films").path, QbtPaths.folder("Films", private, base = downloads))
        assertEquals(403, code { QbtPaths.folder("../data/fr.lillite.partage", private, base = downloads) })
        assertEquals(400, code { QbtPaths.folder("Films", private) })
        assertEquals(400, code { QbtPaths.folder("/a\nb", private) })
    }

    @Test fun aNameInsideATorrentNeverLeavesIt() {
        assertEquals("Dossier/film.mkv", QbtPaths.inTorrent("Dossier/film.mkv"))
        assertEquals(400, code { QbtPaths.inTorrent("../../shared_prefs/x.xml") })
        assertEquals(400, code { QbtPaths.inTorrent("Dossier/../../x") })
        assertEquals(File(downloads, "a/b.bin").canonicalPath, QbtPaths.fileOf(downloads.path, "a/b.bin")?.path)
        assertNull(QbtPaths.fileOf(downloads.path, "../data/fr.lillite.partage/x"))
        assertNull(QbtPaths.fileOf(downloads.path, ""))
    }

    @Test fun banPeersTakesEveryAddressForm() {
        assertEquals("192.0.2.1", QbtPaths.peerAddress("192.0.2.1:6881"))
        assertEquals("192.0.2.1", QbtPaths.peerAddress("192.0.2.1"))
        assertEquals("2001:db8::1", QbtPaths.peerAddress("[2001:db8::1]:6881"))
        assertEquals("2001:db8::1", QbtPaths.peerAddress("2001:db8::1"))
    }

    @Test fun aReadOnlyCallerSeesNoPasskey() {
        assertEquals("https://tracker.example/", QbtSecrets.shown("https://tracker.example/abc123/announce?passkey=0123456789abcdef"))
        assertEquals("udp://tracker.example:6969/", QbtSecrets.shown("udp://tracker.example:6969/announce"))
        assertEquals("** [DHT] **", QbtSecrets.shown("** [DHT] **"))
        assertEquals("magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567&dn=x", QbtSecrets.shown("magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567&dn=x&tr=https%3A%2F%2Ft.example%2Fkey%2Fannounce"))
        val raw = """[{"name":"a","magnet_uri":"magnet:?xt=urn:btih:00&tr=x","tracker":"https://t.example/k/announce","items":[{"torrentURL":"https://site.example/dl/1?apikey=s"}],"size":3}]"""
        val out = QbtSecrets.forReader(HttpResponse.json(raw)).body.decodeToString()
        val row = Json.parseToJsonElement(out).jsonArray[0].jsonObject
        assertEquals("magnet:?xt=urn:btih:00", row["magnet_uri"]!!.jsonPrimitive.content)
        assertEquals("https://t.example/", row["tracker"]!!.jsonPrimitive.content)
        assertEquals("https://site.example/", row["items"]!!.jsonArray[0].jsonObject["torrentURL"]!!.jsonPrimitive.content)
        assertEquals("3", row["size"]!!.jsonPrimitive.content)
        // not JSON: given as it is
        assertEquals("Ok.", QbtSecrets.forReader(HttpResponse.text(200, "Ok.")).body.decodeToString())
    }

    @Test fun aReadOnlyCallerSeesNoKeyInAnArticleId() {
        fun ids(raw: String) = Json.parseToJsonElement(QbtSecrets.forReader(HttpResponse.json(raw)).body.decodeToString()).jsonArray.map { it.jsonObject["id"]!!.jsonPrimitive }
        val link = "https://site.example/dl/1?apikey=secret"
        val (a, b, again, plain, number) = ids("""[{"id":"$link"},{"id":"${link}2"},{"id":"$link"},{"id":"article-12"},{"id":7}]""")
        assertFalse(a.content, "secret" in a.content || "site.example" in a.content)
        assertEquals("toujours le même nom", a.content, again.content)
        assertNotEquals(a.content, b.content)
        assertEquals("article-12", plain.content)
        assertEquals("7", number.content)
        assertFalse("un nombre reste un nombre", number.isString)
        // the feeds of a rule are a plain list of addresses
        val rules = QbtSecrets.forReader(HttpResponse.json("""{"r":{"affectedFeeds":["$link","Nom"]}}""")).body.decodeToString()
        assertEquals("""{"r":{"affectedFeeds":["https://site.example/","Nom"]}}""", rules)
    }
}
