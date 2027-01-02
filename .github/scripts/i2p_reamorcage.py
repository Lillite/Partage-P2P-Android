#!/usr/bin/env python3
"""Veille des serveurs de réamorçage I2P (cahier I2P, IP-9).

Le routeur de l'appli (i2pd) se réamorce sur la liste écrite dans son code (libi2pd/Config.cpp,
option reseed.urls), à la version épinglée dans native/versions.properties. Le client I2P officiel
(Java, Reseeder.java) tient sa propre liste. Ce robot lit les deux, essaie chaque serveur (le
fichier i2pseeds.su3, comme un routeur le demande) et dit :
- les serveurs du client officiel absents de la liste d'i2pd qui répondent : à ajouter à
  --reseed.urls avec le certificat de leur signataire (code de sortie 1, un ticket est ouvert) ;
- les serveurs de la liste d'i2pd qui ne répondent plus (pour information : i2pd en essaie
  d'autres, rien ne casse).

Usage : i2p_reamorcage.py [selftest]
"""
import re
import ssl
import sys
import urllib.request
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
JAVA = "https://raw.githubusercontent.com/i2p/i2p.i2p/master/router/java/src/net/i2p/router/networkdb/reseed/Reseeder.java"
I2PD = "https://raw.githubusercontent.com/PurpleI2P/i2pd/{ref}/libi2pd/Config.cpp"
I2PD_CERTS = "https://api.github.com/repos/PurpleI2P/i2pd/contents/contrib/certificates/reseed?ref={ref}"
# Les serveurs de réamorçage n'acceptent que l'agent des routeurs.
AGENT = "Wget/1.11.4"
TIMEOUT = 30


def get(url, limit=4 << 20, agent="partage-p2p-veille"):
    req = urllib.request.Request(url, headers={"User-Agent": agent})
    with urllib.request.urlopen(req, timeout=TIMEOUT, context=ssl.create_default_context()) as r:
        return r.read(limit)


def java_seeds(src):
    """Serveurs actifs de Reseeder.java (lignes non commentées de DEFAULT_SSL_SEED_URL), avec leur certificat."""
    m = re.search(r"DEFAULT_SSL_SEED_URL\s*=(.*?);", src, re.S)
    if not m:
        raise ValueError("DEFAULT_SSL_SEED_URL introuvable dans Reseeder.java")
    out = {}
    for line in m.group(1).splitlines():
        if line.strip().startswith("//"):
            continue
        u = re.search(r'"(https://[^"]+)"', line)
        if u:
            cert = re.search(r"//\s*([\w.\-]+\.crt)", line)
            out[norm(u.group(1))] = cert.group(1) if cert else None
    return out


def i2pd_seeds(src):
    """Serveurs de l'option reseed.urls d'i2pd (Config.cpp)."""
    m = re.search(r'"reseed\.urls".*?default_value\((.*?)\)\s*,', src, re.S)
    if not m:
        raise ValueError("reseed.urls introuvable dans Config.cpp")
    return {norm(u) for u in re.findall(r'"(https://[^",]+),?"', m.group(1))}


def norm(u):
    return u if u.endswith("/") else u + "/"


def answers(url):
    """Vrai si le serveur donne un fichier su3 (signé, en-tête « I2Psu3 »)."""
    try:
        return get(url + "i2pseeds.su3", limit=6, agent=AGENT)[:6] == b"I2Psu3", ""
    except Exception as e:  # réseau, TLS, HTTP : la raison est montrée
        return False, type(e).__name__ + (": " + str(e)[:80] if str(e) else "")


def i2pd_ref():
    props = (ROOT / "native/versions.properties").read_text()
    m = re.search(r"^i2pd\.commit=(\w+)", props, re.M) or re.search(r"^i2pd=(\S+)", props, re.M)
    return m.group(1)


def report(java, ours, certs, probe):
    lines, code = [], 0
    missing = sorted(set(java) - ours)
    lines.append("### Serveurs de réamorçage I2P (IP-9)\n")
    lines.append("Client officiel : %d serveurs actifs ; i2pd épinglé : %d ; absents d'i2pd : %d\n" % (len(java), len(ours), len(missing)))
    lines.append("| Serveur absent d'i2pd | Répond | Certificat | Dans i2pd |")
    lines.append("| --- | --- | --- | --- |")
    for u in missing:
        ok, why = probe(u)
        cert = java[u] or "?"
        lines.append("| %s | %s | %s | %s |" % (u, "oui" if ok else "non " + why, cert, "oui" if cert in certs else "non"))
        if ok:
            code = 1
    if not missing:
        lines.append("| (aucun) | — | — | — |")
    lines.append("\n| Serveur d'i2pd | Répond |")
    lines.append("| --- | --- |")
    for u in sorted(ours):
        ok, why = probe(u)
        lines.append("| %s | %s |" % (u, "oui" if ok else "non " + why))
    if code:
        lines.append("\nUn serveur du client officiel répond et manque à i2pd : l'ajouter à --reseed.urls (I2pConfig, net-i2p I2pRouter.kt) "
                     "avec le certificat de son signataire copié dans les certificats d'i2pd de l'APK.")
    return "\n".join(lines) + "\n", code


def selftest():
    java = '''
    public static final String DEFAULT_SSL_SEED_URL =
        "https://a.example/"  + ',' +   // a_at_x.crt // CA
        //"https://dead.example/" + ',' + // d_at_x.crt
        "https://b.example:8443/" + ',' + // b_at_x.crt // b.crt
        "https://c.example/"; // c_at_x
    '''
    cpp = '''("reseed.urls", value<std::string>()->default_value(
        "https://a.example/,"
        "https://z.example/"
    ),     "Reseed URLs")'''
    j = java_seeds(java)
    assert j == {"https://a.example/": "a_at_x.crt", "https://b.example:8443/": "b_at_x.crt", "https://c.example/": None}, j
    o = i2pd_seeds(cpp)
    assert o == {"https://a.example/", "https://z.example/"}, o
    text, code = report(j, o, {"b_at_x.crt"}, lambda u: (u == "https://b.example:8443/", ""))
    assert code == 1 and "| https://b.example:8443/ | oui | b_at_x.crt | oui |" in text, text
    assert "https://dead.example/" not in text
    text, code = report(j, o, set(), lambda u: (False, "Timeout"))
    assert code == 0 and "non Timeout" in text
    print("auto-test OK")


def main():
    if sys.argv[1:] == ["selftest"]:
        selftest()
        return 0
    ref = i2pd_ref()
    java = java_seeds(get(JAVA).decode("utf-8", "replace"))
    ours = i2pd_seeds(get(I2PD.format(ref=ref)).decode("utf-8", "replace"))
    try:
        import json
        certs = {e["name"] for e in json.loads(get(I2PD_CERTS.format(ref=ref)))}
    except Exception:
        certs = set()
    text, code = report(java, ours, certs, answers)
    print(text)
    return code


if __name__ == "__main__":
    try:
        sys.exit(main())
    except Exception as e:  # liste illisible, réseau : code 2, jamais confondu avec « un serveur manque » (1)
        print("Échec du robot : %s: %s" % (type(e).__name__, e), file=sys.stderr)
        sys.exit(2)
