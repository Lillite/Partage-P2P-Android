#!/usr/bin/env python3
"""Sources eMule : vérifie les listes publiques utilisées par l'appli et rafraîchit les fichiers fournis.

Les adresses sont lues dans le code (une seule vérité) :
  - ServerList.DEFAULT_URLS        listes de serveurs (server.met, .gz, servers.json, texte)
  - Ed2kEngine.DEFAULT_NODES_URLS  nodes.dat pour Kad
  - IpFilter.DEFAULT_URL et FALLBACK_URLS  filtre IP

Usage :
  sources_emule.py check            écrit un rapport Markdown sur la sortie standard ;
                                    code 1 si une source est morte ou illisible.
  sources_emule.py refresh ASSETS   remplace ASSETS/server.met et ASSETS/nodes.dat par les
                                    versions fraîches d'eMule Security, seulement si elles
                                    passent les contrôles (au moins 10 serveurs, 50 contacts).
"""
import gzip
import io
import json
import re
import struct
import sys
import urllib.request
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
ED2K = ROOT / "net-ed2k/src/main/kotlin/fr/lillite/partage/ed2k"
MIN_SERVERS = 10
MIN_CONTACTS = 50
MAX_BYTES = 64 << 20


def urls_of(file: str, name: str) -> list:
    text = (ED2K / file).read_text(encoding="utf-8")
    m = re.search(name + r"\s*=\s*listOf\((.*?)\n\s*\)", text, re.S)
    if not m:
        raise SystemExit(f"{name} introuvable dans {file}")
    body = m.group(1)
    out = re.findall(r'"(https?://[^"]+)"', body)
    if "NODES_URL," in body:
        out.insert(0, re.search(r'const val NODES_URL = "([^"]+)"', text).group(1))
    return out


def ipfilter_urls() -> list:
    text = (ED2K / "IpFilter.kt").read_text(encoding="utf-8")
    first = re.search(r'const val DEFAULT_URL = "([^"]+)"', text).group(1)
    return [first] + urls_of("IpFilter.kt", "FALLBACK_URLS")


def fetch(url: str) -> bytes:
    req = urllib.request.Request(url, headers={"User-Agent": "PartageP2P-robot"})
    with urllib.request.urlopen(req, timeout=30) as r:
        data = r.read(MAX_BYTES + 1)
    if len(data) > MAX_BYTES:
        raise ValueError("fichier trop gros")
    return data


def gunzip(b: bytes) -> bytes:
    return gzip.decompress(b) if b[:2] == b"\x1f\x8b" else b


def read_tag(b: bytes, i: int) -> int:
    """Skips one eD2k tag; returns the next offset."""
    t = b[i]
    i += 1
    if t & 0x80:
        t &= 0x7F
        i += 1
    else:
        (n,) = struct.unpack_from("<H", b, i)
        i += 2 + n
    if t == 0x02:  # string
        (n,) = struct.unpack_from("<H", b, i)
        return i + 2 + n
    if 0x11 <= t <= 0x20:  # short string
        return i + (t - 0x10)
    if t == 0x07:  # blob
        (n,) = struct.unpack_from("<I", b, i)
        return i + 4 + n
    if t == 0x0A:  # bsob
        return i + 1 + b[i]
    size = {0x03: 4, 0x04: 4, 0x05: 1, 0x08: 2, 0x09: 1, 0x0B: 8, 0x01: 16}.get(t)
    if size is None:
        raise ValueError(f"type de tag inconnu {t:#x}")
    return i + size


def count_servers(b: bytes) -> int:
    b = gunzip(b)
    if not b:
        return 0
    if b[0] in (0x0E, 0x0F, 0xE0):
        (n,) = struct.unpack_from("<I", b, 1)
        i, ok = 5, 0
        for _ in range(min(n, 100000)):
            try:
                i += 6
                (tags,) = struct.unpack_from("<I", b, i)
                i += 4
                for _ in range(tags):
                    i = read_tag(b, i)
                ok += 1
            except (struct.error, IndexError, ValueError):
                break
        return ok
    text = b.decode("utf-8", "replace").lstrip("\ufeff \r\n\t")
    if text[:1] in "{[":
        root = json.loads(text)
        servers = root.get("servers", []) if isinstance(root, dict) else root
        return sum(1 for s in servers if isinstance(s, dict) and s.get("active", True) and s.get("port"))
    links = re.findall(r"ed2k://\|server\|[^|]+\|\d+\|", text, re.I)
    if links:
        return len(set(links))
    return len({l.strip() for l in text.splitlines() if re.match(r"^\s*[\w.-]+:\d{1,5}\s*$", l)})


