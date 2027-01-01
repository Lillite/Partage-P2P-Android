package fr.lillite.partage.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The promise made to every user: nothing that identifies them or what they share leaves the
 * phone. A trapped log full of private data goes through the scrubber; one surviving value
 * fails the build.
 */
class ReportScrubberTest {
    private val privateNames = listOf("Mon Film De Vacances 2024", "Ubuntu-Secret.iso", "Pseudo_Exemple", "AmiTrèsPrivé", "salon-des-copains", "tracker.prive.example")

    private val secrets = listOf(
        "s3cr3tPassw0rd", "abcd1234passkey", "deadbeefcafebabe0123456789abcdef", "0123456789abcdef0123456789abcdef01234567",
        "203.0.113.77", "198.51.100.23", "2001:db8:85a3::8a2e:370:7334", "fe80::1ff:fe23:4567:890a%wlan0",
        "Mon Film De Vacances 2024", "Ubuntu-Secret.iso", "Pseudo_Exemple", "AmiTrèsPrivé", "salon-des-copains",
        "tracker.prive.example", "Salut, on se voit demain à la gare ?", "utilisateur.test@example.org",
        "/storage/emulated/0/Download/Ma Vie Privée.mkv", "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567",
        "3232235777", "b0f7c2e8a1d34e5f6a7b8c9d0e1f2a3b4c5d6e7f8091a2b3c4d5e6f708192a3b",
        "magnet:?xt=urn:btih:", "ed2k://|file|", "verySecretApiKey99", "monTokenGitHub",
        "Ma Vie Privée", "content://com.android.externalstorage.documents/tree/primary%3AFilms",
    )

    private val trapped = """
        12-09 13:00:00.000 I [main] Réglages: webUiPassword=s3cr3tPassw0rd
        12-09 13:00:00.001 I [lt] BitTorrent: annonce https://tracker.prive.example/abcd1234passkey/announce?passkey=abcd1234passkey
        12-09 13:00:00.002 I [lt] BitTorrent: annonce https://t.example/x/deadbeefcafebabe0123456789abcdef/announce
        12-09 13:00:00.003 I [lt] BitTorrent: torrent 0123456789abcdef0123456789abcdef01234567 ajouté : Mon Film De Vacances 2024
        12-09 13:00:00.004 I [lt] BitTorrent: v2 b0f7c2e8a1d34e5f6a7b8c9d0e1f2a3b4c5d6e7f8091a2b3c4d5e6f708192a3b
        12-09 13:00:00.005 W [net] eMule client: pair 203.0.113.77:4662 refusé, puis 198.51.100.23 accepté
        12-09 13:00:00.006 W [net] Réseaux: IPv6 2001:db8:85a3::8a2e:370:7334 et fe80::1ff:fe23:4567:890a%wlan0
        12-09 13:00:00.007 I [ed2k] eMule: partie reçue de Ubuntu-Secret.iso
        12-09 13:00:00.008 I [ed2k] Messages: message de Pseudo_Exemple à AmiTrèsPrivé dans salon-des-copains : « Salut, on se voit demain à la gare ? »
        12-09 13:00:00.009 I [ed2k] Messages: texte "Salut, on se voit demain à la gare ?"
        12-09 13:00:00.010 I [app] Appli: compte utilisateur.test@example.org
        12-09 13:00:00.011 E [io] Disque: impossible d'écrire /storage/emulated/0/Download/Ma Vie Privée.mkv
        12-09 13:00:00.012 I [ed2k] eMule: AICH ABCDEFGHIJKLMNOPQRSTUVWXYZ234567
        12-09 13:00:00.013 I [ed2k] eMule serveur: ID haute 3232235777
        12-09 13:00:00.014 I [app] Ajout: magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567&dn=Mon+Film
        12-09 13:00:00.015 I [app] Ajout: ed2k://|file|Ma%20Vie.mkv|12345|0123456789ABCDEF0123456789ABCDEF|/
        12-09 13:00:00.016 I [http] HTTP: GET https://api.example/search?apikey=verySecretApiKey99&q=film
        12-09 13:00:00.017 I [http] HTTP: Authorization: Bearer monTokenGitHub
        12-09 13:00:00.018 I [saf] Disque: dossier content://com.android.externalstorage.documents/tree/primary%3AFilms
    """.trimIndent()

    @Test
    fun nothingPrivateSurvives() {
        val out = ReportScrubber(privateNames).scrub(trapped)
        val leaks = secrets.filter { out.contains(it, ignoreCase = true) }
        assertTrue("Fuites : $leaks\n$out", leaks.isEmpty())
        // The report stays useful: levels, categories and structure remain.
        assertTrue(out.contains("eMule serveur: ID haute ID-1"))
        assertTrue(out.contains("https://t.example/…"))
        assertTrue(out.contains("fichier-1.mkv"))
    }

