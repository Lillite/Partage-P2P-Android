#!/usr/bin/env python3
"""Diagnostic d'un écart de dex entre deux compilations du même commit (ticket #332).

Appelé par reproductibilite.yml quand comparer-apk.py trouve deux APK différents. diffoscope
s'arrête sur « Too much input for diff » pour un classes.dex de 14 Mo : ce script dit à la place
QUELLES classes diffèrent, et comment.

  diagnostic-dex.py [--dexdump CHEMIN] [--mapping A B] [--max-classes N] APK_1 APK_2

Ordre du rapport (l'étape le coupe à 60 000 octets : le plus court et le plus parlant d'abord) :
1. avec --mapping : les deux mapping.txt de R8 (noms raccourcis différents = R8 a fait d'autres
   choix sur le même code d'entrée) ;
2. pour chaque classesN.dex : identique, d'un seul côté, ou différent ; s'il diffère :
   - nombre de classes de chaque côté, et si l'ordre des classes est le même (la disposition du
     dex suit le profil de démarrage, dexLayoutOptimization) ;
   - classes présentes d'un seul côté ;
   - classes dont le contenu diffère, une fois retirés les décalages qui suivent n'importe quel
     changement (adresses, octets bruts, numéros d'index @…, *_idx) : seul un vrai changement de
     code, de membres ou d'annotations (`dexdump -d -a`) reste ;
   - le diff des premières classes changées ;
   - si aucune classe ne change : l'écart est hors du code désassemblé (tables de chaînes ou de
     types, valeurs statiques, en-tête, map, contenu des données de switch ou de tableaux, que
     dexdump n'affiche pas).

La sortie de dexdump d'un dex de 14 Mo pèse des centaines de Mo : elle est lue ligne par ligne, une
première fois pour une empreinte par classe, une seconde fois pour le texte des seules classes à
montrer. Une erreur sur un dex (dexdump qui échoue, délai) est écrite et n'empêche pas le reste.

Code de sortie : 0 (rapport écrit, même si rien n'a pu être lu), 2 (arguments faux). Le script
n'échoue jamais pour un écart : il décrit, la comparaison décide.
"""
from __future__ import annotations

import argparse
import difflib
import glob
import hashlib
import os
import pathlib
import re
import shutil
import subprocess
import sys
import tempfile
import zipfile
from typing import Iterable, Iterator

DEBUT_CLASSE = re.compile(r"^Class #\d+\s+-\s*$")
# « Class #N header: » (dexdump -h) ouvre un bloc d'en-tête, pas une classe.
ENTETE_CLASSE = re.compile(r"^Class #\d+ header:")
DESCRIPTEUR = re.compile(r"^\s*Class descriptor\s*:\s*'([^']*)'")
# Décalages qui changent dès qu'un octet bouge plus haut dans le fichier : on les retire pour ne
# garder que ce qui diffère vraiment. Une instruction de 8 unités ou plus (données de switch ou de
# tableau) a ses octets bruts coupés par « ... » ; dexdump n'affiche pas ces données, donc un écart
# limité à leur contenu ne se voit pas ici (il tombe dans « hors du code désassemblé »).
ADRESSE_LIGNE = re.compile(r"^[0-9a-f]{6}:(?: [0-9a-f]{4})*(?: \.\.\.)?\s*\|", re.M)
ADRESSE_CROCHETS = re.compile(r"\[[0-9a-f]{6}\]")
INDEX = re.compile(r"(@|#)[0-9a-f]{4,}\b")
DECALAGE = re.compile(r"((?:code_off|offset|off)\s*:\s*)0x[0-9a-f]+(?: \(\d+\))?", re.I)
NUMERO_IDX = re.compile(r"(_idx\s*:\s*)\d+")
# R8 écrit l'empreinte de mapping.txt dans le nom de fichier source de chaque classe
# (« r8-map-id-<sha256> ») : un seul choix différent de R8 la change partout. Elle est retirée ici
# (son écart est déjà dit par la comparaison des mapping.txt) pour que seules les classes vraiment
# changées restent.
R8_MAP_ID = re.compile(r"r8-map-id-[0-9a-f]+")
# Lignes d'en-tête de mapping.txt qui sont des empreintes du reste du fichier.
EMPREINTE_MAPPING = re.compile(r"^# pg_map_(?:id|hash):")
LIGNES_DIFF = 120


