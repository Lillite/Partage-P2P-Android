# Famille SV de docs/ORIGINES.md

Cahier « serveurs eMule moins sûrs et affichage en tableau », SV-1 à SV-29 (accepté d'avance le 14 déc. 2026, retours d'utilisateurs relayés par le mainteneur). Rien n'est retiré : les serveurs écartés jusque-là deviennent visibles, jamais utilisés seuls.

| ID | Fonction | Source citée | eMule | BitTorrent | Outils | Protocoles | Code | Mélange | Licence | Statut |
|---|---|---|---|---|---|---|---|---|---|---|
| SV-1 |Trois niveaux de confiance par serveur (Sûr, En vérification, Moins sûr), avec la raison | Cahier SV | eMule, aMule (faux serveurs) | — | — | — | net-ed2k (ServerTrust.safety, SafetyVerdict) | — | Réimplémentation | Fait (PR 94) |
| SV-2 |Moins sûr : liste d'exclusion, filtre IP, catalogue, contrôle de quarantaine raté ; niveau gardé même si l'utilisateur l'a choisi | Rapport des sources eMule (section Serveurs à écarter), doc aMule | eMule, aMule | — | — | — | net-ed2k (ServerTrust) | — | Réimplémentation | Fait (PR 94) |
| SV-3 |En vérification pour un serveur appris en attente de ses deux réponses UDP, Sûr sinon | Quarantaine SE-8 | — | — | — | — | net-ed2k (ServerTrust) | — | Réimplémentation | Fait (PR 94) |
| SV-4 |Signaux de prudence informatifs (nom célèbre, nom rassurant, sans obfuscation, version inconnue, peu de fichiers par utilisateur, index copié) | Doc aMule (familles de faux serveurs), rapport des sources eMule | aMule | — | — | — | net-ed2k (ServerTrust.signals) | — | Réimplémentation | Fait (PR 94) |
| SV-5 |Aucun serveur utilisé ne change de traitement : les signaux n'écartent rien | Règle du mainteneur (rien retiré) | — | — | — | — | net-ed2k | — | Réimplémentation | Fait (PR 94) |
| SV-6 |Serveur exclu gardé et montré comme moins sûr au lieu d'être jeté (listes, serveurs, clients, liens) | Cahier SV | — | — | — | — | net-ed2k (ServerList.acceptable) | — | Réimplémentation | Fait (PR 94) |
| SV-7 |Une ancienne liste garde ses serveurs exclus au chargement | Cahier SV | — | — | — | — | net-ed2k (ServerList.load) | — | Réimplémentation | Fait (PR 94) |
| SV-8 |Catalogue intégré des serveurs moins sûrs connus, chacun avec raison et source, nouvelle origine | Rapport des sources eMule, wiki aMule, sondes eMule Security, Telemacore, eMule.co.uk, Shortypower | aMule | — | — | — | net-ed2k (RiskyServers.kt, ServerOrigin.RISKY) | — | Réimplémentation | Fait (PR 94) |
| SV-9 |Serveur bloqué par le filtre IP visible avec sa raison | Filtre IP d'eMule Security (liste des faux serveurs) | eMule | — | — | — | net-ed2k (ServerList.ipFiltered) | — | Réimplémentation | Fait (PR 94) |
| SV-10 |Blocage de l'utilisateur gardé ; export server.met sans les moins sûrs que l'utilisateur n'a pas choisis (eMule et aMule n'ont pas de quarantaine) | eMule (server.met) | eMule | — | — | — | net-ed2k (ServerList) | — | Réimplémentation | Fait (PR 94) |
| SV-11 |Serveur moins sûr jamais utilisé seul ni interrogé sans demande | Cahier SV | — | — | — | — | net-ed2k (ServerList.candidates, Ed2kServers) | — | Réimplémentation | Fait (PR 94) |
| SV-12 |Connexion « à mes risques et périls » derrière un avertissement et une case obligatoire | Cahier SV | — | — | — | — | app (ui/EmuleServersTable.kt, ui/EmuleServersTab.kt) | — | Réimplémentation | Fait (PR 94) |
| SV-13 |Connexion ponctuelle : après une coupure ou un redémarrage du moteur, retour à un serveur sûr | Cahier SV | — | — | — | — | net-ed2k (Ed2kServers.onServerClosed) | — | Réimplémentation | Fait (PR 94) |
| SV-14 |Utilisation automatique forcée derrière le même avertissement, réversible | Quarantaine SE-8 (forçage) | — | — | — | — | app + net-ed2k (ServerList.setForced) | — | Réimplémentation | Fait (PR 94) |
| SV-15 |Liste des fichiers partagés jamais publiée sur un serveur moins sûr que l'utilisateur n'a pas choisi (réglage, actif par défaut) | Cahier SV | eMule (OP_OFFERFILES) | — | — | eD2k | net-ed2k (Ed2kEngine.offerIfDue) + jed2k (Session.offerFiles) | — | Réimplémentation | Fait (PR 94) |
| SV-16 |Statut UDP des serveurs moins sûrs : réglage (coupé par défaut) et bouton par serveur | eMule (statut UDP des serveurs) | eMule | — | — | eD2k | net-ed2k (Ed2kServers.askStatus) + app | — | Réimplémentation | Fait (PR 94) |
| SV-17 |Bandeau rouge et journal quand un serveur connecté est moins sûr | Cahier SV | — | — | — | — | app + net-ed2k (Ed2kServers.openPrimary) | — | Réimplémentation | Fait (PR 94) |
| SV-18 |Choix Tableau / Liste mémorisé, tableau par défaut | Fenêtre Serveurs d'eMule (liste en colonnes) | eMule | — | — | — | app (ui/EmuleServersTable.kt) | — | Réimplémentation | Fait (PR 94) |
| SV-19 |Vingt colonnes : confiance, nom, adresse, utilisateurs, maximum, ID basses, fichiers, fichiers par utilisateur, limites, ping, version, obfuscation, plus de 4 Gio, IPv6, priorité, statique, origine, échecs, dernière réponse, utilisation | Fenêtre Serveurs d'eMule et d'aMule | eMule, aMule | — | — | — | app (ui/ServerTableModel.kt) | — | Réimplémentation | Fait (PR 94) |
| SV-20 |Tri par en-tête, second appui pour inverser, valeurs inconnues toujours en bas | eMule (tri des colonnes) | eMule | — | — | — | app (ui/ServerTableModel.kt) | — | Réimplémentation | Fait (PR 94) |
| SV-21 |Défilement horizontal commun et en-tête collant, appui sur une ligne pour la fiche | Cahier SV | — | — | — | — | app (ui/EmuleServersTable.kt) | — | Réimplémentation | Fait (PR 94) |
| SV-22 |Ligne de totaux (serveurs, utilisateurs, fichiers, décompte par niveau) | Cahier SV | — | — | — | — | app (ui/ServerTableModel.kt) | — | Réimplémentation | Fait (PR 94) |
| SV-23 |Filtre par niveau de confiance en plus du filtre texte | Cahier SV | — | — | — | — | app (ui/ServerTableModel.kt, ui/EmuleServersTab.kt) | — | Réimplémentation | Fait (PR 94) |
| SV-24 |Réglage « Montrer les serveurs moins sûrs » et avertissement permanent | Cahier SV | — | — | — | — | app (Prefs.kt, ui/EmuleServersTable.kt) | — | Réimplémentation | Fait (PR 94) |
| SV-25 |Couleur de confiance toujours doublée d'un texte, clair et sombre, lue par TalkBack | Cahier SV | — | — | — | — | app (ui/EmuleServersTable.kt) | — | Réimplémentation | Fait (PR 94) |
| SV-26 |Mode liste enrichi du niveau et des signaux | Cahier SV | — | — | — | — | app (ui/EmuleServersTab.kt) | — | Réimplémentation | Fait (PR 94) |
| SV-27 |Fiche du serveur : niveau, raison, source, signaux et nouveaux boutons | Cahier SV | — | — | — | — | app (ui/EmuleServersTab.kt) | — | Réimplémentation | Fait (PR 94) |
| SV-28 |Tests par comportement et captures clair et sombre | Règles du projet | — | — | — | — | net-ed2k (ServerSafetyTest, RiskyServerOfferTest), app (ServerTableModelTest, ServeursCapturesTest) | — | Réimplémentation | Fait (PR 94) |
| SV-29 |Documentation : ORIGINES, REGLAGES, SECURITE, contrôle verifier-origines étendu à SV | Règles du projet | — | — | — | — | docs, .github/scripts/verifier-origines.py | — | Réimplémentation | Fait (PR 94) |
| SV-30 |Choix de connexion par serveur : Automatique, Toujours, Jamais | Cahier SV | — | — | — | — | net-ed2k (ServerRests.kt, ServerMet.kt, ServerList.kt), app (ui/EmuleServersTab.kt, ui/EmuleServersTable.kt) | — | Réimplémentation | Fait (PR 494) |
| SV-31 |« Toujours » sans plafond, en plus du nombre réglé | Cahier SV | — | — | — | — | net-ed2k (Ed2kServers.kt) | — | Réimplémentation | Fait (PR 494) |
| SV-32 |« Jamais » : ni connexion, ni demande UDP, ni serveur principal | Cahier SV | — | — | — | — | net-ed2k (Ed2kServers.kt, ServerList.kt) | — | Réimplémentation | Fait (PR 494) |
| SV-33 |Choix gardé dans server.met, jamais défait par l'appli | Cahier SV | — | — | — | — | net-ed2k (ServerMet.kt, ServerList.kt) | — | Réimplémentation | Fait (PR 494) |
| SV-34 |Serveur moins sûr sur « Toujours » seulement derrière l'avertissement | Cahier SV | — | — | — | — | app (ui/EmuleServersTab.kt), net-ed2k (ServerList.kt) | — | Réimplémentation | Fait (PR 494) |
| SV-35 |Nombre de serveurs en plus du principal de 0 à 30, puis « Tous » | Cahier SV | — | — | — | — | app (ui/EmuleSettingsScreen.kt), net-ed2k (Ed2kServers.kt) | — | Réimplémentation | Fait (PR 494) |
| SV-36 |Connexions une par une, 15 s entre deux après les trois premières | Cahier SV | — | — | — | — | net-ed2k (Ed2kServers.kt) | — | Réimplémentation | Fait (PR 494) |
| SV-37 |Serveur qui refuse laissé au repos de plus en plus longtemps, puis plus essayé | Cahier SV | — | — | — | — | net-ed2k (ServerRests.kt, ServerTrials.kt, Ed2kServers.kt) | — | Réimplémentation | Fait (PR 494) |
| SV-38 |Serveurs au repos affichés avec leur raison et le prochain essai | Cahier SV | — | — | — | — | app (ui/EmuleServersTab.kt), net-ed2k (Ed2kState.kt) | — | Réimplémentation | Fait (PR 494) |
| SV-39 |Partages publiés seulement au serveur qui vient d'accepter | Cahier SV | — | — | — | — | net-ed2k (Ed2kEngine.kt) | — | Réimplémentation | Fait (PR 494) |
| SV-40 |Actions groupées : rester connecté à tous, tout remettre en automatique | Cahier SV | — | — | — | — | app (ui/EmuleServersTab.kt), net-ed2k (ServerList.kt) | — | Réimplémentation | Fait (PR 494) |
| SV-41 |Banc sur les vrais serveurs, à 3, 10 puis tous | Cahier SV | — | — | — | — | net-ed2k (MesuresServeursTest), .github/workflows/mesures-sources.yml | — | Réimplémentation | Fait (PR 494) |
| SV-42 |Textes français et anglais, aide, documentation, nouveauté | Cahier SV | — | — | — | — | docs, app | — | Réimplémentation | Fait (PR 494) |
