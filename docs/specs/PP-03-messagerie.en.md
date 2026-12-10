# PP-03: messaging between Partage P2P clients (`OP_PPCHAT`)

*Version française : [PP-03-messagerie.md](PP-03-messagerie.md).*

- **Status**: in service (version 1).
- **Code**: `core/…/core/chat/ChatCodec.kt` (format), `net-ed2k/…/ed2k/Community.kt` (transport,
  receipts, rooms), `core/…/core/chat/Outbox.kt` (send queue).
- **Tests**: `ChatTest`, `MessagingTest`, `CommunityTest`, `SpecExamplesTest`.

## Motivation

The classic eD2k message (`OP_MESSAGE`, `0x4E`) only carries text: no identifier, time, receipt
or attachment. Between two Partage P2P clients, messaging uses a private opcode of the eMule
extended protocol; with any other client, `OP_MESSAGE` is still used.

## Transport

- Ordinary eMule TCP packet: protocol `0xC5`, length `u32` LE, opcode `0xE8`, payload.
- SHOULD only be sent to a client recognised by [PP-01](PP-01-reconnaissance.en.md); received from
  any other client, it MUST be ignored. The app applies this rule to every frame (private message,
  room, receipts): sent only after a Hello that proves a Partage P2P client, ignored otherwise on
  receipt (`Community.mayReceive`).
- The payload is a **frame**: first byte = kind, integers **LE**.

## Frames

### Kind 1: message

| Field | Size | Content |
|---|---|---|
| kind | `u8` | `1` |
| id | `i64` | message identifier, non-zero, chosen by the sender |
| sent at | `i64` | milliseconds since 1970 (UTC) |
| text | `u16` + bytes | UTF-8, 4,000 bytes at most |
| attachments | `u8` | count, 10 at most |
| for each attachment | | hash: `u8` + ASCII (eD2k MD4, 32 hex characters); size: `i64`; name: `u16` + UTF-8 (255 characters at most); MIME type: `u8` + ASCII |
| room | `u8` + bytes | UTF-8, 64 characters at most; length `0` = private message. Optional trailing field: when absent, it means "private message" |

The recipient MUST answer with a kind 2 frame carrying this id, **before** any filtering
(anti-spam, blocking): the sender then stops resending. A message whose id the conversation
already holds (resent after a lost receipt) is ignored. A frame with a zero id, more than 10
attachments or a length past the frame's end is ignored.

### Kinds 2 and 3: "received" and "read" receipts

| Field | Size | Content |
|---|---|---|
| kind | `u8` | `2` received, `3` read |
| count | `u8` | number of ids (200 at most) |
| ids | `i64` × count | messages concerned |

The "read" receipt is optional: the user MAY turn it off; it is then never sent.

## Behaviour

- **Send queue.** An unacknowledged private message stays queued and is resent (even after a
  restart); both clients must be online at the same time.
- **Attachments.** The file is not in the frame: it is shared over eD2k with the correspondent
  only (hash allowed for their user hash) and downloaded by its hash. A received name loses any
  path and control character.
- **Rooms.** A room message is sent once to each directory member who joined that room (tag
  `PPdr`, [PP-02](PP-02-annuaire-kad.en.md)) and is not firewalled, 200 members at most, with no
  queue and no resend (live talk). A client that did not join the room ignores it.

## Examples

Message "Salut", id `0x0102030405060708`, sent on 10 December 2025 at 10:00 UTC
(`1765360800000` ms):

<!-- exemple: chat-message -->
```text
01 08 07 06 05 04 03 02 01 00 11 b4 07 9b 01 00 00 05 00 53 61 6c 75 74 00 00
```

The same message in the "linux" room:

<!-- exemple: chat-salon -->
```text
01 08 07 06 05 04 03 02 01 00 11 b4 07 9b 01 00 00 05 00 53 61 6c 75 74 00 05 6c 69 6e 75 78
```

Message without text and one attachment `photo.jpg` (123,456 bytes, `image/jpeg`):

<!-- exemple: chat-piece-jointe -->
```text
01 08 07 06 05 04 03 02 01 00 11 b4 07 9b 01 00 00 00 00 01 20 30 31 32 33 34 35 36 37 38 39 61 62 63 64 65 66 30 31 32 33 34 35 36 37 38 39 61 62 63 64 65 66 40 e2 01 00 00 00 00 00 09 00 70 68 6f 74 6f 2e 6a 70 67 0a 69 6d 61 67 65 2f 6a 70 65 67 00
```

"Read" receipt for messages 1 and 2:

<!-- exemple: chat-lu -->
```text
03 02 01 00 00 00 00 00 00 00 02 00 00 00 00 00 00 00
```

## Security

- Messages are not encrypted by this extension; they benefit from eMule's obfuscation of the TCP
  link when it is on. Do not send secrets through it.
- Filters (blocking, anti-spam, captcha) apply after the "received" receipt.
