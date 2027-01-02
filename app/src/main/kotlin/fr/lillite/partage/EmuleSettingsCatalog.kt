package fr.lillite.partage

import fr.lillite.partage.core.i18n.Texts
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import java.util.concurrent.ConcurrentHashMap

/**
 * EM-33: every eMule setting, for people. For each field of [EmuleSettings]: its label (the
 * title of its line in Réglages › eMule when it has one), a help text in plain words, and
 * whether « Réglages recommandés » (EM-30) may change it:
 *
 * - [Kind.TECHNICAL]: a value that decides speed, load or robustness; the recommended one is
 *   the value of the automatic profile on this phone (EM-1), itself the factory value at its
 *   maximum (maintainer's rule, 9 Dec. 2026).
 * - [Kind.PERSONAL]: a choice of the user (folders, ports, identity, lists, privacy, VPN, mobile
 *   data plan, messaging); never changed by the button.
 * - [Kind.INTERNAL]: kept by the app itself (dates, counters, migrations); never shown.
 *
 * A test fails when a field of [EmuleSettings] has no entry here. Plain Kotlin, tested on the JVM.
 * `.github/scripts/reglages.py` reads the `s(...)` lines below for docs/REGLAGES.md (EM-36).
 */
object EmuleSettingsCatalog {
    enum class Kind(val label: String) { TECHNICAL("technique"), PERSONAL("personnel"), INTERNAL("interne") }

    class Entry(
        val key: String,
        val kind: Kind,
        val label: String,
        val help: String,
        /** Labels of an Int choice (0, 1, 2…), or null. */
        val choices: List<String>? = null,
        /** Unit shown after a number. */
        val unit: String = "",
        /** What 0 means for a number (« Sans limite », « Automatique »…), or null. */
        val zero: String? = null,
        /** Title of the line in Réglages › eMule that shows this setting, when it differs from [label]. */
        val screen: String = label,
    ) {
        // lot L3: what the screens show, in the app's language; the French above stays the reference
        // (reglages.py, the search index, [forScreen] and [Change] read it)

        /** [label] in the app's language. */
        val shownLabel: String get() = EmuleCatalogTexts.of("$key.label") ?: label

        /** [help] in the app's language. */
        val shownHelp: String get() = EmuleCatalogTexts.of("$key.help") ?: help

        /** [choices] in the app's language. */
        val shownChoices: List<String>? get() = choices?.mapIndexed { i, c -> EmuleCatalogTexts.of("$key.choice.$i") ?: c }

        /** [zero] in the app's language. */
        val shownZero: String? get() = zero?.let { EmuleCatalogTexts.of("$key.zero") ?: it }

        /** [unit] in the app's language. */
        val shownUnit: String get() = if (unit.isEmpty()) "" else EmuleCatalogTexts.of("unit." + unit.trim()) ?: unit
    }

    private const val T = 0
    private const val P = 1
    private const val I = 2

    private val list = mutableListOf<Entry>()

    private fun s(key: String, kind: Int, label: String, help: String, choices: List<String>? = null, unit: String = "", zero: String? = null, screen: String = label) {
        list += Entry(key, Kind.entries[kind], label, help, choices, unit, zero, screen)
    }

    private const val KIB = " Ko/s"
    private const val NO_LIMIT = "Sans limite"

