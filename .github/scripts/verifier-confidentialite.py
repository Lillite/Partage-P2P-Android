#!/usr/bin/env python3
"""Contrôle de confidentialité de la documentation publique.

Règle d'Idriss (10 déc.) : la documentation publique ne doit rien exposer des
communautés privées. Ce contrôle bloque une pull request si un fichier de
DOCUMENTATION (README, docs/, spécifications, notes de version, modèles de
tickets, guides de contribution) contient :
  1. un domaine de la liste des trackers privés de l'appli
     (core/src/main/resources/fr/lillite/partage/core/trackers-prives.txt),
     ou un de ses sous-domaines ;
  2. le nom d'un de ces sites (partie principale du domaine, mot entier),
     sauf les mots courants listés dans MOTS_COURANTS ;
  3. un motif de passkey ou de clé d'accès personnelle dans une adresse
     (passkey=, torrent_pass=, authkey=, rsskey=, apikey=…, ou un segment de
     32 caractères hexadécimaux devant /announce) ;
  4. une adresse IPv4 publique réelle (seules les plages réservées à la
     documentation, privées, de bouclage ou de multidiffusion sont permises),
     sauf dans les fichiers de FICHIERS_IP_PUBLIQUES (annuaire public des
     serveurs eMule).

Il ne lit JAMAIS les ressources ni le code de l'appli : la liste des trackers
privés, les définitions Cardigann et la connexion aux sites restent intactes.

Sortie : 0 si rien n'est trouvé, 1 sinon (fichier, ligne, motif).
"""
import ipaddress
import os
import re
import sys

LISTE = os.path.join("core", "src", "main", "resources", "fr", "lillite", "partage", "core", "trackers-prives.txt")

# Fichiers et dossiers de documentation publique (chemins relatifs à la racine).
DOSSIERS_DOC = ["docs", os.path.join(".github", "ISSUE_TEMPLATE"), os.path.join(".github", "DISCUSSION_TEMPLATE")]
FICHIERS_DOC = [
    "README.md", "README.en.md", "CONTRIBUTING.md", "CONTRIBUTING.en.md", "CODE_OF_CONDUCT.md",
    "SECURITY.md", "SUPPORT.md", "GOVERNANCE.md", "CHANGELOG.md",
    os.path.join(".github", "pull_request_template.md"), os.path.join(".github", "FUNDING.yml"),
    os.path.join(".github", "release.yml"),
    os.path.join("app", "src", "main", "assets", "nouveautes.txt"),
    os.path.join("native", "README.md"), os.path.join("extension-rar", "README.md"), os.path.join("relais", "README.md"),
]
EXTENSIONS_DOC = (".md", ".txt", ".yml", ".yaml", ".html", ".csv", ".rst")

# Annuaire public des serveurs eMule : adresses publiques par nature (pas une communauté privée).
FICHIERS_IP_PUBLIQUES = {os.path.join("docs", "serveurs-emule.md"), os.path.join("docs", "serveurs-emule.csv")}

# Parties de domaine qui sont aussi des mots courants (jamais un nom de site à elles seules).
MOTS_COURANTS = {
    "torrent", "torrents", "upload", "speed", "flood", "music", "anime", "games", "movies", "books",
    "cinema", "audio", "video", "files", "share", "tracker", "world", "light", "space", "magic",
    "classic", "digital", "empire", "fusion", "matrix", "planet", "portal", "secret", "signal",
    "station", "stream", "turbo", "ultra", "unity", "vault", "zone", "linux", "comic", "comics",
    "sports", "elite", "nordic", "retro", "storm", "pirate", "darkness", "lostfilm",
    "peers", "redacted", "torrenting", "audiences", "abnormal", "aftershock", "nirvana", "octopus",
    "venom", "magico", "playlet", "theplace", "theshow", "thevault", "thekitchen", "thegeeks",
    "theoccult", "bilibili",
    # Fournisseurs de DNS dynamique (hôtes de nombreux sites, jamais un nom de site) :
    "hopto", "bounceme", "myfqdn", "spdns",
}

PASSKEY_RE = re.compile(
    r"(?i)\b(passkey|torrent_pass|authkey|auth_key|rsskey|rss_key|apikey|api_key|torrentpass|secret_key)\s*=\s*[A-Za-z0-9]{12,}"
)
ANNOUNCE_RE = re.compile(r"(?i)/[0-9a-f]{32}/announce")
IPV4_RE = re.compile(r"(?<![\d.])(\d{1,3}(?:\.\d{1,3}){3})(?![\d.])")
RESEAUX_DOC = [ipaddress.ip_network(n) for n in ("192.0.2.0/24", "198.51.100.0/24", "203.0.113.0/24")]


