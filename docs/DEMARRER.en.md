# Getting started with Partage P2P

*Version française : [DEMARRER.md](DEMARRER.md).*

This guide goes from installing to the first download, without changing any setting: defaults are chosen to go as fast as possible without overloading the phone ([ADR 0009](adr/0009-valeurs-par-defaut-au-maximum-utile.en.md)).

## 1. Install

1. On the phone, open the site's [Download](https://lillite.github.io/Partage-P2P-Android/en/telecharger.html) page, or the latest [GitHub release](https://github.com/Lillite/Partage-P2P-Android/releases).
2. Take the **arm64-v8a** APK: it fits almost all recent phones. The other files are for older 32-bit phones (armeabi-v7a), emulators (x86_64) or all of them at once (universal, larger). Files ending in “-debug.apk” are the debug build, larger, kept for diagnostics: take the file without “-debug”.
3. Open the file. Android asks you to allow installs from the browser or file manager: allow it for that app only.
4. Optional but recommended: check the file with its SHA-256 checksum or its signature (Download page, and [REPRODUCTIBLE.en.md](REPRODUCTIBLE.en.md) to rebuild it yourself).

Android 9 or newer is required. Later updates happen inside the app (Settings › Updates), which checks that the new version is signed with the same key before installing it ([ADR 0011](adr/0011-mise-a-jour-integree-par-les-releases-github-signature-verifiee.en.md)).

## 2. First launch

The welcome wizard is a few screens long, and everything can be changed later in Settings:

1. **Networks**: BitTorrent, eMule (servers) and Kad, all set to the maximum; untick those you do not want.
2. **Where files go**: the phone's Download folder by default, and Download/eMule for eMule, both visible from a computer over USB; you can choose another folder, including on an SD card or a USB drive (from Android 11; before that, only the app's own folder on the card), or have finished eMule files copied elsewhere. A card in FAT32 holds no file over 4 GiB: the app warns you when it downloads there, and exFAT has no such limit.
3. **Permissions**, none required: notifications (progress, finished downloads, messages), local network (opening the router port through UPnP), all files (sharing or saving anywhere), unrestricted battery (transfers with the screen off).
4. **Port test**: checks from the Internet that the router really opened the port. If it is closed, everything still works, with fewer sources.
5. **eMule**: its automatic profile and its live connection (only when eMule is on).

The networks start as soon as the wizard closes, even with "Skip". Android then asks for the permissions still missing.

Then the **Home** tab shows each network's state, current transfers, speeds and free space; Settings › All networks shows every network, its real state and a button to test it. The wizard can be seen again from Settings, and technical words are explained in Settings › Help and glossary.

## 3. First search

1. Open the **Search** tab and type a few words.
2. The search queries eD2k servers, Kad, public sites, your indexers and the DHT index at the same time. The **Sites** button picks the sources.
3. Identical results are grouped: one line per content, with its number of sources. Known fakes and suspicious files are marked.
4. More pages come on demand, at the bottom of the list.

## 4. First download

- Touch a result, then **Download**: the app picks the right network (BitTorrent or eMule).
- A magnet or ed2k link or a `.torrent` file opened from another app always asks for confirmation before starting.
- Follow it in the **Torrents** tab (BitTorrent) or **eMule** › Transfers. Finished files go to the folder chosen in Settings › Finished files.

## 5. eMule in practice

- **High ID or low ID**: with a low ID, the phone cannot be reached from outside (router or carrier). The app tries to open the port (UPnP, NAT-PMP) and uses callbacks through a server or a Kad contact; a low ID still downloads, often more slowly.
- **Queue**: on eMule, you wait your turn at each source. Sharing your own files raises your credits and shortens the wait.
- **Servers**: the list keeps itself up to date; eMule › Servers shows those in use.

## 6. Useful settings

| Need | Where |
|---|---|
| Choose networks and search sources | Settings › Networks and sources |
| eMule on Wi-Fi only | Settings › eMule › Connection |
| Limit speeds or schedule a reduced speed | Settings › Reduced speed and scheduler |
| Choose the finished files folder | Settings › Finished files |
| Theme, start tab, tab order | Settings › App, battery and storage |
| Every setting and its default value | [REGLAGES.en.md](REGLAGES.en.md) |

## 7. If something goes wrong

- **A network stays "starting"**: Settings › All networks, then the network's test button.
- **A bug or a crash**: Settings › Health centre › Log, crashes and reports. The report is cleaned (addresses and keys masked) and only sent with your consent. You can also open an issue from the [Community](https://lillite.github.io/Partage-P2P-Android/en/communaute.html) page.
- **Your IP address** is visible to other peers on BitTorrent and eD2k: use a VPN or the I2P network to hide it.
