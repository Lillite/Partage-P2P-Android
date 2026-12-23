# PP-08 : API compatible qBittorrent, écarts connus

*English version: [PP-08-api-qbittorrent.en.md](PP-08-api-qbittorrent.en.md).*

- **Statut** : en service avec l'interface web (Réglages › Interface web), lot 4a (LE-14 à LE-26).
- **Code** : `net-bittorrent/…/bittorrent/qbtapi/` (routes), `net-bittorrent/…/bittorrent/web/` (serveur,
  sessions, TLS), `app/…/qbt/` (liens avec la recherche, le RSS et les réglages de l'appli).
- **Tests** : `QbtPureTest`, `QbtApiEngineTest`, `QbtSearchJobsTest`, `QbtRssBridgeTest`, `WebServerTest`,
  `QbtApiInteropTest` (pilotage réel par [qbittorrent-api](https://github.com/rmartin16/qbittorrent-api) 2026.11.0,
  job d'interopérabilité « qbittorrent-api »).

Partage P2P répond sous `/api/v2/` à l'API web de qBittorrent 5.3.1 (Web API 2.16.2), pour que les
applications qui pilotent qBittorrent (Sonarr, Radarr, nzb360, LunaSea, extensions de navigateur, scripts
qbittorrent-api) pilotent aussi le téléphone. La référence est le
[changelog de la Web API](https://github.com/qbittorrent/qBittorrent/blob/master/WebAPI_Changelog.md) et les
sources de qBittorrent. Ce document ne liste que ce qui diffère ; tout le reste se comporte comme qBittorrent.

## Versions annoncées

| Méthode | Réponse | Pourquoi |
|---|---|---|
| `app/webapiVersion` | `2.16.2` | Les clients choisissent leurs appels d'après ce numéro. |
| `app/version` | `v` + version de Partage P2P | Ne pas se faire passer pour une version de qBittorrent qui n'existe pas. |
| `app/buildInfo` | version de libtorrent, plateforme `android`, 64 bits ; Qt, Boost, OpenSSL et zlib vides | Information exacte : l'appli n'embarque pas Qt. |

## Connexion et droits

- Comme qBittorrent : `auth/login` répond 200 « Ok. », 401 « Fails. », 403 pendant un blocage ; sans session,
  `/api/v2/` répond 403. Basic (2.15.0) est refusé quand le code à usage unique est actif.
- **En plus** : clé d'API en lecture seule, et trois façons de la donner (`Authorization: Bearer`,
  `X-Api-Key`, paramètre `apikey`). `app/rotateAPIKey` et `app/deleteAPIKey` ne touchent que la clé créée
  par l'API ; les clés créées dans l'appli restent.
- **En plus** : compte invité en lecture seule.
- Une adresse hors des réseaux autorisés voit sa connexion coupée avant toute lecture. Par défaut : réseaux locaux,
  boucle locale et `100.64.0.0/10` (réseaux privés virtuels de type Tailscale).
- Comme le `web_ui_domain_list` de qBittorrent, mais fermé par défaut : le nom d'hôte doit être une
  adresse IP, `localhost`, un nom `.local` ou un nom de la liste réglable (par défaut `*.lan`,
  `*.home.arpa`, `*.internal`, `*.ts.net`) ; sinon 421.
- **En plus** : un appelant en lecture seule ne voit aucun passkey (adresses réduites au schéma et à
  l'hôte, aimant réduit à son empreinte et son nom) ; `torrents/export` d'un torrent privé lui répond 403.
- HTTPS est **coupé par défaut** (qBittorrent aussi) : beaucoup de clients refusent un certificat
  auto-signé. Activé, la clé du certificat ne quitte jamais le Keystore Android.

## Écarts de comportement

| Domaine | qBittorrent | Partage P2P |
|---|---|---|
| `app/shutdown` | quitte le programme | arrête les transferts et le service ; l'appli reste ouverte |
| `app/setPreferences` | toutes les préférences | les préférences qui ont un réglage dans l'appli, enregistrées ; les autres sont ignorées et nommées au journal ; `app/preferences` les relit avec la valeur par défaut de qBittorrent |
| Chemins (`savepath`, `setLocation`, catégories, règles RSS, `save_path`, `sourcePath`) | chemins du disque | chemins du téléphone ; un chemin relatif part du dossier par défaut ; un chemin dans les données privées de l'appli répond 403 ; un nom de `renameFile` ou `renameFolder` qui sortirait du torrent répond 400 |
| `app/setPreferences` `save_path` | dossier par défaut | dossier BitTorrent de l'appli, enregistré |
| `rss/addFeed` sans `path` | flux nommé par son adresse | flux nommé par son site (« site (2) » si pris) |
| `rss/setFeedURL` | change l'adresse | change l'adresse ; un flux public qui reçoit une adresse à clé est scellé ; un flux de site connecté répond 409 |
| Dossiers RSS | dossiers réels | dossiers virtuels : un flux `A\B` est le flux `B` du dossier `A` ; un dossier vide est gardé dans l'appli |
| Adresse d'un flux RSS privé | adresse complète | jamais montrée : une référence scellée ou « privé:hôte » ; la clé du flux ne sort pas |
| `search/start` | extensions Python seulement | recherche fusionnée de l'appli (sites, Torznab, extensions Python du lot 3c) ; `plugins=all` ou `enabled` garde le choix de l'appli ; une source coupée n'est pas cherchée même si elle est nommée |
| `search/installPlugin` | adresse ou fichier | adresse HTTPS seulement, droit administrateur ; même vérification par l'extension Python que dans l'appli, origine « lien » notée |
| Torrent privé | — | toutes les règles de l'appli s'appliquent (aucune DHT, aucun échange de pairs, trackers d'origine seulement) |

## Erreurs

Les codes sont ceux de qBittorrent (400 paramètre manquant ou faux, 404 torrent ou méthode inconnue,
409 conflit, 415 fichier .torrent illisible). Une méthode inconnue répond 404 « Endpoint does not exist » à un appelant connecté
et laisse une ligne au journal ; sans session, 403 comme le reste de l'API.
Au-delà de 16 recherches de métadonnées en cours, `torrents/fetchMetadata` répond 429.