    @Test
    fun replacementsAreStableWithinAReport() {
        val s = ReportScrubber()
        val out = s.scrub("pair 203.0.113.77 lent\npair 198.51.100.1 ok\npair 203.0.113.77 coupé")
        assertEquals("pair IP-1 lent\npair IP-2 ok\npair IP-1 coupé", out)
    }

    @Test
    fun usefulTextStays() {
        val s = ReportScrubber()
        val line = "12-09 13:45:12.345 W [DefaultDispatcher-worker-3] Recherche: Site en panne : HTTP 503 après 1200 ms, 0 résultat"
        assertEquals(line, s.scrub(line))
        assertEquals("at fr.lillite.partage.bittorrent.TorrentEngine.start(TorrentEngine.kt:118)",
            s.scrub("at fr.lillite.partage.bittorrent.TorrentEngine.start(TorrentEngine.kt:118)"))
        assertEquals("localhost 127.0.0.1 et ::1", s.scrub("localhost 127.0.0.1 et ::1"))
    }

    @Test
    fun privateFieldsOfEventsAreReplacedEverywhere() {
        val ev = Journal.Event("abc123", 1, 0, 0, 0, Journal.Level.INFO, "eMule", "main",
            "Fin de Mon secret absolu", mapOf("id" to "t4", "!nom" to "Mon secret absolu"), null)
        val out = ReportScrubber().scrub(ev)
        assertFalse(out, out.contains("secret absolu"))
        assertTrue(out, out.contains("id=t4"))
    }

    /** A name the app no longer knows (file deleted, person gone) is hidden where it is written as a name. */
    @Test
    fun namesTheAppForgotAreHidden() {
        val s = ReportScrubber()
        val long = "x".repeat(600) + " fin privée"
        for (name in listOf("Vacances d'été 2024.mkv", "L'ami « discret »", "a", long)) {
            val out = s.scrub("I [main] Fichiers: Mis à la corbeille : ${Journal.hidden(name)} (3 octets)")
            assertFalse(out, out.contains("été") || out.contains("discret") || out.contains("« a »") || out.contains("privée"))
            assertTrue(out, out.endsWith("» (3 octets)"))
        }
    }

    /** The lines an earlier version wrote, still on the phone for some days. */
    @Test
    fun linesOfEarlierVersionsAreCleaned() {
        val s = ReportScrubber()
        val lines = listOf(
            "Fichier ajouté : Vacances privées.mkv (12 octets)", "Haché : Vacances privées.mkv (3 Mo, 4 ms)", "Mis à la corbeille : Vacances privées.mkv",
            "Client banni : Privées (leecher)", "Rangé dans /storage/emulated/0/Privées : Vacances privées.mkv", "Démarrage du suivant dans la file : Vacances privées",
            """Réglages: ircNick="Privées", proxyUser="moi, \"privées\" & lui", networkRules=[{"match":"wifi:Privées"}]""", "Réglages: telegramChat=-100123, port=3",
        )
        lines.forEach { l ->
            val out = s.scrub(l)
            assertFalse(out, out.contains("privées", ignoreCase = true) || out.contains("100123") || out.contains("moi"))
        }
        assertEquals("Réglages: telegramChat=[modifié], port=3", s.scrub(lines.last()))
        assertEquals("Réglages: (répété 2 fois en 3 s) ircNick=[modifié], port=3", s.scrub("""Réglages: (répété 2 fois en 3 s) ircNick="Prive Nom", port=3"""))
        // a text cut before its closing quote
        assertFalse(s.scrub("""Réglages: emule.bio="bbb, emule.nick="Prive Nom", port=3""").contains("Prive"))
        // what the app writes now stays as it is
        assertEquals("Réglages: ircNick=modifié, encryption=PREFERRED, port=3", s.scrub("Réglages: ircNick=modifié, encryption=PREFERRED, port=3"))
    }

