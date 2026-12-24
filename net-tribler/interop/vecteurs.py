import sys, json, os, time  # noqa: E401
sys.path.insert(0, os.environ['TRIBLER_SRC'])  # LH-21: how src/test/resources/tribler-vecteurs.json was made
from ipv8.keyvault.crypto import default_eccrypto
from pony.orm import db_session
import lz4.frame
from tribler.core.database.store import MetadataStore
from tribler.core.database.orm_bindings.torrent_metadata import entries_to_chunk
from tribler.core.database.serialization import TorrentMetadataPayload, REGULAR_TORRENT
from ipv8.messaging.payload import NewIntroductionRequestPayload, IntroductionRequestPayload
from ipv8.messaging.payload_headers import BinMemberAuthenticationPayload, GlobalTimeDistributionPayload
from ipv8.messaging.serialization import default_serializer

key = default_eccrypto.generate_key('curve25519')
out = {}
out['private_bin'] = key.key_to_bin().hex()
out['public_bin'] = key.pub().key_to_bin().hex()
out['mid'] = key.key_to_hash().hex()
msg = b'Partage P2P vecteur de signature'
out['sig_msg'] = msg.hex()
out['sig'] = default_eccrypto.create_signature(key, msg).hex()

mds = MetadataStore(':memory:', key, disable_sync=True)
with db_session:
    ents = []
    for i in range(30):
        md = mds.TorrentMetadata(title=f"Linux distribution image numéro {i} — édition spéciale", infohash=bytes([i + 1]) * 20,
                                 size=1000000 + i, tracker_info="udp://tracker.example.invalid:1337/announce", timestamp=1700000000000 + i, id_=1000 + i)
        md.health.seeders = i
        md.health.leechers = 2 * i
        md.health.last_check = 1700000000 + i
        ents.append(md)
    # a signed one, as a channel publisher would make
    payload = TorrentMetadataPayload(REGULAR_TORRENT, 0, key.pub().key_to_bin()[10:], 77, 0, 1700000099999, bytes.fromhex('ab' * 20), 4242, 1600000000,
                                     "Signed entry", "tags", "http://tracker.example.invalid/announce")
    data = default_serializer.pack_serializable(payload)
    sig = default_eccrypto.create_signature(key, data)
    out['signed_entry'] = (data + sig).hex()
    chunk, last = entries_to_chunk(ents, 1300, include_health=True)
    out['chunk'] = chunk.hex()
    out['chunk_count'] = last
    out['first_title'] = ents[0].title
big = ("Tribler " * 400).encode()
out['lz4_plain'] = big.hex()
out['lz4_frame'] = lz4.frame.compress(big).hex()
out['lz4_linked'] = lz4.frame.compress(os.urandom(100) * 2000, block_size=lz4.frame.BLOCKSIZE_MAX64KB, block_linked=True, content_checksum=True, block_checksum=True).hex()
# intro request, new style, exactly as py-ipv8 packs it
prefix = b'\x00\x02' + bytes.fromhex('9aca62f878969c437da9844cba29a134917e1648')
pl = NewIntroductionRequestPayload(('1.2.3.4', 5), ('192.168.1.2', 6), ('8.7.6.5', 4), 1234, False, False, True, False, False, False, False, True, b'')
packed = prefix + bytes([234]) + default_serializer.pack_serializable_list([BinMemberAuthenticationPayload(key.pub().key_to_bin()), GlobalTimeDistributionPayload(99), pl])
out['intro_new'] = (packed + default_eccrypto.create_signature(key, packed)).hex()
json.dump(out, open(sys.argv[1], 'w'), indent=1)
lin = bytes.fromhex(out['lz4_linked'])
print(len(chunk), last, len(lin))
# health as Tribler sends it (HealthPayload of ListOf nested items)
from tribler.core.content_discovery.payload import HealthPayload, HealthFormat
hp = HealthPayload(2, [HealthFormat(bytes.fromhex('c3' * 20), 7, 42, 1337, 'udp://tracker.example.invalid:80'), HealthFormat(bytes.fromhex('c4' * 20), 1, 2, 3, '')], b'')
out['health_payload'] = default_serializer.pack_serializable(hp).hex()
# a deleted entry, then a torrent
from tribler.core.database.serialization import DeletedMetadataPayload, DELETED
dp = DeletedMetadataPayload(DELETED, 0, bytes(64), bytes.fromhex('ee' * 64))
dd = default_serializer.pack_serializable(dp)
out['deleted_then_torrent'] = (dd + default_eccrypto.create_signature(key, dd) + bytes.fromhex(out['signed_entry'])).hex()
json.dump(out, open(sys.argv[1], 'w'), indent=1)