def normaliser(texte: str) -> str:
    texte = ADRESSE_LIGNE.sub("|", texte)
    texte = ADRESSE_CROCHETS.sub("[…]", texte)
    texte = DECALAGE.sub(r"\1…", texte)
    texte = NUMERO_IDX.sub(r"\1…", texte)
    texte = R8_MAP_ID.sub("r8-map-id-…", texte)
    return INDEX.sub(r"\1…", texte)


def blocs(lignes: Iterable[str]) -> Iterator[tuple[str, list[str]]]:
    """(descripteur, lignes normalisées) de chaque classe d'une sortie de `dexdump -d`, dans l'ordre."""
    courant: list[str] | None = None
    nom = "?"
    dans_entete = False
    for ligne in lignes:
        ligne = ligne.rstrip("\n")
        if DEBUT_CLASSE.match(ligne):
            if courant is not None:
                yield nom, courant
            courant, nom, dans_entete = [], "?", False
            continue
        if ENTETE_CLASSE.match(ligne):
            dans_entete = True
            continue
        if courant is None or dans_entete:
            continue
        m = DESCRIPTEUR.match(ligne)
        if m and nom == "?":
            nom = m.group(1)
        courant.append(normaliser(ligne))
    if courant is not None:
        yield nom, courant


def classes(dump: str) -> list[tuple[str, str]]:
    return [(n, "\n".join(l)) for n, l in blocs(dump.splitlines())]


def empreintes(lignes: Iterable[str]) -> list[tuple[str, str]]:
    return [(n, hashlib.sha256("\n".join(l).encode()).hexdigest()) for n, l in blocs(lignes)]


def textes(lignes: Iterable[str], voulues: set[str]) -> dict[str, list[str]]:
    return {n: l for n, l in blocs(lignes) if n in voulues}


def comparer(ea: list[tuple[str, str]], eb: list[tuple[str, str]],
             relire_a, relire_b, max_classes: int = 3) -> list[str]:
    """Compare deux listes (classe, empreinte) ; relire_x(noms) rend le texte des classes demandées."""
    da, db = dict(ea), dict(eb)
    ordre_a = [n for n, _ in ea]
    ordre_b = [n for n, _ in eb]
    lignes = [f"classes : {len(ea)} / {len(eb)}"]
    communs_a = [n for n in ordre_a if n in db]
    communs_b = [n for n in ordre_b if n in da]
    ordre_identique = communs_a == communs_b
    if ordre_identique:
        lignes.append("ordre des classes communes : identique")
    else:
        i = next((i for i, (x, y) in enumerate(zip(communs_a, communs_b)) if x != y),
                 min(len(communs_a), len(communs_b)))
        ga = communs_a[i] if i < len(communs_a) else "-"
        gb = communs_b[i] if i < len(communs_b) else "-"
        lignes.append(f"ordre des classes communes : DIFFÉRENT à partir de la position {i} ({ga} / {gb})")
    seuls_a = [n for n in ordre_a if n not in db]
    seuls_b = [n for n in ordre_b if n not in da]
    for titre, liste in (("seulement dans la passe 1", seuls_a), ("seulement dans la passe 2", seuls_b)):
        if liste:
            lignes.append(f"{titre} : {len(liste)} classe(s) : " + ", ".join(liste[:20])
                          + (" …" if len(liste) > 20 else ""))
    changees = [n for n in ordre_a if n in db and da[n] != db[n]]
    lignes.append(f"classes au contenu différent : {len(changees)}"
                  + (" : " + ", ".join(changees[:20]) + (" …" if len(changees) > 20 else "") if changees else ""))
    if not changees and not seuls_a and not seuls_b and ordre_identique:
        lignes.append("aucune classe ne change une fois les décalages retirés : l'écart est hors du code "
                      "désassemblé (tables de chaînes ou de types, valeurs statiques, en-tête, map, ou "
                      "contenu des données de switch ou de tableaux)")
    montrer = changees[:max_classes]
    if montrer:
        ta, tb = relire_a(set(montrer)), relire_b(set(montrer))
        for nom in montrer:
            diff = list(difflib.unified_diff(ta.get(nom, []), tb.get(nom, []),
                                             "passe 1", "passe 2", n=2, lineterm=""))
            lignes.append(f"--- diff de {nom} ({len(diff)} lignes"
                          + (f", {LIGNES_DIFF} premières" if len(diff) > LIGNES_DIFF else "") + ")")
            lignes.extend(diff[:LIGNES_DIFF])
    return lignes