    /** Every line of an earlier version that held a name, in the words it was written with. */
    @Test
    fun everyLineOfEarlierVersionsIsCleaned() {
        val lines = listOf(
            "Dossier surveillé : X ajouté", "Copie de X impossible : plein", "Ouverture de X impossible : a", "Copié et partagé : X", "Déplacé et partagé : X", "Nom nettoyé : X",
            "Torrent rangé dans /a : X", "Traitement de X", "Traitement du torrent X", "Organisation du torrent X", "Extrait : X → X (3 fichiers)", "Extraction de X : mot de passe",
            "VirusTotal : X signalé par 1/2 antivirus", "Contrôle X : 1/2 fichiers justes", "X démarrera à 12:00", "Démarrage programmé : X", "Restauré : X",
            "Miroir FTP a.example utilisé pour X", "X ressemble à un leecher (mod) mais c'est un ami", "Leecher : plus d'envoi pendant 4 h à X (mod)", "Client banni : X (mod)",
            "Message indésirable mis dans le dossier Spam : X", "Captcha résolu par X : message montré", "Liste de fichiers de X : refus", "Liste de fichiers refusée par X",
            "Liste de 12 fichier(s) reçue de X en 3 ms", "Liste de 12 fichier(s) partagé(s) envoyée à X", "Partie 3 de X corrompue : en attente", "X a changé depuis son hachage : AICH non disponible",
            "Hachages AICH de X impossibles : a", "Pièce jointe X", "Pas assez de place pour X : 3 Mo", "Vérification de X : court", "Déplacement impossible de X vers X",
            "Import de X : 3 partie(s) complète(s)", "Reprise abîmée pour X : copie", "Reprise impossible : X", "Identification de X : a", "Identification sécurisée de X : échec",
            "X présente une autre clé que celle connue", "Lecture impossible de X : a", "Hachage impossible de X : a", "Souhait « a » trouvé : X", "« a » S01E02 trouvé : X",
            "Fin de X non enregistrée : nouvel essai", "Slot de X : X → X", "Fin du slot de X : session finie", "libtorrent signale une limite atteinte : X: performance warning: a",
        ).map { "12-30 10:00:00.000 I [main] eMule: $it" } + listOf(
            "12-30 10:00:00.000 W [lt] BitTorrent disque: X file_open (/a) error: No space", "12-30 10:00:00.000 W [lt] BitTorrent disque: X fast resume rejected. a",
            "12-30 10:00:00.000 D [lt] BitTorrent DHT: X ()[] received DHT peers: 12", "12-30 10:00:00.000 D [lt] libtorrent: HASH_FAILED · X hash for piece 3 failed",
            "12-30 10:00:00.000 W [main] Fichiers: (répété 3 fois en 4 s) Copie de X impossible : a", "12-30 10:00:00.000 D [lt] BitTorrent: X: file 3 finished downloading",
            "12-30 10:00:00.000 I [main] Souhaits: Souhait « a » trouvé : « X",
            "12-30 10:00:00.000 D [lt] BitTorrent: X checked", "12-30 10:00:00.000 I [main] Transferts: BitTorrent « Les « X » : nouveau",
            "12-30 10:00:00.000 I [main] eMule: Fichier ajouté : «Tuche» X", "12-30 10:00:00.000 I [main] Transferts: « Tuche » X » : fini",
            "12-30 10:00:00.000 I [main] IRC: Annonces : X", "12-30 10:00:00.000 W [lt] BitTorrent trackers: X (https://t.example/a)[1.2.3.4] refused",
            """12-30 10:00:00.000 D [lt] libtorrent: FILE_RENAMED · X: file 3 renamed from "a" to "X"""",
        )
        for (l in lines) {
            val out = ReportScrubber().scrub(l.replace("X", "Privé d'été 2024.mkv"))
            assertFalse("$l → $out", out.contains("Privé") || out.contains("d'été"))
            assertTrue(out, out.startsWith("12-30 10:00:00.000 "))
        }
        val s = ReportScrubber()
        listOf("Transferts: 3 en cours", "eMule: Démarrage en 12 ms", "Kad: 12 contacts", "libtorrent: DHT_STATS · 12 nodes", "eMule: Demande de perçage vers le serveur", "BitTorrent: Stockage revenu : 0123456789ab repris",
            "BitTorrent DHT: 12 nœuds", "Caused by: java.lang.IllegalStateException: torrent paused").forEach { assertEquals(it, s.scrub(it)) }
    }

    /** A name may hold any mark, even one that looks like a secret. */
    @Test
    fun marksInsideANameHideNothingLess() {
        for (name in listOf("Les « Privé » suite privé", "Privé Token:", "Secret: 'Privé", "password=\"Privé")) {
            for (line in listOf("Transfert « $name » : fini (privé)".replace("(privé)", "(ok)"), "Transfert ${Journal.hidden(name)} : fini")) {
                val out = ReportScrubber().scrub(Journal.redact(line))
                assertFalse("$line → $out", out.contains("privé", ignoreCase = true))
            }
        }
        val folder = ReportScrubber().scrub("/storage/emulated/0/Music/Artiste · Album/01.mp3: open failed")
        assertEquals("fichier-1.mp3: open failed", folder)
    }

