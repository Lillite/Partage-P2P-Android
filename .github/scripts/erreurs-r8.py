#!/usr/bin/env python3
"""Erreurs que R8 peut causer et que l'appli rattrape sans planter, relevées dans le journal Android
du parcours et du singe de la version optimisée (parite-optimisee.sh).

Un plantage arrête déjà la parité. Une classe, une méthode ou un champ retiré ou renommé par R8
peut pourtant n'être vu qu'à travers une exception rattrapée et journalisée (fonction qui ne fait
plus rien, sans plantage). Ce script lit le journal complet de l'émulateur, ne garde que les
processus de l'appli (lignes « Start proc <pid>:fr.lillite.partage… » d'Android), et échoue sur
toute ligne de ces processus qui nomme une de ces erreurs, sauf si elle figure dans la liste des
messages connus et expliqués (.github/parite-erreurs-connues.txt : une expression régulière par
ligne, suivie de « # raison »).

Usage : erreurs-r8.py <logcat.txt> [<liste des connues>]  → code 1 si une erreur reste.
"""
import re
import sys

PAQUET = "fr.lillite.partage"
DEMARRAGE = re.compile(r"Start proc (\d+):" + re.escape(PAQUET) + r"(?::[\w.]+)?/")
# Fin d'un processus de l'appli : son pid ne compte plus (il peut être réutilisé par un autre).
FIN = re.compile(r"Process " + re.escape(PAQUET) + r"(?::[\w.]+)? \(pid (\d+)\) has died|Killing (\d+):"
                 + re.escape(PAQUET) + r"(?::[\w.]+)?/")
# Format « threadtime » : date heure pid tid niveau étiquette: message
LIGNE = re.compile(r"^\S+\s+\S+\s+(\d+)\s+(\d+)\s+([VDIWEF])\s+(.*)$")
ERREURS = re.compile("|".join([
    r"ClassNotFoundException", r"NoClassDefFoundError", r"Didn't find class",
    r"NoSuchMethodError", r"NoSuchMethodException", r"NoSuchFieldError", r"NoSuchFieldException",
    r"AbstractMethodError", r"IncompatibleClassChangeError", r"ExceptionInInitializerError",
    r"Rejecting re-init on previously-failed class", r"VerifyError",
    r"SerializationException", r"MissingFieldException",
    r"UnsatisfiedLinkError", r"JNI DETECTED ERROR", r"No implementation found for",
    r"IllegalAccessError", r"InstantiationException", r"ServiceConfigurationError",
]))
SUITE = re.compile(r"\s*(at |Caused by: |\.\.\. \d+ more|Suppressed: )")
# GitHub garde 10 annotations d'erreur par étape : au-delà de 3, une seule cite les autres.
ANNOTATIONS_SEULES = 3


def connues(texte: str) -> list:
    """(expression, raison) de chaque ligne non vide et hors commentaire. Une raison est exigée."""
    liste = []
    for n, ligne in enumerate(texte.splitlines(), 1):
        if not ligne.strip() or ligne.lstrip().startswith("#"):
            continue
        motif, _, raison = ligne.partition(" # ")
        if not raison.strip():
            raise ValueError(f"ligne {n} sans raison (« expression # raison ») : {ligne}")
        liste.append((re.compile(motif.strip()), raison.strip()))
    return liste


def releve(journal: str, liste: list) -> tuple[list, list]:
    """([(ligne, suite de pile)] non expliquées, [(ligne, raison)] connues) des processus de l'appli."""
    # Un pid ne compte que de sa ligne « Start proc » à la fin de son processus.
    lignes = journal.splitlines()
    actifs, vues, derniere = set(), set(), {}
    restes, expliquees, lues = [], [], set()
    for i, l in enumerate(lignes):
        d = DEMARRAGE.search(l)
        if d:
            actifs.add(d.group(1))
        f = FIN.search(l)
        if f:
            actifs.discard(f.group(1) or f.group(2))
        m = LIGNE.match(l)
        if i in lues or not m or m.group(1) not in actifs or not ERREURS.search(m.group(4)):
            continue
        # adb relancé recopie le tampon : une même ligne n'est comptée qu'une fois.
        if l in vues:
            continue
        vues.add(l)
        fil = (m.group(1), m.group(2))
        # Une cause (« Caused by: ») d'une erreur déjà relevée du même fil, séparée d'elle par une
        # ligne qui n'est pas de la pile (vu sur Android 9) : elle fait partie de cette erreur.
        if SUITE.match(m.group(4).split(": ", 1)[-1]) and i - derniere.get(fil, -10**9) < 300:
            continue
        derniere[fil] = i
        # La suite de la pile : les lignes suivantes du même fil qui la continuent (« at … »,
        # « Caused by: … », « … N more »), lues ici pour ne pas compter une cause comme une autre erreur.
        suite = []
        for j in range(i + 1, min(i + 200, len(lignes))):
            ms = LIGNE.match(lignes[j])
            if not ms or (ms.group(1), ms.group(2)) != (m.group(1), m.group(2)):
                continue
            if not SUITE.match(ms.group(4).split(": ", 1)[-1]):
                break
            lues.add(j)
            suite.append(lignes[j])
        texte = "\n".join([m.group(4)] + [LIGNE.match(x).group(4) for x in suite])
        raison = next((r for motif, r in liste if motif.search(texte)), None)
        if raison:
            expliquees.append((l, raison))
        else:
            restes.append((l, suite[:12]))
    return restes, expliquees


def echappe(m: str) -> str:
    return m.replace("%", "%25").replace("\r", "%0D").replace("\n", "%0A")


def main() -> int:
    journal = open(sys.argv[1], encoding="utf-8", errors="replace").read()
    liste = connues(open(sys.argv[2], encoding="utf-8").read()) if len(sys.argv) > 2 else []
    restes, expliquees = releve(journal, liste)
    pids = sorted(set(DEMARRAGE.findall(journal)))
    print(f"Processus de l'appli relevés : {len(pids)} ; erreurs connues et expliquées : {len(expliquees)}.")
    for l, r in expliquees:
        print(f"  connue ({r}) : {l}")
    if not pids:
        print("::error::Aucun démarrage de l'appli dans le journal : relevé des erreurs R8 impossible.")
        return 1
    if not restes:
        print("Aucune erreur de classe, de méthode, de champ, de sérialisation ou JNI dans l'appli.")
        return 0
    print(f"{len(restes)} erreur(s) rattrapée(s) dans la version optimisée, à expliquer ou corriger :")
    for l, suite in restes:
        print(l)
        for s in suite:
            print("    " + s)
    messages = [LIGNE.match(l).group(4) for l, _ in restes]
    seules = messages if len(messages) <= ANNOTATIONS_SEULES + 1 else messages[:ANNOTATIONS_SEULES]
    for m in seules:
        print(f"::error::Version optimisée, erreur rattrapée : {echappe(m)[:900]}")
    if len(seules) < len(messages):
        reste = messages[len(seules):]
        print(f"::error::{len(reste)} autres erreurs rattrapées (toutes dans le journal du job) :%0A"
              + "%0A".join(echappe(m)[:300] for m in reste))
    return 1


if __name__ == "__main__":
    sys.exit(main())