    init {
        // ---- Connection ----
        s(
            "onMobile", P, "eMule en données mobiles",
            "eMule tourne aussi en 4G/5G. En données mobiles l'opérateur partage presque toujours ton adresse avec d'autres abonnés (CGNAT) : tu auras une ID basse, ce n'est pas grave, tu télécharges quand même. Consomme du forfait.",
        )
        s(
            "tcpPort", P, "Port TCP",
            "La porte par laquelle les autres clients et les serveurs te contactent. Choisie au hasard au premier démarrage puis gardée, pour qu'une redirection faite sur ta box reste valable.",
            zero = "Choisi au premier démarrage",
        )
        s("udpPort", P, "Port UDP", "Sert à Kad, aux sources UDP et à la recherche globale. 0 : le port TCP + 10.", zero = "TCP + 10")
        s("portMapping", T, "Ouvrir les ports sur la box", "L'appli demande à ta box (UPnP, NAT-PMP ou PCP) de laisser entrer les autres clients : c'est ce qui donne l'ID haute, donc plus de sources. Sans effet en données mobiles (CGNAT).")
        s("mapPcp", T, "Méthode PCP", "Le langage le plus récent pour demander un port à la box (RFC 6887). À couper seulement si ta box se comporte mal avec.", screen = "Méthodes d'ouverture")
        s("mapNatPmp", T, "Méthode NAT-PMP", "Le langage des box Apple et de nombreux routeurs (RFC 6886). Un « oui » NAT-PMP est vérifié par UPnP quand la box le permet.", screen = "Méthodes d'ouverture")
        s("mapUpnp", T, "Méthode UPnP", "Le langage le plus répandu (UPnP IGD). Sert aussi à vérifier que la box a vraiment créé la règle.", screen = "Méthodes d'ouverture")
        s(
            "portLeaseMinutes", T, "Durée du bail des ports",
            "Combien de temps la box garde un port ouvert sans nouvelle demande. L'appli le redemande à mi-parcours, et la box le referme seule si le téléphone s'en va.",
            choices = null, unit = " min",
        )
        s("portCheck", T, "Vérifier les ports toutes les 10 min", "L'appli demande à la box si elle garde bien les ports ouverts (une petite requête locale par port) et les rouvre si elle les a oubliés, par exemple après un redémarrage.")
        s(
            "portConflictMove", T, "Changer de port en cas de conflit",
            "Si la box redirige déjà le port vers un autre appareil, l'appli prend le port public libre suivant (jusqu'à 10) et l'annonce aux serveurs et à Kad. Une ancienne règle de ce téléphone est simplement remplacée.",
        )
        s(
            "portBusyNext", T, "Changer de port s'il est pris sur le téléphone",
            "Si une autre appli écoute déjà sur le port TCP ou UDP d'eMule, eMule prend le port libre suivant (jusqu'à 10), l'annonce et le garde. Jamais pour les ports d'un VPN.",
        )
        s(
            "serverKeepAlive", T, "Maintien en vie du lien serveur",
            "Le système vérifie de lui-même que le lien avec le serveur est vivant (au bout de longues minutes de silence). Le contrôle du serveur chaque minute, toujours actif, voit un lien coupé en 90 s au plus et eMule passe au serveur suivant.",
        )
        s(
            "socketBufferKb", T, "Tampons des connexions",
            "Mémoire d'envoi et de réception de chaque connexion. « Système » laisse Android l'ajuster tout seul, ce qui est le plus rapide dans presque tous les cas ; une taille fixe peut aider sur une box très lointaine.",
            choices = null, unit = " Kio", zero = "Système",
        )
        s(
            "networkMode", P, "Réseau utilisé",
            "Sur quels réseaux eMule tourne : Wi-Fi et données mobiles (si autorisées au-dessus), Wi-Fi seulement, ou données mobiles seulement.",
            choices = listOf("Wi-Fi et données mobiles", "Wi-Fi seulement", "Données mobiles seulement"),
        )
        s(
            "maxConnections", T, "Connexions max.",
            "Nombre de connexions ouvertes en même temps, vers les sources, les serveurs et Kad. Plus il y en a, plus de sources travaillent à la fois. " +
                "Seul vrai garde-fou : la mémoire du téléphone et le routeur de l'opérateur. Aucune source n'est perdue au-delà : elle attend son tour.",
        )
        s("newConnectionsPer5s", T, "Nouvelles connexions par 5 s", "Vitesse à laquelle eMule ouvre de nouvelles connexions. Trop d'un coup peut saturer une vieille box ; 100 convient aux box et téléphones récents (eMule : 20).")
        s("halfOpen", T, "Connexions semi-ouvertes max.", "Connexions en cours d'ouverture à la fois (le client d'en face n'a pas encore répondu).")
        s("connectTimeout", T, "Délai d'ouverture d'une connexion", "Secondes d'attente avant d'abandonner un client qui ne répond pas.", unit = " s", screen = "Délais")
        s("idleTimeout", T, "Délai d'inactivité", "Secondes de silence avant de fermer une connexion qui ne sert plus.", unit = " s", screen = "Délais")
        // ---- Servers ----
        s("servers", T, "Connexion aux serveurs", "Se connecter aux serveurs eD2k : ils donnent des sources et des résultats de recherche. Désactivé, eMule n'utilise que Kad.")
        s("autoConnect", T, "Connexion automatique", "Se connecter à un serveur au démarrage et après une coupure, sans rien toucher.")
        s("favoritesOnly", P, "Serveurs favoris seulement", "N'utiliser que les serveurs marqués comme favoris (statiques). Utile seulement si tu as choisi tes serveurs toi-même.")
        s("secondaryWifi", T, "Serveurs secondaires en Wi-Fi", "Connexions en plus du serveur principal : plus de sources et des rappels d'ID basse par chacun. De 0 à 30, ou tous. Choix par serveur : onglet Serveurs.")
        s("secondaryMobile", T, "Serveurs secondaires en données mobiles", "Pareil en données mobiles, de 0 à 30 ou tous. Chaque connexion garde la radio un peu plus éveillée.")
        s("globalSearch", T, "Recherche globale UDP", "Chaque recherche interroge tous les serveurs connus, pas seulement celui où tu es connecté : beaucoup plus de résultats.")
        s("udpSources", T, "Sources UDP sur tous les serveurs", "Demande régulièrement les sources de tes fichiers à tous les serveurs de la liste, pas seulement au tien.")
        s("updateListOnStart", T, "Mise à jour de la liste au démarrage", "Télécharge une liste de serveurs à jour depuis les annuaires, au plus toutes les 6 heures. La liste livrée avec l'appli sert en attendant.")
        s("listUrls", P, "Annuaires de serveurs (server.met)", "Adresses d'où la liste des serveurs est mise à jour. Les adresses que tu ajoutes ou retires sont gardées.")
        s("offeredListUrls", I, "Annuaires déjà proposés", "Adresses par défaut déjà ajoutées à cette installation (une adresse que tu as retirée n'est pas remise).")
        s("lastListUpdate", I, "Dernière mise à jour de la liste", "Date de la dernière mise à jour de la liste des serveurs.")
        s("addAnnouncedServers", T, "Ajouter les serveurs annoncés", "Les serveurs connectés donnent l'adresse de leurs voisins ; ils rejoignent ta liste.")
        s(
            "addClientServers", T, "Ajouter les serveurs des autres clients",
            "Les clients qui te demandent un fichier disent sur quel serveur ils sont. Ce serveur rejoint ta liste, mis à l'écart tant qu'il n'est pas vérifié, " +
                "20 par heure au plus. Éteint par défaut : beaucoup de faux serveurs circulent ainsi, qui peuvent espionner tes recherches ou renvoyer de faux fichiers.",
        )
        s("maxServerFails", T, "Retirer un serveur mort après", "Un serveur qui ne répond plus ce nombre de fois de suite est retiré (0 : jamais). Tes serveurs statiques et ceux que tu as ajoutés restent.", unit = " échecs", zero = "Jamais")
        s("blockedServers", P, "Serveurs bloqués", "Serveurs que tu ne veux jamais contacter (nom ou adresse, * pour n'importe quoi).")
        s("showServerMessages", T, "Afficher les messages des serveurs", "Message de bienvenue et avertissements des serveurs, dans l'onglet Serveurs.")
        s("wifiFavorites", P, "Serveurs préférés en Wi-Fi", "Serveurs essayés en premier en Wi-Fi (choisis dans la liste des serveurs).")
        s("mobileFavorites", P, "Serveurs préférés en données mobiles", "Serveurs essayés en premier en données mobiles.")
        s("showRiskyServers", P, "Montrer les serveurs moins sûrs", "Les serveurs moins sûrs (faux serveurs connus, adresses saisies ou bloquées par le filtre IP) restent visibles dans l'onglet Serveurs ; l'appli ne s'y connecte jamais seule.")
        s("protectSharesOnRisky", P, "Ne pas publier mes partages sur les serveurs moins sûrs", "Même connecté à un serveur moins sûr que tu n'as pas choisi, la liste de tes fichiers partagés ne lui est jamais envoyée.")
        s("statusOfRiskyServers", P, "Demander le statut des serveurs moins sûrs", "Demande aussi aux serveurs moins sûrs leur nombre d'utilisateurs et de fichiers ; chaque demande leur donne ton adresse IP.")
        s("serversTable", P, "Serveurs en tableau", "L'onglet Serveurs montre un tableau triable (utilisateurs, fichiers, ping…) ; coupé, la liste de fiches.")
        // ---- Sharing and upload ----
        s("shareFolders", P, "Dossiers partagés", "Dossiers partagés en plus de tes téléchargements terminés (choisis avec le sélecteur d'Android ; l'appli n'y écrit rien).")
        s("shareSubfolders", P, "Sous-dossiers", "Partager aussi le contenu des sous-dossiers des dossiers partagés.")
        s("shareHeld", P, "Documents personnels gardés privés", "Dossiers partagés dont les documents personnels (papiers, mots de passe, photos…) ne sont pas partagés. Se choisit en ajoutant un dossier.")
        s("shareWhole", P, "Dossiers partagés en entier", "Dossiers dont tu as choisi de partager aussi les documents personnels.")
        s("shareExclude", P, "Fichiers exclus", "Modèles de noms jamais partagés (* et ?), en plus des fichiers temporaires toujours exclus.")
        s("shareIncomplete", P, "Partager les fichiers en cours", "Les parties déjà vérifiées d'un téléchargement sont envoyées aux autres, comme eMule : cela aide les fichiers rares à circuler.")
        s("hashOnlyCharging", P, "Hacher seulement sur chargeur", "Le calcul des empreintes lit chaque nouveau fichier partagé en entier ; activé, il attend que le téléphone soit branché.")
        s("recheckSharedDays", P, "Revérifier les fichiers partagés", "Jours entre deux vérifications du contenu d'un fichier partagé, un fichier à la fois et seulement sur chargeur. Un fichier abîmé est retiré du partage. 0 = jamais.")
        s("uploadEnabled", T, "Envoi activé", "Les autres peuvent télécharger chez toi. Envoyer te donne des crédits eMule : tu passes devant dans leurs files, donc tu télécharges plus vite.")
        s("uploadOnMobile", P, "Envoi en données mobiles", "Envoyer aussi en 4G/5G : plus de crédits, mais du forfait consommé.")
        s(
            "uploadLimitWifi", T, "Limite d'envoi en Wi-Fi",
            "Débit d'envoi maximal en Wi-Fi. Automatique : 80 % de la capacité mesurée de ta ligne, pour que ta connexion reste fluide.",
            unit = KIB, zero = NO_LIMIT, screen = "Limite d'envoi automatique en Wi-Fi",
        )
        s("lineDownKb", P, "Capacité de la ligne en réception", "Débit de ta ligne, si tu le connais. 0 : celui mesuré par le test de débit.", unit = KIB, zero = "Mesurée", screen = "Capacité de la ligne")
        s("lineUpKb", P, "Capacité de la ligne en envoi", "Débit d'envoi de ta ligne. 0 : celui mesuré.", unit = KIB, zero = "Mesurée", screen = "Capacité de la ligne")
        s("uploadLimitMobile", P, "Limite d'envoi en données mobiles", "Débit d'envoi maximal en 4G/5G, pour ménager ton forfait.", unit = KIB, zero = NO_LIMIT)
        s("downloadLimitWifi", P, "Limite de réception en Wi-Fi", "Débit de réception maximal en Wi-Fi.", unit = KIB, zero = NO_LIMIT)
        s("downloadLimitMobile", P, "Limite de réception en données mobiles", "Débit de réception maximal en 4G/5G, pour ménager ton forfait.", unit = KIB, zero = NO_LIMIT)
        s("crossLimits", T, "Limites croisées (1:3, 1:4)", "Règle d'eMule : avec un petit débit d'envoi, la réception est limitée à 3 ou 4 fois l'envoi. Coupé : ta réception n'est jamais freinée.")
        s("schedule", P, "Planificateur", "Tes règles horaires (débits, pause) : jour, heure et ce qui change.")
        s("speedSense", T, "Envoi adaptatif", "Baisse l'envoi quand la ligne sature (latence), pour que le reste de la maison garde une connexion fluide.", choices = listOf("Coupé", "Selon la latence (USS)", "Selon tout l'appareil (NAFC)"))
        s("pingTolerance", T, "Tolérance de latence", "Latence en plus de celle au calme que l'envoi adaptatif accepte.", unit = " ms")
        s("flags", T, "Drapeaux", "Le drapeau du pays devant chaque client et serveur, d'après une base locale (rien n'est envoyé).")
        s("pingHost", T, "Hôte mesuré par l'envoi adaptatif", "Adresse dont la latence est suivie, au-delà de ta box.")
        s("uploadSlots", T, "Slots d'envoi", "Clients servis en même temps. Automatique : la règle d'eMule, un slot de plus tant que chacun reçoit bien.", zero = "Automatique")
        s("maxQueue", T, "Taille de la file d'attente", "Clients qui peuvent attendre leur tour chez toi.", unit = " clients")
        s("uploadCompression", T, "Compression", "Envoie compressé quand le fichier s'y prête (textes, documents), jamais les vidéos ni les archives.")
        s("compressionLevel", T, "Niveau de compression", "1 : rapide, moins de batterie ; 9 : le plus compact. 6 est un bon compromis.")
        s("credits", T, "Crédits", "Ceux qui t'ont envoyé des données passent devant dans ta file : le système d'équité d'eMule.")
        // ---- Upload mods ----
        s("powerShare", P, "Fichiers en PowerShare", "Fichiers que tu as choisis pour être servis avant la file (dans Partagés).", screen = "Slots PowerShare")
        s("releaseFiles", P, "Fichiers en Release Bonus", "Fichiers que tu viens de publier : leurs demandeurs comptent double temps d'attente.")
        s("powerShareMaxCopies", T, "Arrêter le PowerShare après", "Le PowerShare d'un fichier s'arrête après ce nombre de copies complètes envoyées (0 : jamais).", unit = " copies", zero = "Jamais")
        s("spreadCredits", T, "Slot pour les nouveaux venus", "Toutes les 20 minutes, un slot va à quelqu'un qui n'a encore rien échangé avec toi : les crédits ne bloquent pas les débutants.")
        s("payBackFirst", T, "Rembourser d'abord (PayBackFirst)", "Ceux qui t'ont envoyé plus que tu ne leur as rendu passent avant les autres.")
        s("fairPlay", T, "Fair Play", "Un même fichier ne prend pas plus de la moitié des slots : les autres fichiers avancent aussi.")
        s("recycleSlowSlots", T, "Recycler les slots lents", "Un client qui reçoit moins de 1 Ko/s pendant une minute rend son slot à un plus rapide, en gardant sa place dans la file.")
        s("enforceRatio", T, "Imposer un ratio (Enforce Ratio)", "Ta réception est tenue à ce multiple de ton envoi (0 : jamais). Freine ton téléchargement, d'où l'arrêt par défaut.", zero = "Coupé")
        s("powerShareSlots", T, "Slots PowerShare", "Slots que les fichiers en PowerShare peuvent prendre.")
        s("sotn", T, "Share Only The Need (SOTN)", "Montre à chacun seulement les parties que les autres ont le moins : le fichier se diffuse plus vite. Utile surtout pour publier.")
        s("hideOvershares", T, "Cacher les parties trop envoyées", "Une partie déjà envoyée ce nombre de fois n'est plus proposée (0 : coupé). Utile surtout pour publier.", zero = "Coupé")
        s("pushSmallFiles", T, "Pousser les petits fichiers", "Les clients qui veulent un fichier de moins de 9,28 Mo passent devant.")
        s("pushRareFiles", T, "Pousser les fichiers rares", "Les clients d'un fichier que peu d'autres attendent passent devant.")
        s("maxOffered", T, "Fichiers publiés par serveur", "Nombre de tes fichiers annoncés à chaque serveur ; les serveurs refusent les listes trop longues.")
        // ---- Identity and security ----
        s("ipFilter", T, "Filtre IP", "Bloque les adresses des listes anti-espions (clients et sources).")
        s("ipFilterLevel", T, "Niveau du filtre", "Les plages de niveau inférieur sont bloquées (eMule : 127).")
        s("ipFilterUrl", P, "Adresse de la liste", "D'où la liste du filtre IP est téléchargée.")
        s("ipFilterAutoUpdate", T, "Mise à jour chaque semaine", "Télécharge la liste du filtre IP tous les 7 jours.")
        s("ipFilterLastUpdate", I, "Dernière mise à jour du filtre", "Date du dernier téléchargement de la liste.")
        s("filterServers", T, "Filtrer aussi les serveurs", "Les serveurs dont l'adresse est dans la liste ne sont jamais contactés.")
        s("secureIdent", T, "Identification sécurisée", "Prouve par signature qui est qui : personne ne peut voler les crédits que les autres t'ont donnés.")
        s(
            "obfuscation", T, "Obfuscation du protocole",
            "Chiffre les échanges pour que le fournisseur d'accès ne les reconnaisse pas. « Demandée » : chiffré avec ceux qui savent, en clair avec les autres, aucune source perdue.",
            choices = listOf("Coupée", "Acceptée", "Demandée", "Exigée"),
        )
        s("aich", T, "AICH (réparation des parties corrompues)", "Seuls les petits blocs abîmés sont retéléchargés au lieu de la partie entière.")
        s("corruptBanHours", T, "Bannir l'envoyeur de données corrompues", "Heures pendant lesquelles un client qui a envoyé des données fausses est ignoré (0 : jamais).", unit = " h", zero = "Jamais")
        s("antiLeech", T, "Détecter les leechers", "Refuse l'envoi aux mods de profiteurs connus et aux faux clients. Tu peux toujours télécharger chez eux.")
        s("antiLeechHours", T, "Durée du refus d'envoi", "Heures pendant lesquelles un profiteur détecté n'est pas servi.", unit = " h")
        s("antiLeechNames", P, "Noms et mods à bannir en plus", "Tes noms ou mods à refuser, en plus de la liste intégrée.")
        s("antiLeechCreditThieves", T, "Vol de crédits", "Plus d'envoi au client dont la clé d'identité contredit celle qu'on connaît.")
        s("antiLeechAggressive", T, "Clients agressifs", "Plus d'envoi à qui redemande un slot plus de 5 fois en 10 minutes.")
        s("antiLeechNickThief", T, "Voleurs de pseudo", "Plus d'envoi à qui prend ton pseudo.")
        s("antiLeechFakeMods", T, "Faux mods", "Plus d'envoi aux clients au nom truqué ou qui changent de mod à chaque connexion.")
        s("antiLeechSxAbuse", T, "Abus de l'échange de sources", "Plus d'envoi à qui demande des sources bien plus souvent qu'eMule.")
        s("antiLeechSdc", T, "Listes strictes SDC", "Listes anti-profiteurs des mods chinois, plus strictes : elles visent aussi des mods normaux ailleurs, d'où l'arrêt par défaut.")
        s("antiLeechListUrl", P, "Liste anti-leecher en ligne", "Adresse d'une liste de noms à refuser, mise à jour chaque semaine (vide : aucune).")
        s("antiLeechOnline", I, "Liste anti-leecher téléchargée", "Contenu de la liste en ligne au dernier téléchargement.")
        s("antiLeechListUpdated", I, "Dernière mise à jour de la liste anti-leecher", "Date du dernier téléchargement.")
        s("ipWhitelist", P, "Liste blanche", "Adresses jamais filtrées.")
        s("ipStaticBlock", P, "Filtre IP fixe", "Adresses toujours bloquées, en plus de la liste.")
        s("vpnGuardCountries", P, "VPN Guard", "eMule s'arrête tant que ton adresse publique est dans un de ces pays (ex. le tien : le VPN est tombé).")
        s("randomPort", P, "Port au hasard à chaque démarrage", "Un nouveau port à chaque lancement. Déconseillé si tu as redirigé un port sur ta box ou ton VPN.")
        s("lanCast", P, "LanCast (même Wi-Fi)", "Les autres téléphones avec Partage P2P sur ton Wi-Fi deviennent des sources. Coupé par défaut : cela annonce l'appli sur ton réseau local.")
        s("directoryShareIndex", P, "Partager mon index avec l'annuaire", "Les autres membres de l'annuaire peuvent chercher dans ton index local. Coupé par défaut.")
        s("directoryShareEd2kIndex", P, "Partager mon index eMule public avec l'annuaire", "Les membres qui le demandent reçoivent les fichiers vus par la moisson, jamais ceux de tes recherches. Coupé par défaut.")
        s("proxy", P, "Proxy SOCKS5", "Les connexions eMule sortantes passent par ce proxy (hôte:port ; vide : aucun).")
        s("proxyUser", P, "Identifiant du proxy", "Si le proxy en demande un.")
        s("proxyPassword", P, "Mot de passe du proxy", "Gardé sur le téléphone seulement.")
        // ---- Community ----
        s("showShared", P, "Qui peut voir mes fichiers partagés", "Qui peut afficher la liste de tes fichiers partagés.", choices = listOf("Personne", "Mes amis", "Tout le monde"))
        s("messages", P, "Messages", "Les autres clients peuvent t'écrire.")
        s("messagesFriendsOnly", P, "Amis seulement", "Seuls tes amis peuvent t'écrire.")
        s("chatCaptcha", P, "Captcha", "Un inconnu recopie quelques lettres avant que son premier message t'arrive.")
        s("ircEnabled", P, "Chat IRC", "Un onglet IRC dans eMule. Coupé par défaut.")
        s("ircServer", P, "Serveur IRC", "Serveur du chat IRC.")
        s("ircPort", P, "Port IRC", "Port du serveur IRC (souvent 6697 en TLS, 6667 sans).", screen = "Serveur IRC")
        s("ircTls", P, "Connexion chiffrée (TLS)", "Chiffre la connexion au serveur IRC.")
        s("ircNick", P, "Pseudo IRC", "Vide : ton pseudo eMule.")
        s("ircChannels", P, "Salons rejoints à la connexion", "Salons ouverts à chaque connexion.")
        s("ircShowJoins", P, "Arrivées et départs", "Affiche qui entre et sort des salons.")
        s("directoryEnabled", P, "Annuaire Partage P2P", "Ta fiche dans l'annuaire des utilisateurs de l'appli (inscription volontaire).")
        s("directoryPseudo", P, "Pseudo dans l'annuaire", "Le nom de ta fiche.")
        s("directoryShowFiles", P, "Nombre de fichiers sur ma fiche", "Ta fiche montre combien de fichiers tu partages.")
        s("directoryShowCountry", P, "Pays sur ma fiche", "Ta fiche montre ton pays.")
        s("directoryOpenList", P, "Liste de fichiers ouverte", "Les membres voient ta liste de fichiers sans te la demander.")
        s("spamFilter", P, "Filtre anti-spam", "Un inconnu à qui tu n'as pas répondu ne peut pas envoyer de lien, de mot de spam, ni plus de 3 messages par minute.")
        s("spamWords", P, "Mots de spam en plus", "Tes mots à filtrer, en plus de la liste intégrée.")
        s("readReceipts", P, "Accusés de lecture", "Tes correspondants Partage P2P voient « lu » quand tu ouvres leur message.")
        s("spamLearning", P, "Filtre qui apprend", "Chaque « C'est un spam » et « Pas un spam » lui apprend tes goûts. Rien ne quitte le téléphone.")
        s("spamTraps", P, "Pièges des spammeurs", "Lettres déguisées, caractères invisibles, liens raccourcis, même texte envoyé par plusieurs inconnus.")
        s("spamDays", P, "Garder le dossier Spam", "Jours pendant lesquels un message retenu est gardé.", unit = " j", zero = "Jusqu'à effacement")
        s("sharedSpamList", P, "Liste de spammeurs partagée", "Tes signalements sont publiés dans l'annuaire, et ceux des autres membres te protègent. Coupé par défaut.")
        s("spamDigest", P, "Résumé du dossier Spam", "Une notification par jour au plus s'il a reçu de nouveaux messages.")
        s("away", P, "Message d'absence", "Une réponse automatique, une fois par correspondant et par jour.")
        s("awayText", P, "Texte d'absence", "Le texte envoyé quand le message d'absence est actif.")
        s("autoAttachments", P, "Pièces jointes automatiques", "Les fichiers envoyés par un ami ou une personne de confiance se téléchargent seuls.")
        s("probeFriends", P, "Savoir quels amis sont en ligne", "Contacte tes amis toutes les 10 minutes pour afficher qui est connecté.")
        s("quickReplies", P, "Réponses rapides", "Réponses proposées au-dessus du champ de message.")
        s("directoryBio", P, "Présentation dans l'annuaire", "Quelques mots sur toi, sur ta fiche.")
        s("directoryInterests", P, "Centres d'intérêt", "Sur ta fiche de l'annuaire.")
        s("directoryRooms", P, "Salons de discussion", "Salons de l'annuaire que tu as rejoints.")
        s("directoryHidden", P, "Membres cachés", "Membres de l'annuaire que tu as masqués.")
        s("spamReports", P, "Spammeurs signalés", "Ceux que tu as signalés.")
        s("addPresets", P, "Préréglages d'ajout", "Tes préréglages pour les liens ed2k : catégorie, priorité, pause.")
        // ---- Notifications ----
        s("notifyFinished", P, "Téléchargement terminé", "Une notification à chaque fichier eMule fini.")
        s("notifyHighIdLost", P, "ID haute perdue", "Prévient quand tu passes en ID basse (port fermé ou VPN changé).")
        s("notifyServerLost", P, "Serveur perdu", "Prévient quand la connexion au serveur tombe.")
        s("notifyDiskLow", P, "Espace presque plein", "Prévient quand il reste peu de place pour les téléchargements.")
        // ---- VPN ----
        s("vpnOnly", P, "Lier eMule au VPN", "Toutes les connexions eMule passent par le VPN ; s'il tombe, eMule s'arrête aussitôt (aucune fuite).")
        s("vpnInterface", P, "Interface du VPN", "Nom de l'interface du VPN ; vide : le VPN actif, quel que soit son nom.")
        s("vpnForward", P, "Redirection de port du VPN", "Comment ton VPN ouvre un port vers toi.", choices = listOf("Aucune", "NAT-PMP (Proton…)", "Port fixe (AirVPN…)"))
        s("vpnGateway", P, "Passerelle NAT-PMP du VPN", "Adresse de la passerelle dans le VPN.")
        s("vpnFixedTcp", P, "Port redirigé (TCP)", "Le port que ton VPN redirige vers ce téléphone.", zero = "À indiquer")
        s("vpnFixedUdp", P, "Port redirigé (UDP)", "0 : le même que TCP.", zero = "Le même que TCP")
        s("vpnForwardFor", P, "Réseau qui reçoit le port du VPN", "Le VPN ne donne souvent qu'un port : eMule, BitTorrent ou le routeur I2P écoute dessus, les autres gardent leurs ports.", choices = listOf("eMule", "BitTorrent", "Routeur I2P"))
        // ---- Between Partage P2P apps ----
        s("linkIpv6", P, "Par IPv6", "Se connecter en IPv6 aux autres utilisateurs de l'appli quand les deux en ont une : pas de CGNAT en IPv6.")
        s("linkNatTraversal", P, "Traversée de NAT (UDP)", "Deux utilisateurs de l'appli en ID basse se joignent quand même, en perçant leur NAT ensemble.")
        s("linkNatPort", P, "Port UDP de la traversée", "0 : port TCP + 3.", zero = "Automatique")
        s("stunServers", P, "Serveurs STUN", "Serveurs qui disent à l'appli son adresse publique ; vide : ceux intégrés.")
        // ---- Kad ----
        s("kadPublish", P, "Publier mes fichiers dans Kad", "Tes fichiers sont trouvables par Kad : mots-clés, sources, notes.")
        s("kadServeBuddy", P, "Servir de buddy aux ID basses", "Quand ton port est ouvert, un client derrière un pare-feu peut passer par toi pour être rappelé.")
        s("kadMaxResults", T, "Réponses max. par recherche Kad", "0 : toutes les réponses sont gardées (eMule s'arrête à 300).", zero = "Toutes")
        s("kadParallel", T, "Recherches Kad simultanées", "Recherches Kad menées en même temps.")
        s("kadPerSubnet", T, "Contacts max. par sous-réseau /24", "Protège la table Kad contre l'empoisonnement (eMule : 2).")
        s("kadNodesUrls", P, "Amorçage : nodes.dat", "Adresses d'où l'appli prend des contacts Kad pour démarrer. La liste livrée avec l'appli sert en attendant.")
        s("kadHarvest", P, "Moisson Kad du Flux", "Une recherche Kad de mot fréquent toutes les 20 s au plus, pour remplir le Flux en direct (jamais plus de 3 par minute vers un même nœud, la limite d'eMule).")
        s(
            "serverHarvest", P, "Moisson des serveurs du Flux",
            "Une recherche de mot fréquent par minute au plus sur le serveur connecté, et une recherche UDP aux serveurs toutes les 3 min ; " +
                "arrêtée jusqu'au prochain lancement au premier refus d'un serveur.",
        )
        s("harvestMobile", P, "Moisson aussi en données mobiles", "Coupé : la moisson Kad et serveurs attend le Wi-Fi.")
        s(
            "harvestVariedWords", P, "Mots de moisson variés",
            "Les mots cherchés viennent aussi de l'index DHT, du Flux et des œuvres cherchées ; ceux qui apportent des fichiers nouveaux reviennent plus tôt.",
        )
        s(
            "harvestServerRound", P, "Un mot par serveur",
            "La recherche UDP de moisson demande un mot différent à chaque serveur. Chaque serveur reçoit toujours une recherche toutes les 3 min au plus.",
        )
        s(
            "harvestServerMore", P, "Pages suivantes du serveur",
            "La recherche de moisson sur le serveur connecté demande la page suivante de ses réponses, quatre au plus, au lieu d'un nouveau mot. Même rythme : une recherche par minute au plus.",
        )
        s(
            "harvestLanguageTour", P, "Toutes les langues dans la moisson",
            "Un mot de moisson sur trois vient de la table des langues (35 langues, chacune à son tour). Même rythme de recherche.",
        )
        s(
            "harvestLanguageBrake", P, "Freiner la langue dominante",
            "Les mots fréquents d'une langue qui dépasse 40 % de tes réponses comptent moins, pour que la moisson ne cherche pas surtout dans ta langue.",
        )
        s("harvestServers", P, "Serveurs moissonnés", "Tous par défaut. Sinon, seuls les serveurs cochés reçoivent les recherches de moisson ; tes recherches ne changent pas.")
        s("offeredNodesUrls", I, "Adresses nodes.dat déjà proposées", "Adresses par défaut déjà ajoutées à cette installation.")
        s("localIndex", T, "Index Kad local", "Garde sur le téléphone les réponses des recherches eMule et les fichiers de la moisson du Flux (serveurs, Kad) : une recherche les retrouve ensuite, même hors ligne. Jusqu'à 10 % de la place libre.")
        // ---- Downloads and sources ----
        s("maxActiveDownloads", T, "Téléchargements simultanés", "0 : tous en même temps, comme eMule.", zero = "Tous")
        s("addPaused", P, "Ajouter en pause", "Les nouveaux téléchargements attendent que tu les lances.")
        s("startNextInCategory", T, "Suivant de la même catégorie", "Quand un téléchargement finit, le prochain en file de sa catégorie démarre d'abord.")
        s("autoPriority", T, "Priorité automatique", "Haute quand le fichier a peu de sources, basse quand il en a beaucoup.")
        s("firstLastFirst", T, "Première et dernière parties d'abord", "L'aperçu des vidéos et des archives marche plus tôt.")
        s("ics", T, "Sélection intelligente des parties (ICS)", "Finit les parties une à une, les plus rares d'abord : le fichier se complète plus sûrement.")
        s("a4afMode", T, "Sources partagées entre fichiers (A4AF)", "Une source qui a plusieurs de tes fichiers sert celui qui en a le plus besoin.", choices = listOf("Automatique", "Le plus rare", "Manuel"))
        s("maxSourcesPerFile", T, "Sources max. par fichier", "0 : illimité. Une source refusée peut être la seule à avoir un fichier rare.", zero = "Illimité")
        s("maxSourcesTotal", T, "Sources max. en tout", "0 : illimité.", zero = "Illimité")
        s("autoHardLimit", T, "Limite automatique", "Avec un total limité seulement : partage la limite entre les téléchargements.")
        s("sourceExchange", T, "Échange de sources", "Demande aux autres clients les sources qu'ils connaissent, et répond aux leurs : beaucoup plus de sources.")
        s("lanSources", T, "Sources du réseau local", "Accepte les adresses privées reçues par échange ; utile seulement avec d'autres clients chez toi.")
        s("dropNoNeededMinutes", T, "Abandon des sources inutiles", "Minutes sans partie utile avant de lâcher une source (0 : jamais, une source rare peut en avoir plus tard).", unit = " min", zero = "Jamais")
        s("dropFullQueue", T, "Abandonner si leur file est pleine", "Déconseillé : une source rare peut rouvrir sa file plus tard.")
        s("dropRankAbove", T, "Abandonner au-delà du rang", "0 : jamais.", zero = "Jamais", screen = "Abandon des sources inutiles")
        s("saveSources", T, "Garder les sources entre deux lancements", "Les fichiers rares repartent sans attendre.")
        s("savedSourcesPerFile", T, "Sources gardées par fichier", "Sources les plus récentes gardées entre deux lancements.", screen = "Garder les sources entre deux lancements")
        s("finishedFolder", P, "Copier aussi les fichiers terminés dans…", "Dossier choisi avec le sélecteur ; vide : Téléchargements/eMule de l'appli.")
        // ---- Rates ----
        s("uploadLimitRoaming", P, "Limite d'envoi en itinérance", "Débit d'envoi à l'étranger, pour éviter les frais.", unit = KIB, zero = NO_LIMIT, screen = "Limites en itinérance")
        s("downloadLimitRoaming", P, "Limite de réception en itinérance", "Débit de réception à l'étranger.", unit = KIB, zero = NO_LIMIT, screen = "Limites en itinérance")
        s("altRates", P, "Débits alternatifs", "Une part des débits normaux, à basculer d'un appui sur la notification.")
        s("altPercent", P, "Part des débits alternatifs", "Pourcentage des limites quand les débits alternatifs sont actifs.", unit = " %")
        // ---- Mobile data and battery ----
        s("mobileQuotaMb", P, "Quota de données mobiles", "eMule se met en pause au-delà de ce volume par mois (0 : aucun quota).", unit = " Mo", zero = "Aucun")
        s("heatPause", T, "Pause si le téléphone chauffe", "eMule s'arrête quand Android dit que le téléphone chauffe trop, et repart une fois refroidi.")
        // ---- Files and storage ----
        s("reserveSpace", T, "Réserver l'espace à l'ajout", "Toute la taille est prise sur le disque dès l'ajout : pas de disque plein en cours de route, mais la place est prise tout de suite.")
        s("minFreeMb", T, "Espace libre minimal", "Les téléchargements se mettent en pause en dessous, et repartent seuls.", unit = " Mo", zero = "Jamais de pause")
        s("partMetMinutes", T, "Sauvegarde des .part.met", "L'état des téléchargements est enregistré à cet intervalle, avec une copie de secours.", unit = " min")
        // ---- Advanced ----
        s("diskBufferMb", T, "Tampon d'écriture disque", "Moins d'écritures, plus de mémoire.", unit = " Mo")
        s("udpPacketSize", T, "Taille max. des paquets UDP", "Baisse-la seulement si ta connexion a un petit MTU.", unit = " octets")
        s("serverSourcesMinutes", T, "Demande de sources aux serveurs", "Intervalle par fichier (jamais moins de 14 : règle d'eMule, sinon les serveurs bannissent).", unit = " min")
        s("clientSourcesMinutes", T, "Échange de sources avec un client", "Intervalle par client (jamais moins de 40 : règle d'eMule).", unit = " min")
        s("nickname", P, "Pseudo affiché", "Le nom que voient les autres clients.")
        s("modShown", P, "Mod affiché aux autres clients", "Nom du mod annoncé aux autres clients.")
        // ---- Profile and display ----
        s("profile", T, "Profil", "Le profil appliqué. Automatique : choisi pour ce téléphone et ce réseau.")
        s("profileAuto", T, "Profil automatique", "Le profil suit le téléphone et le réseau tant que tu ne choisis rien toi-même.")
        s("profileAutoChecked", I, "Profil automatique vérifié", "Une ancienne installation a été examinée une fois.")
        s("expert", P, "Mode expert", "Montre tous les réglages ; sinon seulement l'essentiel.")
        s("limitsRev", I, "Révision des limites", "Migrations des valeurs par défaut déjà appliquées.")
    }

