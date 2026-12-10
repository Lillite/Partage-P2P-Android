# PP-01: recognition between Partage P2P clients

*Version française : [PP-01-reconnaissance.md](PP-01-reconnaissance.md).*

- **Status**: in service (version 1).
- **Code**: `net-ed2k/…/ed2k/Ed2kLinks.kt` (`tags()`, `isPartage`, `onKadSource`), `ModName.kt`.
- **Tests**: `PartageLinksTest`, `ModNameTest`, `EmuleAiInteropTest`, `SpecExamplesTest`.

## Motivation

Two Partage P2P clients must recognise each other at the first Hello to turn on their extensions
(messaging, index, IPv6 links and NAT traversal), without sending anything unknown to other
clients: some anti-leech mods penalise tags they do not know.

## Recognition

A client is recognised as Partage P2P if either condition holds:

1. its Hello carries the named tag `PPx`;
2. its mod string (`CT_MOD_VERSION`) starts with `Partage`.

The mod string sent is `Partage`, or `Partage <chosen name>` when the user picks a name accepted by
the anti-impersonation rules of common mods (limited punctuation, no string containing "emule", no
leading `[`). The mod string is enough at the first meeting; the `PP*` tags only go into a Hello
for a client already recognised or already met at the same address and port.

## Hello tags

Ordinary eD2k named tags (type byte, name length `u16` LE, name, value), added to the Hello tag
list. A reader MUST accept every eMule string form (`TAGTYPE_STRING` and the compact strings
`TAGTYPE_STR1` to `TAGTYPE_STR16`).

| Tag | Type | Value | Present |
|---|---|---|---|
| `PPx` | integer | extensions version, currently `1` | always |
| `PPv6` | string | `[IPv6 address]:port`, eD2k TCP port listened to over IPv6 | when a reachable global IPv6 address exists and the setting is on |
| `PPnt` | string | `a.b.c.d:port`, public UDP address of the NAT traversal, learnt through STUN | when NAT traversal is on and STUN answered |

Examples (output of jed2k's tag serialiser):

<!-- exemple: hello-ppx -->
```text
03 03 00 50 50 78 01 00 00 00
```

`03`: 32-bit integer; `03 00`: 3-byte name; `50 50 78`: "PPx"; `01 00 00 00`: 1.

<!-- exemple: hello-ppv6 -->
```text
02 04 00 50 50 76 36 13 00 5b 32 30 30 31 3a 64 62 38 3a 3a 31 30 5d 3a 34 36 36 32
```

`02`: string; name "PPv6"; length `0x13`; "[2001:db8::10]:4662".

<!-- exemple: hello-ppnt -->
```text
1f 04 00 50 50 6e 74 31 39 32 2e 30 2e 32 2e 31 30 3a 34 36 36 35
```

`1f`: 15-byte compact string (`TAGTYPE_STR15`); name "PPnt"; "192.0.2.10:4665".

## Kad source tags

The same `PPv6` and `PPnt` tags are added to the sources the client publishes on Kad for its
shared files. A client looking for sources that is itself firewalled MAY use them to reach a
firewalled source (Kad source type 3, 5 or 6): directly over IPv6, or through the NAT traversal of
[PP-05](PP-05-traversee-nat-udp.en.md). Other clients ignore these tags.

## Security

- `PPv6` and `PPnt` reveal a reachable address; they are only published while the user keeps
  these settings on (on by default) and never while eMule is bound to a VPN.
- A received `PPnt` address goes through the IP filter and bans before any connection; this is
  not yet the case for a `PPv6` address, nor for incoming IPv6 connections (open problem).
- Recognition **does not authenticate**: any client can send `PPx` or a mod string starting with
  `Partage`. It only avoids sending unknown packets to other clients; no security decision may
  rely on it.
