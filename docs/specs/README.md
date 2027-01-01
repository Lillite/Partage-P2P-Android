# Spécifications des extensions de protocole de Partage P2P

*English version: [README.en.md](README.en.md).*

Ce dossier décrit, octet par octet, chaque extension que Partage P2P ajoute aux protocoles
eD2k et Kad. Le but : qu'un autre client puisse les implémenter et parler avec Partage P2P sans
lire notre code. Chaque spécification est écrite depuis le code et ses tests, jamais de mémoire.

## Conventions

- Les mots **DOIT**, **NE DOIT PAS**, **DEVRAIT**, **NE DEVRAIT PAS** et **PEUT** ont le sens
  de MUST, MUST NOT, SHOULD, SHOULD NOT et MAY du [RFC 2119](https://www.rfc-editor.org/rfc/rfc2119)
  et du [RFC 8174](https://www.rfc-editor.org/rfc/rfc8174).
- `u8`, `u16`, `u32`, `i32`, `i64` : entiers non signés ou signés de 1, 2, 4 ou 8 octets.
  L'ordre des octets est indiqué pour chaque format (« LE » petit-boutiste, « BE » gros-boutiste) :
  les formats d'origine eMule sont LE ; certains formats internes sont BE, ce qui est signalé.
- Les exemples hexadécimaux marqués `<!-- exemple: … -->` sont **vérifiés en CI** : le test
  `SpecExamplesTest` (module `net-ed2k`) les compare à la sortie du vrai codec de l'appli, dans les documents français
  et anglais. Un exemple faux fait échouer ce test, donc la CI.
- Les adresses des exemples sont des adresses de documentation
  ([RFC 5737](https://www.rfc-editor.org/rfc/rfc5737), [RFC 3849](https://www.rfc-editor.org/rfc/rfc3849)) ;
  aucune donnée réelle d'utilisateur n'y figure.

## Registre

| Élément | Valeur | Transport | Spécification |
|---|---|---|---|
| Tag de Hello `PPx` | version des extensions | Hello eD2k (`OP_HELLO` / `OP_HELLOANSWER`) | [PP-01](PP-01-reconnaissance.md) |
| Tag de Hello et de source Kad `PPv6` | adresse IPv6 joignable | Hello eD2k, sources Kad | [PP-01](PP-01-reconnaissance.md) |
| Tag de Hello et de source Kad `PPnt` | adresse UDP publique de la traversée de NAT | Hello eD2k, sources Kad | [PP-01](PP-01-reconnaissance.md), [PP-05](PP-05-traversee-nat-udp.md) |
| Mot-clé Kad `partagep2pannuaire` | annuaire des utilisateurs | publication de mot-clé Kad | [PP-02](PP-02-annuaire-kad.md) |
| Tags Kad `PPdv`, `PPda`, `PPdn`, `PPdc`, `PPdl`, `PPdf`, `PPdi`, `PPde`, `PPdb`, `PPdt`, `PPdr`, `PPds` | fiche d'annuaire | entrée de mot-clé Kad | [PP-02](PP-02-annuaire-kad.md) |
| Opcode `0xE8` (`OP_PPCHAT`) | messagerie | protocole étendu eMule `0xC5`, TCP | [PP-03](PP-03-messagerie.md) |
| Opcode `0xE7` (`OP_SHAREDINDEX`) | recherche dans l'index d'un autre utilisateur | protocole étendu eMule `0xC5`, TCP | [PP-04](PP-04-echange-index.md) |
| Octet de tête `0xA9` | traversée de NAT par UDP | UDP, port dédié | [PP-05](PP-05-traversee-nat-udp.md) |
| Signature `PPLAN` | annonce sur le réseau local | UDP multicast `239.255.77.84:4673` | [PP-06](PP-06-reseau-local.md) |
| Port UDP tiré une fois (`vuze-dht-port.txt`) | DHT de Vuze et BiglyBT (protocole existant) | UDP | [PP-07](PP-07-dht-vuze.md) |
| Chemins `/api/v2/` | API compatible qBittorrent (protocole existant, écarts) | HTTP ou HTTPS, port de l'interface web | [PP-08](PP-08-api-qbittorrent.md) |
| Cible SHA-1(empreinte + `partage-avis`), sels `partage-torrents-N` | avis signés et listes de torrents | DHT Vuze, éléments mutables BEP 44 | [PP-09](PP-09-avis-et-listes.md) |
| Port UDP tiré une fois (`tribler-port.txt`) | réseau Tribler : IPv8, Content Discovery (protocole existant) | UDP | [PP-10](PP-10-tribler.md) |
| Liste `anonymes.txt`, drapeaux des tunnels | tunnels anonymes de Tribler : circuits, torrents anonymes, recherches par un circuit (protocole existant) | UDP (même socket), SOCKS5 local | [PP-11](PP-11-tunnels-tribler.md) |

Les opcodes `0xE7` et `0xE8` ne sont utilisés ni par eMule 0.50 ni par aMule 2.3.3 ; `0x8E` est
laissé à ICS (`OP_FILEINCSTATUS`) et `0xAA` au NAT-T d'eMuleAI (`OP_NATT_ENDPOINT_HINT`). Les tags
nommés commencent tous par `PP` pour ne pas croiser ceux d'un autre client.
`0xA6` et `0xA7`, par UDP, sont le rappel NAT des serveurs Lugdunum
(demande au serveur, puis transmission à l'autre client), que l'appli emploie sans y rien ajouter (TM-1).

## Règles communes

1. **Jamais à un client qui ne l'a pas annoncé.** Un paquet de PP-03 ou PP-04 NE DEVRAIT être
   envoyé qu'à un client reconnu comme Partage P2P (PP-01) ; un paquet de ces opcodes venant d'un
   autre client DOIT être ignoré. L'implémentation le fait pour PP-03 (`Community.mayReceive`) et
   PP-04 (`IndexExchange`).
2. **Décodage défensif.** Un décodeur NE DOIT PAS lever d'erreur sur une entrée mal formée : il
   l'ignore. Les décodeurs de l'appli rendent `null` ou ignorent l'entrée ; ils sont fuzzés (Jazzer
   pour ChatCodec et SharedIndex, entrées aléatoires dans le `FuzzTest` de `net-ed2k` pour
   l'annuaire, l'annonce locale, STUN et les trames NAT-T).
3. **Compatibilité.** Un champ ajouté plus tard va à la fin d'un format, et un lecteur DOIT
   ignorer ce qui suit les champs qu'il connaît, sauf mention contraire.
4. **Vie privée.** L'annuaire, le partage de l'index et l'annonce sur le réseau local sont
   coupés par défaut et activés par l'utilisateur. Exception : les adresses `PPv6` et `PPnt`
   (PP-01) sont publiées par défaut dans le Hello et les sources Kad, car elles servent à
   télécharger ; deux réglages les coupent.

## Proposer une évolution

Une modification d'un format passe par une PR qui met à jour la spécification (français et anglais), l'exemple
hexadécimal et le test dans la même PR. Une rupture de compatibilité DOIT augmenter le numéro de
version du format concerné.
