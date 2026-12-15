#!/usr/bin/env python3
"""Compare deux APK (ou deux fichiers quelconques) au bit près, signature mise à part.

Pour un APK (zip) : mêmes entrées dans le même ordre, mêmes noms, méthodes de compression, dates,
attributs, champs « extra » (alignement), CRC, tailles et octets compressés. Sont exclus : les
fichiers de signature v1 (META-INF/*.SF, *.RSA, *.DSA, *.EC, MANIFEST.MF) et le bloc de signature
APK v2/v3/v4 (hors des entrées du zip). Pour un autre fichier : sha256.

Usage :
  comparer-apk.py A B                     -> code 0 si identiques, 1 sinon, différences listées
  comparer-apk.py --json SORTIE --nom NOM A B   -> écrit aussi {"nom", "identique", "detail"}
  comparer-apk.py --dossiers DA DB --json SORTIE  -> compare tous les fichiers des deux dossiers
                                                   (code 2 : dossier absent ou vide, ce n'est pas un écart)
  comparer-apk.py --sans-signature SORTIE APK     -> copie de l'APK sans son bloc de signature v2/v3
                                                    (pour « apksigcopier compare --unsigned »)
Python standard seulement.
"""
from __future__ import annotations

import argparse
import hashlib
import json
import pathlib
import re
import struct
import sys
import zipfile

SIGNATURE_V1 = re.compile(r"^META-INF/([^/]+\.(SF|RSA|DSA|EC)|MANIFEST\.MF)$", re.IGNORECASE)
MAX_DIFFS = 40


def sha256(p: pathlib.Path) -> str:
    h = hashlib.sha256()
    with p.open("rb") as f:
        for bloc in iter(lambda: f.read(1 << 20), b""):
            h.update(bloc)
    return h.hexdigest()


def donnees_brutes(f, info: zipfile.ZipInfo) -> tuple[bytes, bytes]:
    """(en-tête local brut sans le nom, octets compressés) d'une entrée."""
    f.seek(info.header_offset)
    entete = f.read(30)
    if entete[:4] != b"PK\x03\x04":
        raise ValueError(f"en-tête local invalide pour {info.filename}")
    n, m = struct.unpack("<HH", entete[26:30])
    nom_extra = f.read(n + m)
    extra_local = nom_extra[n:]
    # version, drapeaux, méthode, heure, date (CRC et tailles comparés via le répertoire central)
    return entete[4:14] + extra_local, f.read(info.compress_size)


def comparer_zip(a: pathlib.Path, b: pathlib.Path) -> list[str]:
    diffs: list[str] = []
    with zipfile.ZipFile(a) as za, zipfile.ZipFile(b) as zb, a.open("rb") as fa, b.open("rb") as fb:
        ea = [i for i in za.infolist() if not SIGNATURE_V1.match(i.filename)]
        eb = [i for i in zb.infolist() if not SIGNATURE_V1.match(i.filename)]
        na, nb = [i.filename for i in ea], [i.filename for i in eb]
        if set(na) != set(nb):
            for x in sorted(set(na) - set(nb))[:MAX_DIFFS]:
                diffs.append(f"seulement dans {a.name} : {x}")
            for x in sorted(set(nb) - set(na))[:MAX_DIFFS]:
                diffs.append(f"seulement dans {b.name} : {x}")
        elif na != nb:
            premier = next(i for i, (x, y) in enumerate(zip(na, nb)) if x != y)
            diffs.append(f"ordre des entrées différent à partir de n°{premier} ({na[premier]} / {nb[premier]})")
        ib = {i.filename: i for i in eb}
        for ia in ea:
            jb = ib.get(ia.filename)
            if jb is None:
                continue
            champs = []
            for champ in ("compress_type", "CRC", "file_size", "compress_size", "date_time", "external_attr",
                          "internal_attr", "create_system", "flag_bits", "extra", "comment"):
                if getattr(ia, champ) != getattr(jb, champ):
                    champs.append(champ)
            try:
                la, da = donnees_brutes(fa, ia)
                lb, db = donnees_brutes(fb, jb)
                if la != lb:
                    champs.append("en-tête local")
                if da != db:
                    champs.append("contenu")
            except ValueError as e:
                champs.append(str(e))
            if champs:
                diffs.append(f"{ia.filename} : " + ", ".join(champs))
            if len(diffs) >= MAX_DIFFS:
                diffs.append("… (liste coupée)")
                break
    return diffs


