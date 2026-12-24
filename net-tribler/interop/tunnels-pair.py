"""
LH-13, LH-14, LH-21: three real tunnel nodes (py-ipv8's TunnelCommunity on the Rust engine
ipv8-rust-tunnels, as Tribler 8.4 runs them) under Tribler's tunnel community id, on 127.0.0.1,
for the interop test of the Kotlin tunnels. All three relay and exit BitTorrent traffic.
Prints one JSON line per event on stdout:
  {"ready": [ports]}               the three nodes listen and know each other
  {"flags": {mid: [flags]}}        flags each node learned from the Kotlin node (every 2 s)
Ends when stdin closes or after 120 s. Needs PYIPV8_SRC (py-ipv8's folder) and ipv8-rust-tunnels.
"""
import asyncio
import json
import os
import sys
from binascii import unhexlify

sys.path.insert(0, os.environ["PYIPV8_SRC"])

from ipv8.keyvault.crypto import default_eccrypto  # noqa: E402
from ipv8.messaging.anonymization.community import TunnelCommunity, TunnelSettings  # noqa: E402
from ipv8.peer import Peer  # noqa: E402
from ipv8.peerdiscovery.network import Network  # noqa: E402
from ipv8_rust_tunnels import PEER_FLAG_EXIT_BT, PEER_FLAG_EXIT_IPV8, PEER_FLAG_RELAY  # noqa: E402
from ipv8_rust_tunnels.endpoint import Endpoint as RustEndpoint  # noqa: E402


class TriblerTunnels(TunnelCommunity):
    community_id = unhexlify("a3591a6bd89bbaca0974062a1287afcfbc6fd6bc")


def say(**kw):
    print(json.dumps(kw), flush=True)


async def main():
    nodes = []
    for _ in range(3):
        endpoint = RustEndpoint(0, "127.0.0.1")
        await endpoint.open()
        settings = TunnelSettings(my_peer=Peer(default_eccrypto.generate_key("curve25519")), endpoint=endpoint,
                                  network=Network(), max_peers=30)
        settings.peer_flags = {PEER_FLAG_RELAY, PEER_FLAG_EXIT_BT, PEER_FLAG_EXIT_IPV8}
        community = TriblerTunnels(settings)
        community.on_endpoint_open()
        # the engine's default exit socket is [::]:0, which fails where IPv6 is off (os error 97)
        community.engine.set_exit_address(("127.0.0.1", 0))
        nodes.append((endpoint, community))
    ports = [e.get_address()[1] for e, _ in nodes]
    for _, c in nodes:
        for p in ports:
            c.walk_to(("127.0.0.1", p))

    async def walk():
        while True:
            for _, c in nodes:
                for p in c.get_peers():
                    c.send_introduction_request(p)
                for p in ports:
                    c.walk_to(("127.0.0.1", p))
            await asyncio.sleep(1)

    async def report():
        while True:
            await asyncio.sleep(2)
            seen = {}
            for _, c in nodes:
                for peer, flags in c.candidates.items():
                    if peer.address[1] not in ports:
                        seen[peer.mid.hex()] = sorted(flags)
            say(flags=seen)

    walker = asyncio.ensure_future(walk())
    reporter = asyncio.ensure_future(report())
    await asyncio.sleep(2)
    say(ready=ports)
    loop = asyncio.get_running_loop()
    stdin = asyncio.ensure_future(loop.run_in_executor(None, sys.stdin.read))
    await asyncio.wait([stdin], timeout=120)
    walker.cancel()
    reporter.cancel()
    for e, c in nodes:
        await c.unload()
        await e.close()
    os._exit(0)


asyncio.run(main())