def charger_domaines(racine):
    domaines = []
    with open(os.path.join(racine, LISTE), encoding="utf-8") as f:
        for ligne in f:
            ligne = ligne.strip().lower()
            if ligne and not ligne.startswith("#"):
                domaines.append(ligne)
    return domaines


def noms_de_sites(domaines):
    noms = set()
    for d in domaines:
        parties = d.split(".")
        nom = parties[-2] if len(parties) >= 2 else d
        if len(nom) >= 5 and not nom.isdigit() and nom not in MOTS_COURANTS:
            noms.add(nom)
    return noms


def fichiers_doc(racine):
    vus = []
    for f in FICHIERS_DOC:
        if os.path.isfile(os.path.join(racine, f)):
            vus.append(f)
    for d in DOSSIERS_DOC:
        for dossier, _, fichiers in os.walk(os.path.join(racine, d)):
            for f in fichiers:
                if f.endswith(EXTENSIONS_DOC):
                    vus.append(os.path.relpath(os.path.join(dossier, f), racine))
    for f in os.listdir(racine):
        if re.match(r"(?i)(README|CONTRIBUTING|SECURITY|CODE_OF_CONDUCT)[.\w-]*\.md$", f) and f not in vus:
            vus.append(f)
    return sorted(set(vus))


def ip_publique(texte):
    if all(len(o) == 1 for o in texte.split(".")):
        return False  # « 3.0.0.1 » : un numéro de version (ou 1.1.1.1, résolveur public), pas l'adresse d'une personne
    try:
        ip = ipaddress.ip_address(texte)
    except ValueError:
        return False
    if any(ip in n for n in RESEAUX_DOC) or ip.is_multicast:
        return False
    return ip.is_global


def examiner(texte, chemin, domaines, noms):
    trouves = []
    domaine_re = [(d, re.compile(r"(?<![a-z0-9-])(?:[a-z0-9-]+\.)*" + re.escape(d) + r"(?![a-z0-9-])")) for d in domaines]
    nom_re = re.compile(r"(?<![a-z0-9])(" + "|".join(sorted(map(re.escape, noms), key=len, reverse=True)) + r")(?![a-z0-9])") if noms else None
    for n, ligne in enumerate(texte.splitlines(), 1):
        bas = ligne.lower()
        for d, rx in domaine_re:
            if d in bas and rx.search(bas):
                trouves.append((chemin, n, "domaine de tracker privé"))
                break
        else:
            if nom_re:
                m = nom_re.search(bas)
                if m:
                    trouves.append((chemin, n, "nom de tracker privé"))
        if PASSKEY_RE.search(ligne) or ANNOUNCE_RE.search(ligne):
            trouves.append((chemin, n, "passkey ou clé personnelle"))
        if chemin not in FICHIERS_IP_PUBLIQUES:
            for m in IPV4_RE.finditer(ligne):
                if ip_publique(m.group(1)):
                    trouves.append((chemin, n, "adresse IP publique réelle (utiliser 192.0.2.x, 198.51.100.x ou 203.0.113.x)"))
                    break
    return trouves


def verifier(racine, sortie=sys.stdout):
    domaines = charger_domaines(racine)
    noms = noms_de_sites(domaines)
    trouves = []
    fichiers = fichiers_doc(racine)
    for chemin in fichiers:
        try:
            with open(os.path.join(racine, chemin), encoding="utf-8", errors="ignore") as fh:
                texte = fh.read()
        except OSError:
            continue
        trouves += examiner(texte, chemin, domaines, noms)
    for chemin, n, motif in trouves:
        # Le motif seul est affiché, jamais le texte trouvé : le journal de la CI est public.
        msg = "%s:%d : %s" % (chemin, n, motif)
        if os.environ.get("GITHUB_ACTIONS"):
            print("::error file=%s,line=%d::%s" % (chemin, n, motif), file=sortie)
        else:
            print(msg, file=sortie)
    if not trouves:
        print("Documentation sans information privée : %d fichiers relus, %d domaines et %d noms surveillés." % (len(fichiers), len(domaines), len(noms)), file=sortie)
    return 1 if trouves else 0


if __name__ == "__main__":
    racine = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
    sys.exit(verifier(racine))
