# Traduire Partage P2P

*English version: [TRADUIRE.en.md](TRADUIRE.en.md).*

L'appli est écrite en français (langue d'origine) et traduite en anglais. Toute autre langue est
bienvenue. Ce document dit **où sont les textes**, **comment les traduire** (par Weblate, par une
pull request ou par un ticket), **ce que vérifie la CI** et **comment le mainteneur ouvre le projet
sur Weblate**. Exigence DOC-27 du cahier de documentation (lot 5), en lien avec le lot L
(CF-61, CF-62) d'[ORIGINES.md](ORIGINES.md#cf).

## Où sont les textes

| Textes | Fichiers (français = base) | Format | Traductions |
|---|---|---|---|
| Écrans de l'appli, par zone | `app/src/main/res/values/strings.xml` et `app/src/main/res/values/strings_<zone>.xml` | ressources Android | `app/src/main/res/values-<langue>/` (mêmes noms de fichiers) |
| Moteurs (recherche unifiée, eD2k, BitTorrent, réglages des moteurs) | `<module>/src/main/resources/fr/lillite/partage/<paquet>/i18n/messages.properties` pour `core`, `search`, `net-ed2k`, `net-bittorrent` | Java Properties en UTF-8 | `messages_<langue>.properties` à côté |
| Extensions (APK séparés) | `extension-python/src/main/res/values/strings.xml`, `extension-rar/src/main/res/values/strings.xml` | ressources Android | `values-<langue>/` du module |
| Nouveautés de chaque version | `app/src/main/assets/nouveautes.txt`, puis un fichier par changement dans `app/src/main/assets/nouveautes/fr/` (`AAAA-MM-JJ-sujet.txt`, lus dans l'ordre des noms après le fichier de base) | texte, sections `# titre` sous une date `## AAAA-MM-JJ` | `nouveautes-en.txt` et le fichier du même nom dans `nouveautes/en/` (mêmes sections, même ordre) |
| Documentation | `docs/*.md` | Markdown | `docs/*.en.md` (anglais seulement aujourd'hui) |
| Langues proposées par Android 13+ | `app/src/main/res/xml/locales_config.xml` | XML | une ligne par langue |

Les zones (`strings_<zone>.xml`) évitent que deux chantiers modifient le même fichier en même
temps ; une nouvelle zone apparaît avec chaque lot de traduction des écrans. Les textes des
moteurs sont dans des fichiers `.properties` parce que les moteurs ne dépendent pas d'Android
(future version pour ordinateur).

## Règles de traduction

1. **Les valeurs restent identiques** : `%1$s`, `%2$d`, `{0}`, `{1}` sont remplacés par l'appli ;
   ils doivent tous être présents dans la traduction, sans en ajouter. La CI le vérifie pour
   l'anglais (`StringsTest` pour l’appli ; `TextsTest`, `SearchTextsTest`, `Ed2kTextsTest` et `BtTextsTest` pour les moteurs).
2. **Aucun texte inventé** : une phrase qu'on ne sait pas traduire reste en français, l'appli la
   montre alors en français plutôt qu'une traduction fausse.
3. **Les mots du P2P** gardent leur sens technique : ID haute / ID basse (eMule), seed, magnet,
   tracker, passkey, DHT, Kad. En cas de doute, la page Aide et glossaire de l'appli les explique.
4. **Les données ne se traduisent pas** : étiquettes de release (Remux, MULTi…), noms de clients,
   de réseaux et de protocoles, lignes du journal, noms de fichiers.
5. **Rien de privé** : aucun exemple réel de tracker privé, de passkey, d'adresse IP ou de pseudo
   ([INTERDITS.md](INTERDITS.md)).
6. **Ton** : l'appli tutoie en français ; dans les autres langues, suivre l'usage courant des
   applications de la langue.

## Trois façons de traduire

### Par Weblate (le plus simple, sans outil)

Une fois le projet ouvert sur Weblate (voir plus bas), chacun traduit dans le navigateur, phrase par
phrase, avec la base française à côté. Weblate propose les changements au dépôt par une pull
request. Comme toute pull request extérieure, elle est relue (y compris sous l'angle de la
sécurité) puis le mainteneur décide ; elle n'est jamais fusionnée automatiquement.

### Par une pull request

1. Copier le fichier français de la zone dans `values-<langue>/` (même nom), ou
   `messages.properties` en `messages_<langue>.properties`.
2. Traduire les valeurs, jamais les noms (`name="…"`, clés avant le `=`).
3. Pour une nouvelle langue : l'ajouter à `locales_config.xml` et au choix de la langue de l'appli
   (`AppLanguage.CHOICES`, dans `app/src/main/kotlin/fr/lillite/partage/i18n/AppLanguage.kt`).
   « Automatique » ne passe à une langue que quand elle est complète (`AppLanguage.READY`) ;
   le français et l'anglais le sont ; un téléphone dans une autre langue garde le français, celui de
   `res/values`, que lisent aussi les parties dessinées par Android (tuiles, raccourcis, services).
   Pour les moteurs, la langue s'ajoute à `Texts.LANGUAGES`
   (`core/src/main/kotlin/fr/lillite/partage/core/i18n/Texts.kt`) une fois ses fichiers
   complets : les tests exigent alors chaque clé dans cette langue.
4. Lancer `python3 scripts/verifier-local.py` (ou laisser la CI le faire) et suivre le
   [modèle de pull request](../.github/pull_request_template.md).

### Par un ticket

Un texte mal traduit, absent, coupé à l'écran, ou une nouvelle langue : le formulaire
[Traduction](https://github.com/Lillite/Partage-P2P-Android/issues/new?template=8-traduction.yml).

## Choisir la langue dans l'appli

Réglages › Apparence et affichage › Langue (Automatique, Français, English). Sur
Android 13 et plus, le choix est aussi dans les réglages d'Android (Applis › Partage P2P ›
Langue). Les écrans changent aussitôt ; les notifications et widgets prennent la nouvelle langue
au prochain démarrage de l'appli.

## Ouvrir le projet sur Weblate (mainteneur, une fois)

Weblate héberge gratuitement les projets libres (offre « Libre » de Hosted Weblate). Étapes :

1. Se connecter à [hosted.weblate.org](https://hosted.weblate.org/) avec son compte GitHub.
2. « Ajouter un nouveau projet de traduction », offre **Libre** (gratuite, validée par l'équipe de
   Weblate) : nom « Partage P2P », site du projet
   `https://lillite.github.io/Partage-P2P-Android/`, langue source **français**.
3. Premier composant « Appli » :
   - dépôt `https://github.com/Lillite/Partage-P2P-Android.git`, branche `main` ;
   - système de contrôle de version **GitHub pull request** (Weblate pousse dans sa copie et ouvre
     une pull request ; il n'a jamais le droit d'écrire dans le dépôt) ;
   - format **Android String Resource**, masque `app/src/main/res/values-*/strings.xml`,
     fichier de base monolingue `app/src/main/res/values/strings.xml`, modèle pour une nouvelle
     langue `app/src/main/res/values/strings.xml` ;
   - licence de la traduction : GPL-3.0-or-later (celle de l'appli).
4. Extension **Découverte de composants** (Component discovery), pour que chaque zone et chaque
   moteur devienne un composant sans réglage à la main, avec ces deux règles :

   | Règle | Expression | Fichier de base | Format |
   |---|---|---|---|
   | Zones de l'appli | `app/src/main/res/values-(?P<language>[^/]*)/strings_(?P<component>[^/]*)\.xml` | `app/src/main/res/values/strings_{{ component }}.xml` | Android String Resource |
   | Moteurs | `(?P<component>core\|search\|net-ed2k\|net-bittorrent)/src/main/resources/fr/lillite/partage/(?P<paquet>[a-z0-9]+)/i18n/messages_(?P<language>[^/.]+)\.properties` | `{{ component }}/src/main/resources/fr/lillite/partage/{{ paquet }}/i18n/messages.properties` (aussi modèle d'une nouvelle langue) | Java Properties (UTF-8) |

   Le groupe `paquet` sert parce que le dossier du paquet n'est pas toujours le nom du module
   (`ed2k` pour `net-ed2k`, `bittorrent` pour `net-bittorrent`).
   Les deux extensions (APK séparés) se traduisent par deux composants de plus, créés à la main
   comme le premier : masques `extension-python/src/main/res/values-*/strings.xml` et
   `extension-rar/src/main/res/values-*/strings.xml`, fichier de base `values/strings.xml` du
   même module. L'extension RAR n'a encore aucune traduction (pas de `values-en`), et aucun test
   de la CI ne compare encore les textes des extensions.
5. Dans le dépôt GitHub : Settings › Webhooks › Add webhook, adresse
   `https://hosted.weblate.org/hooks/github/`, type `application/json`, événement « push »
   seulement. Weblate relit alors le dépôt à chaque fusion.
6. Facultatif : ajouter le badge de Weblate au README (Weblate le donne dans « Partager »).

Ces étapes ne donnent à Weblate aucun droit d'écriture sur le dépôt : chaque traduction arrive par
une pull request relue.

## Ce que vérifie la CI

- `StringsTest` (app) : chaque texte français de l'appli a sa traduction anglaise, avec les mêmes
  valeurs (`%1$s`…), et « Automatique » suit le téléphone en français ou en anglais (le français pour toute autre langue).
- `TextsTest`, `SearchTextsTest`, `Ed2kTextsTest`, `BtTextsTest` (moteurs) : mêmes clés et mêmes
  valeurs `{0}` en anglais.
- `releases.py` (robot « Notes et ordre des releases ») : prévient si `nouveautes-en.txt` n'a pas
  les mêmes sections, dans le même ordre, que `nouveautes.txt`, fichiers de `nouveautes/en/` et
  `nouveautes/fr/` compris.
- `verifier-origines.py` : chaque document de `docs/` a sa version anglaise `.en.md`, liée dans
  les deux sens.
- `verifier-communaute.py` : ce document cite bien chaque dossier de textes traduisibles du dépôt.