    val entries: List<Entry> = list.toList()
    private val byKey = entries.associateBy { it.key }

    fun entry(key: String): Entry? = byKey[key]

    /** Entries shown on the line titled [title] in Réglages › eMule (EM-34). */
    fun forScreen(title: String): List<Entry> = entries.filter { it.screen == title && it.kind != Kind.INTERNAL }

    private val json = Json { encodeDefaults = true; ignoreUnknownKeys = true }

    private fun obj(e: EmuleSettings): JsonObject = json.encodeToJsonElement(EmuleSettings.serializer(), e).jsonObject

    /** The recommended settings: [current] with every technical value from [choice] (EM-30). */
    fun recommended(current: EmuleSettings, choice: EmuleAuto.Choice): EmuleSettings {
        val rec = obj(EmuleAuto.applyAuto(choice.profile, EmuleSettings()).copy(profileAuto = true))
        val cur = obj(current)
        val merged = cur.mapValues { (k, v) -> if (byKey[k]?.kind == Kind.TECHNICAL) rec[k] ?: v else v }
        return json.decodeFromJsonElement(EmuleSettings.serializer(), JsonObject(merged)).copy(profileAutoChecked = true)
    }

    /** One line of « Ce qui va changer » (EM-31). */
    data class Change(val key: String, val label: String, val before: String, val after: String)

