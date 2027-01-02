# Fonctions par réseau et par écran

*English version: [FONCTIONS.en.md](FONCTIONS.en.md).*

Carte des fonctions telles qu'on les trouve dans l'appli. Pour l'origine de chaque fonction, son
état exact et la PR qui l'a livrée, chercher son identifiant dans [ORIGINES.md](ORIGINES.md) ; pour
chaque réglage et sa valeur par défaut, voir [REGLAGES.md](REGLAGES.md). Les familles
d'identifiants citées ici (ED, MOD, BT, BU, CF…) sont expliquées en tête d'ORIGINES.md.

## Onglets

La barre du bas montre de 1 à 5 pages, dans l'ordre choisi par l'utilisateur (Réglages ›
Application, batterie et stockage › Ordre des onglets et barre du bas), puis un bouton fixe
**Plus** qui ouvre toutes les autres pages. Par défaut : **Accueil**, **Flux**, **Torrents**,
**eMule**, la cinquième place étant gardée pour le prochain réseau ; **Recherche**, **Réglages**,
**Mes fichiers** et **Tous les transferts** sont derrière **Plus** ou ouverts par les cartes de
l'Accueil. L'onglet d'ouverture est réglable (Accueil par défaut). Chaque réseau a ses sous-onglets
**Outils** et **Réglages** (réglages rangés par familles : Profil, Connexion, Débits, Sécurité,
Automatisation, Avancé). La recherche universelle des Réglages trouve toute page et tout réglage
par son nom. Familles : BB, OA.

### Accueil

