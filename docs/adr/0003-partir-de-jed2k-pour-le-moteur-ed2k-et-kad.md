# ADR 0003 : Partir de jed2k pour le moteur eD2k et Kad

*English version: [0003-partir-de-jed2k-pour-le-moteur-ed2k-et-kad.en.md](0003-partir-de-jed2k-pour-le-moteur-ed2k-et-kad.en.md).*

- Date : 8 déc. 2026
- Statut : acceptée

## Contexte

Il n'existe pas de bibliothèque eD2k/Kad maintenue en Java ou en Kotlin. aMule et eMule sont en C++ et liés à leur interface (wxWidgets, MFC). jed2k (Andrey Pavlov, Apache-2.0) est un moteur eD2k et Kad en Java pur, utilisable sur Android.

## Décision

Intégrer jed2k dans `third-party/jed2k` (commit `bc10ef8a7c966ccde1590a1077b32f01ac94122a`) et le faire évoluer librement, la logique propre à Partage P2P vivant dans `net-ed2k` (Kotlin). Interopérabilité vérifiée en CI contre de vrais clients (aMule 2.3.3, eMuleAI 1.6).

## Conséquences

- Moteur entièrement modifiable : obfuscation, AICH, crédits, file d'attente officielle, échange de sources, Kad 2 complet, NAT-T eMuleAI, extensions Partage P2P.
- Plus de mise à jour possible depuis l'amont (projet peu actif) : nous en assumons la maintenance.
- Licence Apache-2.0 compatible avec la GPL-3.0 de l'appli.

## Options écartées

- Porter aMule en natif par JNI : énorme surface C++, interface mêlée au moteur, compilation Android lourde.
- Écrire un moteur depuis zéro : des mois de travail pour retrouver ce que jed2k fait déjà.

## Références

`third-party/jed2k/`, `net-ed2k/`, [PROJETS.md](../PROJETS.md).
