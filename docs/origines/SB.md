# Famille SB de docs/ORIGINES.md

Cahier de l'envoi vers une seedbox (numérotation SB créée ici) (accepté d'avance le 9 déc. 2026).

| ID | Fonction | Source citée | eMule | BitTorrent | Outils | Protocoles | Code | Mélange | Licence | Statut |
|---|---|---|---|---|---|---|---|---|---|---|
| SB-1 |Envoyer à ma seedbox : qBittorrent 4.1 à 5.2+ (WebUI API, clé qbt_) | qBittorrent | — | qBittorrent | — | — | search/seedbox + app (SeedboxStore, KeystoreSealer) | — | Réimplémentation | Fait, PR 37 |
| SB-2 |Envoyer à ma seedbox : Transmission 2.x à 4.x (RPC, jeton 409) | Transmission | — | Transmission | — | — | search/seedbox + app (SeedboxStore, KeystoreSealer) | — | Réimplémentation | Fait, PR 37 |
| SB-3 |Envoyer à ma seedbox : Deluge 2.x (JSON-RPC de l'interface web) | Deluge | — | Deluge | — | JSON-RPC | search/seedbox + app (SeedboxStore, KeystoreSealer) | — | Réimplémentation | Fait, PR 37 |
| SB-4 |Envoyer à ma seedbox : rTorrent / ruTorrent (XML-RPC) | rTorrent, ruTorrent | — | rTorrent, ruTorrent | — | XML-RPC | search/seedbox + app (SeedboxStore, KeystoreSealer) | Combine : rTorrent + ruTorrent | Réimplémentation | Prévu, lot 2 seedbox |
| SB-5 |Envoyer à ma seedbox : Flood | Flood | — | Flood | — | — | search/seedbox + app (SeedboxStore, KeystoreSealer) | — | Réimplémentation | Prévu, lot 2 seedbox |
| SB-6 |Envoyer à ma seedbox : aria2 (JSON-RPC) | aria2 | — | aria2 | — | JSON-RPC | search/seedbox + app (SeedboxStore, KeystoreSealer) | — | Réimplémentation | Prévu, lot 2 seedbox |
| SB-7 |Envoyer à ma seedbox : Synology Download Station (API Web) | Synology Download Station | — | — | Synology Download Station | — | search/seedbox + app (SeedboxStore, KeystoreSealer) | — | Réimplémentation | Prévu, lot 2 seedbox |
