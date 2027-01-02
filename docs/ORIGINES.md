# Origine de chaque fonction de Partage P2P

*English: [reader's guide](ORIGINES.en.md).*

Ce document dit, pour chaque fonction de Partage P2P, d'où elle vient : quel mod ou client eMule, quel client BitTorrent, quel outil ou service, quel protocole, quel moteur et quelle bibliothèque, et ce qui a été mélangé. Il sert à vérifier que l'application est complète et à signaler ce qui manquerait.

> Il manque un mod, un client, une fonction ou une origine ? Ouvrez un ticket **« Fonction, mod ou client manquant »** : https://github.com/Lillite/Partage-P2P-Android/issues/new?template=4-origine-manquante.yml

Les projets externes (dépôts GitHub et autres), avec leur lien, leur version et leur licence, sont dans [PROJETS.md](PROJETS.md).

## Comment ce document est construit

- Les sources sont écrites, jamais la mémoire de quelqu'un : les cahiers des charges et inventaires validés par le mainteneur (documents de travail internes, listés par famille ci-dessous), les descriptions des pull requests et le code du dépôt.
- Une origine qu'aucune de ces sources ne donne n'est jamais inventée : la fonction est listée dans [Origine non retrouvée ou non citée](#origine-non-retrouvée-ou-non-citée).
- « Vu chez » ou « inspiré de » ne veut pas dire « code copié ». Sauf mention contraire dans la colonne Licence, la fonction est **réimplémentée** dans notre code (GPL-3.0) d'après la documentation, le protocole ou le comportement observé.
- Le contrôle automatique `verifier-origines` vérifie à chaque pull request que tout identifiant cité dans le code (CF-, BU-, ED-, JR-, OPT-, P-…) figure ici, et que toute dépendance déclarée figure dans PROJETS.md.
- Les lignes de chaque famille sont dans leur propre fichier, `docs/origines/XX.md` (par exemple `docs/origines/CF.md`) : sous chaque titre `## XX`, une seule ligne y renvoie, et le document complet (celui du site, de l'appli et du contrôle) est reconstitué à partir de ces fichiers par `.github/scripts/origines_familles.py` (et `Origins.assemble` dans l'appli). Deux pull requests qui touchent des familles différentes ne modifient donc plus le même fichier.
- L'appli affiche ce document et PROJETS.md tels quels, hors connexion, dans Réglages › Application › « Origines, projets et licences » : ils y sont copiés à chaque compilation. Un tableau mal formé se voit donc aussi dans l'appli ; le test `OriginsTest` (module `core`) vérifie que chaque ligne est lue et que le résumé ci-dessous est juste.

## Colonnes

| Colonne | Contenu |
|---|---|
| ID | Identifiant de la fonction dans son cahier |
| Fonction | Ce que fait la fonction |
| Source citée | L'origine telle qu'écrite dans le cahier (« vu chez », « origine », mod entre parenthèses) |
| eMule | Mods ou clients du monde eMule (eMule officiel, eMuleAI, aMule, ScarAngel, StulleMule…) |
| BitTorrent | Clients ou moteurs BitTorrent (qBittorrent, BiglyBT, Transmission, Deluge, libtorrent…) |
| Outils | Autres logiciels ou services (Sonarr, autobrr, Prowlarr, Inoreader, Sentry…) |
| Protocoles | BEP, opcodes, protocoles réseau nommés |
| Code | Module ou bibliothèque qui porte la fonction chez nous |
| Mélange | Quand plusieurs sources sont combinées, lesquelles |
| Licence | Réimplémentation, ou code et données repris avec leur licence |
| Statut | Fait (avec la PR), en cours, prévu (avec le lot), partiel, reporté ou écarté |

## Résumé

Les comptes de chaque famille (fonctions, faites, en cours ou partielles, prévues, autres) et le total ne sont jamais écrits à la main : le contrôle `verifier-origines` les calcule depuis la colonne Statut à chaque pull request et à chaque fusion, et les affiche dans le résumé de son exécution ([dernières exécutions sur main](https://github.com/Lillite/Partage-P2P-Android/actions/workflows/origines.yml?query=branch%3Amain)). En local : `python3 .github/scripts/verifier-origines.py --resume`. Un total écrit à la main créait un conflit entre toutes les pull requests qui ajoutent une fonction.

Catégories, les mêmes que sur la page « Origines » de l'appli, qui recompte elle aussi depuis les lignes : « Faites » = statut commençant par Fait, Mesuré ou Couvert ; « En cours ou partielles » = En cours, Partiel, Dans le moteur, Compilé, Caché ou À afficher ; « Prévues » = Prévu, À faire, Validé ou Proposé ; « Autres » = Écarté, Reporté, Non fait ou Abandonné. Un statut qui ne commence par aucun de ces mots est refusé par le contrôle.

| Famille | Source |
|---|---|
| [AE](#ae) | Cahier « Améliorer encore eMule », AE-1, AE-6 et AE-9 (accepté le 31 déc. 2026) |
| [AF](#af) | Personnaliser l'affichage, AF-1 à AF-35 (accepté d'avance le 10 déc. 2026) |
| [AL](#al) | Cahier « Premier lancement et accessibilité », AL-1 à AL-11 (30 déc. 2026) |
| [BB](#bb) | Barre du bas configurable et bouton Plus, BB-1 à BB-7 (validé le 9 déc. 2026) |
| [BD](#bd) | Tableau de bord des réseaux, BD-4, BD-5, BD-6, BD-7, BD-8, BD-10, BD-13, BD-20 et BD-21 (accepté le 31 déc. 2026) |
| [BEP](#bep) | Protocoles et BEP recensés dans l'inventaire BitTorrent (numérotation BEP-n créée ici) (9 déc. 2026) |
| [BT](#bt) | Cahier BitTorrent d'origine, 37 exigences numérotées par sections de BT-01 à BT-56, et 12 exigences non fonctionnelles BT-NF (validé le 8 déc. 2026) |
| [BU](#bu) | Inventaire du client BitTorrent « ultime », BU-1 à BU-176 (validé le 9 déc. 2026) |
| [CF](#cf) | Cahier des fonctionnalités à ajouter, CF-1 à CF-90 (validé le 9 déc. 2026) |
| [CM](#cm) | Cahier « Comparaison avec les meilleurs clients », CM-3 (30 déc. 2026) |
| [CT](#ct) | Cahier « Créer un torrent depuis l'onglet Torrents », CT-1 à CT-23 (accepté d'avance le 10 déc. 2026) |
| [CX](#cx) | Cahier connexion et démarrage plus rapides, CX-1 à CX-44 (accepté d'avance le 10 déc. 2026, famille G ajoutée le 14 déc.) |
| [DG](#dg) | Cahier du rapport de diagnostic du 10 déc. 2026, DG-1 à DG-33 (accepté d'avance le 10 déc. 2026) |
| [ED](#ed) | Cahier eMule (eD2k + Kad), ED-01 à ED-78 et exigences non fonctionnelles (validé le 8 déc. 2026) |
| [EM](#em) | Cahier « eMule prêt à l'emploi », EM-1 à EM-36 (accepté d'avance le 10 déc. 2026) |
| [FX](#fx) | Cahier de l'onglet Flux, FX-1 à FX-32 (validé le 9 déc. 2026, FX-27 ajouté le 30 déc. 2026, FX-28 à FX-32 le 2 janv. 2027) |
| [IP](#ip) | Cahier « Améliorations I2P : trouver plus de fichiers », IP-1 à IP-9 (écrit le 30 déc. 2026) |
| [JD](#jd) | Cahier « un seul onglet pour journaux, plantages et rapports », JD-1 à JD-47 (accepté d'avance le 14 déc. 2026, JD-31 à JD-33 ajoutés le 26 déc. 2026, JD-34 à JD-47 le 30 déc. 2026) |
| [JR](#jr) | Cahier du journal et de la détection des bugs, JR-1 à JR-62 (validé d'avance le 9 déc. 2026) |
| [LA](#la) | Cahier du lot 1a, l'onglet BitTorrent, LA-1 à LA-24 (accepté d'avance le 10 déc. 2026) |
| [LB](#lb) | Cahier du lot 1b, le détail du torrent et la fenêtre d'ajout, LB-1 à LB-36 (accepté d'avance le 14 déc. 2026) |
| [LC](#lc) | Cahier du lot 3a, l'organisation des téléchargements, LC-1 à LC-27 (accepté d'avance le 14 déc. 2026) |
| [LD](#ld) | Cahier du lot 3b, automatisation, débits, trackers et sécurité, LD-1 à LD-38 (accepté d'avance le 14 déc. 2026) |
| [LE](#le) | Cahier du lot 4, télécommande : serveur web, API compatible qBittorrent, pilotage de clients distants, LE-1 à LE-51 (accepté d'avance le 22 déc. 2026) |
| [LF](#lf) | Cahier du lot 5, échanger, créer, se retrouver : import et export de listes, éditeur de .torrent, semblables, tablette, torrents mutables, chat, LF-1 à LF-26 (accepté d'avance le 23 déc. 2026) |
| [LG](#lg) | Cahier du lot 6 BitTorrent, médias : lecteur intégré, télé, sous-titres, infos et captures, LG-1 à LG-23 (accepté d'avance le 24 déc. 2026) |
| [LH](#lh) | Cahier du lot 7, réseau Tribler : recherche Content Discovery (7a) et tunnels anonymes (7b), LH-1 à LH-24 (accepté d'avance le 24 déc. 2026) |
| [MOD](#mod) | Inventaire des mods eMule (numérotation MOD créée pour ce document, dans l'ordre de l'inventaire) (validé le 9 déc. 2026) |
| [OA](#oa) | Cahier « Organisation de l'appli », OA-1 à OA-92 (accepté d'avance le 15 déc. 2026) |
| [OE](#oe) | Cahier « trouver plus d'œuvres et chercher sous tous les titres », OE-1 à OE-45 (accepté d'avance le 14 déc. 2026), OE-46 à OE-67 (langue des titres et recherche exacte, 31 déc. 2026) |
| [OPT](#opt) | Étude des moteurs BitTorrent : optimisations OPT-1 à OPT-11, mesurées (9 déc. 2026) |
| [OUT](#out) | Cahier des outils du dépôt GitHub (numérotation OUT créée ici) (validé le 9 déc. 2026) |
| [P](#p) | Cahier des protocoles manquants (BitTorrent et eMule) (validé le 9 déc. 2026) |
| [PF](#pf) | Cahier performances et fluidité, PF-A1 à PF-I10, PF-C11 à PF-C15, PF-D10, PF-H7 et PF-H8 (accepté d'avance le 10 déc. 2026) |
| [PN](#pn) | Cahier « Résistance aux pannes », PN-1 à PN-17, PN-20 à PN-23 et PN-29 à PN-31 |
| [PR](#pr) | Fonctions livrées par une PR sans cahier numéroté (numérotation PR-n créée ici) (descriptions des PR) |
| [RE](#re) | Recherche : sites, moteurs, bases de médias (numérotation RE créée ici) (9 déc. 2026) |
| [RS](#rs) | Cahier « plus de résultats, sources, nœuds et pairs », RS-0 à RS-114 (accepté d'avance le 10 déc. 2026, étendu les 11, 14, 15, 16 et 30 déc.) |
| [RX](#rx) | Page « Tous les réseaux », RX-1 à RX-22 (accepté d'avance le 14 déc. 2026) |
| [SB](#sb) | Cahier de l'envoi vers une seedbox (numérotation SB créée ici) (accepté d'avance le 9 déc. 2026) |
| [SE](#se) | Cahier des sources eMule / eD2k / Kad (serveurs, nodes.dat, filtres) (accepté d'avance le 9 déc. 2026) |
| [SI](#si) | Cahier « Site du projet », SI-1 à SI-65 (accepté d'avance le 16 déc. 2026) |
| [SV](#sv) | Cahier « serveurs eMule moins sûrs et affichage en tableau », SV-1 à SV-42 (accepté d'avance le 14 déc. 2026, lot G le 1er janv. 2027) |
| [T](#t) | Cahier des trackers publics, lots T1 à T7 (accepté d'avance le 9 déc. 2026) |
| [TM](#tm) | Cahier « Trouver et joindre plus de monde », TM-1, TM-2, TM-7, TM-8, TM-10 et TM-11 (accepté le 31 déc. 2026) |
| [VF](#vf) | Cahier « Voir les fichiers d'un utilisateur et annuaire Partage P2P », VF-1 à VF-27 (accepté d'avance le 14 déc. 2026) |
| [VP](#vp) | Cahier « VPN et coupure générale », VP-1 à VP-8 |
| [VT](#vt) | Cahier « Vitesse de téléchargement au maximum », VT-M1 à VT-M5, VT-T15 (accepté le 31 déc. 2026) |

Plus les fonctions écartées volontairement, avec leur raison, dans [Fonctions écartées](#fonctions-écartées) (leur nombre est calculé par le contrôle, avec les comptes ci-dessus).

## Mods et clients eMule recensés

Liste de l'inventaire des mods (9 déc. 2026). Les fonctions de chacun sont rattachées aux lignes MOD et ED ci-dessous.

| Mod | Base | Dernière version | État | Ce qui le distingue |
|---|---|---|---|---|
| eMule Community | eMule officiel | 0.70b | vivant | TLS 1.3 pour l'interface web, connexion serveur chiffrée, corrections |
| eMule AI | 0.70b | 2026 | vivant | NAT-T (ID basse vers ID basse), QUIC/uTP, IPv6, panneau de protection, vérificateur de téléchargements, VPN Guard |
| eMule BB | 0.60 à 0.70 | 2020s | vivant | envoi haut débit : peu de slots à pleine vitesse, slots lents recyclés |
| MorphCA | MorphXT | 2020s | vivant | Morph remis à jour |
| MorphXT | officiel | 12.7 (0.50a) | mort | Upload SpeedSense, PowerShare, SLS (sauvegarde des sources), barres de diffusion, Hide OS, SOTN |
| Xtreme | officiel | 8.1 (0.50a) | mort | Xtreme upload, NAFC, crédits Xtreme, statistiques par mod |
| ScarAngel | Xtreme | 4.2 (0.50a) | mort | Sivka file settings, ReAsk Timer, PayBackFirst, Release Bonus, Smart Category Control, MiniMule |
| StulleMule | MorphXT | 7.0 (0.50a) | mort | ASFU, Source Cache, Global Hardlimit, Enforce Ratio, anti-leecher le plus fourni |
| NeoMule | officiel | 5.x | mort | NAT-T, LanCast, Argos (anti-leecher), Voodoo (plusieurs clients en grappe), Source Saver |
| iONiX | officiel | mort | mort | interface web multi-utilisateur |
| Mephisto | Xtreme | mort | mort | gestion des slots, anti-leecher |
| eMule Plus | ancien eMule | 1.2e | mort | Fake check, filtres intelligents, sans Kad |
| Sivka | officiel | mort | mort | réglages par fichier, Sivka-Ban |
| ZZUL / ZZUL-TRA | officiel | mort | mort | ZZ Ratio, slot focus, PowerShare d'origine |
| TK4, Magic Angel, Spike2, X-Ray, SharkX, Beba, NetF, Tombstone | divers | morts | morts | variantes : systèmes de crédits, détections, mises en page |
| DreaMule | officiel | mort | mort | portage brésilien grand public, rien d'unique |

## Moteurs BitTorrent étudiés

| Moteur | Langage | Ce qui a été étudié |
|---|---|---|
| libtorrent 2.1.3 (le nôtre ; aussi sous qBittorrent, Deluge, Tribler) | C++ | v2/hybride, WebTorrent, I2P, smart ban, disque pread multi-fils |
| Transmission 4 | C++ | mémoire, uTP par libutp, test de port, liste de blocage |
| Azureus / Vuze / BiglyBT | Java | DHT à part, fusion d'essaims, AutoSpeed, rang de partage |
| anacrolix/torrent | Go | lecture à la demande, stockages, TCP et uTP en parallèle |
| rqbit | Rust | faible mémoire, délai de connexion 2 s, reprise sans relecture |
| WebTorrent | JavaScript | pairs WebRTC, streaming |
| aria2 | C++ | sources HTTP et BitTorrent mêlées, premières et dernières pièces |
| µTorrent / BitTorrent | fermé | uTP (LEDBAT), limite d'envoi automatique |
| BitComet | fermé | partage longue durée (écarté : serveurs privés) |
| qBittorrent, Deluge, Tribler | sur libtorrent | réglages exposés, rotation des pairs, tunnels anonymes |

## AE

Lignes de cette famille : [origines/AE.md](origines/AE.md).

## AF

Lignes de cette famille : [origines/AF.md](origines/AF.md).

## AL

Lignes de cette famille : [origines/AL.md](origines/AL.md).

## BB

Lignes de cette famille : [origines/BB.md](origines/BB.md).

## BD

Lignes de cette famille : [origines/BD.md](origines/BD.md).

## BEP

Lignes de cette famille : [origines/BEP.md](origines/BEP.md).

## BT

Lignes de cette famille : [origines/BT.md](origines/BT.md).

## BU

Lignes de cette famille : [origines/BU.md](origines/BU.md).

## CF

Lignes de cette famille : [origines/CF.md](origines/CF.md).

## CM

Lignes de cette famille : [origines/CM.md](origines/CM.md).

## CT

Lignes de cette famille : [origines/CT.md](origines/CT.md).

## CX

Lignes de cette famille : [origines/CX.md](origines/CX.md).

## DG

Lignes de cette famille : [origines/DG.md](origines/DG.md).

## ED

Lignes de cette famille : [origines/ED.md](origines/ED.md).

## EM

Lignes de cette famille : [origines/EM.md](origines/EM.md).

## FX

Lignes de cette famille : [origines/FX.md](origines/FX.md).

## IP

Lignes de cette famille : [origines/IP.md](origines/IP.md).

## JD

Lignes de cette famille : [origines/JD.md](origines/JD.md).

## JR

Lignes de cette famille : [origines/JR.md](origines/JR.md).

## LA

Lignes de cette famille : [origines/LA.md](origines/LA.md).

## LB

Lignes de cette famille : [origines/LB.md](origines/LB.md).

## LC

Lignes de cette famille : [origines/LC.md](origines/LC.md).

## LD

Lignes de cette famille : [origines/LD.md](origines/LD.md).

## LE

Lignes de cette famille : [origines/LE.md](origines/LE.md).

## LF

Lignes de cette famille : [origines/LF.md](origines/LF.md).

## LG

Lignes de cette famille : [origines/LG.md](origines/LG.md).

## LH

Lignes de cette famille : [origines/LH.md](origines/LH.md).

## MOD

Lignes de cette famille : [origines/MOD.md](origines/MOD.md).

## OA

Lignes de cette famille : [origines/OA.md](origines/OA.md).

## OE

Lignes de cette famille : [origines/OE.md](origines/OE.md).

## OPT

Lignes de cette famille : [origines/OPT.md](origines/OPT.md).

## OUT

Lignes de cette famille : [origines/OUT.md](origines/OUT.md).

## P

Lignes de cette famille : [origines/P.md](origines/P.md).

## PF

Lignes de cette famille : [origines/PF.md](origines/PF.md).

## PN

Lignes de cette famille : [origines/PN.md](origines/PN.md).

## PR

Lignes de cette famille : [origines/PR.md](origines/PR.md).

## RE

Lignes de cette famille : [origines/RE.md](origines/RE.md).

## RS

Lignes de cette famille : [origines/RS.md](origines/RS.md).

## RX

Lignes de cette famille : [origines/RX.md](origines/RX.md).

## SB

Lignes de cette famille : [origines/SB.md](origines/SB.md).

## SE

Lignes de cette famille : [origines/SE.md](origines/SE.md).

## SI

Lignes de cette famille : [origines/SI.md](origines/SI.md).

## SV

Lignes de cette famille : [origines/SV.md](origines/SV.md).

## T

Lignes de cette famille : [origines/T.md](origines/T.md).

## TM

Lignes de cette famille : [origines/TM.md](origines/TM.md).

## VF

Lignes de cette famille : [origines/VF.md](origines/VF.md).

## VP

Lignes de cette famille : [origines/VP.md](origines/VP.md).

## VT

Lignes de cette famille : [origines/VT.md](origines/VT.md).

## Fonctions écartées

Écartées volontairement, presque toujours parce qu'elles trichent, usurpent, nuisent à un réseau, visent un réseau mort ou n'apportent aucun gain mesuré. Voir aussi [INTERDITS.md](INTERDITS.md).

| Fonction | Vue chez | Raison | Document |
|---|---|---|---|
| Imiter un autre client (MLDonkey, eDonkey, Shareaza, Lphant) | Stulle | mentir sur son logiciel sert à contourner les anti-leechers ; détecté et banni par les mods | Inventaire des mods eMule |
| Systèmes de crédits alternatifs (TK4, ZZUL, Fine CS, Magic Angel, Peace, S.W.A.T.) | Scar, Stulle | changent les règles d'échange à notre avantage ou au hasard ; le système officiel est le seul que tous les clients comprennent | Inventaire des mods eMule |
| Envoyer moins qu'on reçoit, limiter l'envoi à zéro, ne partager que les fichiers en cours | mods de leechers | c'est la définition du leech | Inventaire des mods eMule |
| Vol ou usurpation de crédits, pseudos aléatoires, changement de pseudo pour échapper aux bans | mods de leechers | triche | Inventaire des mods eMule |
| Parcourir Kad pour écrire à des inconnus | aucun mod sérieux | spam ; remplacé par l'annuaire Partage P2P sur inscription | Inventaire des mods eMule |
| WebCache, PeerCache | Morph, officiel | services morts, retirés d'eMule 0.70b | Inventaire des mods eMule |
| Exécution comme service Windows, menus XP, icône de la barre des tâches, mode invisible | Scar, Stulle | sans objet sur Android | Inventaire des mods eMule |
| Voodoo : piloter plusieurs clients en grappe | NeoMule | pour des parcs de PC ; l'interface web couvre le pilotage à distance | Inventaire des mods eMule |
| Mise à jour automatique d'une DLL anti-leecher | Scar | code exécutable téléchargé : risque de sécurité ; remplacé par une liste de données mise à jour | Inventaire des mods eMule |
| Emails de notification | officiel | les notifications Android font mieux ; pas de mot de passe de messagerie à stocker | Inventaire des mods eMule |
| Plugins de recherche qBittorrent | qBittorrent | Écartés à tort puis repris (BU-158) : le cahier d'origine prévoit de les exécuter avec Chaquopy, un Python embarqué dans l'appli. | Inventaire BitTorrent |
| BitTorrent par Tor | réglage proxy de tout client | Fuite l'adresse réelle par l'UDP et la DHT, et le projet Tor demande de ne pas le faire. I2P est la bonne voie pour l'anonymat. | Inventaire BitTorrent |
| Réseau anonyme Tribler | Tribler | Réseau à part, écrit en Python, très peu d'utilisateurs : beaucoup de travail pour presque aucun pair. | Inventaire BitTorrent |
| Tracker intégré | qBittorrent | Un téléphone derrière une box ou un réseau mobile n'est presque jamais joignable ; LSD et la DHT font le travail. | Inventaire BitTorrent |
| HTTP seeding façon Hoffman (BEP 17) | anciens clients | Retiré de libtorrent 2.1, aucun site ne l'utilise ; les web seeds (BEP 19) le remplacent. | Inventaire BitTorrent |
| BEP 34, 35, 49, 50 | brouillons | Jamais déployés par aucun client. | Inventaire BitTorrent |
| Échange de trackers lt_trackers | µTorrent | Retiré de libtorrent 2.0, abus fréquents. | Inventaire BitTorrent |
| Antivirus en ligne, conversion vidéo, publicités, « boost » payant | µTorrent | Envoie les fichiers de l'utilisateur à un service tiers ou n'apporte rien. | Inventaire BitTorrent |
| Résolution des noms d'hôte des pairs | qBittorrent | Ralentit, consomme du DNS, ne sert à rien sur un téléphone. | Inventaire BitTorrent |
| Lancer un programme à la fin | qBittorrent, Deluge Execute | Impossible sous Android ; remplacé par les actions de fin (BU-73). | Inventaire BitTorrent |
| Chat décentralisé de BiglyBT | BiglyBT | Protocole propre à BiglyBT. L'annuaire Partage P2P (prévu pour eMule) sera plutôt étendu aux torrents. | Inventaire BitTorrent |
| CODEOWNERS (relecteurs désignés) | Outils du dépôt | Le mainteneur recevrait une demande de relecture à chaque PR, y compris chaque mise à jour Dependabot : du bruit sans gain de sécurité, les PR extérieures étant de toute façon relues avant toute fusion. | Cahier des outils du dépôt |
| Robot qui ferme les vieux tickets (stale) | Outils du dépôt | Utile aux grands projets ouverts au public ; ici il fermerait des idées encore valables. | Cahier des outils du dépôt |
| Renovate | Outils du dépôt | Fait la même chose que Dependabot, déjà en place et branché sur l'auto-fusion. | Cahier des outils du dépôt |
| OSV-Scanner, Trivy, OWASP Dependency-Check | Outils du dépôt | Mêmes bases de failles que Dependabot et la revue des dépendances. | Cahier des outils du dépôt |
| Spotless, SpotBugs | Outils du dépôt | Doublons de ktlint (style) et d'Error Prone avec CodeQL (bugs Java). | Cahier des outils du dépôt |
| Harden-Runner | Outils du dépôt | Surveille le réseau des robots, mais envoie ces données à un service extérieur. L'épinglage des actions et zizmor couvrent l'essentiel. | Cahier des outils du dépôt |
| Codecov | Outils du dépôt | Affiche la couverture des tests sur un site extérieur ; le résumé Kover de la PR 24 suffit. | Cahier des outils du dépôt |
| Firebase Test Lab (vrais téléphones dans le cloud) | Outils du dépôt | Compte Google Cloud, quota gratuit limité, et l'APK part chez Google. Les émulateurs de la CI et les essais sur appareil réel suffisent. | Cahier des outils du dépôt |
| Sentry, Crashlytics (rapports de plantage en ligne) | Outils du dépôt | Enverraient des données des utilisateurs à un tiers. L'appli a déjà ses rapports de plantage et son fichier de diagnostic, envoyés seulement si on le décide. | Cahier des outils du dépôt |
| Mergify | Outils du dépôt | L'auto-fusion GitHub fait déjà le travail. | Cahier des outils du dépôt |
| Correcteur d'orthographe automatique (typos) | Outils du dépôt | Conçu pour l'anglais : il signalerait presque chaque mot français. | Cahier des outils du dépôt |
| CONTRIBUTING, code de conduite, Discussions | Outils du dépôt | Écartés le 9 déc. tant que le projet était tenu seul ; repris le 10 déc. avec l'ouverture du projet aux contributeurs (lot 5 de la documentation). | Cahier des outils du dépôt |
| Environnement de développement en ligne (Codespaces) | Outils du dépôt | Payant au-delà d'un quota ; écarté le 9 déc., réétudié au lot 5 de la documentation (conteneur de développement). | Cahier des outils du dépôt |
| Vérification des empreintes des bibliothèques Gradle | Outils du dépôt | Excellente contre les bibliothèques trafiquées, mais chaque mise à jour Dependabot demanderait une intervention manuelle : l'auto-fusion ne marcherait plus. Reportée à la passe finale. | Cahier des outils du dépôt |

Écartées aussi par l'étude des moteurs : io_uring (interdit par SELinux sur Android), fichiers projetés en mémoire (SIGBUS, PR 12), TCP et uTP lancés en même temps vers un pair (visible, pris pour un abus), « lazy bitfield » et fausses annonces (triche), plus de requêtes que le pair n'en accepte (abus), usurpation d'un autre client (triche), cache et partage longue durée de BitComet et µTorrent (serveurs privés), remplacement de libtorrent (moins complet), TCP Fast Open (non géré, inutile), super-seeding automatique (ralentit la diffusion ; reste disponible à la main). Écartés par le cahier des protocoles : BEP 34, 35, 49, 50 (brouillons jamais déployés), BEP 8, 18, 22, 25, 26, 30 (abandonnés ou remplacés), BEP 17 (retiré de libtorrent), eD2k et Kad en IPv6 (aucun réseau compatible), PeerCache (service disparu). BEP 28, d'abord écarté, a été repris par le cahier des trackers publics (T-4). Écartés par le journal : Sentry, Crashlytics, Firebase, Bugsnag (services tiers), ACRA (redondant), envoi OpenTelemetry (serveur à héberger), envoi automatique sans accord, enregistrement de l'écran ou du texte saisi.

## Origine non retrouvée ou non citée

Fonctions pour lesquelles aucune source écrite ne nomme de modèle. Elles sont soit des créations de Partage P2P, soit des fonctions dont le cahier n'a pas noté l'inspiration. Si vous reconnaissez une origine, ouvrez un ticket « Fonction, mod ou client manquant ».

| Famille | Identifiants | Nombre |
|---|---|---|
| ED | ED-09, ED-10, ED-11, ED-17, ED-24, ED-26, ED-62, ED-65, ED-72, ED-78 | 10 |
| MOD | MOD-41, MOD-42, MOD-55, MOD-56, MOD-57, MOD-58, MOD-59, MOD-60, MOD-68, MOD-72 | 10 |
| BT | BT-01, BT-02, BT-03, BT-04, BT-06, BT-10, BT-11, BT-12, BT-13, BT-20, BT-21, BT-22, BT-23, BT-24, BT-25, BT-26, BT-27, BT-28, BT-30, BT-31, BT-32, BT-33, BT-34, BT-35, BT-40, BT-41, BT-43, BT-44, BT-50, BT-52, BT-53, BT-54, BT-55, BT-56, BT-NF-01, BT-NF-02, BT-NF-03, BT-NF-04, BT-NF-05, BT-NF-06, BT-NF-07, BT-NF-08, BT-NF-09, BT-NF-10, BT-NF-11, BT-NF-12 | 46 |
| BU | BU-1, BU-20, BU-72, BU-86, BU-151, BU-173, BU-174 | 7 |
| RE | RE-16, RE-20, RE-21, RE-23, RE-28 | 5 |
| CF | CF-1, CF-2, CF-3, CF-5, CF-7, CF-8, CF-9, CF-10, CF-11, CF-12, CF-13, CF-14, CF-15, CF-16, CF-17, CF-18, CF-19, CF-20, CF-21, CF-22, CF-23, CF-24, CF-25, CF-27, CF-28, CF-29, CF-36, CF-37, CF-38, CF-39, CF-40, CF-41, CF-43, CF-46, CF-47, CF-48, CF-49, CF-53, CF-54, CF-55, CF-56, CF-57, CF-58, CF-59, CF-60, CF-65, CF-66, CF-67, CF-68, CF-69, CF-70, CF-71, CF-74, CF-76, CF-78, CF-79, CF-80, CF-81, CF-82, CF-84, CF-85, CF-86, CF-87, CF-89, CF-90 | 65 |
| JR | JR-2, JR-6, JR-7, JR-10, JR-11, JR-12, JR-17, JR-18, JR-19, JR-20, JR-21, JR-25, JR-27, JR-29, JR-31, JR-34, JR-35, JR-36, JR-37, JR-38, JR-39, JR-40, JR-41, JR-42, JR-45, JR-46, JR-47, JR-48, JR-49, JR-50, JR-51, JR-52, JR-54, JR-55, JR-57, JR-58, JR-59, JR-60, JR-61, JR-62 | 40 |
| FX | FX-24, FX-26, FX-27, FX-28, FX-29, FX-30, FX-31, FX-32 | 8 |
| PR | PR-3, PR-5, PR-10, PR-15, PR-16 | 5 |

Les familles ED et BT (cahiers d'origine) décrivent souvent une fonction de base du protocole (eD2k, Kad, BitTorrent) sans nommer de client : leur origine est alors le protocole lui-même, indiqué dans la colonne Protocoles.

## Tenir ce document à jour

Chaque pull request qui ajoute ou change une fonction ajoute ou met à jour sa ligne dans le fichier de sa famille, `docs/origines/XX.md`, avec son origine, et met à jour [PROJETS.md](PROJETS.md) si elle ajoute un projet externe. Le robot `verifier-origines` le contrôle. Voir [docs/README.md](README.md).

Une nouvelle famille d'identifiants n'a qu'à avoir sa section `## XX` (titre en majuscules seules) : le contrôle lit la liste des familles dans ces titres, puis cherche leurs identifiants `XX-n` dans le code. Un titre en majuscules seules est donc toujours une famille, et un `PR-n` ou `T-n` écrit dans le code doit exister ici (pour citer une pull request, écrire « PR 130 », sans tiret). Il n'y a rien à ajouter dans le script, ce qui évite un conflit entre toutes les pull requests qui créent une famille.

Pour prendre un numéro dans une famille existante, lancer `python3 .github/scripts/prochain-identifiant.py XX` : il donne le numéro qui suit le plus grand pris sur main **et** dans les pull requests ouvertes (les trous ne sont jamais repris), ce qui évite que deux pull requests prennent le même (cas d'un identifiant DG pris deux fois le 30 décembre 2026). Le robot « Conflits des PR » signale aussi un numéro pris par deux pull requests ouvertes.

Pour créer une famille `XX` : créer `docs/origines/XX.md`, dont la 1re ligne est `# Famille XX de docs/ORIGINES.md`, puis une ligne vide, puis la phrase de source et le tableau (liens relatifs écrits depuis `docs/origines/`, par exemple `../PROJETS.md`) ; puis, ici, ajouter à sa place dans l'ordre alphabétique le titre `## XX` suivi d'une ligne vide et de la ligne `Lignes de cette famille : [origines/XX.md](origines/XX.md).`, et la ligne de la famille dans le tableau du résumé. Le contrôle refuse une famille hors de l'ordre alphabétique, une ligne de fonction écrite directement ici, un fichier de famille que rien ne renvoie, un titre dans un fichier de famille et un lien relatif mal écrit.
