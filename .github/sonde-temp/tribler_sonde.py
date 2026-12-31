"""Sonde temporaire : quelles adresses d'amorçage Tribler (py-ipv8) répondent à une demande d'introduction."""
import asyncio, sys
from ipv8.community import Community, CommunitySettings
from ipv8.keyvault.crypto import default_eccrypto
from ipv8.messaging.interfaces.udp.endpoint import UDPEndpoint
from ipv8.peer import Peer
from ipv8.peerdiscovery.network import Network

ADDRS = [("130.161.119.206", 6421), ("130.161.119.206", 6422), ("131.180.27.155", 6423), ("131.180.27.156", 6424),
         ("131.180.27.161", 6427), ("131.180.27.161", 6521), ("131.180.27.161", 6522), ("131.180.27.162", 6523),
         ("131.180.27.162", 6524), ("130.161.119.215", 6525), ("130.161.119.215", 6526), ("130.161.119.201", 6527),
         ("130.161.119.201", 6528)]
GOT = set()

class Sonde(Community):
    community_id = bytes.fromhex("7e313685c1912a141279f8248fc8db5899c5df5a")  # DiscoveryCommunity
    def introduction_response_callback(self, peer, dist, payload):
        GOT.add(tuple(peer.address))

async def main():
    ep = UDPEndpoint(0)
    await ep.open()
    c = Sonde(CommunitySettings(my_peer=Peer(default_eccrypto.generate_key("curve25519")), endpoint=ep, network=Network()))
    for _ in range(4):
        for a in ADDRS:
            c.walk_to(a)
        await asyncio.sleep(5)
    print("| Adresse Tribler | Répond |\n| --- | --- |")
    for a in ADDRS:
        print(f"| {a[0]}:{a[1]} | {'oui' if a in GOT else 'non'} |")
    await c.unload(); ep.close()

asyncio.run(main())
