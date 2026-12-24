package fr.lillite.partage.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.HelpOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import fr.lillite.partage.R
import fr.lillite.partage.core.i18n.Texts
import fr.lillite.partage.i18n.appText

/**
 * Built-in help (CF-59): the words of file sharing in plain French. Each entry says what the word
 * means and what it changes for the user; [forText] finds the entries a setting's text mentions.
 */
object Glossary {
    data class Term(val word: String, val text: String, val also: List<String> = emptyList()) {
        /** Lot L3: the key of this entry in glossaire_<lang>.properties, made from [word]. */
        val key: String by lazy { slug(word) }

        /** [word] in the app's language (the French stays the reference: the search of the app reads it). */
        val shownWord: String get() = GlossaryTexts.of("$key.word") ?: word

        /** [text] in the app's language. */
        val shownText: String get() = GlossaryTexts.of("$key.text") ?: text

        /** The spellings of the entry in other languages, so that a « ? » finds the word in an English setting too. */
        val otherSpellings: List<String> by lazy {
            GlossaryTexts.languages.flatMap { l -> GlossaryTexts.table(l).let { t -> listOfNotNull(t["$key.word"]) + t["$key.also"].orEmpty().split(',') } }
                .map { it.trim() }.filter { it.isNotEmpty() }
        }
    }

