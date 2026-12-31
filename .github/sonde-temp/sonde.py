#!/usr/bin/env python3
"""Sonde temporaire (fil « Élargir les serveurs et nœuds », 31 déc. 2026), lancée une fois depuis une
machine GitHub : dit quelles adresses trouvées répondent vraiment. Écrit un rapport Markdown."""
import os, random, socket, struct, sys, time, urllib.request, ssl

HERE = os.path.dirname(os.path.abspath(__file__))
UA = {"User-Agent": "Partage-P2P-sonde/1"}

ED2K = """176.123.5.89:4725 176.125.242.230:5555 85.17.116.222:6082 176.116.0.51:6555 91.208.162.87:4232 85.121.5.137:4232
77.42.68.79:4232 91.208.162.182:4232 176.116.0.62:7555 213.252.245.239:43333 212.95.35.240:4232 91.208.162.55:4235
57.128.161.24:6666 146.19.248.158:4325 57.131.35.107:4232 213.252.245.239:33333 82.192.72.186:4661 54.37.74.32:4661
185.25.48.89:18357 143.246.192.192:4232 37.15.63.130:4232 85.137.248.210:56612 185.213.22.235:4661 147.78.0.252:18357
91.148.135.254:9197 147.78.2.254:9197 31.40.212.254:9197 185.186.77.252:47111 185.237.185.226:31031 185.123.101.79:42830
91.148.135.253:18357 223.165.4.251:42011 103.75.116.41:48617 91.148.135.252:47111 37.143.128.252:47111 103.97.203.251:42011
145.14.131.254:43333 91.126.175.242:5687 5.45.85.226:6584 176.125.231.98:18357 5.188.6.125:31031 37.221.65.107:4232
37.221.65.235:4232 193.233.203.107:4232""".split()

SERVER_LISTS = ["http://ed2k.sharing-devils.to/server.met", "https://ed2k.sharing-devils.to/server.met",
                "http://peerates.net/servers.met", "http://update.adunanza.net/servers.met",
                "http://emulefans.com/nodes.dat"]

NODES = ["https://upd.emule-security.org/nodes.dat", "https://emulemods.altervista.org/download/nodes.dat",
         "https://raw.githubusercontent.com/chenjia404/emule_helper/master/config/nodes.dat",
         "http://upd.emule-security.net/nodes.dat"]

RESEEDS = ["https://banana.incognet.io/", "https://cubicchaos.net:8443/", "https://i2p.ghativega.in/",
           "https://reseed.tidepeers.org/"]


def get(url, n=8 << 20):
    ctx = ssl.create_default_context()
    with urllib.request.urlopen(urllib.request.Request(url, headers=UA), timeout=25, context=ctx) as r:
        return r.status, r.headers.get("Content-Type", ""), r.read(n)


def udp_many(packets, wait=4.0, rounds=2):
    """packets: list of (addr, bytes); returns {addr: reply bytes}."""
    s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    s.setblocking(False)
    got = {}
    for _ in range(rounds):
        for a, p in packets:
            if a in got:
                continue
            try:
                s.sendto(p, a)
            except OSError:
                pass
            time.sleep(0.02)
        end = time.time() + wait
        while time.time() < end:
            try:
                data, frm = s.recvfrom(4096)
                got.setdefault(frm, data)
            except BlockingIOError:
                time.sleep(0.05)
    s.close()
    return got


def ed2k_servers():
    out = ["## Serveurs eD2k (statut UDP, port TCP + 4)", "", "| Serveur | Répond | Utilisateurs | Fichiers |", "| --- | --- | --- | --- |"]
    pk = []
    for x in ED2K:
        h, p = x.split(":")
        pk.append(((h, int(p) + 4), b"\xe3\x96" + struct.pack("<I", 0x55AA0000 | random.randint(0, 0xFFFF))))
    got = udp_many(pk, wait=6, rounds=3)
    alive = 0
    for x, (a, _) in zip(ED2K, pk):
        r = got.get(a)
        if r and len(r) >= 14 and r[1] == 0x97:
            u, f = struct.unpack("<II", r[6:14])
            alive += 1
            out.append(f"| {x} | oui | {u} | {f} |")
        else:
            out.append(f"| {x} | non | | |")
    out.append(f"\n{alive} sur {len(ED2K)} répondent.\n")
    return out