def comparer_dumps(a: str, b: str, max_classes: int = 3) -> list[str]:
    """Même comparaison, sur deux sorties de dexdump déjà en mémoire (tests)."""
    la, lb = a.splitlines(), b.splitlines()
    return comparer(empreintes(la), empreintes(lb),
                    lambda v: textes(la, v), lambda v: textes(lb, v), max_classes)


def classe_englobante(lignes: list[str], i: int) -> str:
    """Ligne « classe -> nom: » de mapping.txt qui contient la ligne i (lignes non indentées)."""
    for j in range(min(i, len(lignes) - 1), -1, -1):
        if lignes[j] and not lignes[j][0].isspace() and not lignes[j].startswith("#"):
            return lignes[j]
    return "(en-tête)"


def comparer_mappings(a: str, b: str, max_lignes: int = 150) -> list[str]:
    la, lb = a.splitlines(), b.splitlines()
    version = [l for l in la[:20] if l.startswith("# compiler_version") or l.startswith("# compiler:")]
    lignes = list(version)
    ia = [i for i, l in enumerate(la) if not EMPREINTE_MAPPING.match(l)]
    ib = [i for i, l in enumerate(lb) if not EMPREINTE_MAPPING.match(l)]
    if [l for l in la if EMPREINTE_MAPPING.match(l)] != [l for l in lb if EMPREINTE_MAPPING.match(l)]:
        lignes.append("pg_map_id / pg_map_hash différents (empreintes du reste du fichier, et du "
                      "« r8-map-id » écrit dans chaque classe)")
    sa, sb = [la[i] for i in ia], [lb[i] for i in ib]
    blocs = [op for op in difflib.SequenceMatcher(None, sa, sb).get_opcodes() if op[0] != "equal"]
    lignes.append(f"mapping.txt : {len(la)} / {len(lb)} lignes, {len(blocs)} endroit(s) différent(s)")
    if not blocs:
        lignes.append("mapping.txt identique (hors empreintes) : R8 a fait les mêmes choix de noms et de retraits")
        return lignes
    sortie: list[str] = []
    def plage(idx: list[int], debut: int, fin: int) -> str:
        """Lignes du fichier d'origine (empreintes comprises) ; intervalle vide = point d'insertion."""
        if debut < fin:
            return f"{idx[debut] + 1}-{idx[fin - 1] + 1}"
        return f"après la ligne {idx[debut - 1] + 1}" if debut > 0 else "au début"

    for _, a1, a2, b1, b2 in blocs:
        # Une ligne ajoutée est vue dans son contexte de la passe 2 (sinon la ligne qui suit le point
        # d'insertion peut être l'en-tête de la classe suivante) ; une ligne retirée, dans la passe 1.
        if b1 < b2:
            classe = classe_englobante(lb, ib[b1])
        else:
            classe = classe_englobante(la, ia[a1] if a1 < len(ia) else len(la) - 1)
        sortie.append(f"@@ dans « {classe} » (lignes {plage(ia, a1, a2)} / {plage(ib, b1, b2)})")
        enlevees, ajoutees = sa[a1:a2], sb[b1:b2]
        sortie.extend("-" + l for l in enlevees[:8])
        if len(enlevees) > 8:
            sortie.append(f"- … {len(enlevees) - 8} ligne(s) de plus")
        sortie.extend("+" + l for l in ajoutees[:8])
        if len(ajoutees) > 8:
            sortie.append(f"+ … {len(ajoutees) - 8} ligne(s) de plus")
        if len(sortie) >= max_lignes:
            sortie.append(f"… (coupé à {max_lignes} lignes)")
            break
    return lignes + sortie


def version_outils(chemin: str) -> list[int]:
    return [int(x) if x.isdigit() else 0 for x in re.split(r"[.\-]", pathlib.Path(chemin).parent.name)]


def trouver_dexdump(choix: str | None) -> str | None:
    if choix:
        return choix
    trouve = shutil.which("dexdump")
    if trouve:
        return trouve
    for racine in (os.environ.get("ANDROID_HOME"), os.environ.get("ANDROID_SDK_ROOT")):
        if racine:
            outils = glob.glob(os.path.join(racine, "build-tools", "*", "dexdump"))
            if outils:
                return max(outils, key=version_outils)
    return None


