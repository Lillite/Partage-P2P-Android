#!/usr/bin/env python3
"""Taille de l'APK comparée à la dernière version publiée : INFORMATION SEULEMENT.

Ne fait jamais échouer la CI et ne retire rien. Sert à repérer le poids inutile (bibliothèque
embarquée deux fois, images oubliées, code mort) ; une vraie nouvelle fonction qui pèse est normale.
Usage : taille-apk.py <nouvel APK> [<APK de référence>]  → Markdown sur la sortie standard.
"""
import os
import sys
import zipfile

SIGNAL_OCTETS = 2 * 1024 * 1024  # au-delà de +2 Mo, une note (jamais une erreur)


def categorie(nom: str) -> str:
    if nom.startswith("lib/"):
        return "Code natif (lib/)"
    if nom.endswith(".dex"):
        return "Code Kotlin/Java (dex)"
    if nom.startswith("assets/"):
        return "Fichiers intégrés (assets/)"
    if nom.startswith("res/") or nom == "resources.arsc":
        return "Ressources (res/)"
    if nom.startswith("META-INF/"):
        return "Signature et métadonnées"
    return "Autres"


def contenu(apk: str) -> dict:
    tailles = {}
    with zipfile.ZipFile(apk) as z:
        for i in z.infolist():
            c = categorie(i.filename)
            tailles[c] = tailles.get(c, 0) + i.compress_size
    return tailles


def mo(n: float) -> str:
    return f"{n / 1024 / 1024:.2f} Mo"


def main() -> None:
    nouveau = sys.argv[1]
    ref = sys.argv[2] if len(sys.argv) > 2 and os.path.isfile(sys.argv[2]) else None
    t_new = os.path.getsize(nouveau)
    print(f"## Taille de l'APK ({os.path.basename(nouveau)})\n")
    print("_Information seulement : ne bloque rien et ne retire aucune fonction._\n")
    if not ref:
        print(f"Taille : **{mo(t_new)}** (pas de version publiée à comparer).")
        return
    t_ref = os.path.getsize(ref)
    diff = t_new - t_ref
    print(f"Taille : **{mo(t_new)}** contre {mo(t_ref)} pour la dernière version publiée ({'+' if diff >= 0 else ''}{mo(diff)}).\n")
    a, b = contenu(ref), contenu(nouveau)
    print("| Partie | Publiée | Cette version | Écart |")
    print("|---|---:|---:|---:|")
    for c in sorted(set(a) | set(b)):
        d = b.get(c, 0) - a.get(c, 0)
        print(f"| {c} | {mo(a.get(c, 0))} | {mo(b.get(c, 0))} | {'+' if d >= 0 else ''}{mo(d)} |")
    if diff > SIGNAL_OCTETS:
        print(f"::notice::L'APK grossit de {mo(diff)} : vérifier que c'est une vraie fonction et pas du poids inutile.",
              file=sys.stderr)


if __name__ == "__main__":
    main()
