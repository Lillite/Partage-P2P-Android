package fr.lillite.partage.core

/**
 * The journal lines written before 1.0.0, still on the phone for some days (JD-48): their names of
 * files, torrents and people were not between « ». What follows the words below, or comes before
 * them, is hidden. Today's lines write a name with [Journal.hidden] and are left as they are.
 */
internal object EarlierLines {
    fun replace(text: String, hide: (String) -> String): String {
        var s = NAME_LAST.replace(text) { m -> m.groupValues[1] + hide(m.groupValues[2]) }
        s = NAME_FIRST.replace(s) { m -> m.groupValues[1] + hide(m.groupValues[2]) }
        if (s.contains("IRC: ")) s = IRC.replace(s) { m -> m.groupValues[1] + hide(m.groupValues[2]) }
        return if (s.contains("BitTorrent")) ALERT.replace(s) { m -> m.groupValues[1] + hide(m.groupValues[2]) } else s
    }

    /** The changed settings, with what the user typed. */
    fun settings(text: String): String =
        if (!text.contains("Réglages")) text else SETTING_VALUE.replace(text) { m -> m.groupValues[1] + "[modifié]" }

    // a text may have been cut before its closing quote: it ends where the next setting starts
    private val SETTING_VALUE = Regex("""(\b\w[\w.]*=)(?:"[^\n]*?(?:"(?=, \w[\w.]*=)|(?=\n|\z))|[\[{][^\n]*|(?<=telegramChat=)-?\d+(?:→-?\d+)?)""")

    /** The start of a message: of the line, or after its category. */
    private const val START = """(?:(?<=: )|(?<=\n)|(?<![\s\S]))"""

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
        "Stockage revenu : ", """Souhait « [^»\n]* » trouvé : """, """« [^»\n]* » \S+ trouvé : """, "Commande Telegram ignorée : conversation ", """Chat BiglyBT : message signalé dans « [^»\n]* », auteur """,
        "Slot (?:lent de|de|pour|d'envoi pour) ", "Fin du slot de ", "Envoi à ", "Rappel de ", "Demande de ", "Réponse d'absence envoyée à ",
        "libtorrent signale une limite atteinte : ",
        """(?:TORRENT|METADATA|FILE|STORAGE|PIECE|BLOCK|PEER|SAVE_RESUME)_\w+ · """, "(?:STATE_CHANGED|ADD_TORRENT|READ_PIECE) · ",
    )
    private val NAME_LAST = Regex(START + leads.joinToString("|", "((?>", "))") + """(?!«)([^\n]+)""")

    /** The announces of an IRC channel had their title first. */
    private val IRC = Regex("""(\bIRC: )(?!«)([^\n]+)""")

    private val NAME_FIRST = Regex(
        """((?<=: ))(?!«)([^\n]+?)(?= (?:ressemble à un leecher|démarrera |a changé depuis son hachage|présente une autre clé que|s'est déconnecté pendant son slot|coupé en plein téléchargement))""",
    )

    /** What libtorrent says starts with the torrent's name. */
    private val ALERT = Regex(
        """(\bBitTorrent(?: trackers| pairs| disque)?: )(?!«)([^\n]+?)(?= \((?:https?|udp|wss?)://| peer \[| hash for piece|: (?:performance|fast resume)| (?:checked|paused|resumed|torrent deletion failed|moved storage)\b| storage move| file \d)""",
    )
}
