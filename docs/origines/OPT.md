# Famille OPT de docs/ORIGINES.md

Étude des moteurs BitTorrent : optimisations OPT-1 à OPT-11, mesurées (9 déc. 2026).

| ID | Fonction | Source citée | eMule | BitTorrent | Outils | Protocoles | Code | Mélange | Licence | Statut |
|---|---|---|---|---|---|---|---|---|---|---|
| OPT-1 |Réagir au passage Wi-Fi / données mobiles : sockets rouverts, réannonce immédiate (ConnectivityManager → reopen_network_sockets) | Transmission, BiglyBT, µTorrent | — | Transmission, BiglyBT, µTorrent | — | — | net-bittorrent + libtorrent 2.1.3 | Combine : Transmission + BiglyBT + µTorrent | Réimplémentation | Fait, PR 20 (RestartTest) |
| OPT-2 |Premiers et derniers morceaux d'abord pour l'aperçu | qBittorrent, aria2, eMule (notre eMule l'avait) | eMule | qBittorrent, aria2 | — | — | net-bittorrent + libtorrent 2.1.3 | Combine : eMule + qBittorrent + aria2 | Réimplémentation | Fait, PR 20 (FirstLastTest) |
| OPT-3 |Limite d'envoi automatique selon la latence (pings DHT réels) | BiglyBT (AutoSpeed), µTorrent, Tixati | — | BiglyBT, µTorrent, Tixati | — | DHT | net-bittorrent + libtorrent 2.1.3 | Combine : BiglyBT + µTorrent + Tixati | Réimplémentation | Fait, PR 20 (AutoUploadTest) : délai 2 041 ms → 42 ms sur ligne simulée |
| OPT-4 |Réglage du disque selon le téléphone : un fil de vérification par cœur | qBittorrent, rqbit | — | qBittorrent, rqbit | — | — | net-bittorrent + libtorrent 2.1.3 | Combine : qBittorrent + rqbit | Réimplémentation | Fait, PR 20 : 1 065 → 1 399-1 834 Mo/s |
| OPT-5 |Compilation optimisée : LTO, suppression du code mort, SHA ARMv8 vérifié | Transmission, rqbit | — | Transmission, rqbit | — | — | net-bittorrent + libtorrent 2.1.3 | Combine : Transmission + rqbit | Réimplémentation | Fait, PR 20 : bibliothèque 16 % plus petite |
| OPT-6 |Démarrage rapide : contact immédiat de tous les pairs connus (torrentConnectBoost) | rqbit, anacrolix | — | anacrolix, rqbit | — | — | net-bittorrent + libtorrent 2.1.3 | Combine : anacrolix + rqbit | Réimplémentation | Fait, PR 20 : premières données 3,4 s → 1,0 s |
| OPT-7 |uTP : tampon de réception UDP d'au moins 2 Mo (correctif libtorrent 0001) | Transmission (libutp), µTorrent | — | Transmission, µTorrent | — | uTP | net-bittorrent + libtorrent 2.1.3 (correctif 0001) | Combine : Transmission + µTorrent | Correctif à libtorrent (BSD-3-Clause), dans native/patches | Fait, PR 20 : 89 → 800 Mbit/s |
| OPT-8 |Streaming : lecture anticipée qui suit le débit | anacrolix (Reader), WebTorrent, rqbit | — | anacrolix, rqbit, WebTorrent | — | — | net-bittorrent + libtorrent 2.1.3 | Combine : anacrolix + rqbit + WebTorrent | Réimplémentation | Écarté après mesure (aucun gain, PR 20) |
| OPT-9 |Redémarrage à chaud : état de session enregistré toutes les 10 min | Transmission (dht.dat), rqbit | — | Transmission, rqbit | — | dht | net-bittorrent + libtorrent 2.1.3 | Combine : Transmission + rqbit | Réimplémentation | Fait, PR 20 (RestartTest) |
| OPT-10 |Reprise sans revérification après arrêt brutal | rqbit (fastresume), Transmission | — | Transmission, rqbit | — | — | net-bittorrent + libtorrent 2.1.3 | Combine : Transmission + rqbit | Réimplémentation | Fait, PR 20 (RestartTest) |
| OPT-11 |Web seeds en parallèle par morceaux | aria2 | — | aria2 | — | — | net-bittorrent + libtorrent 2.1.3 | — | Réimplémentation | Mesuré, PR 20 : réglage existant (3) déjà au maximum utile |
