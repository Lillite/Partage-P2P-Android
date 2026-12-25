# Famille P de docs/ORIGINES.md

Cahier des protocoles manquants (BitTorrent et eMule) (validé le 9 déc. 2026).

| ID | Fonction | Source citée | eMule | BitTorrent | Outils | Protocoles | Code | Mélange | Licence | Statut |
|---|---|---|---|---|---|---|---|---|---|---|
| P-1 |BEP 31 : respecter « retry in » des trackers (correctif libtorrent 0003) | BEP 31 ; absent de libtorrent 2.1.3 | — | libtorrent | — | BEP 31 | net-bittorrent + libtorrent 2.1.3 (correctifs native/patches) + i2pd | — | Correctif à libtorrent (BSD-3-Clause) | Fait, PR 20 (TrackerRetryTest) |
| P-2 |Web seeds FTP (BEP 19 complet), lecteur FTP passif avec reprise et FTPS | BEP 19 | — | — | — | BEP 19 | net-bittorrent + libtorrent 2.1.3 (correctifs native/patches) + i2pd | — | Réimplémentation | Fait, PR 20 (FtpSeedsTest) |
| P-3 |Ouvrir le pare-feu IPv6 de la box (UPnP IGD 2 WANIPv6FirewallControl, PCP) | UPnP IGD 2, PCP (RFC 6887), qBittorrent (discussion forum) | — | qBittorrent | — | IPv6, UPnP, IGD 2, PCP, RFC 6887 | net-bittorrent + libtorrent 2.1.3 (correctifs native/patches) + i2pd | — | Réimplémentation | Fait, PR 20 (Ipv6FirewallTest, PortMapperTest) |
| P-4 |DHT I2P compatible i2psnark (extension i2p_dht, SAM 3.3, correctif 0004) | i2psnark (I2P), spécification i2p.net | — | i2psnark | — | DHT, I2P, SAM 3.3 | net-bittorrent + libtorrent 2.1.3 (correctifs native/patches) + i2pd | — | Correctifs à libtorrent et i2pd (BSD-3-Clause) | Fait, PR 20 (I2pDhtTest, I2psnarkInteropTest) |
| P-5 |Trackers UDP sur I2P (Datagram 2/3, correctif i2pd 0001) | I2P (spécification juin 2025), i2pd | — | — | i2pd | I2P | net-bittorrent + libtorrent 2.1.3 (correctifs native/patches) + i2pd | — | Correctifs à libtorrent et i2pd (BSD-3-Clause) | Fait, PR 20 (I2pUdpTrackerTest) |
| P-6 |Pays des pairs IPv6 (base DB-IP Lite IPv6) | DB-IP | — | — | DB-IP | IPv6 | net-bittorrent + libtorrent 2.1.3 (correctifs native/patches) + i2pd | — | Base DB-IP Lite (CC BY 4.0), téléchargée par le téléphone | Fait, PR 20 (GeoIpTest) |
| P-7 |NAT-T compatible eMuleAI : rendez-vous par buddy ou serveur, perçage, uTP (OP_RENDEZVOUS, OP_HOLEPUNCH, OP_SERVINGBUDDYPULL) | eMuleAI 1.6 (code lu), analyse eMuleBB | eMuleAI, eMuleBB | — | — | uTP, OP_RENDEZVOUS, OP_HOLEPUNCH, OP_SERVINGBUDDYPULL | net-ed2k + jed2k | Combine : eMuleAI + eMuleBB | Réimplémentation | Fait, PR 20 (EmuleAiInteropTest contre le vrai eMuleAI 1.6 sous Wine) |
| P-8 |Intelligent Chunk Selection (ICS) : ET_INCOMPLETEPARTS 0x3D, OP_FILEINCSTATUS 0x8E, modes RELEASE/SPREAD/SHARE | mods eMule, eMuleAI | eMuleAI, mods | — | — | OP_FILEINCSTATUS | net-ed2k + jed2k | Combine : eMuleAI + mods | Réimplémentation | Fait, PR 20 (IcsTest) |
