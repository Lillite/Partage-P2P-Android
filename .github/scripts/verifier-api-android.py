#!/usr/bin/env python3
"""Fonctions de Java trop récentes dans les moteurs (core, search, net-*, jed2k).

Android Lint ne lit pas les modules purement JVM (core, search, jed2k…), et les tests de tous les moteurs
tournent sur un JDK récent, qui a toutes ces fonctions. Un appel absent d'Android 9 à 12 y passe
donc inaperçu, puis échoue sur le téléphone (NoSuchMethodError). D8 ne remplace pas ces fonctions-là.
Seuls les appels de REGLES (et les conversions d'URL) sont cherchés ; les commentaires ne comptent pas.

  verifier-api-android.py [RACINE]     code 0 = rien, 1 = appels trouvés (détaillés)
"""
import os
import re
import sys

DOSSIERS = ("core", "search", "net-bittorrent", "net-ed2k", "net-i2p", "net-tribler", "third-party/jed2k",
            "extension-python-contrat", "extension-rar-contrat")

# (motif, première version d'Android qui a la fonction, quoi écrire à la place)
REGLES = [
    (r"\breadNBytes\b", 13, "readInto ou readUpTo (core/Streams.kt)"),
    (r"\breadAllBytes\b", 13, "readBytes() de Kotlin"),
    (r"\bskipNBytes\b", 14, "une boucle sur skip"),
    (r"\bFiles\.(?:readString|writeString)\(", 13, "readText et writeText de Kotlin"),
    (r"\.(?:orTimeout|completeOnTimeout)\(", 12, "une minuterie (voir VuzeNode)"),
    (r"\bjava\.net\.http\.", 0, "les connexions du module (absent de tout Android)"),
]
# Ces fonctions ont aussi une forme ancienne, permise : les arguments les distinguent.
URL = re.compile(r"\bURL(?:En|De)coder\.(?:en|de)code\(")
TRANSFERT = re.compile(r"\.transferTo\(")
CHAINE = re.compile(r'"(?:\\.|[^"\\\n])*"')
COMMENTAIRE = re.compile(r'""".*?"""|"(?:\\.|[^"\\\n])*"|\'(?:\\.|[^\'\\\n])*\'|/\*.*?\*/|//[^\n]*', re.S)


def sans_commentaires(texte):
    """Le code sans ses commentaires, chaînes gardées, mêmes numéros de ligne."""
    return COMMENTAIRE.sub(lambda m: "\n" * m[0].count("\n") if m[0].startswith("/") else m[0], texte)


def arguments(code, debut):
    """Les arguments de l'appel dont la parenthèse ouvrante finit à [debut], même sur plusieurs lignes."""
    args, profondeur, i, depuis = [], 1, debut, debut
    while i < len(code) and profondeur:
        chaine = CHAINE.match(code, i)
        if chaine:
            i = chaine.end()
            continue
        c = code[i]
        profondeur += (c in "([{") - (c in ")]}")
        if (c == "," and profondeur == 1) or not profondeur:
            args.append(code[depuis:i].strip())
            depuis = i + 1
        i += 1
    return [a for a in args if a]


def defauts(texte):
    """[(ligne, extrait, version d'Android, remplacement)] pour un fichier source."""
    code = sans_commentaires(texte)
    trouves = []
    for motif, version, remplacement in REGLES:
        for m in re.finditer(motif, code):
            trouves.append((code.count("\n", 0, m.start()) + 1, m[0], version, remplacement))
    for m in URL.finditer(code):
        args = arguments(code, m.end())
        # Un nom de jeu de caractères est une chaîne : écrite telle quelle, ou obtenue par name().
        if len(args) == 2 and not CHAINE.fullmatch(args[1]) and not re.search(r"\bname(?:\(\))?$", args[1]):
            trouves.append((code.count("\n", 0, m.start()) + 1, m[0], 13, "le nom du jeu de caractères : \"UTF-8\""))
    for m in TRANSFERT.finditer(code):
        if len(arguments(code, m.end())) == 1:
            trouves.append((code.count("\n", 0, m.start()) + 1, m[0], 13, "copyTo de Kotlin"))
    return sorted(trouves)


def fichiers(racine):
    for d in DOSSIERS:
        base = os.path.join(racine, d, "src", "main")
        if not os.path.isdir(base):
            raise SystemExit("Dossier introuvable : %s (mettre DOSSIERS à jour)" % base)
        for dossier, _, noms in os.walk(base):
            for n in sorted(noms):
                if n.endswith((".kt", ".java")):
                    yield os.path.join(dossier, n)


def main(args):
    racine = args[0] if args else os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "..")
    total = lus = 0
    for f in fichiers(racine):
        lus += 1
        with open(f, encoding="utf-8") as s:
            for ligne, extrait, version, remplacement in defauts(s.read()):
                total += 1
                quand = "existe depuis Android %d seulement" % version if version else "n'existe dans aucun Android"
                print("%s:%d : « %s » %s ; utiliser %s." % (os.path.relpath(f, racine), ligne, extrait, quand, remplacement))
    print("%d fichier(s) des moteurs lus, %d appel(s) trop récent(s) pour Android 9." % (lus, total))
    return 1 if total else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
