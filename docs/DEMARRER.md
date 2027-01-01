# Démarrer avec Partage P2P

*English version: [DEMARRER.en.md](DEMARRER.en.md).*

Ce guide va de l'installation au premier téléchargement, sans rien régler : les valeurs par défaut sont choisies pour aller au plus vite sans surcharger le téléphone ([ADR 0009](adr/0009-valeurs-par-defaut-au-maximum-utile.md)).

## 1. Installer

1. Sur le téléphone, ouvrez la page [Télécharger](https://lillite.github.io/Partage-P2P-Android/telecharger.html) du site, ou la dernière [release GitHub](https://github.com/Lillite/Partage-P2P-Android/releases).
2. Prenez l'APK **arm64-v8a** : il convient à presque tous les téléphones récents. Les autres fichiers servent aux anciens téléphones 32 bits (armeabi-v7a), aux émulateurs (x86_64) ou à tous à la fois (universel, plus lourd). Les fichiers qui finissent par « -debug.apk » sont la version de débogage, plus lourde, gardée pour le diagnostic : prenez le fichier sans « -debug ».
3. Ouvrez le fichier. Android demande d'autoriser l'installation depuis le navigateur ou le gestionnaire de fichiers : acceptez pour cette application seulement.
4. Facultatif mais conseillé : vérifiez le fichier avec son empreinte SHA-256 ou sa signature (page Télécharger, et [REPRODUCTIBLE.md](REPRODUCTIBLE.md) pour le recompiler vous-même).

Il faut Android 9 ou plus récent. Les mises à jour suivantes se font dans l'appli (Réglages › Mises à jour), qui vérifie que la nouvelle version est signée par la même clé avant de l'installer ([ADR 0011](adr/0011-mise-a-jour-integree-par-les-releases-github-signature-verifiee.md)).

## 2. Premier lancement

L'assistant de bienvenue tient en quelques écrans, et tout peut être changé plus tard dans Réglages :

1. **Réseaux** : BitTorrent, eMule (serveurs) et Kad, tous réglés au maximum ; décochez ceux dont vous ne voulez pas.
2. **Où vont les fichiers** : le dossier Téléchargements du téléphone par défaut, et Téléchargements/eMule pour eMule, visibles depuis un ordinateur en USB ; vous pouvez choisir un autre dossier, y compris sur une carte SD ou une clé USB (à partir d'Android 11 ; avant, seulement le dossier de l'appli sur la carte), ou faire copier les fichiers eMule terminés ailleurs. Une carte au format FAT32 n'accepte aucun fichier de plus de 4 Gio : l'appli prévient quand elle y télécharge, et le format exFAT n'a pas cette limite.
3. **Autorisations**, aucune obligatoire : notifications (progression, fin de téléchargement, messages), réseau local (ouvrir le port de la box par UPnP), tous les fichiers (partager ou enregistrer n'importe où), batterie sans restriction (transferts écran éteint).
4. **Test du port** : vérifie depuis Internet que la box a bien ouvert le port. Fermé, tout marche quand même, avec moins de sources.
5. **eMule** : son profil automatique et sa connexion en direct (seulement si eMule est activé).

Les réseaux démarrent dès que l'assistant se ferme, même avec « Passer ». Android demande alors les autorisations encore manquantes.

Ensuite, l'onglet **Accueil** montre l'état de chaque réseau, les transferts en cours, les débits et l'espace libre ; Réglages › Tous les réseaux montre chaque réseau, son état réel et un bouton pour le tester. L'assistant se revoit dans Réglages › Revoir l'assistant de démarrage, et les mots techniques sont expliqués dans Réglages › Aide et glossaire.

## 3. Première recherche

1. Ouvrez l'onglet **Recherche** et tapez quelques mots.
2. La recherche interroge en même temps les serveurs eD2k, Kad, les sites publics, vos indexeurs et l'index DHT. Le bouton **Sites** choisit les sources.
3. Les résultats identiques sont regroupés : une ligne par contenu, avec le nombre de sources. Les faux connus et les fichiers suspects sont marqués.
4. D'autres pages arrivent à la demande, en bas de la liste.

## 4. Premier téléchargement

- Touchez un résultat, puis **Télécharger** : l'appli choisit le réseau qui convient (BitTorrent ou eMule).
- Un lien magnet, ed2k ou un fichier `.torrent` ouvert depuis une autre appli demande toujours une confirmation avant de démarrer.
- Le suivi se fait dans l'onglet **Torrents** (BitTorrent) ou **eMule** › Transferts. Les fichiers terminés vont dans le dossier choisi dans Réglages › Fichiers terminés.

## 5. eMule en pratique

- **ID haut ou ID bas** : avec un ID bas, le téléphone n'est pas joignable de l'extérieur (box ou opérateur). L'appli tente d'ouvrir le port (UPnP, NAT-PMP) et utilise le rappel par un serveur ou un contact Kad ; un ID bas télécharge quand même, souvent plus lentement.
- **File d'attente** : sur eMule, on attend son tour chez chaque source. Partager vos propres fichiers fait monter vos crédits et raccourcit l'attente.
- **Serveurs** : la liste est tenue à jour seule ; eMule › Serveurs montre ceux qui sont utilisés.

## 6. Réglages utiles

| Besoin | Où |
|---|---|
| Choisir les réseaux et les sources de recherche | Réglages › Réseaux et sources |
| eMule en Wi-Fi seulement | Réglages › eMule › Connexion |
| Limiter les débits ou planifier une vitesse réduite | Réglages › Vitesse réduite et planificateur |
| Choisir le dossier des fichiers terminés | Réglages › Fichiers terminés |
| Thème, onglet d'ouverture, ordre des onglets | Réglages › Application, batterie et stockage |
| Tous les réglages et leur valeur par défaut | [REGLAGES.md](REGLAGES.md) |

## 7. En cas de problème

- **Un réseau reste « en cours de démarrage »** : Réglages › Tous les réseaux, puis le bouton de test du réseau.
- **Un bug ou un plantage** : Réglages › Centre de santé › Journal, plantages et rapports. Le rapport est nettoyé (adresses et clés masquées) et ne part qu'avec votre accord. Vous pouvez aussi ouvrir un ticket depuis la page [Communauté](https://lillite.github.io/Partage-P2P-Android/communaute.html).
- **Votre adresse IP** est visible des autres pairs sur BitTorrent et eD2k : utilisez un VPN ou le réseau I2P pour la masquer.