def comparer(a: pathlib.Path, b: pathlib.Path) -> list[str]:
    if not a.is_file() or not b.is_file():
        return [f"fichier absent : {a if not a.is_file() else b}"]
    if sha256(a) == sha256(b):
        return []
    if zipfile.is_zipfile(a) and zipfile.is_zipfile(b):
        diffs = comparer_zip(a, b)
        # Seuls la signature ou son bloc diffèrent : identique au sens de ce comparateur.
        return diffs
    return [f"sha256 différent : {sha256(a)[:16]}… / {sha256(b)[:16]}…"]


def sans_signature(apk: pathlib.Path, sortie: pathlib.Path) -> bool:
    """Retire le bloc de signature APK (v2/v3/v4, « APK Sig Block 42 ») placé juste avant le
    répertoire central, et corrige l'adresse de ce dernier. Renvoie False s'il n'y en a pas."""
    data = apk.read_bytes()
    fin = data.rfind(b"PK\x05\x06")
    if fin < 0:
        raise ValueError("pas un zip")
    debut_cd = struct.unpack("<I", data[fin + 16:fin + 20])[0]
    if data[debut_cd - 16:debut_cd] != b"APK Sig Block 42":
        sortie.write_bytes(data)
        return False
    taille = struct.unpack("<Q", data[debut_cd - 24:debut_cd - 16])[0]
    debut_bloc = debut_cd - taille - 8
    if debut_bloc < 0 or struct.unpack("<Q", data[debut_bloc:debut_bloc + 8])[0] != taille:
        raise ValueError("bloc de signature incohérent")
    sans = data[:debut_bloc] + data[debut_cd:fin + 16] + struct.pack("<I", debut_bloc) + data[fin + 20:]
    sortie.write_bytes(sans)
    return True


def main(argv=None) -> int:
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("--json", help="fichier de résultat (ajouté à la liste s'il existe)")
    p.add_argument("--nom")
    p.add_argument("--dossiers", action="store_true", help="A et B sont des dossiers : tout comparer")
    p.add_argument("--sans-signature", action="store_true", help="A = sortie, B = APK : écrit B sans bloc de signature dans A")
    p.add_argument("a")
    p.add_argument("b")
    args = p.parse_args(argv)
    if args.sans_signature:
        retire = sans_signature(pathlib.Path(args.b), pathlib.Path(args.a))
        print("Bloc de signature retiré." if retire else "Aucun bloc de signature : copie telle quelle.")
        return 0
    a, b = pathlib.Path(args.a), pathlib.Path(args.b)
    paires = []
    if args.dossiers:
        manquants = [str(d) for d in (a, b) if not d.is_dir()]
        if manquants:
            print(f"Dossier absent : {', '.join(manquants)} (compilation en échec ?)", file=sys.stderr)
            return 2
        noms = sorted({str(f.relative_to(a)) for f in a.rglob("*") if f.is_file()} |
                      {str(f.relative_to(b)) for f in b.rglob("*") if f.is_file()})
        if not noms:
            print("Aucun fichier à comparer : rien n'a été compilé.", file=sys.stderr)
            return 2
        paires = [(n, a / n, b / n) for n in noms]
    else:
        paires = [(args.nom or a.name, a, b)]
    resultats = []
    tout_ok = True
    for nom, x, y in paires:
        diffs = comparer(x, y)
        ok = not diffs
        tout_ok &= ok
        print(f"{'IDENTIQUE' if ok else 'DIFFÉRENT'} : {nom}")
        for d in diffs:
            print(f"  - {d}")
        resultats.append({"nom": nom, "identique": ok, "detail": "; ".join(diffs)[:1000],
                          "sha256": sha256(x) if x.is_file() else ""})
    if args.json:
        f = pathlib.Path(args.json)
        try:
            data = json.loads(f.read_text(encoding="utf-8")) if f.is_file() else {}
        except ValueError:
            data = {}
        data["fichiers"] = list(data.get("fichiers") or []) + resultats
        f.write_text(json.dumps(data, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    return 0 if tout_ok else 1


def principal(argv=None) -> int:
    """main(), mais une exception (fichier illisible, zip abîmé…) = « comparaison impossible » (2),
    jamais « différent » (1)."""
    try:
        return main(argv)
    except Exception as e:  # noqa: BLE001 - tout plantage est une erreur technique
        print(f"Comparaison impossible : {type(e).__name__} : {e}", file=sys.stderr)
        return 2


if __name__ == "__main__":
    sys.exit(principal())
