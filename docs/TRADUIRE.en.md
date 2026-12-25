# Translating Partage P2P

*Version française : [TRADUIRE.md](TRADUIRE.md).*

The app is written in French (the original language) and translated into English. Any other
language is welcome. This document says **where the texts are**, **how to translate them**
(through Weblate, a pull request or an issue), **what the CI checks** and **how the maintainer
opens the project on Weblate**. Requirement DOC-27 of the documentation cahier (batch 5), linked
to batch L (CF-61, CF-62) of [ORIGINES.md](ORIGINES.md#cf) ([reader's guide](ORIGINES.en.md)).

## Where the texts are

| Texts | Files (French = base) | Format | Translations |
|---|---|---|---|
| App screens, by area | `app/src/main/res/values/strings.xml` and `app/src/main/res/values/strings_<area>.xml` | Android resources | `app/src/main/res/values-<language>/` (same file names) |
| Engines (unified search, eD2k, BitTorrent, engine settings) | `<module>/src/main/resources/fr/lillite/partage/<package>/i18n/messages.properties` for `core`, `search`, `net-ed2k`, `net-bittorrent` | Java Properties in UTF-8 | `messages_<language>.properties` next to it |
| Extensions (separate APKs) | `extension-python/src/main/res/values/strings.xml`, `extension-rar/src/main/res/values/strings.xml` | Android resources | the module's `values-<language>/` |
| What's new in each version | `app/src/main/assets/nouveautes.txt`, then one file per change in `app/src/main/assets/nouveautes/fr/` (`YYYY-MM-DD-subject.txt`, read in name order after the base file) | text, `# title` sections under a `## YYYY-MM-DD` date | `nouveautes-en.txt` and the file of the same name in `nouveautes/en/` (same sections, same order) |
| Documentation | `docs/*.md` | Markdown | `docs/*.en.md` (English only today) |
| Languages offered by Android 13+ | `app/src/main/res/xml/locales_config.xml` | XML | one line per language |

The areas (`strings_<area>.xml`) keep two work streams from changing the same file at the same
time; a new area appears with each batch of screen translation. Engine texts live in
`.properties` files because the engines do not depend on Android (future desktop version).

## Translation rules

1. **Values stay identical**: `%1$s`, `%2$d`, `{0}`, `{1}` are replaced by the app; they must all
   be present in the translation, with none added. The CI checks it for English (`StringsTest`
   for the app; `TextsTest`, `SearchTextsTest`, `Ed2kTextsTest` and `BtTextsTest` for the
   engines).
2. **No invented text**: a sentence you cannot translate stays in French, and the app then shows
   it in French rather than a wrong translation.
3. **P2P words** keep their technical meaning: High ID / Low ID (eMule), seed, magnet, tracker,
   passkey, DHT, Kad. When in doubt, the app's Help and glossary page explains them.
4. **Data is not translated**: release tags (Remux, MULTi…), names of clients, networks and
   protocols, log lines, file names.
5. **Nothing private**: no real example of a private tracker, passkey, IP address or nickname
   ([INTERDITS.md](INTERDITS.md)).
6. **Tone**: the French app uses the informal "tu"; in other languages, follow the usual practice
   of apps in that language.

## Three ways to translate

### Through Weblate (the simplest, no tool needed)

Once the project is open on Weblate (see below), anyone translates in the browser, sentence by
sentence, with the French base alongside. Weblate proposes the changes to the repository through
a pull request. Like every outside pull request, it is reviewed (security included) and then the
maintainer decides; it is never merged automatically.

### Through a pull request

1. Copy the French file of the area into `values-<language>/` (same name), or
   `messages.properties` to `messages_<language>.properties`.
2. Translate the values, never the names (`name="…"`, keys before the `=`).
3. For a new language: add it to `locales_config.xml` and to the app's language picker
   (`AppLanguage.CHOICES`, in `app/src/main/kotlin/fr/lillite/partage/i18n/AppLanguage.kt`).
   "Automatique" only switches to a language once it is complete (`AppLanguage.READY`);
   French and English are; a phone in any other language keeps French, the language of
   `res/values`, which the parts Android draws itself (tiles, shortcuts, services) also read.
   For the engines, the language is added to `Texts.LANGUAGES`
   (`core/src/main/kotlin/fr/lillite/partage/core/i18n/Texts.kt`) once its files are complete:
   the tests then require every key in that language.
4. Run `python3 scripts/verifier-local.py` (or let the CI do it) and follow the
   [pull request template](../.github/pull_request_template.md).

### Through an issue

A badly translated text, a missing one, one cut off on screen, or a new language: the
[Traduction](https://github.com/Lillite/Partage-P2P-Android/issues/new?template=8-traduction.yml)
(translation) form.

## Choosing the language in the app

Réglages › Apparence et affichage › Langue (Settings › Appearance and display › Language:
Automatique, Français, English). On Android 13 and later, the choice is also in Android's
settings (Apps › Partage P2P › Language). Screens change at once; notifications and widgets take
the new language at the next start of the app.

## Opening the project on Weblate (maintainer, once)

Weblate hosts free software projects for free (Hosted Weblate "Libre" offer). Steps:

1. Sign in to [hosted.weblate.org](https://hosted.weblate.org/) with a GitHub account.
2. "Add new translation project", **Libre** offer (free, approved by the Weblate team): name
   "Partage P2P", project website `https://lillite.github.io/Partage-P2P-Android/`, source
   language **French**.
3. First component "Appli":
   - repository `https://github.com/Lillite/Partage-P2P-Android.git`, branch `main`;
   - version control system **GitHub pull request** (Weblate pushes to its own copy and opens a
     pull request; it never gets write access to the repository);
   - format **Android String Resource**, file mask `app/src/main/res/values-*/strings.xml`,
     monolingual base file `app/src/main/res/values/strings.xml`, template for new languages
     `app/src/main/res/values/strings.xml`;
   - translation licence: GPL-3.0-or-later (the app's).
4. **Component discovery** add-on, so that every area and every engine becomes a component with
   no manual setting, with these two rules:

   | Rule | Expression | Base file | Format |
   |---|---|---|---|
   | App areas | `app/src/main/res/values-(?P<language>[^/]*)/strings_(?P<component>[^/]*)\.xml` | `app/src/main/res/values/strings_{{ component }}.xml` | Android String Resource |
   | Engines | `(?P<component>core\|search\|net-ed2k\|net-bittorrent)/src/main/resources/fr/lillite/partage/(?P<paquet>[a-z0-9]+)/i18n/messages_(?P<language>[^/.]+)\.properties` | `{{ component }}/src/main/resources/fr/lillite/partage/{{ paquet }}/i18n/messages.properties` (also the template for a new language) | Java Properties (UTF-8) |

   The `paquet` group is needed because the package folder is not always the module name
   (`ed2k` for `net-ed2k`, `bittorrent` for `net-bittorrent`).
   The two extensions (separate APKs) are translated through two more components, created by
   hand like the first one: masks `extension-python/src/main/res/values-*/strings.xml` and
   `extension-rar/src/main/res/values-*/strings.xml`, base file `values/strings.xml` of the same
   module. The RAR extension has no translation yet (no `values-en`), and no CI test compares the
   extensions' texts yet.
5. In the GitHub repository: Settings › Webhooks › Add webhook, URL
   `https://hosted.weblate.org/hooks/github/`, content type `application/json`, "push" event
   only. Weblate then re-reads the repository at every merge.
6. Optional: add Weblate's badge to the README (Weblate gives it under "Share").

These steps give Weblate no write access to the repository: every translation arrives through a
reviewed pull request.

## What the CI checks

- `StringsTest` (app): every French text of the app has its English translation, with the same
  values (`%1$s`…), and "Automatique" follows the phone into French or English (French for any other language).
- `TextsTest`, `SearchTextsTest`, `Ed2kTextsTest`, `BtTextsTest` (engines): same keys and same
  `{0}` values in English.
- `releases.py` ("Notes et ordre des releases" robot): warns if `nouveautes-en.txt` does not have
  the same sections, in the same order, as `nouveautes.txt`, files of `nouveautes/en/` and
  `nouveautes/fr/` included.
- `verifier-origines.py`: every document in `docs/` has its English version `.en.md`, linked both
  ways.
- `verifier-communaute.py`: this document does mention every folder of translatable texts of the
  repository.
