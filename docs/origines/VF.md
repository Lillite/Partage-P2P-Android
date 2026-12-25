# Famille VF de docs/ORIGINES.md

Cahier « Voir les fichiers d'un utilisateur et annuaire Partage P2P », VF-1 à VF-27 (accepté d'avance le 14 déc. 2026). Numéro VF-19 non attribué.

| ID | Fonction | Source citée | eMule | BitTorrent | Outils | Protocoles | Code | Mélange | Licence | Statut |
|---|---|---|---|---|---|---|---|---|---|---|
| VF-1 |Liste de fichiers demandée à un client reçue jusqu'à 2 000 000 octets (au-delà de 190 Ko la connexion était coupée) ; un paquet non demandé garde la limite de 190 Ko | Cahier VF ; aMule (EMSocket.cpp, MAX_PACKET_SIZE) | eMule, aMule | — | — | eD2k OP_ASKSHAREDFILESANSWER 0x4B, demandée sur cette connexion après le Hello | jed2k (Connection, PeerConnection) | — | Réimplémentation | Fait, PR 97 |
| VF-2 |Mémoire de réception et d'envoi rendue après une grande liste | Cahier VF | — | — | — | — | jed2k (Connection) | — | Réimplémentation | Fait, PR 97 |
| VF-3 |Notre liste envoyée tient dans 2 000 000 octets, la limite d'eMule et d'aMule | Cahier VF ; aMule | eMule, aMule | — | — | eD2k OP_ASKSHAREDFILESANSWER | net-ed2k (Community.fitList) | — | Réimplémentation | Fait, PR 97 |
| VF-4 |Délai de connexion : 30 s sans connexion donnent « client injoignable » | Cahier VF | — | — | — | — | net-ed2k (Community.browseTick) | — | Réimplémentation | Fait, PR 97 |
| VF-5 |Délai de réponse : 90 s après la connexion sans liste donnent « pas de réponse » | Cahier VF | — | — | — | — | net-ed2k (Community.browseTick) | — | Réimplémentation | Fait, PR 97 |
| VF-6 |Connexion coupée avant la réponse : échec immédiat | Cahier VF | — | — | — | — | net-ed2k (Community.onDisconnect) | — | Réimplémentation | Fait, PR 97 |
| VF-7 |eMule arrêté, port ou adresse invalide, ID basse sans empreinte : échec immédiat expliqué | Cahier VF | — | — | — | eD2k (ID basse) | net-ed2k (Community.askShared) | — | Réimplémentation | Fait, PR 97 |
| VF-8 |Lecture entrée par entrée : une entrée illisible garde les autres, liste partielle signalée | Cahier VF | — | — | — | — | net-ed2k (Community.parseSharedList) | — | Réimplémentation | Fait, PR 97 |
| VF-9 |Une liste reçue d'un autre client ne remplace plus celle demandée | Cahier VF | — | — | — | — | net-ed2k (Community.onSharedList) | — | Réimplémentation | Fait, PR 97 |
| VF-10 |La demande passe par la connexion déjà ouverte avec le client, même entrante | Cahier VF | — | — | — | — | jed2k (Session.findLivePeer), net-ed2k | — | Réimplémentation | Fait, PR 97 |
| VF-11 |Demande en attente rattachée à l'empreinte du client, envoyée dès qu'il se connecte | Cahier VF | — | — | — | — | net-ed2k (Community) | — | Réimplémentation | Fait, PR 97 |
| VF-12 |Nouvel essai chiffré quand la connexion simple est refusée et l'empreinte connue | Cahier VF ; eMule (obfuscation) | eMule | — | — | eD2k obfuscation | net-ed2k (Community.onDisconnect) | — | Réimplémentation | Fait, PR 97 |
| VF-13 |Liste gardée 30 min (20 au plus) : réouverture instantanée, mise à jour en fond | Cahier VF | — | — | — | — | net-ed2k (Community) | — | Réimplémentation | Fait, PR 97 |
| VF-14 |Étapes visibles de la demande avec le temps écoulé | Cahier VF | — | — | — | — | app (RemoteFilesDialog) | — | Réimplémentation | Fait, PR 97 |
| VF-15 |Boutons Réessayer et Actualiser | Cahier VF | — | — | — | — | app (RemoteFilesDialog), net-ed2k (retryBrowse) | — | Réimplémentation | Fait, PR 97 |
| VF-16 |Liste paresseuse pour des milliers de fichiers | Cahier VF | — | — | Jetpack Compose (LazyColumn) | — | app (RemoteFilesDialog) | — | Réimplémentation | Fait, PR 97 |
| VF-17 |Filtre par nom et tri par nom ou taille, calculés hors du dessin | Cahier VF | — | — | — | — | app (RemoteFilesDialog) | — | Réimplémentation | Fait, PR 97 |
| VF-18 |Chaque étape de la demande écrite dans le Journal | Cahier VF | — | — | — | — | net-ed2k (Community) | — | Réimplémentation | Fait, PR 97 |
| VF-20 |Membres de l'annuaire affichés au fil des réponses Kad | Cahier VF | — | — | — | Kad KADEMLIA2_SEARCH_KEY_REQ | jed2k (PartialListener, Direct), net-ed2k (Directory.refreshLive) | — | Réimplémentation | Fait, PR 97 |
| VF-21 |Annuaire gardé sur le téléphone (5 000 membres, 7 jours) et affiché dès l'ouverture | Cahier VF | — | — | — | — | net-ed2k (Directory, annuaire.tsv) | — | Réimplémentation | Fait, PR 97 |
| VF-22 |La recherche de l'annuaire ne fait plus la queue derrière les recherches Kad de fond | Cahier VF | — | — | — | — | net-ed2k (Ed2kEngine.directorySlot) | — | Réimplémentation | Fait, PR 97 |
| VF-23 |Actualisation de fond : à l'ouverture si plus de 10 min, et une fois quand Kad est prêt | Cahier VF | — | — | — | — | net-ed2k (Directory.autoRefreshDue), app | — | Réimplémentation | Fait, PR 97 |
| VF-24 |Compteur « Recherche… N trouvé(s) » | Cahier VF | — | — | — | — | app (DirectoryCard) | — | Réimplémentation | Fait, PR 97 |
| VF-25 |« Vu il y a » sur chaque fiche et tri « vus récemment » | Cahier VF | — | — | — | — | app (DirectoryCard), net-ed2k | — | Réimplémentation | Fait, PR 97 |
| VF-26 |Filtre et tri de l'annuaire calculés une fois par changement | Cahier VF | — | — | — | — | app (DirectoryCard) | — | Réimplémentation | Fait, PR 97 |
| VF-27 |Fusion par empreinte en gardant l'adresse la plus récente | Cahier VF | — | — | — | — | net-ed2k (Directory) | — | Réimplémentation | Fait, PR 97 |
