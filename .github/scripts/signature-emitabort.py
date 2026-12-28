#!/usr/bin/env python3
"""Montre où R8 a rangé emitAbort de kotlinx.coroutines et s'il a resserré ses types (#332).

Lit un ou plusieurs mapping.txt. Pour chaque occurrence de la fonction privée
emitAbort$FlowKt__LimitKt et de son accesseur « access$ » (#366), écrit la classe qui la contient
et la ligne « residualsignature » qui la suit, s'il y en a une. R8 écrit cette ligne avec les noms raccourcis des types : ils sont
retraduits par les lignes de classes du même mapping, puis comparés aux types d'origine.
Avertit (annotation GitHub) si la fonction est rangée sous une autre classe que FlowKt__LimitKt
ou si un de ses types a changé : la règle R8 de #332 ne s'applique alors plus.
Code de sortie toujours 0 : c'est un diagnostic.
"""
import json
import re
import sys

METHODES = ("kotlinx.coroutines.flow.FlowKt__LimitKt.emitAbort$FlowKt__LimitKt(",
            "kotlinx.coroutines.flow.FlowKt__LimitKt.access$emitAbort$FlowKt__LimitKt(")
METHODES_LOCALES = (" emitAbort$FlowKt__LimitKt(", " access$emitAbort$FlowKt__LimitKt(")
CLASSE = "kotlinx.coroutines.flow.FlowKt__LimitKt -> "
PRIMITIFS = {"void": "V", "boolean": "Z", "byte": "B", "char": "C", "short": "S", "int": "I",
             "long": "J", "float": "F", "double": "D"}


def descripteur(type_java):
    """« java.lang.Object[] » -> « [Ljava/lang/Object; » ; « int » -> « I »."""
    t, dims = type_java.strip(), 0
    while t.endswith("[]"):
        t, dims = t[:-2], dims + 1
    return "[" * dims + (PRIMITIFS.get(t) or "L" + t.replace(".", "/") + ";")


def origine(ligne):
    """Descripteur d'origine écrit sur la ligne du membre : « 1:2:java.lang.Object f(a.B,int):0 -> c »."""
    m = re.search(r"(?:\d+:)*([\w.$\[\]]+) [\w.$]+\(([^)]*)\)", ligne)
    if not m:
        return None
    params = [p for p in m.group(2).split(",") if p.strip()]
    return "(" + "".join(descripteur(p) for p in params) + ")" + descripteur(m.group(1))


def noms_raccourcis(lignes):
    """Nom raccourci -> nom d'origine, d'après les lignes de classes « a.B -> c: »."""
    table = {}
    for ligne in lignes:
        if (ligne and not ligne[0].isspace() and not ligne.startswith("#") and " -> " in ligne
                and ligne.rstrip().endswith(":")):
            origine, court = ligne.rstrip()[:-1].split(" -> ", 1)
            table[court.strip()] = origine.strip()
    return table


def retraduire(signature, table):
    """Remplace dans un descripteur chaque type raccourci par son nom d'origine."""
    def un(m):
        nom = m.group(1).replace("/", ".")
        return "L" + table.get(nom, nom).replace(".", "/") + ";"
    return re.sub(r"L([^;]+);", un, signature)


def types_changes(resid, table, ligne):
    """Rend la signature retraduite si elle diffère de celle de la ligne du membre, sinon None."""
    if not resid:
        return None
    try:
        signature = json.loads(resid.lstrip("# "))["signature"]
    except (ValueError, KeyError, TypeError):
        return resid
    traduite = retraduire(signature, table)
    return None if traduite == origine(ligne) else traduite


def analyser(lignes):
    """Rend la liste (classe, ligne de la fonction, residualsignature ou None)."""
    vus, classe = [], None
    for i, ligne in enumerate(lignes):
        if ligne and not ligne[0].isspace() and not ligne.startswith("#"):
            classe = ligne.rstrip("\n")
            continue
        if any(m in ligne for m in METHODES) or (classe and classe.startswith(CLASSE) and any(m in ligne for m in METHODES_LOCALES)):
            suite = lignes[i + 1] if i + 1 < len(lignes) else ""
            resid = suite.strip() if "residualsignature" in suite else None
            vus.append((classe, ligne.strip(), resid))
    return vus


def main(chemins):
    for chemin in chemins:
        print(f"== {chemin}")
        try:
            with open(chemin, encoding="utf-8") as f:
                lignes = f.readlines()
        except OSError as e:
            print(f"mapping absent ou illisible : {e}")
            continue
        vus = analyser(lignes)
        table = noms_raccourcis(lignes)
        if not vus:
            print("emitAbort absente (retirée par R8, ou kotlinx.coroutines l'a renommée)")
            continue
        for classe, ligne, resid in vus:
            change = types_changes(resid, table, ligne)
            etat = ("pas de residualsignature" if not resid else
                    "types d'origine (noms raccourcis seulement)" if not change else f"types changés : {change}")
            print(f"  classe : {classe}\n  {ligne}")
            if resid:
                print(f"  {resid}")
            print(f"  {etat}")
            if not (classe or "").startswith(CLASSE) or change:
                print(f"::warning::{chemin} : emitAbort rangée sous « {classe} »"
                      f"{' avec types changés' if change else ''} : la règle R8 de #332 ne s'applique plus.")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
