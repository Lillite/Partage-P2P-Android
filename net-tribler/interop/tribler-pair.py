"""
LH-3, LH-4, LH-21: a real Tribler Content Discovery community (Tribler's own code, on py-ipv8),
on 127.0.0.1, for the interop test of net-tribler. Prints one JSON line per event on stdout:
  {"ready": port}                  listening, one torrent known ("Debian ... netinst")
  {"peer": mid}                    our Kotlin node was introduced and verified
  {"peers": [[mid, port], ...]}    every peer verified so far, each time a new one comes (LH-18)
  {"results": [titles]}            what the Kotlin node answered to Tribler's search for "ubuntu"
Ends when stdin closes or after 90 s. Needs TRIBLER_SRC (Tribler's src folder) and pyipv8, pony, lz4.
"""
import asyncio
import json
import os
import sys
import tempfile
import time

sys.path.insert(0, os.environ["TRIBLER_SRC"])

from ipv8.keyvault.crypto import default_eccrypto  # noqa: E402
from ipv8.messaging.interfaces.udp.endpoint import UDPEndpoint  # noqa: E402
from ipv8.peer import Peer  # noqa: E402
from ipv8.peerdiscovery.network import Network  # noqa: E402
from pony.orm import db_session  # noqa: E402

from tribler.core.content_discovery.community import ContentDiscoveryCommunity, ContentDiscoverySettings  # noqa: E402
from tribler.core.database.store import MetadataStore  # noqa: E402
from tribler.core.notifier import Notification, Notifier  # noqa: E402
from tribler.core.torrent_checker.healthdataclasses import HealthInfo  # noqa: E402

DEBIAN = bytes.fromhex("d1" * 20)


class Checker:
    def __init__(self):
        self.torrents_checked = {DEBIAN: HealthInfo(DEBIAN, 12, 3, int(time.time()))}


def say(**kw):
    print(json.dumps(kw), flush=True)


async def main():
    key = default_eccrypto.generate_key("curve25519")
    notifier = Notifier()
    # a file, not ":memory:": Tribler reads answers on another thread, with its own connection
    db = os.path.join(tempfile.mkdtemp(prefix="tribler-pair-"), "metadata.db")
    mds = MetadataStore(db, key, disable_sync=True, notifier=notifier)
    with db_session:
        md = mds.TorrentMetadata(title="Debian 13.2 netinst amd64", infohash=DEBIAN, size=754974720,
                                 tracker_info="udp://tracker.example.invalid:6969/announce")
        md.health.seeders = 12
        md.health.leechers = 3
        md.health.last_check = int(time.time())
    endpoint = UDPEndpoint(port=0, ip="127.0.0.1")
    await endpoint.open()
    settings = ContentDiscoverySettings(my_peer=Peer(key), endpoint=endpoint, network=Network(),
                                        metadata_store=mds, torrent_checker=Checker(), notifier=notifier)
    community = ContentDiscoveryCommunity(settings)
    results = []
    notifier.add(Notification.remote_query_results, lambda **kw: results.extend(r["name"] for r in kw["results"]))
    say(ready=endpoint.get_address()[1])

    stdin_closed = asyncio.Event()
    loop = asyncio.get_running_loop()
    loop.add_reader(sys.stdin.fileno(), lambda: sys.stdin.readline() or stdin_closed.set())
    deadline = time.time() + 90
    searched = False
    told_peer = False
    told = set()
    while time.time() < deadline and not stdin_closed.is_set():
        peers = community.get_peers()
        if peers and not told_peer:
            told_peer = True
            say(peer=peers[0].mid.hex())
        now = {(p.mid.hex(), p.address[1]) for p in peers}
        if now - told:
            told |= now
            say(peers=sorted([m, port] for m, port in told))
        if peers and not searched:
            searched = True
            community.send_search_request(txt_filter='"ubuntu"', hide_xxx=False, first=1, last=50)
        if results:
            say(results=sorted(set(results)))
            results.clear()
        await asyncio.sleep(0.2)
    await community.unload()
    endpoint.close()


asyncio.run(main())