def parse_met(b):
    if not b or b[0] not in (0x0E, 0xE0):
        return None
    return struct.unpack("<I", b[1:5])[0]


def lists():
    out = ["## Listes de serveurs et nodes.dat proposées", "", "| Adresse | Résultat |", "| --- | --- |"]
    for u in SERVER_LISTS:
        try:
            st, ct, b = get(u)
            n = parse_met(b)
            out.append(f"| {u} | HTTP {st}, {len(b)} octets, {ct or '?'}, " + (f"server.met de {n} serveurs |" if n is not None else f"pas un server.met (début {b[:12]!r}) |"))
        except Exception as e:  # noqa: BLE001
            out.append(f"| {u} | échec : {e} |")
    return out


def parse_nodes(b):
    first = struct.unpack("<I", b[:4])[0]
    p, ver = 4, 0
    if first == 0:
        ver, count = struct.unpack("<II", b[4:12]); p = 12
        if ver == 3:
            count = struct.unpack("<I", b[12:16])[0]; p = 16
    else:
        count = first
    size = 25 if ver == 0 else (34 if ver >= 2 else 25)
    cs = []
    for i in range(count):
        e = b[p:p + size]
        if len(e) < 25:
            break
        ip = ".".join(str(x) for x in e[16:20][::-1])
        udp, tcp, kv = struct.unpack("<HHB", e[20:25])
        cs.append((ip, udp, kv))
        p += size
    return ver, cs


def kad():
    out = ["## nodes.dat (contacts Kad qui répondent à KADEMLIA2_PING)", "", "| Source | Version | Contacts | Répondent |", "| --- | --- | --- | --- |"]
    for u in NODES:
        try:
            st, ct, b = get(u)
            ver, cs = parse_nodes(b)
            cs = [c for c in cs if c[2] >= 2][:400]
            got = udp_many([((ip, port), b"\xe4\x60") for ip, port, _ in cs], wait=6, rounds=2)
            ok = sum(1 for ip, port, _ in cs if (ip, port) in got)
            out.append(f"| {u} | {ver} | {len(cs)} (Kad 2) | {ok} |")
        except Exception as e:  # noqa: BLE001
            out.append(f"| {u} | échec : {e} | | |")
    return out


def reseeds():
    out = ["## Serveurs de réamorçage I2P absents d'i2pd", "", "| Adresse | Résultat |", "| --- | --- |"]
    for u in RESEEDS:
        try:
            st, ct, b = get(u + "i2pseeds.su3", 1 << 20)
            out.append(f"| {u} | HTTP {st}, {len(b)} octets, " + ("SU3 valide en tête |" if b[:6] == b"I2Psu3" else f"pas un SU3 ({b[:8]!r}) |"))
        except Exception as e:  # noqa: BLE001
            out.append(f"| {u} | échec : {e} |")
    return out


def trackers():
    out = ["## Trackers candidats (absents du catalogue)", "", "| Tracker | Résultat |", "| --- | --- |"]
    for u in open(os.path.join(HERE, "trackers.txt")).read().split():
        try:
            if u.startswith("udp://"):
                hp = u[6:].split("/")[0]
                h, p = (hp.rsplit(":", 1) + ["80"])[:2] if ":" in hp else (hp, "80")
                tid = random.randint(0, 1 << 31)
                s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM); s.settimeout(5)
                ok = False
                for _ in range(2):
                    s.sendto(struct.pack(">QII", 0x41727101980, 0, tid), (h, int(p)))
                    try:
                        d, _ = s.recvfrom(64)
                        ok = len(d) >= 16 and struct.unpack(">II", d[:8]) == (0, tid); break
                    except socket.timeout:
                        pass
                s.close()
                out.append(f"| {u} | {'connexion BEP 15 acceptée' if ok else 'muet'} |")
            elif u.startswith("http"):
                q = "?info_hash=" + "%11" * 20 + "&peer_id=" + "-PP0001-" + "0" * 12 + "&port=6881&uploaded=0&downloaded=0&left=0&compact=1"
                st, ct, b = get(u + q, 4096)
                out.append(f"| {u} | HTTP {st} {b[:40]!r} |")
            else:
                out.append(f"| {u} | WebSocket : non testé ici |")
        except Exception as e:  # noqa: BLE001
            out.append(f"| {u} | échec : {e} |")
    return out


