#!/usr/bin/env python3
"""Aucune suppression récursive qui puisse sortir de son dossier.

Le 31 déc. 2026, un test a effacé la machine d'un fil : le dossier Wine d'un banc eMule
contient `dosdevices/z:`, un lien vers « / », et `File.deleteRecursively()` de Kotlin suit les
liens vers des dossiers. Ce contrôle refuse donc, dans tout le dépôt (appli, tests, scripts,
robots) :

- Kotlin, Java, scripts Gradle : `deleteRecursively()` sur un `File` (utiliser `deleteTree()`
  de core/files/SafeDelete.kt, qui ne suit jamais un lien) ; seule la forme
  `.toPath().deleteRecursively()` de kotlin.io.path, qui ne suit pas les liens, est admise ;
  `walkTopDown()` / `walkBottomUp()` sur une ligne qui supprime ; `FOLLOW_LINKS` sur une ligne
  qui supprime ;
- shell (scripts, robots, Dockerfile) : `rm -r` dont le chemin commence par une variable non
  gardée (`"$X/…"` devient `/…` si X est vide) : écrire `"${X:?}/…"` ; `rm -r /` ou `/*` ;
  `--no-preserve-root` ;
- Python : `followlinks=True` sur une ligne qui supprime.

Sortie 1 avec la liste « fichier:ligne : raison » au moindre cas.
"""
import re
import subprocess
import sys

# Les seules définitions admises de la suppression sûre.
DEFINITIONS = {"core/src/main/kotlin/fr/lillite/partage/core/files/SafeDelete.kt"}

KOTLIN = (".kt", ".kts", ".java")
SHELL = (".sh", ".bash", ".yml", ".yaml")

RE_DELETE_FILE = re.compile(r"(?<!toPath\(\))\.deleteRecursively\b|(?<![.\w:])deleteRecursively\b|::deleteRecursively\b")
RE_WALK = re.compile(r"\bwalk(TopDown|BottomUp)\(")
RE_SUPPRIME = re.compile(r"\bdelete\w*\(|::delete\w*\b|\bremove\w*\(|\bunlink\(|\brmtree\(")
# rm avec une option récursive (-r, -R, -rf, -fr, --recursive), puis ses arguments.
RE_RM = re.compile(r"(?:^|[;&|({`]|\bthen\b|\bdo\b|\belse\b|\bexec\b|\bxargs\b|\bsudo\b|\s)rm\s+((?:-[a-zA-Z]+\s+|--[a-z-]+\s+)+)(.*)")
# Chemin qui commence par une expansion ($X, ${X…}, $1, ${{ … }}) suivie d'un « / ».
RE_VAR_TETE = re.compile(r"""^"?\$(\{\{[^}]*\}\}|\{([^}]*)\}|([A-Za-z_][A-Za-z0-9_]*)|([0-9@*]))\S*/""")
RE_VAR_GARDEE = re.compile(r"""^"?\$\{[A-Za-z_][A-Za-z0-9_]*:\?[^}]*\}""")
# Les scripts et leurs tests contiennent exprès les formes refusées.
EXCLUS = {".github/scripts/verifier-suppressions.py", ".github/scripts/test_verifier_suppressions.py"}


def racine():
    return subprocess.run(["git", "rev-parse", "--show-toplevel"], capture_output=True, text=True, check=True).stdout.strip()


def fichiers(depot):
    sortie = subprocess.run(["git", "ls-files", "-z"], capture_output=True, text=True, check=True, cwd=depot).stdout
    for f in sortie.split("\0"):
        if not f or f in EXCLUS or f.startswith(("third-party/", "native/work/")):
            continue
        yield f


def sans_commentaire_kotlin(ligne):
    """La ligne sans ses chaînes (où « // » n'ouvre pas un commentaire) ni son commentaire."""
    ligne = re.sub(r'"(?:[^"\\]|\\.)*"', '""', ligne)
    i = ligne.find("//")
    return ligne if i < 0 else ligne[:i]