    /** A very long value never stops the log. */
    @Test
    fun longValuesAreMasked() {
        assertEquals("password=\"***\"", Journal.redact("password=\"" + "a\\\"b".repeat(50_000) + "\""))
        val start = System.nanoTime()
        assertFalse(ReportScrubber().scrub("« " + "x ".repeat(100_000) + "« b »").contains("x x"))
        ReportScrubber().scrub("x: ".repeat(50_000))
        assertTrue("cleaning a long line takes a time that grows with its square", System.nanoTime() - start < 20_000_000_000)
    }

    /** A folder or a file may hold spaces and apostrophes: nothing of it stays. */
    @Test
    fun wholePathsAreHidden() {
        val s = ReportScrubber()
        val lines = listOf(
            "/storage/emulated/0/L'album privé/Mes photos.zip", "/storage/emulated/0/Dossier privé d'été", "/storage/emulated/0/v1.2 privé/suite privée",
            "/Download/L'album privé.zip", "/data/user/0/app/files/a privé (1).bin",
        )
        for (p in lines) {
            for (l in listOf("Écrit $p", "$p: open failed: ENOENT (No such file)", "« $p » vu", "\"$p\" vu", "$p → $p", "$p · fini")) {
                val out = s.scrub(l)
                assertFalse("$l → $out", out.contains("priv", ignoreCase = true) || out.contains("été") || out.contains("album"))
            }
        }
        assertTrue(s.scrub("${lines[0]}: open failed: ENOENT").endsWith(".zip: open failed: ENOENT"))
    }

    /** Random lines built around secrets: none may come out (JR-50 fuzzing). */
    @Test
    fun randomLinesNeverLeak() {
        val rnd = java.util.Random(42)
        val seps = listOf(" ", " (", ": ", "=", "«", "» ", "[", "] ", ", ", "\"", "/", " → ")
        val words = listOf("pair", "torrent", "erreur", "ok", "=", ":", "(", ")", "«", "»", "\"", "/", "?", "&", "port", "4662", "ID", "id", "→")
        fun ip4() = "${rnd.nextInt(223) + 1}.${rnd.nextInt(256)}.${rnd.nextInt(256)}.${rnd.nextInt(254) + 1}"
        fun hex(n: Int) = (1..n).map { "0123456789abcdef"[rnd.nextInt(16)] }.joinToString("")
        fun ip6() = (1..8).joinToString(":") { Integer.toHexString(rnd.nextInt(0xFFFF) + 1) }
        repeat(3_000) {
            val secret = when (rnd.nextInt(6)) {
                0 -> ip4(); 1 -> hex(40); 2 -> hex(32); 3 -> ip6(); 4 -> "passkey=" + hex(20); else -> "AMI" + hex(6) + "privé"
            }
            val name = "AMI" + hex(6) + "privé"
            // Words glued or spaced, the secret between separators as in real lines (« pair 1.2.3.4: », « [ip] »).
            val glue = if (rnd.nextBoolean()) " " else ""
            fun noise() = (0..rnd.nextInt(6)).joinToString(glue) { words[rnd.nextInt(words.size)] }
            val line = noise() + seps[rnd.nextInt(seps.size)] + secret + seps[rnd.nextInt(seps.size)] + noise()
            val out = ReportScrubber(listOf(name, secret.takeIf { it.startsWith("AMI") } ?: name)).scrub(line)
            val bare = secret.substringAfter("passkey=")
            assertFalse("« $line » → « $out »", out.contains(bare, ignoreCase = true))
        }
    }

    /** DG-41 : un nom d'une ou deux lettres est masqué là où il est seul, sans abîmer le reste du rapport. */
    @Test
    fun shortNamesAreHiddenWhereTheyStandAlone() {
        val s = ReportScrubber(listOf("Up", "12", "君", "君の名は"))
        assertEquals("BitTorrent: privé-1 : terminé", s.scrub("BitTorrent: Up : terminé"))
        assertEquals("BitTorrent · pairs 12 · privé-2", s.scrub("BitTorrent · pairs 12 · 12"))
        assertEquals("12-09 13:12:12.012 W [w-12] UPnP: up 12 ms, port 10:12", s.scrub("12-09 13:12:12.012 W [w-12] UPnP: up 12 ms, port 10:12"))
        assertEquals("ajout de privé-3 fini, puis privé-4", s.scrub("ajout de 君 fini, puis 君の名は"))
        assertEquals("trackers: privé-1 (https://t.example/…) refusé", s.scrub("trackers: Up (https://t.example/announce) refusé"))
        assertEquals("privé-1", s.privateToken("Up"))
        assertEquals("[] = {a=1}", ReportScrubber(listOf("", " ")).scrub("[] = {a=1}"))
    }