def count_contacts(b: bytes) -> int:
    (n,) = struct.unpack_from("<I", b, 0)
    if n != 0:
        rec, off = 25, 4  # version 0
    else:
        (ver,) = struct.unpack_from("<I", b, 4)
        if ver == 3 and struct.unpack_from("<I", b, 8)[0] == 1:
            (n,) = struct.unpack_from("<I", b, 12)
            rec, off = 25, 16
        elif 1 <= ver <= 3:
            (n,) = struct.unpack_from("<I", b, 8)
            rec, off = (34 if ver >= 2 else 25), 12
        else:
            return 0
    if off + n * rec > len(b):
        return 0
    return n


def count_ranges(b: bytes) -> int:
    if b[:2] == b"PK":
        with zipfile.ZipFile(io.BytesIO(b)) as z:
            names = [n for n in z.namelist() if not n.endswith("/")]
            best = next((n for n in names if n.lower().endswith((".dat", ".p2p", ".txt"))), names[0])
            b = z.read(best)
    b = gunzip(b)
    dotted = re.compile(rb"\d{1,3}\.\d{1,3}\.\d{1,3}\.\d{1,3}")
    return sum(1 for line in b.splitlines()[:5_000_000] if len(dotted.findall(line)) >= 2)


def check() -> int:
    groups = [
        ("Listes de serveurs", urls_of("ServerList.kt", "DEFAULT_URLS"), count_servers, "serveurs", 1),
        ("nodes.dat (Kad)", urls_of("Ed2kEngine.kt", "DEFAULT_NODES_URLS"), count_contacts, "contacts", MIN_CONTACTS),
        ("Filtre IP", ipfilter_urls(), count_ranges, "plages", 1000),
    ]
    bad = []
    print("| Source | Adresse | Résultat |\n| --- | --- | --- |")
    for title, urls, counter, unit, minimum in groups:
        for u in urls:
            try:
                n = counter(fetch(u))
                status = f"{n} {unit}" + ("" if n >= minimum else f" (moins de {minimum} : illisible ou presque vide)")
                if n < minimum:
                    bad.append(u)
            except Exception as e:  # noqa: BLE001 - every failure is reported, none stops the others
                status = f"erreur : {type(e).__name__} {e}"[:200]
                bad.append(u)
            print(f"| {title} | {u} | {status} |")
    if bad:
        print("\nSources en échec :\n" + "\n".join(f"- {u}" for u in bad))
    return 1 if bad else 0


def refresh(assets: Path) -> int:
    changed = 0
    for name, url, counter, minimum in [
        ("server.met", "https://upd.emule-security.org/server.met", count_servers, MIN_SERVERS),
        ("nodes.dat", "https://upd.emule-security.org/nodes.dat", count_contacts, MIN_CONTACTS),
    ]:
        try:
            data = fetch(url)
            n = counter(data)
        except Exception as e:  # noqa: BLE001 - the committed file stays in place
            print(f"{name} : non rafraîchi ({e}), fichier du dépôt gardé")
            continue
        if n < minimum:
            print(f"{name} : {n} seulement, fichier du dépôt gardé")
            continue
        (assets / name).write_bytes(data)
        changed += 1
        print(f"{name} : rafraîchi ({n})")
    # A failed refresh never fails the build: the committed files are valid (BundledDataTest).
    return 0


if __name__ == "__main__":
    if len(sys.argv) >= 2 and sys.argv[1] == "check":
        sys.exit(check())
    if len(sys.argv) >= 3 and sys.argv[1] == "refresh":
        sys.exit(refresh(Path(sys.argv[2])))
    print(__doc__)
    sys.exit(2)