Cartes : Réseaux (état et démarrage d'eD2k, Kad, BitTorrent, I2P), Transferts en cours, Débits,
Messages, Tous les transferts, Mes fichiers, Espace libre. Familles : CF (lot S).

### Recherche

| Fonction | Où | Familles |
|---|---|---|
| Recherche unifiée simultanée : serveurs eD2k, Kad, sites publics, moteur Cardigann (définitions de Prowlarr et Jackett), indexeurs Torznab, index DHT local et partagé, bases de médias | champ de recherche | SE, RE, ED |
| Résultats fusionnés par contenu, marqués (déjà là, en partage, faux connu, suspect) | liste de résultats | ED, RE |
| Fenêtre « Sites » : publics, privés, autres ; filtre ; tout cocher | bouton Sites | RE |
| Pages à la demande, tri, masquer ce qui est déjà là, filtres enregistrés | barre de résultats | CF (lot R) |
| Fiche d'œuvre (film, série, anime) depuis les bases de médias | appui sur une œuvre | RE, CF |
| Recherche d'œuvre élargie (plus de bases, nouvel essai sans accents, article ou sous-titre) et recherche des fichiers sous tous les titres et toutes les langues de l'œuvre | Œuvres › fiche › « Titres cherchés ensemble » | OE |
| Langue de chaque titre d'une œuvre, puces « Langues de recherche » (Toutes, Aucune, VO, une par langue), langues par défaut réglables, fichiers dans ces langues seulement | Œuvres › fiche ; Œuvres › Bases de médias | OE |
| Recherche exacte activable à chaque recherche (suite exacte, tous les mots, même titre ; accents, majuscules), résultats écartés visibles sur place, filtre « Les noms doivent contenir » | puce « Exacte » ; Filtres | OE |
| Historique des recherches (supprimable, désactivable) | champ de recherche | RE |
| Recherches enregistrées, liste de souhaits et séries suivies | Recherche › Liste de souhaits | ED, CF |
| Recherche vocale, sélection multiple | barre de recherche | CF |

### Flux

Sous-onglets : **Tout**, **Alertes**, **Flux**, **Règles**.

| Fonction | Où | Familles |
|---|---|---|
| Liste unifiée et dédoublonnée de tout ce qui arrive (flux RSS torrent, nouveautés DHT, Kad et sites), recherche plein texte, filtres enregistrés en vues, tri, lu / non lu, favoris | Flux › Tout | FX |
| Fiche d'un élément et ses actions (télécharger, enregistrer ou partager le `.torrent`, chercher ailleurs) | appui sur un élément | FX, BU |
| Alertes « Me prévenir quand ça sort » | Flux › Alertes | FX |
| Flux (ajout avec détection et aperçu, dossiers, pause, OPML, santé), règles de téléchargement automatique (aperçu en direct, profils de qualité, quotas, journal des décisions ; coupées pour les flux privés) | Flux › Flux et Flux › Règles ; bouton « Gérer les flux et les règles » | FX, RE |

### Torrents

Sous-onglets : **Torrents**, **Pairs et envois**, **Statistiques**, **Journal**, **DHT**,
**Outils**, **Réglages**.

| Fonction | Où | Familles |
|---|---|---|
| Liste des torrents, filtres, actions groupées | onglet Torrents | BT, BU |
| Fiche d'un torrent : Infos, Fichiers, Pairs, Trackers, Pièces | appui sur un torrent | BT, BU |
| Ajout d'un magnet ou d'un `.torrent` (aperçu, choix des fichiers, préréglages) | partage vers l'appli, bouton Ajouter | BT, BU |
| Enregistrer ou partager le `.torrent`, copier le magnet | menu d'un torrent | BU |
| Création de torrents v1, v2, hybrides | Torrents › Outils › Créer un torrent | BT |
| Historique des téléchargements | onglet Torrents | BU |
| Trackers publics ajoutés automatiquement (catalogue), mis au repos s'ils échouent | Torrents › Outils › Trackers publics | T |
| Trackers privés : connexion pour la recherche seulement | Recherche › Sites › Comptes | RE |
| Flux RSS et téléchargement automatique (coupé pour les flux privés) | Flux › Gestion des flux et règles | RE, FX |
| Seedbox | Torrents › Outils › Seedbox | SB |
| Éditeur brut des réglages de libtorrent | Torrents › Réglages › Avancé › Éditeur brut libtorrent | BU |

### eMule

Sous-onglets : **Transferts**, **Partagés**, **Envois**, **Serveurs**, **Kad**, **Clients**,
**Statistiques**, puis **Outils** (état d'eMule, assistant) et **Réglages** (par familles).

| Fonction | Où | Familles |
|---|---|---|
| Téléchargements : sources, parties, priorités, catégories, notes et commentaires, contrôle des fichiers | Transferts | ED, MOD |
| Fichiers partagés : note et commentaire publiés (eD2k et Kad), priorités | Partagés | ED, MOD |
| File d'attente d'envoi, crédits, anti-leecher | Envois | ED, MOD |
| Liste des serveurs (simple et expert), connexion, recherche globale | Serveurs | ED, SE |
| Kad : état, contacts, pare-feu, buddy | Kad | ED |
| Clients rencontrés, notes privées, actions sur une source (message, fichiers, ami, bannir) | Clients | MOD |
| Messagerie (bulles, accusés, pièces jointes, file d'envoi), dossier Spam, blocages, amis | Clients › Messages, Spam, Amis ; carte Messages de l'Accueil | CF (lot M), MOD |
| Annuaire des utilisateurs de Partage P2P, salons | Clients › Annuaire Partage P2P | MOD, CF ; [PP-02](specs/PP-02-annuaire-kad.md) |
| Planificateur, vitesse réduite | Torrents › Réglages › Automatisation › Vitesse réduite et planificateur | MOD |
| Chat IRC (coupé par défaut) | sous-onglet IRC une fois activé | MOD |
| Statistiques et graphiques | Statistiques | ED, MOD |

### Réglages

Tous les réseaux (chaque réseau et sous-réseau : BitTorrent, I2P et le routeur i2pd, eMule, Kad, IRC, annuaire…, activé ou non, son état réel et un test pour chacun, famille RX), Profil BitTorrent, Réseaux et sources, eMule, Fichiers terminés, Trackers publics et privés, Filtre
IP et pairs bannis, Flux RSS, Liste de souhaits et séries, Seedbox, Créer un torrent, Empreintes
d'un fichier, Mes fichiers, Tous les transferts, Place occupée, Corbeille, Sauvegarde,
Statistiques, Application, batterie et stockage (thème, onglet d'ouverture, ordre des onglets,
optimisation de la batterie), Centre de santé (un tableau de l'état de chaque réseau, des ports, du VPN, de l'espace,
de la batterie et des autorisations, « Tout réparer », et sa partie Diagnostic : Garder l'appli active, Mesurer la vitesse (stockage, connexion et BitTorrent comparés), Journal, plantages et rapports, une seule page :
fichier de diagnostic au contenu choisi, enregistré dans Téléchargements ou partagé, rapports de
plantage, santé de l'appli, signalement de bug, journal en direct), Mises à jour, Nouveautés, Aide et glossaire, Origines,
projets et licences (lue depuis [ORIGINES.md](ORIGINES.md) et [PROJETS.md](PROJETS.md) copiés dans
l'appli à la compilation), Revoir l'assistant de démarrage.

## Fonctions transversales

| Domaine | Fonctions | Familles |
|---|---|---|
| Fichiers terminés | nettoyage des noms, rangement, extraction d'archives (zip, 7z, tar…), RAR chiffrés par l'extension séparée, contrôle de danger, VirusTotal (coupé par défaut), corbeille cachée jamais partagée | CF (lot F) |
| Notifications et Android | notifications par téléchargement, heures calmes, tuiles rapides, raccourcis, widgets, démarrage au boot, service de premier plan | CF (lot N) |
| Diagnostic | journal structuré, plantages natifs et ANR, anomalies, rapport nettoyé envoyé avec accord, page unique et fichier au contenu choisi | JR, JD |
| Mises à jour | vérification des releases GitHub, signature vérifiée, notes affichées | CF (lot N) |
| Entre utilisateurs de l'appli | reconnaissance, IPv6, traversée de NAT, réseau local, index partagé | [specs](specs/README.md) |
