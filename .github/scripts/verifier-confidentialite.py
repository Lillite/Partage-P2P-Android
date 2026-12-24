#!/usr/bin/env python3
"""Contrôle de confidentialité de la documentation publique.

Règle du mainteneur (10 déc. 2026) : la documentation publique ne doit rien exposer des
communautés privées. Ce contrôle bloque une pull request si un fichier de
DOCUMENTATION (README, docs/, spécifications, notes de version, modèles de
tickets, guides de contribution) contient :
  1. un domaine de la liste des trackers privés de l'appli
     (core/src/main/resources/fr/lillite/partage/core/trackers-prives.txt),
     ou un de ses sous-domaines ;
  2. le nom d'un de ces sites (partie principale du domaine, mot entier, y compris
     écrit en plusieurs mots : « Nom Du Site », « nom-du-site ») ; un mot courant de
     MOTS_COURANTS n'est signalé que s'il est écrit comme un nom propre (majuscule
     hors début de phrase) ;
  3. le prénom d'une personne réelle liée au projet (comparé par empreinte salée) ;
     un sigle connu de tracker privé (comparé par empreinte salée, pour ne pas
     publier la liste dans ce fichier) ;
  4. un motif de passkey ou de clé d'accès personnelle dans une adresse
     (passkey=, passkey:, torrent_pass=, authkey=, rsskey=, apikey=…, une clé
     devant ou après /announce) ;
  5. une adresse IP publique réelle, IPv4 ou IPv6 (seules les plages réservées à
     la documentation, privées, de bouclage ou de multidiffusion sont permises,
     ainsi que les résolveurs DNS publics et les numéros de version des composants),
     sauf dans les fichiers de FICHIERS_IP_PUBLIQUES (annuaire public des
     serveurs eMule).

Il ne lit JAMAIS les ressources ni le code de l'appli : la liste des trackers
privés, les définitions Cardigann et la connexion aux sites restent intactes.

Sortie : 0 si rien n'est trouvé, 1 sinon (fichier, ligne, motif).
"""
import hashlib
import ipaddress
import os
import re
import sys

LISTE = os.path.join("core", "src", "main", "resources", "fr", "lillite", "partage", "core", "trackers-prives.txt")

# Fichiers et dossiers de documentation publique (chemins relatifs à la racine).
DOSSIERS_DOC = ["docs", os.path.join(".github", "ISSUE_TEMPLATE"), os.path.join(".github", "DISCUSSION_TEMPLATE"),
                # textes du site public (cahier SI)
                "site",
                # nouveautés en fragments (un fichier par changement, WhatsNew.FRAGMENTS), publiées comme nouveautes.txt
                os.path.join("app", "src", "main", "assets", "nouveautes")]
FICHIERS_DOC = [
    "README.md", "README.en.md", "CONTRIBUTING.md", "CONTRIBUTING.en.md", "CODE_OF_CONDUCT.md",
    "SECURITY.md", "SUPPORT.md", "GOVERNANCE.md", "CHANGELOG.md",
    os.path.join(".github", "pull_request_template.md"), os.path.join(".github", "FUNDING.yml"),
    os.path.join(".github", "release.yml"),
    # Fichiers de la communauté reconnus par GitHub dans .github/ (cahier DOC, lot 5)
    os.path.join(".github", "CONTRIBUTING.md"), os.path.join(".github", "CODE_OF_CONDUCT.md"), os.path.join(".github", "SUPPORT.md"),
    os.path.join("app", "src", "main", "assets", "nouveautes.txt"),
    os.path.join("app", "src", "main", "assets", "nouveautes-en.txt"),
    os.path.join("native", "README.md"), os.path.join("extension-rar", "README.md"), os.path.join("extension-python", "README.md"), os.path.join("relais", "README.md"),
]
EXTENSIONS_DOC = (".md", ".txt", ".yml", ".yaml", ".html", ".csv", ".rst", ".json", ".svg", ".xml")

# Annuaire public des serveurs eMule : adresses publiques par nature (pas une communauté privée).
FICHIERS_IP_PUBLIQUES = {os.path.join("docs", "serveurs-emule.md"), os.path.join("docs", "serveurs-emule.csv")}
# Pages et données des tableaux publics dans le site produit (--dossier) : résultats des tests contre
# les vrais clients, écrits par les robots, pleins de numéros de version à quatre parties
# (« libtorrent 2.1.3.0 », « BiglyBT 4.2.0.0 ») ; les tests n'utilisent que des adresses locales.
# La règle des adresses IP n'y vise que les textes libres « message » et « detail » des clients ;
# noms, domaines, clés et sigles restent contrôlés partout.
DOSSIERS_TABLEAUX = ("interop", "performances", "reproductible")