def met_servers(b):
    n = struct.unpack("<I", b[1:5])[0]; p = 5; out = []
    for _ in range(n):
        ip = ".".join(str(x) for x in b[p:p + 4]); port = struct.unpack("<H", b[p + 4:p + 6])[0]
        tc = struct.unpack("<I", b[p + 6:p + 10])[0]; p += 10; name = ""
        for _ in range(tc):
            ty = b[p]; p += 1
            if ty & 0x80:
                ty &= 0x7F; tn = b[p]; p += 1
            else:
                nl = struct.unpack("<H", b[p:p + 2])[0]; tn = b[p + 2]; p += 2 + nl
            if ty == 2:
                ln = struct.unpack("<H", b[p:p + 2])[0]; v = b[p + 2:p + 2 + ln]; p += 2 + ln
                if tn == 1:
                    name = v.decode("utf-8", "replace")
            elif ty in (3, 4): p += 4
            elif ty == 8: p += 2
            elif ty == 9: p += 1
            elif 0x11 <= ty <= 0x20: p += ty - 0x10
            elif ty == 0x0B: p += 8
            elif ty in (1, 7): p += 16
            else: raise ValueError("tag %x" % ty)
        out.append((f"{ip}:{port}", name))
    return out


def list_contents():
    out = ["## Contenu des listes nouvelles (statut UDP de chaque serveur)", ""]
    for u in ["https://ed2k.sharing-devils.to/server.met", "http://peerates.net/servers.met"]:
        try:
            _, _, b = get(u)
            ss = met_servers(b)
            pk = []
            for x, _ in ss:
                h, p = x.split(":")
                pk.append(((h, int(p) + 4), b"\xe3\x96" + struct.pack("<I", 0x55AA0000 | random.randint(0, 0xFFFF))))
            got = udp_many(pk, wait=6, rounds=3)
            out += [f"### {u}", "", "| Serveur | Nom | Répond | Utilisateurs |", "| --- | --- | --- | --- |"]
            for (x, nm), (a, _) in zip(ss, pk):
                r = got.get(a)
                ok = r and len(r) >= 14 and r[1] == 0x97
                out.append(f"| {x} | {nm} | {'oui' if ok else 'non'} | {struct.unpack('<I', r[6:10])[0] if ok else ''} |")
            out.append("")
        except Exception as e:  # noqa: BLE001
            out.append(f"{u} : échec {e}")
    extra = ["85.239.33.123:4232", "91.208.162.55:4232"]
    pk = [((x.split(":")[0], int(x.split(":")[1]) + 4), b"\xe3\x96" + struct.pack("<I", 0x55AA1234)) for x in extra]
    got = udp_many(pk, wait=6, rounds=3)
    out.append("Serveurs du server.met d'eMule Qt : " + ", ".join(f"{x} {'oui' if a in got else 'non'}" for x, (a, _) in zip(extra, pk)))
    return out


if __name__ == "__main__":
    for part in (list_contents,) if os.environ.get("SONDE2") else (ed2k_servers, lists, kad, reseeds, trackers):
        try:
            print("\n".join(part()) + "\n")
        except Exception as e:  # noqa: BLE001
            print(f"{part.__name__} : échec {e}\n")
        sys.stdout.flush()