    /** What going from [before] to [after] changes, in the order of the screen (EM-31). */
    fun changes(before: EmuleSettings, after: EmuleSettings): List<Change> {
        val a = obj(before)
        val b = obj(after)
        return entries.filter { it.kind != Kind.INTERNAL && a[it.key] != b[it.key] }.map { e ->
            Change(e.key, e.label, ValueText.show(e, a[e.key]), ValueText.show(e, b[e.key]))
        }
    }

    /** True when [key] of [e] differs from the recommended value (EM-35). */
    fun differs(key: String, e: EmuleSettings, recommended: EmuleSettings): Boolean =
        byKey[key]?.kind == Kind.TECHNICAL && obj(e)[key] != obj(recommended)[key]

    /** Technical settings of [e] that differ from [recommended] (EM-35), computed once for a screen. */
    fun differing(e: EmuleSettings, recommended: EmuleSettings): Set<String> {
        val a = obj(e)
        val b = obj(recommended)
        return entries.filter { it.kind == Kind.TECHNICAL && a[it.key] != b[it.key] }.map { it.key }.toSet()
    }

    /** OA-42: [e] with [key] alone back to its value in [recommended] (« Revenir au défaut »). */
    fun revert(key: String, e: EmuleSettings, recommended: EmuleSettings): EmuleSettings {
        val v = obj(recommended)[key] ?: return e
        val merged = JsonObject(obj(e).toMutableMap().apply { put(key, v) })
        return json.decodeFromJsonElement(EmuleSettings.serializer(), merged)
    }