class EchecDexdump(Exception):
    pass


def lancer(dexdump: str, dex: pathlib.Path, traiter):
    """Lance `dexdump -d -a dex` et passe sa sortie, ligne par ligne, à traiter()."""
    with tempfile.TemporaryFile() as err:
        proc = subprocess.Popen([dexdump, "-d", "-a", str(dex)], stdout=subprocess.PIPE, stderr=err,
                                text=True, errors="replace")
        try:
            resultat = traiter(proc.stdout)
            proc.stdout.close()
            code = proc.wait(timeout=600)
        finally:
            if proc.poll() is None:
                proc.kill()
                proc.wait()
        if code != 0:
            err.seek(0)
            raise EchecDexdump(f"dexdump a échoué (code {code}) : "
                               + err.read(500).decode(errors="replace").strip())
    return resultat


def comparer_dex(dexdump: str, fa: pathlib.Path, fb: pathlib.Path, max_classes: int) -> list[str]:
    ea = lancer(dexdump, fa, empreintes)
    eb = lancer(dexdump, fb, empreintes)
    if not ea and not eb:
        return ["dexdump n'a sorti aucune classe des deux côtés : détail impossible"]
    return comparer(ea, eb, lambda v: lancer(dexdump, fa, lambda s: textes(s, v)),
                    lambda v: lancer(dexdump, fb, lambda s: textes(s, v)), max_classes)


def rapport(apk_a: pathlib.Path, apk_b: pathlib.Path, dexdump: str | None,
            mappings: list[pathlib.Path] | None, max_classes: int) -> list[str]:
    lignes = [f"=== {apk_a.name}"]
    if mappings:
        lus = [m.read_text(errors="replace") if m.is_file() else None for m in mappings]
        if None in lus:
            lignes.append("mapping.txt absent d'une passe : "
                          + ", ".join(str(m) for m, t in zip(mappings, lus) if t is None))
        else:
            lignes.extend(comparer_mappings(*lus))
    with zipfile.ZipFile(apk_a) as za, zipfile.ZipFile(apk_b) as zb, tempfile.TemporaryDirectory() as tmp:
        dex_a = {n for n in za.namelist() if re.fullmatch(r"classes\d*\.dex", n)}
        dex_b = {n for n in zb.namelist() if re.fullmatch(r"classes\d*\.dex", n)}
        for nom in sorted(dex_a ^ dex_b):
            lignes.append(f"{nom} : seulement dans la passe {1 if nom in dex_a else 2}")
        for nom in sorted(dex_a & dex_b):
            xa, xb = za.read(nom), zb.read(nom)
            if xa == xb:
                lignes.append(f"{nom} : identique")
                continue
            lignes.append(f"{nom} : DIFFÉRENT ({len(xa)} / {len(xb)} octets)")
            if not dexdump:
                lignes.append("  dexdump introuvable (ANDROID_HOME/build-tools) : détail impossible")
                continue
            fa, fb = pathlib.Path(tmp, "1-" + nom), pathlib.Path(tmp, "2-" + nom)
            fa.write_bytes(xa)
            fb.write_bytes(xb)
            del xa, xb
            try:
                lignes.extend("  " + l for l in comparer_dex(dexdump, fa, fb, max_classes))
            except (OSError, EchecDexdump, subprocess.SubprocessError, MemoryError) as e:
                lignes.append(f"  détail impossible : {e}")
    return lignes


def main(argv=None) -> int:
    p = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    p.add_argument("--dexdump")
    p.add_argument("--mapping", nargs=2, type=pathlib.Path)
    p.add_argument("--max-classes", type=int, default=3)
    p.add_argument("apk", nargs=2, type=pathlib.Path)
    a = p.parse_args(argv)
    try:
        lignes = rapport(a.apk[0], a.apk[1], trouver_dexdump(a.dexdump), a.mapping, a.max_classes)
    except (OSError, zipfile.BadZipFile, subprocess.SubprocessError) as e:
        lignes = [f"diagnostic impossible : {e}"]
    print("\n".join(lignes))
    return 0


if __name__ == "__main__":
    sys.exit(main())
