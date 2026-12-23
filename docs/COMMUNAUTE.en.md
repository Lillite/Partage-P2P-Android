# Community rules

*Version française : [COMMUNAUTE.md](COMMUNAUTE.md).*

These rules apply to the project's Discord server, GitHub Discussions, issues and the website comments. They are copied as is into the "règles" channel of the Discord server ([DISCORD.en.md](DISCORD.en.md)), and summarised on the website's Community page with a link to this document. Requirement SI-59 of [ORIGINES.md](ORIGINES.md#si).

## The topic

We talk about developing Partage P2P: code, architecture, tests, interface, translation, documentation, bugs and ideas. The server is not a place to exchange files.

## What is forbidden

1. No link to copyrighted content, no request for copyrighted content (films, series, music, games, software, books…), in any form: magnet link, ed2k link, .torrent file, file name to search for.
2. No name, domain, screenshot or example of a private tracker or discreet community. Say "private trackers" in general.
3. No passkey, no login or password, no IP address, no personal data (yours or anyone else's). In a log or screenshot shared for a bug, hide them first: the app's log already masks known secrets, check anyway.
4. For tests, only free files: Linux distributions, free software, public domain or freely licensed works.
5. No invitation to another server, no advertising, no mass messages.
6. Respect everyone: no insults, no harassment, no discrimination. Beginners are welcome: everyone started one day.

## Where to post

- A bug: describe it in the "bugs" channel for first help, then open an issue with the [bug form](https://github.com/Lillite/Partage-P2P-Android/issues/new/choose) (the app's log helps a lot: Réglages › Centre de santé › Journal, plantages et rapports, the app's "Settings › Health centre › Log, crashes and reports" page).
- An idea: the "idées" channel, then an issue or a GitHub Discussion, where the history is kept.
- A security flaw: never in public. Use [GitHub private reporting](https://github.com/Lillite/Partage-P2P-Android/security/advisories/new) ([SECURITE.en.md](SECURITE.en.md)).
- In English: the "english" channel.

## Moderation

Moderation is done by the maintainer and the moderation team. Sanctions are graduated: reminder of the rule, 24-hour timeout, ban. A message breaking points 1 to 3 is deleted at once, often by the server's automatic filter. When in doubt, ask before posting.

GitHub Discussions stays the project's reference place: what is decided on Discord is carried over to an issue or a Discussion.

## Maintainer settings (once)

These repository settings can only be changed from the maintainer's GitHub page (the robots have
no access to them). Everything else is already in the repository.

1. **Enable Discussions**: Settings › General › Features › tick "Discussions". GitHub then creates
   its default categories; the forms of [.github/DISCUSSION_TEMPLATE/](../.github/DISCUSSION_TEMPLATE/)
   apply by themselves to four of them, through their identifier:

   | Category (identifier) | Format | Use | Form |
   |---|---|---|---|
   | Announcements (`announcements`) | announcement, only the maintainer posts | versions, important changes | none |
   | Q&A (`q-a`) | question / answer, an answer can be marked | help with the app, a setting, a network | `q-a.yml` |
   | Ideas (`ideas`) | open discussion | ideas before an "Idée" issue | `ideas.yml` |
   | General (`general`) | open discussion | development: code, tests, interface, translation, documentation | `general.yml` |
   | Show and tell (`show-and-tell`) | open discussion | configurations, automations, measurements | `show-and-tell.yml` |
   | Polls (`polls`) | poll | choices put to the community | none (GitHub accepts none) |

   Do not rename these categories: the identifier would follow the new name and the form would no
   longer apply. Descriptions can be changed freely. The site comments (Giscus,
   [SITE.en.md](SITE.en.md)) also use Discussions.
2. **Financial support (optional)**: open an account on a platform (GitHub Sponsors, Liberapay,
   Open Collective, Ko-fi), remove the "#" of its line in
   [.github/FUNDING.yml](../.github/FUNDING.yml) with the account name, then tick Settings ›
   General › Features › "Sponsorships". The repository's "Sponsor" button and the link on the
   site's Community page then appear. As long as no line is active,
   nothing is shown.
3. **Translation on Weblate (optional)**: steps in [TRADUIRE.en.md](TRADUIRE.en.md).
4. **OpenSSF Best Practices badge (optional)**: answers prepared in [OPENSSF.en.md](OPENSSF.en.md).
5. **Discord server**: step-by-step guide in [DISCORD.en.md](DISCORD.en.md).