def verifier_kotlin(chemin, lignes):
    for n, brute in enumerate(lignes, 1):
        ligne = sans_commentaire_kotlin(brute)
        s = ligne.strip()
        if s.startswith(("*", "/*", "import ")):
            continue
        if RE_DELETE_FILE.search(ligne) and chemin not in DEFINITIONS:
            yield n, "deleteRecursively() suit les liens : utiliser deleteTree() (core/files/SafeDelete.kt)"
        # La chaîne d'appels continue sur les lignes qui commencent par « . » (mise en forme usuelle).
        suite = [ligne]
        for x in lignes[n:n + 4]:
            if not x.lstrip().startswith((".", "?.")):
                break
            suite.append(sans_commentaire_kotlin(x))
        suite = " ".join(suite)
        if RE_WALK.search(ligne) and RE_SUPPRIME.search(suite):
            yield n, "walkTopDown/walkBottomUp suivent les liens : utiliser deleteTree()"
        if "FOLLOW_LINKS" in ligne and RE_SUPPRIME.search(ligne):
            yield n, "suppression qui suit les liens (FOLLOW_LINKS)"


def arguments_rm(reste):
    """Les chemins donnés à rm, jusqu'à la fin de la commande."""
    reste = re.sub(r"\$\{\{[^}]*\}\}", "${{E}}", reste)  # expression de GitHub d'un seul tenant
    reste = re.split(r"\s(?:&&|\|\||;|\|)\s|[;)]\s*$|\s#", reste)[0]
    return reste.split()


def lignes_jointes(lignes):
    """Chaque commande avec ses lignes de suite (barre oblique inverse finale), et son numéro."""
    i = 0
    while i < len(lignes):
        n, ligne = i + 1, lignes[i]
        while ligne.endswith("\\") and i + 1 < len(lignes):
            i += 1
            ligne = ligne[:-1] + " " + lignes[i]
        yield n, ligne
        i += 1


def verifier_rm(lignes):
    for n, ligne in lignes_jointes(lignes):
        s = ligne.lstrip()
        if s.startswith("#"):
            continue
        for m in RE_RM.finditer(ligne):
            if re.search(r"\bgit\s+$", ligne[:m.start(1)].rsplit("rm", 1)[0]):
                continue  # git rm : l'index seulement
            options = m.group(1)
            if not re.search(r"(?:^|\s)-[a-zA-Z]*[rR]|--recursive", options):
                continue
            if "--no-preserve-root" in options:
                yield n, "rm --no-preserve-root"
            for arg in arguments_rm(m.group(2)):
                arg = arg.rstrip(";")
                nu = arg.strip("\"'")
                if nu in ("/", "/*", "/.", "~", "~/", "$HOME", "${HOME}"):
                    yield n, f"rm {options}{arg} : efface la machine ou le dossier personnel"
                elif arg.startswith("'"):
                    continue  # entre guillemets simples : littéral
                elif RE_VAR_TETE.match(arg) and not RE_VAR_GARDEE.match(arg):
                    t = RE_VAR_TETE.match(arg)
                    var = (t.group(2) or t.group(3) or t.group(4) or t.group(1)).split(":")[0].split("-")[0]
                    yield n, f"rm {options}{arg} : devient /… si {var} est vide, écrire \"${{{var}:?}}/…\""


def verifier_python(lignes):
    for n, ligne in enumerate(lignes, 1):
        if "followlinks=True" in ligne and RE_SUPPRIME.search(ligne):
            yield n, "suppression qui suit les liens (followlinks=True)"


def verifier(chemin, texte):
    lignes = texte.split("\n")
    nom = chemin.rsplit("/", 1)[-1]
    if chemin.endswith(KOTLIN):
        yield from verifier_kotlin(chemin, lignes)
    if chemin.endswith(SHELL) or nom == "Dockerfile" or nom.startswith("Dockerfile.") or texte.startswith("#!/bin/") or texte.startswith("#!/usr/bin/env bash"):
        yield from verifier_rm(lignes)
    if chemin.endswith(".py"):
        yield from verifier_python(lignes)


def principal():
    problemes = []
    depot = racine()
    for chemin in fichiers(depot):
        try:
            texte = open(f"{depot}/{chemin}", encoding="utf-8").read()
        except (UnicodeDecodeError, IsADirectoryError, FileNotFoundError):
            continue
        for n, raison in verifier(chemin, texte):
            problemes.append(f"{chemin}:{n} : {raison}")
    for p in problemes:
        print(p)
    if problemes:
        print(f"{len(problemes)} suppression(s) récursive(s) dangereuse(s) (règle dans AGENTS.md).")
        return 1
    print("Suppressions récursives sûres : aucune ne suit un lien ni ne peut devenir « / ».")
    return 0


if __name__ == "__main__":
    sys.exit(principal())