    val terms: List<Term> = listOf(
        Term("ID haute / ID basse", "Ce que le serveur eMule dit de toi. ID haute : les autres peuvent se connecter à toi, tu reçois plus de sources. ID basse : ton port n'est pas joignable depuis Internet (box, opérateur, VPN), seuls ceux qui ont une ID haute peuvent t'envoyer. Ouvrir le port (UPnP ou à la main sur la box) donne l'ID haute.", listOf("id haute", "id basse", "lowid", "highid")),
        Term("Port", "Le numéro de « porte » par lequel les autres te joignent. S'il est fermé par la box, tu restes joignable seulement par ceux que tu contactes toi-même : moins de sources et de pairs.", listOf("ports")),
        Term("UPnP / NAT-PMP / PCP", "Façons de demander à la box d'ouvrir le port toute seule. Si la box le refuse, il faut ouvrir le port dans ses réglages.", listOf("upnp", "nat-pmp", "pcp")),
        Term("Pare-feu (firewalled)", "Tu es derrière une protection qui empêche les autres de te joindre directement. Tout marche, mais avec moins de sources.", listOf("pare-feu", "firewall")),
        Term("Kad", "Le réseau eMule sans serveur : chaque utilisateur garde une petite partie de l'annuaire des fichiers. Il trouve des sources même quand aucun serveur ne répond.", listOf("kademlia")),
        Term("Serveur eD2k", "Un ordinateur qui connaît la liste des fichiers de ses utilisateurs connectés. Il sert à chercher et à trouver des sources. Il ne contient aucun fichier.", listOf("serveur", "ed2k", "edonkey")),
        Term("Source", "Une personne qui a tout ou partie du fichier que tu télécharges. Plus il y a de sources, plus ça va vite.", listOf("sources")),
        Term("File d'attente", "Sur eMule, chacun sert un nombre limité de personnes à la fois ; les autres attendent leur tour. Ton rang baisse avec le temps et les crédits.", listOf("file", "rang", "queue")),
        Term("Crédits", "eMule retient ce que tu as envoyé à chacun : ceux à qui tu as beaucoup donné te font passer devant dans leur file.", listOf("crédit")),
        Term("Partie (part)", "Un morceau de 9,28 Mo d'un fichier eMule. Chaque partie est vérifiée à l'arrivée ; une partie abîmée est retéléchargée.", listOf("parties", "part.met")),
        Term("Empreinte (hash)", "L'identité unique d'un fichier, calculée à partir de son contenu. Deux fichiers de même empreinte sont identiques, quel que soit leur nom.", listOf("hash", "md4", "btih", "aich")),
        Term("Lien ed2k", "Un lien ed2k://|file|… qui désigne un fichier eMule par son nom, sa taille et son empreinte.", listOf("ed2k://")),
        Term("Lien magnet", "Un lien magnet:?xt=… qui désigne un torrent par son empreinte, sans fichier .torrent. Les informations arrivent des autres pairs.", listOf("magnet")),
        Term("Torrent", "Un petit fichier (ou un lien magnet) qui décrit des fichiers à télécharger par BitTorrent : noms, tailles, empreintes des pièces.", listOf(".torrent")),
        Term("Pair", "Une autre personne connectée au même torrent que toi, qui envoie ou reçoit des morceaux.", listOf("pairs", "peer", "peers")),
        Term("Seed (semeur)", "Un pair qui a le fichier complet et ne fait plus qu'envoyer.", listOf("seeder", "seeds", "semeur")),
        Term("Leech", "Un pair qui télécharge encore. « Leecher » désigne aussi celui qui prend sans jamais rendre.", listOf("leecher", "anti-leecher")),
        Term("Ratio", "Ce que tu as envoyé divisé par ce que tu as reçu. 1 veut dire que tu as rendu autant que tu as pris. Les sites privés exigent souvent un ratio minimum.", listOf("ratio")),
        Term("DHT", "L'annuaire BitTorrent sans serveur : il trouve des pairs pour un torrent même sans tracker.", listOf("dht")),
        Term("PEX", "Échange de pairs : les pairs se donnent les adresses des autres pairs qu'ils connaissent.", listOf("pex")),
        Term("LSD", "Découverte locale : trouve les pairs du même réseau Wi-Fi, pour aller très vite entre deux appareils de la maison.", listOf("lsd")),
        Term("Tracker", "Un serveur qui donne la liste des pairs d'un torrent. Les trackers privés suivent aussi ton ratio.", listOf("trackers")),
        Term("Tracker privé", "Un site où il faut un compte. Son torrent est marqué privé : pas de DHT ni de PEX, seulement son tracker, pour que le site puisse compter ce que chacun envoie.", listOf("privé", "passkey")),
        Term("µTP", "Une façon de transférer qui laisse passer en priorité le reste de ta connexion (navigation, vidéo).", listOf("utp")),
        Term("Chiffrement", "Masque le contenu des échanges pour que l'opérateur ne puisse pas les ralentir facilement. Ne cache pas ton adresse IP.", listOf("chiffré", "obfuscation", "brouillage")),
        Term("VPN", "Un tunnel qui fait passer ta connexion par un autre ordinateur : les autres voient l'adresse du VPN au lieu de la tienne.", listOf("vpn")),
        Term("I2P", "Un réseau anonyme : les pairs ne voient pas ton adresse IP. Plus lent que le réseau ordinaire.", listOf("i2p")),
        Term("Adresse IP", "L'adresse de ta connexion sur Internet. Chaque personne avec qui tu échanges la voit, sauf derrière un VPN ou I2P.", listOf("ip")),
        Term("Filtre IP", "Une liste d'adresses avec lesquelles l'appli refuse d'échanger.", listOf("ipfilter", "peerguardian")),
        Term("Slot", "Une place d'envoi : le nombre de personnes à qui tu envoies en même temps.", listOf("slots")),
        Term("Débit", "La vitesse de transfert, en octets par seconde (Ko/s, Mo/s).", listOf("vitesse", "ko/s", "mo/s")),
        Term("Connexions", "Le nombre de liaisons ouvertes en même temps avec d'autres. Plus il y en a, plus il y a de sources possibles.", listOf("connexion")),
        Term("Partage", "Les fichiers que tu laisses les autres télécharger depuis ton téléphone.", listOf("partagé", "partager")),
        Term("PowerShare", "Un fichier envoyé avant tous les autres, pour aider à diffuser un fichier rare.", listOf("powershare")),
        Term("Faux (fake)", "Un fichier dont le nom ment sur le contenu, souvent pour piéger. La recherche les marque en rouge.", listOf("fake", "faux")),
        Term("Catégorie", "Un classement de tes téléchargements, avec son propre dossier.", listOf("catégories")),
        Term("Captcha", "Quelques lettres à recopier avant que ton premier message à un inconnu lui arrive, pour arrêter les robots.", listOf("captcha")),
        Term("Annuaire Partage P2P", "La liste des utilisateurs de cette appli qui ont choisi d'y figurer, publiée dans Kad, sans serveur.", listOf("annuaire")),
        Term("Accusé de réception", "« Reçu » : le message est arrivé sur le téléphone de l'autre. « Lu » : il l'a ouvert. Seulement entre deux Partage P2P.", listOf("reçu", "lu")),
        Term("Webseed", "Un serveur web qui envoie lui aussi des morceaux d'un torrent, comme un pair toujours présent.", listOf("web seed", "webseed")),
        Term("Pièce (piece)", "Un morceau d'un torrent, vérifié à l'arrivée par son empreinte.", listOf("pièces")),
        Term("Ordre (séquentiel)", "Télécharger le fichier du début à la fin, pour le regarder pendant qu'il arrive. Moins bon pour les fichiers rares.", listOf("séquentiel", "dans l'ordre")),
    )

    /**
     * One pattern per entry (its word and its other spellings), compiled once: compiling them again for every
     * « ? » of a long settings page held the main thread long enough for an ANR (seen by the monkey on API 28).
     */
    private fun patternsOf(spellings: (Term) -> List<String>): List<Pair<Term, Regex>> = terms.map { term ->
        val words = spellings(term).distinct().joinToString("|") { Regex.escape(it.lowercase()) }
        term to Regex("(^|[^\\p{L}])(?:$words)($|[^\\p{L}])")
    }