    @Test
    fun shortPrivateFieldIsHiddenInItsOwnMessage() {
        val s = ReportScrubber()
        fun event(m: String, vararg f: Pair<String, String>) = Journal.Event("abc123", 1, 0, 0, 0, Journal.Level.INFO, "eMule", "main", m, mapOf(*f), null)
        val out = s.scrub(event("Fin de Up après 3 essais", "!nom" to "Up"))
        assertTrue(out, out.endsWith("eMule: Fin de privé-1 après 3 essais {nom=privé-1}"))
        // inside a longer private name, or a piece of an address: the longer one is hidden whole
        val nested = ReportScrubber(listOf("Up and Down")).scrub(event("Fin de Up and Down puis Up", "!nom" to "Up"))
        assertTrue(nested, nested.endsWith("eMule: Fin de privé-2 puis privé-1 {nom=privé-1}"))
        val address = ReportScrubber().scrub(event("Pair 203.0.113.12 pour 12", "!nom" to "12"))
        assertTrue(address, address.endsWith("eMule: Pair IP-1 pour privé-1 {nom=privé-1}"))
        val later = s.scrub(event("Wake up"))
        assertTrue(later, later.endsWith("eMule: Wake up"))
    }

    /** DG-41 : le nom de fil d'OkHttp garde son crochet, l'adresse est toujours masquée. */
    @Test
    fun bracketAroundAnAddressStays() {
        val s = ReportScrubber()
        assertEquals("[OkHttp https://site.example/…] HTTP: lent", s.scrub("[OkHttp https://site.example/...] HTTP: lent"))
        assertEquals("[https://site.example/] x", s.scrub("[https://site.example/] x"))
        assertEquals("[https://site.example] x", s.scrub("[https://site.example] x"))
        assertEquals("https://site.example/… x", s.scrub("https://site.example/a?b[]=secret] x"))
    }

    @Test
    fun crashSignatureIgnoresLinesAndLambdas() {
        val a = """
            java.lang.IllegalStateException: session fermée (torrent 42)
                at fr.lillite.partage.bittorrent.TorrentEngine.start(TorrentEngine.kt:118)
                at fr.lillite.partage.bittorrent.TorrentEngine${'$'}add${'$'}1${'$'}2.invoke(TorrentEngine.kt:300)
                at kotlinx.coroutines.DispatchedTask.run(DispatchedTask.kt:108)
        """.trimIndent()
        val b = a.replace("118", "131").replace("300", "305").replace("42", "7").replace("\$1\$2", "\$3")
        assertEquals(CrashSignature.of(a), CrashSignature.of(b))
        assertEquals("IllegalStateException · TorrentEngine.start", CrashSignature.title(a))
        val other = a.replace("start", "stop")
        assertFalse(CrashSignature.of(a) == CrashSignature.of(other))
    }

    /** DG-43 : un cadre « $lambda » faisait échouer la signature, et le rapport de blocage n'était jamais écrit. */
    @Test
    fun freezeTraceWithLambdaFramesIsSigned() {
        val d = '$'
        val trace = """
            Subject: Input dispatching timed out (MainActivity is not responding. Waited 5000ms for MotionEvent)
            "main" prio=5 tid=1 Runnable
              at fr.lillite.partage.ui.DiagnosticHubKt.DiagnosticHubScreen${d}lambda${d}25${d}1${d}0(DiagnosticHub.kt:205)
              at androidx.compose.runtime.internal.ComposableLambdaImpl.invoke(ComposableLambda.kt:131)
        """.trimIndent()
        assertEquals(12, CrashSignature.of(trace).length)
        assertEquals(CrashSignature.of(trace), CrashSignature.of(trace.replace("${d}25${d}1${d}0", "${d}31${d}2").replace(":205", ":300")))
    }

    @Test
    fun nativeSignatureIgnoresAddresses() {
        val a = """
            #00 pc 000000000012a3b4  /data/app/~~x==/fr.lillite.partage-1/lib/arm64/libtorrent4j.so (libtorrent::aux::session_impl::on_tick+120)
            #01 pc 0000000000056789  /apex/com.android.runtime/lib64/bionic/libc.so (__pthread_start+64)
        """.trimIndent()
        val b = a.replace("12a3b4", "99aa00").replace("+120", "+124").replace("~~x==", "~~y==").replace("-1/", "-2/")
        assertEquals(CrashSignature.of(a), CrashSignature.of(b))
        assertTrue(CrashSignature.title(a).startsWith("Plantage natif"))
    }
}