# Parties de domaine qui sont aussi des mots génériques : jamais signalées seules.
MOTS_GENERIQUES = {
    "torrent", "torrents", "upload", "speed", "flood", "music", "anime", "games", "movies", "books",
    "cinema", "audio", "video", "files", "share", "tracker", "world", "light", "space", "magic",
    "classic", "digital", "signal", "station", "stream", "turbo", "ultra", "unity", "zone", "linux",
    "comic", "comics", "sports", "retro", "storm", "pirate", "peers",
    # Fournisseurs de DNS dynamique (hôtes de nombreux sites, jamais un nom de site) :
    "hopto", "bounceme", "myfqdn", "spdns",
}
# Parties de domaine qui sont des mots courants mais aussi des noms de sites : signalées
# seulement écrites comme un nom propre (majuscule hors début de phrase).
MOTS_COURANTS = {
    "elite", "nordic", "darkness", "lostfilm", "empire", "fusion", "matrix", "planet", "portal",
    "secret", "vault", "redacted", "torrenting", "audiences", "abnormal", "aftershock", "nirvana",
    "octopus", "venom", "magico", "playlet", "theplace", "theshow", "thevault", "thekitchen",
    "thegeeks", "theoccult", "bilibili",
}

# Sigles de trackers privés qui ne se déduisent pas des domaines : seulement leur empreinte.
SEL = "partage-p2p-confidentialite"
SIGLES = {
    "6adf4bbb767a717d2417", "84ff080b16cab9ca967e", "45e30b80141c411b6172", "f27484e870c1d7ace188",
    "9667697afadb178c78bd", "321425d88301b5680af9", "f646eed7079cf5725696", "93e6ce6aa1abcb2a023b",
    "b7f3959380ecddc30777", "08cfed98db22d3a03f79",
}
# Noms courts (3 ou 4 caractères) tirés des domaines mais qui sont aussi des mots ou sigles courants.
# Noms de personnes réelles liées au projet : jamais dans la documentation publique. Ils viennent de la
# variable d'environnement PARTAGE_NOMS_PRIVES (secret du dépôt en CI), jamais du dépôt lui-même, pas
# même sous forme d'empreinte (un prénom haché se retrouve par dictionnaire).
PERSONNES = {n.strip().lower() for n in os.environ.get("PARTAGE_NOMS_PRIVES", "").split(",") if n.strip()}
COURTS_COURANTS = {"open", "utp", "kiev", "0day", "521", "gtk", "myds", "lst", "pte", "0ff"}
SUFFIXES_DOUBLES = {"co", "com", "org", "net", "ac", "gov", "edu"}

CLE = r"(?:passkey|pass_key|torrent_pass|torrentpass|authkey|auth_key|rsskey|rss_key|apikey|api_key|secret_key|uid|pid)"
PASSKEY_RES = [
    re.compile(r"(?i)\b" + CLE + r"\s*[:=]\s*[\"']?[A-Za-z0-9]{12,}"),
    re.compile(r"(?i)/[0-9a-z]{32,64}/announce"),
    re.compile(r"(?i)/announce(?:\.php)?/[0-9a-z]{16,}"),
]
IPV4_RE = re.compile(r"(?<![\d.])(\d{1,3}(?:\.\d{1,3}){3})(?![\d.])")
IPV6_RE = re.compile(r"(?<![\w:.])((?:[0-9A-Fa-f]{1,4}:){1,7}:?(?:[0-9A-Fa-f]{1,4}(?::[0-9A-Fa-f]{1,4}){0,6})?)(?![\w:])")
RESEAUX_DOC = [ipaddress.ip_network(n) for n in ("192.0.2.0/24", "198.51.100.0/24", "203.0.113.0/24", "2001:db8::/32")]
RESOLVEURS_PUBLICS = {"1.1.1.1", "1.0.0.1", "8.8.8.8", "8.8.4.4", "9.9.9.9", "149.112.112.112", "208.67.222.222", "208.67.220.220"}
MOTS_DE_VERSION = {"version", "versions", "v", "build", "release", "commit"}


def empreinte(mot):
    return hashlib.sha256((SEL + mot.lower()).encode()).hexdigest()[:20]


def versions_declarees(racine):
    """Numéros de version à quatre parties déclarés par le dépôt (ex. i2pd 3.0.0.1) : pas des IP."""
    versions = set()
    fichiers = [os.path.join(racine, "native", "versions.properties"), os.path.join(racine, "gradle", "libs.versions.toml")]
    for dossier, sous, noms in os.walk(racine):
        sous[:] = [x for x in sous if x not in {".git", "build", ".gradle", "node_modules"}]
        fichiers += [os.path.join(dossier, f) for f in noms if f.endswith(".gradle.kts")]
    for chemin in fichiers:
        if os.path.exists(chemin):
            with open(chemin, encoding="utf-8") as fh:
                versions.update(re.findall(r"(?<![\d.])\d+\.\d+\.\d+\.\d+(?![\d.])", fh.read()))
    return versions


