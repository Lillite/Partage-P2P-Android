# Project Discord server: maintainer's guide

*Version française : [DISCORD.md](DISCORD.md).*

The Discord server is created and moderated by the maintainer, focused on developing the app. This guide gives every step, in order; everything else (rules, robot, website, link in the app) is already ready in the repository. Requirements SI-56 to SI-64 of [ORIGINES.md](ORIGINES.md#si). The public rules are in [COMMUNAUTE.en.md](COMMUNAUTE.en.md).

Menu names are those of the Discord desktop or browser app; they sometimes move, the feature stays the same. Channel names stay in French, as on the server.

## 1. Create the server

1. In Discord, the "+" button at the bottom of the server list, then "Create My Own", "For a club or community".
2. Name: "Partage P2P". Icon: the file [site/icone.svg](../site/icone.svg) exported as PNG, or the preview image `site/apercu.png`.

## 2. Enable Community features

Server Settings › "Enable Community" › "Get Started". The wizard asks for:

- a verified email address on the moderation team's accounts;
- the **verification level**: choose "Medium" (Discord account older than 5 minutes) or "High" (server member for more than 10 minutes before talking);
- the **explicit content filter**: "Scan messages from all members";
- the rules channel: "règles" (created in step 3); the Discord updates channel: "journal-modération".

## 3. Channels (SI-57)

| Category | Channel | Use | Who writes |
|---|---|---|---|
| Accueil | règles | FR and EN rules (text of [COMMUNAUTE.md](COMMUNAUTE.md) then of [COMMUNAUTE.en.md](COMMUNAUTE.en.md)) | Maintainer |
| Accueil | annonces | New versions, posted by the robot (announcement channel) | Robot |
| Accueil | bienvenue | Project presentation and links: website, repository, Discussions, forms | Maintainer |
| Développement | général-dev | Code and architecture | Everyone |
| Développement | compiler-et-tester | Building, running tests, CI ([ROBOTS.en.md](ROBOTS.en.md)) | Everyone |
| Développement | bittorrent, emule, i2p | One channel per network | Everyone |
| Développement | interface | Screens, ergonomics, accessibility | Everyone |
| Développement | traduction | Translations of the app and the docs | Everyone |
| Retours | bugs | First help, then a GitHub issue (form) | Everyone |
| Retours | idées | Proposals, then an issue or a Discussion | Everyone |
| Robots | robots-github | Merged PRs, issues, dashboard regressions | Robot |
| English | english | Discussion in English | Everyone |
| Modération (private) | journal-modération | AutoMod alerts and moderation actions | Moderation |
| Vocal | réunion-dev | Occasional meetings | Everyone |

For "règles", "annonces" and "robots-github": Edit Channel › Permissions › role `@everyone` › "Send Messages" denied. For "journal-modération": private channel, visible only to Maintainer and Moderation. "annonces" can be an announcement channel ("Announcement" type) that other servers follow; in that case a robot message only reaches followers after clicking "Publish" under the message. A normal text channel works too.

## 4. Roles (SI-58)

Server Settings › Roles, in this order (highest to lowest):

| Role | Special permissions |
|---|---|
| Mainteneur (maintainer) | Administrator |
| Modération (moderation) | Manage Messages (delete; pin too as long as Discord keeps pinning in this permission), "Pin Messages" if that permission shows in the list, Timeout Members, Kick, Ban, View Audit Log |
| Contributeur (contributor) | no moderation permission; visible colour |
| Traduction (translation) | no moderation permission |
| Testeur (tester) | no moderation permission |
| Robot | no permission; for an app added later (a webhook has no role) |

Only Maintainer and Moderation can pin, time out or kick: check that `@everyone` and the other roles have neither "Manage Messages" nor "Pin Messages" (if it exists), nor "Timeout Members", "Kick", "Ban", nor "Mention @everyone, @here and All Roles".

## 5. AutoMod (SI-60)

Server Settings › AutoMod. First enable the rules suggested by Discord (mention spam, spam, commonly flagged words). Then two "Custom Keyword" rules:

1. In a terminal, at the root of the repository: `python3 .github/scripts/discord.py automod`. The command prints the expressions of rule 1 and the keyword list of rule 2; nothing is published or sent.
2. **Rule "Liens de partage et clés"** (sharing links and keys): paste the regular expressions ("Regex" field): magnet links, ed2k links, passkeys in a text or an announce address, invitations to other servers. In "Allow", add the three forms of the server's own invite (step 6) so it stays allowed: `discord.gg/CODE`, `discord.com/invite/CODE` and `discordapp.com/invite/CODE`. Responses: "Block message" (with the message: "Sharing links, keys and invites are forbidden, see #règles") and "Send alert" to "journal-modération".
3. **Rule "Trackers privés"** (private trackers): paste the keyword list as is: domains of the private trackers known to the app, plus the names you want to block. Those names go into a file of yours, outside the repository, one per line, given to the command: `python3 .github/scripts/discord.py automod --noms ~/noms-trackers.txt`. The command's output is copied nowhere but into AutoMod (neither a channel nor a repository file). Same responses: block the message and alert "journal-modération".
4. Exemptions: Maintainer and Moderation roles, "journal-modération" channel.

Discord accepts at most 10 expressions of 260 characters and 1,000 keywords per rule; the command respects these limits (one more rule if the list goes over 1,000).

## 6. Permanent invite and widget

1. Right-click "bienvenue" › "Invite People" › "Edit invite link": expire "Never", max uses "No limit". Keep the address (`https://discord.gg/…`).
2. Server Settings › Widget: enable "Enable Server Widget", invite channel "bienvenue". Copy the "Server ID".
3. On GitHub: Settings › Secrets and variables › Actions › **Variables** tab › "New repository variable":
   - `SITE_DISCORD_INVITATION` = the invite address;
   - `SITE_DISCORD_ID` = the server ID.

   These are public values (they show on the website). At the next publication (one hour at most), the Community page shows the invite button and the widget, loaded only when the visitor clicks ([SITE.en.md](SITE.en.md)).

## 7. Robot webhooks (SI-61 to SI-63)

1. Edit the "annonces" channel › Integrations › Webhooks › "New Webhook". Name "Partage P2P". "Copy Webhook URL".
2. On GitHub: Settings › Secrets and variables › Actions › **Secrets** tab › "New repository secret": `DISCORD_WEBHOOK_ANNONCES` = that address.
3. Same for the "robots-github" channel: secret `DISCORD_WEBHOOK_ROBOTS`.
4. Optional: secret `DISCORD_NOMS_AUTOMOD`, with the same names as the file given to `--noms` (step 5), separated by commas. The robot then also refuses a title that contains one of those names. Without this secret, it applies the patterns and the app's domains, not those names.

A webhook address lets anyone write in the channel: it only goes into the secrets, never into a message or a file. If it leaks, delete it in Discord and create another.

Then the robot [`discord.yml`](../.github/workflows/discord.yml) announces every release in "annonces" (after the `main` build that published it, when a final version is published, or as soon as it is published if done by hand) (French then English, link, SHA-256 checksums of the APKs) and posts to "robots-github" merged PRs, new issues and the night's dashboard regressions (an interoperability cell that passed and now fails, a build that is no longer reproducible). Its messages have no mention (nobody is notified) and no link preview, and go through the privacy and personal-data checks before sending: a refused message is not sent. AutoMod does not read webhook messages: the robot therefore applies those rules itself (patterns, domains, and the names of the optional `DISCORD_NOMS_AUTOMOD` secret) and does not send a title that breaks them; a refused PR does not stop the others being announced; Discord markup and addresses written in a title are neutralised. Without the secrets, it does nothing and says so in its summary. Trial: Actions › Discord › Run workflow (the message is shown without being sent; tick "Envoyer vraiment" to send it).

## 8. After creation

- Pin in "bienvenue": the website, the repository, Discussions, issue forms.
- Server Settings › Welcome Screen (Community): point to "règles" and "bienvenue".
- In the app, Settings › Application › "Communauté" opens the website's Community page, where the invite is available (SI-64).