    /** The value of [key] in [e], as the screens show it. */
    fun value(key: String, e: EmuleSettings): String = byKey[key]?.let { ValueText.show(it, obj(e)[key]) } ?: ""

    /** The values of [e] read with one encoding for many keys (OA-31: the lines of one search). */
    fun values(e: EmuleSettings): (String) -> String {
        val o = obj(e)
        return { key -> byKey[key]?.let { ValueText.show(it, o[key]) } ?: "" }
    }
}

/** How the screens write a setting's value. */
private object ValueText {
    fun show(entry: EmuleSettingsCatalog.Entry, v: JsonElement?): String = when (v) {
        null, JsonNull -> "—"
        is JsonArray -> showList(v)
        is JsonObject -> EmuleCatalogTexts.of("value.items")?.replace("%1\$s", v.size.toString()) ?: "${v.size} élément(s)"
        is JsonPrimitive -> showPrimitive(entry, v)
    }

    private fun showList(v: JsonArray): String {
        if (v.isEmpty()) return EmuleCatalogTexts.of("value.none") ?: "Aucun"
        val all = v.joinToString(", ") { (it as? JsonPrimitive)?.content ?: it.toString() }
        return if (all.length > 80) all.take(77) + "…" else all
    }

    private fun showPrimitive(entry: EmuleSettingsCatalog.Entry, v: JsonPrimitive): String {
        val b = v.booleanOrNull.takeIf { !v.isString }
        val n = v.longOrNull.takeIf { !v.isString }
        return when {
            b != null -> if (b) EmuleCatalogTexts.of("value.on") ?: "Activé" else EmuleCatalogTexts.of("value.off") ?: "Désactivé"
            entry.key == "uploadLimitWifi" && v.intOrNull == AUTO_LIMIT -> EmuleCatalogTexts.of("value.automatic") ?: "Automatique"
            n != null -> showNumber(entry, n)
            else -> showText(entry, v.content)
        }
    }