def charger_domaines(racine):
    domaines = []
    with open(os.path.join(racine, LISTE), encoding="utf-8") as f:
        for ligne in f:
            ligne = ligne.strip().lower()
            if ligne and not ligne.startswith("#"):
                domaines.append(ligne)
    return domaines


def nom_principal(domaine):
    parties = domaine.split(".")
    if len(parties) >= 3 and parties[-2] in SUFFIXES_DOUBLES:
        return parties[-3]
    return parties[-2] if len(parties) >= 2 else domaine


def noms_de_sites(domaines):
    """(noms surveillés partout, noms qui sont aussi des mots courants)."""
    noms, courants = set(), set()
    for d in domaines:
        nom = nom_principal(d)
        if nom.isdigit() or len(nom) < 3:
            continue
        if len(nom) < 5 and nom in COURTS_COURANTS:
            continue
        if nom in MOTS_GENERIQUES:
            continue
        if nom in MOTS_COURANTS:
            courants.add(nom)
        else:
            noms.add(nom)
    return noms, courants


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


def ip_publique(texte, avant, composants):
    if texte in RESOLVEURS_PUBLICS:
        return False
    if texte in composants:
        return False  # numéro de version déclaré par le dépôt (i2pd 3.0.0.1, jdom2 2.0.6.1)
    # « version 2.1.3.4 », et dans les données des tableaux « "version": "4.2.0.0" »
    mot = re.search(r"([A-Za-z][\w-]*)[\"']?\s*[:=]?\s*[\"']?\s*$", avant)
    if mot and mot.group(1).lower() in MOTS_DE_VERSION:
        return False
    if re.search(r"\"versions\"\s*:\s*\{[^{}]*$", avant):
        return False  # objet « "versions": {"BiglyBT": "4.2.0.0", …} » des historiques (JSONL)
    try:
        ip = ipaddress.ip_address(texte)
    except ValueError:
        return False
    if any(ip.version == n.version and ip in n for n in RESEAUX_DOC) or ip.is_multicast:
        return False
    return ip.is_global


def plage_large(adresse, apres):
    """Vrai pour une notation de réseau large (IPv4 /16 ou moins, IPv6 /32 ou moins), jamais pour
    « 5.9.1.2/announce » ni « 8.8.4.5/32 » (une seule machine)."""
    m = re.match(r"/(\d{1,3})(?!\d|[A-Za-z_]|\.\d)", apres)
    if not m:
        return False
    try:
        reseau = ipaddress.ip_network("%s/%s" % (adresse, m.group(1)), strict=False)
    except ValueError:
        return False
    return reseau.prefixlen <= (16 if reseau.version == 4 else 32)


def debut_de_phrase(ligne, pos):
    avant = ligne[:pos].rstrip()
    return avant == "" or avant[-1] in ".!?:|#>-*(«\"" or re.search(r"^\s*(\d+\.|[-*])$", avant) is not None


def mots(ligne):
    # Mots Unicode entiers : « de débit » ne doit pas donner « de » + « bit ».
    return [(m.group(0).lower(), m.start(), m.end()) for m in re.finditer(r"[^\W_]+", ligne)]


CHAMPS_LIBRES_RE = re.compile(r'"(?:message|detail)"\s*:\s*"((?:[^"\\]|\\.)*)"')


