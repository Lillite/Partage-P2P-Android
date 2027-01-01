package fr.lillite.partage.core

/**
 * The journal lines written before 1.0.0, still on the phone for some days (JD-48): their names of
 * files, torrents and people were not between « ». What follows the words below, or comes before
 * them, is hidden. Today's lines write a name with [Journal.hidden] and are left as they are.
 */
internal object EarlierLines {
    fun replace(text: String, hide: (String) -> String): String =
        if ('\n' !in text) line(text, hide) else text.split('\n').joinToString("\n") { line(it, hide) }

    /** One line: its category, « : », its message; or a message alone. */
    private fun line(l: String, hide: (String) -> String): String {
        // « (répété 3 fois en 4 s) » comes before the message: read without it
        val again = REPEATED.find(l) ?: return plainLine(l, hide)
        val before = l.substring(0, again.range.first)
        if (before.isNotEmpty() && !before.endsWith(": ")) return plainLine(l, hide)
        val clean = plainLine(l.removeRange(again.range), hide)
        return if (clean.startsWith(before)) before + again.value + clean.substring(before.length) else again.value + clean
    }

    private fun plainLine(l: String, hide: (String) -> String): String {
        val start = l.indexOf(": ").let { if (it < 0) l.length else it + 2 }
        val head = l.substring(0, start)
        val setting = head.endsWith("Réglages: ")
        val rest = if (setting) SETTING_VALUE.replace(l.substring(start)) { m -> m.groupValues[1] + "[modifié]" } else l.substring(start)
        return message(head, rest, hide)?.let { head + it } ?: message("", head + rest, hide) ?: (head + rest)
    }

    /** [m] without its name, null when none of the words below is there. */
    private fun message(head: String, m: String, hide: (String) -> String): String? {
        val lead = LEAD.matchAt(m, 0)?.value?.length ?: LIMIT.findIn(m) ?: 0
        val from = if (lead == 0 && !isAllName(head, m)) -1 else lead
        // a name written as one today
        if (from >= 0) return if (from >= m.length || m.startsWith("« ", from)) m else m.substring(0, from) + hide(m.substring(from))
        val end = (if (head.endsWith("BitTorrent: ")) TAILS + ENGINE_TAILS else TAILS).firstNotNullOfOrNull { t -> t.findIn(m) } ?: return null
        val name = m.substring(0, end)
        return if (head.isEmpty() || name.startsWith("« ")) null else hide(name) + m.substring(end)
    }

    /** IRC announces, and what libtorrent says of a torrent: they start with a title or a name. */
    private fun isAllName(head: String, m: String): Boolean =
        ALL_NAME.any(head::endsWith) || (head.endsWith("BitTorrent DHT: ") && m.contains("received DHT peers"))

    private val ALL_NAME = listOf(" IRC: ", "BitTorrent trackers: ", "BitTorrent pairs: ", "BitTorrent disque: ")

    // a text may have been cut before its closing quote: it ends where the next setting starts
    private val SETTING_VALUE = Regex("""(\b\w[\w.]*=)(?:"[^\n]*?(?:"(?=, \w[\w.]*=)|(?=\n|\z))|[\[{][^\n]*|(?<=telegramChat=)-?\d+(?:→-?\d+)?)""")

    /** Words found by a plain search: where the name after them starts, or the name before them ends. */
    private class Words(private val text: String, private val after: Boolean) {
        fun findIn(m: String): Int? = m.indexOf(text).takeIf { it > 0 || (it == 0 && after) }?.let { if (after) it + text.length else it }
    }

    private val LIMIT = Words("libtorrent signale une limite atteinte : ", after = true)

    private val TAILS = listOf(
        " ressemble à un leecher", " démarrera ", " a changé depuis son hachage", " présente une autre clé que", " s'est déconnecté pendant son slot", " coupé en plein téléchargement",
    ).map { Words(it, after = false) }

    /** What libtorrent says of a torrent: elsewhere, these words may be those of an exception. */
    private val ENGINE_TAILS = listOf(": performance warning", ": file ", " checked", " paused", " resumed", " moved storage", " url seed").map { Words(it, after = false) }
    private val REPEATED = Regex("""\(répété \d+ fois en \d+ s\) """)

    private val leads = listOf(
        "Dossier surveillé : ", "Copié dans le dossier choisi : ", "Copie de ", "Ouverture de ", "(?:Copié|Déplacé) et partagé : ", "Nom nettoyé : ", "(?:Torrent rangé|Rangé) dans ",
        "Traitement (?:de|du torrent) ", "Organisation du torrent ", "Extrait : ", "Extraction de ", "VirusTotal : ", "Archive gardée tant que son torrent est dans la liste : ",
        """Contrôle (?=[^\n]* : \d+/\d+ fichiers)""", "Démarrage programmé : ", "Déplacement dans la corbeille impossible : ", "Mis à la corbeille : ", "Restauré : ",
        """Miroir FTP \S+ utilisé pour """, """Leecher : plus d'envoi pendant \d+ h à """, "Client banni : ", "Message indésirable mis dans le dossier Spam : ", "Captcha (?:résolu par|envoyé à) ",
        "Liste de fichiers (?:de|refusée par|demandée sur la connexion déjà ouverte avec) ", """Liste de \d+ fichier\(s\) (?:reçue de|partagé\(s\) envoyée à) """,
        """Partie \d+ de """, """Données AICH envoyées : partie \d+ de """, "Hachages AICH de ", "Pièce jointe ", "Réservation de l'espace impossible pour ", "Fichier ajouté : ",
        "Empreintes de parties du lien incorrectes pour ", "Pas assez de place pour ", "Démarrage du suivant dans la file : ", "Vérification de ", "Copie coupée par un arrêt effacée : ",
        "Déplacement impossible de ", """Import de (?=[^\n]* : \d+ partie)""", "Reprise (?:abîmée|perdue|impossible)(?: pour| :) ", "Identification (?:sécurisée )?de ", "Lecture impossible de ",
        "Haché : ", "Hachage impossible de ", "Nouvel essai d'écriture pour ", """Fin de (?=[^\n]* non enregistrée)""", "Dossier hors d'atteinte pour ", "Fichier partiel effacé ou coupé pour ",
        "Stockage revenu : (?![0-9a-f]{8,} repris)", """Souhait « [^»\n]* » trouvé : """, """« [^»\n]* » \S+ trouvé : """, "Commande Telegram ignorée : conversation ", """Chat BiglyBT : message signalé dans « [^»\n]* », auteur """,
        "Slot (?:lent de|de|pour|d'envoi pour) ", "Fin du slot de ", "Envoi à ", "Rappel de ", "Demande de (?!perçage)", "Réponse d'absence envoyée à ",
        "(?!DHT_(?!REPLY)|LISTEN|PORTMAP|SESSION|UDP|LSD|ALERTS|LOG|PICKER|EXTERNAL|I2P|SOCKS5|INCOMING)[A-Z][A-Z_]+ · ",
    )
    private val LEAD = Regex(leads.joinToString("|", "(?>", ")"))
}
