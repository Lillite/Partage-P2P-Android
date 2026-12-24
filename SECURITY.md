# Sécurité

## Signaler une faille

Merci de **ne pas** ouvrir de ticket public pour une faille de sécurité.
Utilise le signalement privé de GitHub : onglet **Security › Report a vulnerability**
(https://github.com/Lillite/Partage-P2P-Android/security/advisories/new).

Indique si possible la version de l’appli (nom de l’APK), le téléphone, et les étapes
pour reproduire. Une réponse arrive en général sous quelques jours, et au plus tard sous 14 jours.
La correction est publiée dans une nouvelle version, et la faille décrite dans un avis de sécurité
une fois corrigée (avec ton accord, ton nom peut y être cité).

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

## Politique de sécurité du développement

Les pratiques suivies (analyse CodeQL, Detekt, fuzzing, audit de l'APK par MobSF, Scorecard,
dépendances vérifiées chaque jour, actions épinglées par empreinte, compilations reproductibles)
sont décrites dans [docs/SECURITE.md](docs/SECURITE.md) et [docs/OPENSSF.md](docs/OPENSSF.md).

---

# Security (English)

## Reporting a vulnerability

Please do **not** open a public issue for a security vulnerability. Use GitHub's private
reporting: **Security › Report a vulnerability** tab
(https://github.com/Lillite/Partage-P2P-Android/security/advisories/new).

If possible, give the app version (APK name), the phone and the steps to reproduce. An answer
usually comes within a few days, and at the latest within 14 days. The fix is published in a new
version, and the vulnerability is described in a security advisory once fixed (with your consent,
your name can be credited).

## Supported versions

Only the latest version published in the [Releases](https://github.com/Lillite/Partage-P2P-Android/releases)
receives fixes.

## Verifying an APK

Every APK published by the CI carries a signed attestation proving it was built by this
repository, from a precise commit:

```
gh attestation verify PartageP2P-….apk -R Lillite/Partage-P2P-Android
```

The SHA-256 fingerprint of the signing certificate is given in the notes of every release and
never changes. Development security practices: [docs/SECURITE.en.md](docs/SECURITE.en.md) and
[docs/OPENSSF.en.md](docs/OPENSSF.en.md).
