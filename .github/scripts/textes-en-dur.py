#!/usr/bin/env python3
"""Robot « aucun texte en dur » (cahier du lot L, LG-10).

Compte, fichier par fichier, les textes d'écran écrits en dur dans le code de l'appli
(app/src/main/kotlin), c'est-à-dire les littéraux passés à Text(...), contentDescription,
label, placeholder, Toast, Snackbar, messages du modèle et notifications, qui contiennent un vrai mot. Les noms
propres et sigles (eMule, BitTorrent, ed2k, DHT...) et les littéraux sans lettre (« • », « +30 »)
ne comptent pas.

Le compte de chaque fichier est comparé à config/textes-en-dur.txt (le « cliquet »).
- Un fichier qui dépasse son compte, ou un fichier nouveau qui en a un, fait échouer le robot :
  un nouveau texte va dans res/values*/strings_<zone>.xml et s'affiche par appText ou
  stringResource.
- Un fichier passé sous son compte est seulement signalé : `--ecrire` abaisse le cliquet.

Usage : python3 .github/scripts/textes-en-dur.py [--ecrire] [--detail]
"""
import os
import re
import sys

RACINE = os.path.normpath(os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", ".."))
SOURCES = os.path.join(RACINE, "app", "src", "main", "kotlin")
CLIQUET = os.path.join(RACINE, "config", "textes-en-dur.txt")

# Appels dont le premier argument (ou l'argument nommé) est un texte montré à l'utilisateur.
APPELS = re.compile(
    r'(?:\bText\(\s*(?:text\s*=\s*)?(?:if\s*\([^()]*\)\s*)?'
    r'|\b(?:contentDescription|placeholder|onClickLabel|onLongClickLabel|stateDescription)\s*=\s*'
    r'|\blabel\s*=\s*\{\s*Text\(\s*'
    r'|\bsetContent(?:Title|Text)\(\s*'
    r'|\bmakeText\([^,()]*,\s*'
    r'|\bshowSnackbar\(\s*(?:message\s*=\s*)?'
    # notification, tuile, widget, passage vers un autre téléphone, place occupée
    r'|\baddAction\([^,()]*,\s*(?:if\s*\([^()]*\)\s*)?'
    r'|\b(?:Handovers\.)?Progress\(\s*(?:if\s*\([^()]*\)\s*)?|\bUsage\(\s*'
    r'|\boverride val name\s*=\s*'
    r'|\bcopyMessage\(\s*|\b_?message\.value\s*=\s*)'
    r'"((?:[^"\\]|\\.)*)"'
)
# Noms propres, sigles et unités qui restent tels quels dans toutes les langues.
NOMS = {
    "emule", "amule", "bittorrent", "ed2k", "kad", "dht", "ok", "ip", "id", "url", "rss", "http",
    "https", "api", "vpn", "i2p", "tor", "upnp", "nat", "pex", "lsd", "utp", "tcp", "udp", "wifi",
    "wi", "fi", "magnet", "torrent", "torrents", "aich", "md4", "sha", "kib", "mib", "gib", "kio",
    "mio", "gio", "ko", "mo", "go", "min", "ms", "qbittorrent", "virustotal", "tmdb", "tvdb",
    "imdb", "anilist", "tvmaze", "anidb", "github", "android", "partage", "p2p", "irc", "nzb",
    "usenet", "qr", "md", "webui", "json", "xml", "csv", "zip", "rar", "7z", "seedbox", "tracker", "trackers",
    "tls", "starttls", "smtp", "telegram",
}
MOT = re.compile(r"[A-Za-zÀ-ÖØ-öø-ÿŒœ]{2,}")


def textes_du_fichier(texte):
    """Les littéraux d'écran du fichier qui contiennent un mot à traduire."""
    # Commentaires de ligne et blocs retirés (en gardant les chaînes intactes).
    # Un seul passage qui saute les chaînes : un "*/*" (type MIME) n'ouvre pas de faux commentaire.
    sans = re.sub(r'"(?:[^"\\\n]|\\.)*"|/\*.*?\*/|//[^\n]*',
                  lambda m: m.group(0) if m.group(0)[0] == '"' else " ", texte, flags=re.S)
    trouves = []
    for m in APPELS.finditer(sans):
        lit = m.group(1)
        if "://" in lit:  # adresse ou exemple de lien, pas une phrase
            continue
        nu = re.sub(r"\$\{[^}]*\}|\$[A-Za-z_][A-Za-z0-9_]*|\\.", " ", lit)
        mots = [w for w in MOT.findall(nu) if w.lower() not in NOMS]
        if mots:
            trouves.append(lit)
    return trouves


def comptes():
    resultat = {}
    for base, _, fichiers in os.walk(SOURCES):
        for nom in sorted(fichiers):
            if not nom.endswith(".kt"):
                continue
            chemin = os.path.join(base, nom)
            with open(chemin, encoding="utf-8") as f:
                n = len(textes_du_fichier(f.read()))
            if n:
                resultat[os.path.relpath(chemin, RACINE).replace(os.sep, "/")] = n
    return resultat


def lire_cliquet(chemin=CLIQUET):
    cliquet = {}
    if not os.path.exists(chemin):
        return cliquet
    with open(chemin, encoding="utf-8") as f:
        for ligne in f:
            ligne = ligne.strip()
            if not ligne or ligne.startswith("#"):
                continue
            n, fichier = ligne.split(None, 1)
            cliquet[fichier] = int(n)
    return cliquet


def ecrire_cliquet(valeurs, chemin=CLIQUET):
    with open(chemin, "w", encoding="utf-8") as f:
        f.write("# Robot « aucun texte en dur » (LG-10) : textes d'écran encore écrits en dur, par fichier.\n")
        f.write("# Généré par python3 .github/scripts/textes-en-dur.py --ecrire ; ne fait que baisser.\n")
        for fichier in sorted(valeurs):
            f.write(f"{valeurs[fichier]} {fichier}\n")


def comparer(actuel, cliquet):
    """(échecs, baisses) : les fichiers au-dessus de leur compte, et ceux passés en dessous."""
    echecs = [(f, n, cliquet.get(f, 0)) for f, n in sorted(actuel.items()) if n > cliquet.get(f, 0)]
    baisses = [(f, actuel.get(f, 0), n) for f, n in sorted(cliquet.items()) if actuel.get(f, 0) < n]
    return echecs, baisses


def main(args):
    actuel = comptes()
    cliquet = lire_cliquet()
    echecs, baisses = comparer(actuel, cliquet)
    if "--detail" in args:
        for fichier in sorted(actuel):
            with open(os.path.join(RACINE, fichier), encoding="utf-8") as f:
                for lit in textes_du_fichier(f.read()):
                    print(f"{fichier}: \"{lit}\"")
    if "--ecrire" in args:
        # Le tout premier cliquet (fichier absent) part de l'état du dépôt.
        if echecs and os.path.exists(CLIQUET):
            print("Refusé : le cliquet ne fait que baisser. Textes en dur ajoutés :")
            for f, n, avant in echecs:
                print(f"  {f} : {n} (au plus {avant})")
            return 1
        ecrire_cliquet(actuel)
        print(f"config/textes-en-dur.txt écrit : {sum(actuel.values())} textes en dur dans {len(actuel)} fichiers.")
        return 0
    for f, n, avant in baisses:
        print(f"Bien : {f} est passé de {avant} à {n} textes en dur (lancer --ecrire pour baisser le cliquet).")
    if echecs:
        print("Textes d'écran ajoutés en dur (à mettre dans res/values*/strings_<zone>.xml, avec appText) :")
        for f, n, avant in echecs:
            print(f"  {f} : {n} au lieu de {avant} au plus (détail : --detail)")
        return 1
    print(f"Aucun nouveau texte en dur : {sum(actuel.values())} restants dans {len(actuel)} fichiers, suivis par le cliquet.")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
