# Public search sites

[Version française](sources-publiques.md)

This page says how Partage P2P chooses, queries and marks the public torrent search sites, from
every country and in every language (RS cahier, lot 20). It covers public sites only: sites that
need an account are handled apart, and none is named here.

## Where the sites come from

- **Prowlarr's public list**, read again every week by the app: one definition per site (address,
  search page, how the results are read). Jackett's definitions missing from Prowlarr are added.
- **Definitions written for the app**, for the sites Prowlarr and Jackett read with code rather
  than a definition. They are written anew: Jackett's code (GPL-2.0 only) is not copied.
- **Built-in sources** (The Pirate Bay, YTS, Internet Archive, LimeTorrents, Knaben, Torrents-CSV,
  BTDigg, Bitsearch…), queried by their own code.

## By language and by country

The sites screen (Search › Sites) sorts the sites by language, the largest first, then by country
when a language has several ("Portuguese (Brazil)"). A chosen language filters the list, with
"Turn all on" and "Turn all off". "Turn all on" never turns on a site that needs an account, a site
kept off on purpose, an adult site or a site marked as a possible copy: each stays one tap away.

## The sites turned on by default

- The app's own list, checked by hand.
- Plus every public site the Monday probe advises: alive, median answer within 8 s, at least two
  answers out of three, not for adults, no sign of a fake copy.
- Never: a site that needs an account, a source already built in (queried once only), an adult
  site, a cracked software site, a site reachable only through I2P or only in HTTP. These sites stay
  in the list, and each can be turned on by hand.
- Once the user turns a site on or off, their choice stays as it is.

## The Monday probe

The `sites-publics.yml` robot tries the home page of every public site each Monday: three requests
at most per site, two seconds apart, eight sites at a time, half an hour at most in all. It gets
round no anti-robot check: a site showing one is noted "browser needed". It publishes
`sites-publics.json` on the `donnees-sites` branch, which the app reads with its weekly list. A
survey that does not look like the real sites (under 30 % alive, over 40 % signs of a copy, half
as many sites as the week before) is not published, and a ticket says so.

## Fake copies

The probe notes three signs: the page moves to a domain that is in none of the site's addresses, it
offers a program to install (.exe, .msi, .dmg, .scr, .bat), or it has no magnet or .torrent link. A
site showing one is turned off by default and marked "Possible copy". For a site of the app's own
list, only the program to install counts. No site is taken off the list: the user has the last word.

## Politeness

Each public site gets one request at a time, at least two seconds apart. After a "too many
requests" (429) or "service unavailable" (503) answer, the site rests a minute, then twice as long
at each new answer of the kind, up to an hour. The pause is kept from one start to the next.

## What is never shown

A name of child abuse material is never shown, in the search, the Flux or the index, whatever the
source, with no setting to change it.