    private fun showNumber(entry: EmuleSettingsCatalog.Entry, n: Long): String = when {
        entry.choices != null -> entry.shownChoices.orEmpty().getOrElse(n.toInt()) { n.toString() }
        n == 0L && entry.zero != null -> entry.shownZero ?: entry.zero
        else -> "$n${entry.shownUnit}"
    }

    private fun showText(entry: EmuleSettingsCatalog.Entry, text: String): String = when (entry.key) {
        "profile" -> EmuleProfile.of(text).shownLabel
        "proxyPassword" -> if (text.isEmpty()) EmuleCatalogTexts.of("value.none") ?: "Aucun" else "••••••"
        else -> text.ifEmpty { "—" }
    }
}

/**
 * Lot L3: the English of this catalogue, in `emule-reglages_en.properties` (resources of the app,
 * read on the JVM too). Null in French, or for a key the table does not have: the caller then shows its French.
 */
internal object EmuleCatalogTexts {
    const val PATH = "/fr/lillite/partage/i18n/emule-reglages"

    private val tables = ConcurrentHashMap<String, Map<String, String>>()

    /** The table of [language] (empty for French and for a language without a file). */
    fun table(language: String): Map<String, String> =
        if (language == Texts.BASE) emptyMap() else tables.getOrPut(language) { Texts.moduleTable(PATH, language) }

    /** The text of [key] in the engines' language, which the app sets from the user's choice. */
    fun of(key: String): String? = table(Texts.language)[key]
}