    /** In French: the French spellings only, as before lot L3 (« part » or « torrents » in a French text stay plain words). */
    private val patterns: List<Pair<Term, Regex>> by lazy { patternsOf { listOf(it.word) + it.also } }

    /** Lot L3: in another language, its spellings too, so that the « ? » shows on English settings. */
    private val allPatterns: List<Pair<Term, Regex>> by lazy { patternsOf { listOf(it.word) + it.also + it.otherSpellings } }

    private val cache = java.util.concurrent.ConcurrentHashMap<String, List<Term>>()

    /** The entries a setting's [text] speaks of. */
    fun forText(text: String): List<Term> = cache.getOrPut(Texts.language + "\u0000" + text) {
        val t = " " + text.lowercase() + " "
        (if (Texts.language == Texts.BASE) patterns else allPatterns).filter { (_, re) -> re.containsMatchIn(t) }.map { it.first }
    }

    fun search(q: String): List<Term> {
        val s = q.trim().lowercase()
        if (s.isEmpty()) return terms
        return terms.filter {
            it.word.lowercase().contains(s) || it.also.any { a -> a.contains(s) } || it.text.lowercase().contains(s) ||
                it.shownWord.lowercase().contains(s) || it.shownText.lowercase().contains(s) || it.otherSpellings.any { a -> a.lowercase().contains(s) }
        }
    }

    /** Lower case without accents and with dashes: « Tracker privé » → « tracker-prive ». */
    internal fun slug(word: String): String =
        java.text.Normalizer.normalize(word.lowercase(), java.text.Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "")
            .replace(Regex("[^a-z0-9]+"), "-").trim('-')
}

/**
 * Lot L3: the glossary in other languages, in glossaire_<lang>.properties (keys <slug>.word, .text,
 * .also with other spellings separated by commas). The French stays written in [Glossary].
 */
internal object GlossaryTexts {
    const val PATH = "/fr/lillite/partage/i18n/glossaire"

    /** The languages that have a table (French apart). */
    val languages = listOf("en")

    private val tables = java.util.concurrent.ConcurrentHashMap<String, Map<String, String>>()

    fun table(language: String): Map<String, String> =
        if (language == Texts.BASE) emptyMap() else tables.getOrPut(language) { Texts.moduleTable(PATH, language) }

    /** The text of [key] in the app's language; null in French. */
    fun of(key: String): String? = table(Texts.language)[key]
}

/** A small « ? » next to a setting: the words it uses, explained (CF-59). Shows nothing when no word is known. */
@Composable
fun HelpButton(text: String) {
    val terms = remember(text) { Glossary.forText(text) }
    if (terms.isEmpty()) return
    var open by remember { mutableStateOf(false) }
    IconButton({ open = true }) { Icon(Icons.AutoMirrored.Filled.HelpOutline, appText(R.string.ui_help_aide)) }
    if (open) TermsDialog(terms) { open = false }
}

@Composable
fun TermsDialog(terms: List<Glossary.Term>, close: () -> Unit) {
    AlertDialog(
        onDismissRequest = close,
        title = { Text(if (terms.size == 1) terms[0].shownWord else appText(R.string.ui_help_mots_reglage)) },
        text = {
            Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState())) {
                terms.forEach { t ->
                    if (terms.size > 1) Text(t.shownWord, Modifier.padding(top = 8.dp), fontWeight = FontWeight.SemiBold)
                    Text(t.shownText, style = MaterialTheme.typography.bodyMedium)
                }
            }
        },
        confirmButton = { TextButton(close) { Text(appText(R.string.ui_help_compris)) } },
    )
}

/** Réglages › Aide et glossaire. */
@Composable
fun GlossaryScreen() {
    var q by rememberSaveable { mutableStateOf("") }
    var shown by remember { mutableStateOf<Glossary.Term?>(null) }
    Column(Modifier.fillMaxSize()) {
        OutlinedTextField(q, { q = it }, Modifier.fillMaxWidth().padding(12.dp), singleLine = true, label = { Text(appText(R.string.ui_help_chercher_mot)) })
        LazyColumn(Modifier.fillMaxSize()) {
            items(Glossary.search(q), key = { it.word }) { t ->
                Column(Modifier.fillMaxWidth().clickable { shown = t }.padding(horizontal = 16.dp, vertical = 10.dp)) {
                    Text(t.shownWord, fontWeight = FontWeight.SemiBold)
                    Text(t.shownText, style = MaterialTheme.typography.bodySmall, maxLines = 2)
                }
                HorizontalDivider()
            }
        }
    }
    shown?.let { TermsDialog(listOf(it)) { shown = null } }
}
