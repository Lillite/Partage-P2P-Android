# Sécurité

## Signaler une faille

Merci de **ne pas** ouvrir de ticket public pour une faille de sécurité.
Utilise le signalement privé de GitHub : onglet **Security › Report a vulnerability**
(https://github.com/Lillite/Partage-P2P-Android/security/advisories/new).

Indique si possible la version de l’appli (nom de l’APK), le téléphone, et les étapes
pour reproduire. Une réponse arrive en général sous quelques jours.

## Versions suivies

Seule la dernière version publiée dans les [Releases](https://github.com/Lillite/Partage-P2P-Android/releases)
reçoit des corrections.

## Vérifier un APK

Chaque APK publié par la CI porte une attestation signée qui prouve qu'il a été construit
par ce dépôt, depuis un commit précis :

```
gh attestation verify PartageP2P-….apk -R Lillite/Partage-P2P-Android
```

L'empreinte SHA-256 du certificat de signature est rappelée dans les notes de chaque release
et ne change jamais.
