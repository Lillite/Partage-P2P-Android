#!/usr/bin/env python3
"""Fonctions de Java trop récentes dans les moteurs (core, search, net-*, jed2k).

Android Lint ne lit que l'appli et ses extensions : les moteurs sont de simples modules JVM, et leurs
tests tournent sur un JDK récent, qui a toutes ces fonctions. Un appel absent d'Android 9 à 12 y passe
donc inaperçu, puis échoue sur le téléphone (NoSuchMethodError). D8 ne remplace pas ces fonctions-là.
Les commentaires ne comptent pas.

  verifier-api-android.py [RACINE]     code 0 = rien, 1 = appels trouvés (détaillés)
"""
import os
import re
import sys

DOSSIERS = ("core", "search", "net-bittorrent", "net-ed2k", "net-i2p", "net-tribler", "third-party/jed2k")

# (motif, première version d'Android qui a la fonction, quoi écrire à la place)
REGLES = [
    (r"\.readNBytes\(", 13, "readInto ou readUpTo (core/Streams.kt)"),
    (r"\.readAllBytes\(", 13, "readBytes() de Kotlin"),
    (r"\.skipNBytes\(", 14, "une boucle sur skip"),
    (r"\.transferTo\([^,()]*(?:\([^()]*\))?[^,()]*\)", 13, "copyTo de Kotlin"),
    (r"URL(?:En|De)coder\.(?:en|de)code\([^\n]*(?:Charsets\.|StandardCharsets\.|Charset\.)(?![^\n]*\.name\(\))", 13,
     "le nom du jeu de caractères : \"UTF-8\""),
    (r"\bFiles\.(?:readString|writeString)\(", 13, "readText et writeText de Kotlin"),
    (r"\.(?:orTimeout|completeOnTimeout)\(", 12, "une minuterie (voir VuzeNode)"),
    (r"\bjava\.net\.http\.", 0, "les connexions du module (absent de tout Android)"),
]
COMMENTAIRE = re.compile(r'""".*?"""|"(?:\\.|[^"\\\n])*"|\'(?:\\.|[^\'\\\n])*\'|/\*.*?\*/|//[^\n]*', re.S)


def sans_commentaires(texte):
    """Le code sans ses commentaires, chaînes gardées, mêmes numéros de ligne."""
    return COMMENTAIRE.sub(lambda m: "\n" * m[0].count("\n") if m[0].startswith("/") else m[0], texte)


def defauts(texte):
    """[(ligne, extrait, version d'Android, remplacement)] pour un fichier source."""
    code = sans_commentaires(texte)
    trouves = []
    for motif, version, remplacement in REGLES:
        for m in re.finditer(motif, code):
            trouves.append((code.count("\n", 0, m.start()) + 1, m[0], version, remplacement))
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