def examiner(texte, chemin, domaines, noms, composants=frozenset(), ip_tableau=False):
    """ip_tableau : données d'un tableau public (résultats de tests, numéros de version de clients
    réels) ; la règle des adresses IP n'y vise que les textes libres « message » et « detail »."""
    noms, courants = noms if isinstance(noms, tuple) else (noms, set())
    trouves = []
    colles = {x.replace("-", "") for x in noms}
    domaine_re = [(d, re.compile(r"(?<![a-z0-9-])(?:[a-z0-9-]+\.)*" + re.escape(d) + r"(?![a-z0-9-])")) for d in domaines]
    nom_re = re.compile(r"(?<![a-z0-9])(" + "|".join(sorted(map(re.escape, noms), key=len, reverse=True)) + r")(?![a-z0-9])") if noms else None
    for n, ligne in enumerate(texte.splitlines(), 1):
        bas = ligne.lower()
        motif = None
        for d, rx in domaine_re:
            if d in bas and rx.search(bas):
                motif = "domaine de tracker privé"
                break
        if motif is None and nom_re and nom_re.search(bas):
            motif = "nom de tracker privé"
        if motif is None:
            ms = mots(ligne)
            for i in range(len(ms)):
                for k in (2, 3, 4):
                    if i + k > len(ms):
                        break
                    colle = "".join(m[0] for m in ms[i:i + k])
                    if colle in colles:
                        motif = "nom de tracker privé (en plusieurs mots)"
                        break
                if motif:
                    break
        if motif is None and courants:
            for m in re.finditer(r"[^\W_]+", ligne):
                mot = m.group(0)
                if mot.lower() in courants and mot[0].isupper() and not debut_de_phrase(ligne, m.start()):
                    motif = "nom de tracker privé (écrit comme un nom propre)"
                    break
        if motif is None:
            for m in re.finditer(r"(?<![A-Za-z0-9])([A-Z][A-Za-z]{1,3})(?![A-Za-z0-9])", ligne):
                mot = m.group(1)
                if sum(c.isupper() for c in mot) >= 2 and empreinte(mot) in SIGLES:
                    motif = "sigle de tracker privé"
                    break
        if motif is None:
            for m in re.finditer(r"(?<![A-Za-z])([A-Z][a-z]{2,})(?![a-z])", ligne):
                if m.group(1).lower() in PERSONNES:
                    motif = "nom d'une personne (écrire « le mainteneur »)"
                    break
        if motif:
            trouves.append((chemin, n, motif))
        if any(rx.search(ligne) for rx in PASSKEY_RES):
            trouves.append((chemin, n, "passkey ou clé personnelle"))
        if chemin not in FICHIERS_IP_PUBLIQUES:
            ip_trouvee = False
            zones = [m.group(1) for m in CHAMPS_LIBRES_RE.finditer(ligne)] if ip_tableau else [ligne]
            for rx, zone in ((rx, z) for z in zones for rx in (IPV4_RE, IPV6_RE)):
                for m in rx.finditer(zone):
                    ligne_ip = zone
                    if plage_large(m.group(1), ligne_ip[m.end():]):
                        continue  # plage d'adresses (« 200::/7 ») : décrit un réseau, pas une personne
                    if ip_publique(m.group(1), ligne_ip[:m.start()], composants):
                        trouves.append((chemin, n, "adresse IP publique réelle (utiliser 192.0.2.x, 198.51.100.x, 203.0.113.x ou 2001:db8::)"))
                        ip_trouvee = True
                        break
                if ip_trouvee:
                    break
    return trouves


def fichiers_dossier(dossier):
    """Tous les fichiers texte d'un dossier produit (site public, cahier SI-49)."""
    vus = []
    for d, _, fichiers in os.walk(dossier):
        for f in fichiers:
            if f.endswith(EXTENSIONS_DOC + (".js", ".css", ".txt", ".jsonl", ".webmanifest")):
                vus.append(os.path.relpath(os.path.join(d, f), dossier))
    return sorted(vus)


def chemin_source(chemin):
    """Page du site -> document d'origine, pour les exceptions (annuaire public des serveurs eMule)."""
    c = chemin.replace(os.sep, "/")
    if c.startswith("en/"):
        c = c[3:]
    if c.endswith(".html"):
        c = c[:-5] + ".md"
    return os.path.join(*c.split("/"))


def verifier(racine, sortie=sys.stdout, dossier=None):
    domaines = charger_domaines(racine)
    noms = noms_de_sites(domaines)
    composants = versions_declarees(racine)
    trouves = []
    base = dossier or racine
    fichiers = fichiers_dossier(dossier) if dossier else fichiers_doc(racine)
    for chemin in fichiers:
        try:
            with open(os.path.join(base, chemin), encoding="utf-8", errors="ignore") as fh:
                texte = fh.read()
        except OSError:
            continue
        nom = chemin_source(chemin) if dossier else chemin
        tableau = bool(dossier) and chemin.replace(os.sep, "/").split("/")[0] in DOSSIERS_TABLEAUX
        trouves += [(chemin, n, motif) for _, n, motif in examiner(texte, nom, domaines, noms, composants, ip_tableau=tableau)]
    for chemin, n, motif in trouves:
        # Le motif seul est affiché, jamais le texte trouvé : le journal de la CI est public.
        msg = "%s:%d : %s" % (chemin, n, motif)
        if os.environ.get("GITHUB_ACTIONS"):
            print("::error file=%s,line=%d::%s" % (chemin, n, motif), file=sortie)
        else:
            print(msg, file=sortie)
    if not trouves:
        quoi = "Site produit" if dossier else "Documentation"
        print("%s sans information privée : %d fichiers relus, %d domaines, %d noms et %d sigles surveillés." % (quoi, len(fichiers), len(domaines), len(noms[0]) + len(noms[1]), len(SIGLES)), file=sortie)
    return 1 if trouves else 0


if __name__ == "__main__":
    racine = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
    # --dossier DIR : relit tous les fichiers texte d'un dossier produit (le site, avant sa mise en ligne).
    dossier = None
    if "--dossier" in sys.argv:
        dossier = os.path.abspath(sys.argv[sys.argv.index("--dossier") + 1])
    sys.exit(verifier(racine, dossier=dossier))
