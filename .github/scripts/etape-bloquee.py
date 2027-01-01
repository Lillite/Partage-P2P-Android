#!/usr/bin/env python3
"""Où la série de tests sur l'émulateur est restée bloquée (diagnostic, tests-emulateur.sh).

Le 29 et le 30 déc. 2026, sur Android 9, Gradle a écrit « Running tests on devices » puis plus
rien pendant 8 minutes : aucun test lancé, aucun processus de l'appli. Le journal de l'émulateur ne
dit pas si l'installation des APK ou le lancement de l'orchestrateur attendait. Ce script le dit,
sans rien changer à la série :

- côté machine : les processus java et adb encore vivants, avec leur âge, et la pile de chaque fil
  de Gradle et du lanceur de tests (UTP) qui touche à l'installation, à adb ou au lancement ; les
  piles complètes vont dans DOSSIER/piles-<pid>.txt (artefact) ;
- côté émulateur : quels paquets de test sont installés (appli, APK de test, orchestrateur,
  services de test) et les processus d'installation ou d'instrumentation en cours ;
- une conclusion : l'étape où la série s'est arrêtée, déduite de ce qui est installé et du journal
  (DOSSIER/logcat.txt : un test a-t-il déjà démarré ?).

La veille (veille-progression.py --avant-arret) le lance AVANT d'arrêter Gradle : après l'arrêt, UTP
est parti et peut avoir désinstallé les APK. Chaque appel a sa propre limite de temps, et le relevé
des piles s'arrête après ECHEANCE secondes : un adb ou une JVM bloqués ne bloquent pas le diagnostic.

  etape-bloquee.py DOSSIER
"""
import os
import re
import subprocess
import sys
import time

PAQUETS = (
    ("fr.lillite.partage", "l'appli"),
    ("fr.lillite.partage.test", "l'APK de test"),
    ("androidx.test.orchestrator", "l'orchestrateur"),
    ("androidx.test.services", "les services de test"),
)
# Fils intéressants dans une pile Java : installation, adb, lancement des tests par UTP.
# « utp » seul prendrait aussi « output » (LineBufferingOutputStream…) : on vise ses paquets.
MOTIF_FIL = re.compile(r"(?i)\butp\b|com\.google\.testing\.platform|com\.android\.tools\.utp|ddmlib|adblib|\badb\b"
                       r"|installPackage|install(er|Apk|Session)|instrument|orchestrat|DeviceController|AndroidDevice")
ECHEANCE = 180  # au-delà, les piles des JVM suivantes ne sont plus relevées
PAS_DE_REPONSE = "(pas de réponse en"
MOTIF_PROC_HOTE = re.compile(r"(^|/)(java|adb)(\s|$)")
MOTIF_PROC_APPAREIL = re.compile(r"app_process|instrument|\bpm\b|\bam\b|installd|dex2oat|androidx\.test|fr\.lillite")


def lancer(args, delai=20):
    """Sortie d'une commande, ou ce qui l'a empêchée de répondre ; jamais d'exception."""
    try:
        p = subprocess.run(args, capture_output=True, text=True, timeout=delai)
        return p.stdout + p.stderr
    except subprocess.TimeoutExpired:
        return f"{PAS_DE_REPONSE} {delai} s)"
    except OSError as e:
        return f"({e})"


def processus_hote(racine="/proc"):
    """(pid, âge en s, ligne de commande) des processus java et adb de la machine."""
    tic = os.sysconf("SC_CLK_TCK")
    with open(os.path.join(racine, "uptime"), encoding="ascii") as f:
        depuis = float(f.read().split()[0])
    res = []
    for nom in os.listdir(racine):
        if not nom.isdigit():
            continue
        try:
            with open(os.path.join(racine, nom, "cmdline"), "rb") as f:
                ligne = f.read().replace(b"\0", b" ").decode("utf-8", "replace").strip()
            with open(os.path.join(racine, nom, "stat"), encoding="ascii") as f:
                debut = int(f.read().rsplit(")", 1)[1].split()[19]) / tic
        except (OSError, IndexError, ValueError):
            continue
        if ligne and MOTIF_PROC_HOTE.search(ligne.split(" ", 1)[0] + " "):
            res.append((int(nom), int(depuis - debut), ligne))
    return sorted(res)


def fils_utiles(piles):
    """Blocs de pile (fil par fil) qui touchent à l'installation, à adb ou au lancement."""
    blocs = [b for b in re.split(r"\n(?=\")", piles) if b.startswith('"')]
    return [b for b in blocs if MOTIF_FIL.search(b)]


def installes(liste_pm):
    """Paquets de test présents, d'après « pm list packages »."""
    presents = {l.strip().removeprefix("package:") for l in liste_pm.splitlines()}
    return {nom: nom in presents for nom, _ in PAQUETS}


# Installation côté émulateur : commande pm ou install de la machine distante, ou compilation dex2oat.
# Android 7 à 9 : « cmd package install » ; Android 10 et plus : « abb » ; plus anciens : « pm install ».
MOTIF_INSTALLATION_APPAREIL = re.compile(r"\bcmd\s+package\b|\babb\b|\bpm\b|\binstall\b|install-create|"
                                         r"install-write|dex2oat|app_process")


def conclusion(etat, appli_lancee, test_demarre=False, adb_repond=True, ps_lu=True, adb_sans_suite=False):
    """L'étape où la série s'est arrêtée, déduite de ce qui est installé sur l'émulateur.

    etat None : « pm list packages » n'a pas répondu. Si adb répond encore, c'est le gestionnaire de
    paquets qui attend, donc l'installation.

    adb_sans_suite : la machine attend encore un « adb install » alors que l'émulateur n'a plus
    aucune commande d'installation en cours (#401, 31 déc.) : l'échange entre adb et l'émulateur
    s'est perdu. L'appli n'a jamais tourné ; tests-emulateur.sh relance alors adb et la série."""
    if not adb_repond:
        return "émulateur muet : adb ne répond plus, l'étape ne peut pas être déduite"
    if etat is None:
        return "installation : le gestionnaire de paquets ne répond pas (adb, lui, répond)"
    manquants = [texte for nom, texte in PAQUETS if not etat.get(nom)]
    if manquants and adb_sans_suite and not test_demarre and not appli_lancee:
        return ("installation perdue par adb : la machine attend encore « adb install », mais "
                "l'émulateur n'installe plus rien ; il manque " + ", ".join(manquants))
    if manquants:
        return "installation : il manque " + ", ".join(manquants)
    if test_demarre:
        return "tests : au moins un test a démarré, la série attendait pendant ou entre deux tests"
    if appli_lancee:
        return "tests : l'appli tourne, mais aucun test n'a encore démarré"
    if not ps_lu:
        return ("lancement probable : tout est installé et aucun test n'a démarré, mais la liste des "
                "processus de l'émulateur n'a pas pu être lue")
    return "lancement : tout est installé, mais aucun test n'a démarré (orchestrateur ou instrumentation)"


def test_demarre(journal):
    """Un test a-t-il déjà démarré, d'après le journal de l'émulateur ?"""
    try:
        with open(journal, encoding="utf-8", errors="replace") as f:
            return any("TestRunner: started:" in l for l in f)
    except OSError:
        return False


def principal(dossier, adb="adb", lister=processus_hote, lancer=lancer, horloge=time.monotonic):
    os.makedirs(dossier, exist_ok=True)
    debut = horloge()
    print("Processus java et adb de la machine (pid, âge, commande) :")
    procs = lister()
    for pid, age, ligne in procs:
        print(f"  {pid} {age} s {ligne[:180]}")
    for pid, _, ligne in procs:
        if not ligne.split(" ", 1)[0].endswith("java"):
            continue
        if horloge() - debut > ECHEANCE:
            print(f"Piles du processus {pid} non relevées : le relevé dépasse déjà {ECHEANCE} s.")
            continue
        piles = lancer(["jcmd", str(pid), "Thread.print"], 30)
        with open(os.path.join(dossier, f"piles-{pid}.txt"), "w", encoding="utf-8") as f:
            f.write(piles)
        utiles = fils_utiles(piles)
        print(f"Fils du processus {pid} liés à l'installation, à adb ou aux tests : {len(utiles)}"
              f" (piles complètes : {dossier}/piles-{pid}.txt)")
        for bloc in utiles[:8]:
            print("\n".join("    " + l for l in bloc.splitlines()[:18]))
    sonde = lancer([adb, "shell", "echo", "ok"], 10)
    adb_repond = sonde.strip().endswith("ok")
    etat = None
    if adb_repond:
        pm = lancer([adb, "shell", "pm", "list", "packages"])
        etat = installes(pm) if "package:" in pm else None
        print("Paquets sur l'émulateur :", "le gestionnaire de paquets ne répond pas (" + pm.strip()[:120] + ")"
              if etat is None else ", ".join(f"{texte} {'oui' if etat[nom] else 'non'}" for nom, texte in PAQUETS))
    else:
        print("adb ne répond pas : " + sonde.strip()[:120])
    ps = ""
    if adb_repond:
        ps = lancer([adb, "shell", "ps", "-A", "-o", "PID,ETIME,NAME,ARGS"])
        if "PID" not in ps and PAS_DE_REPONSE not in ps:  # colonnes refusées par un vieux ps : liste simple
            ps = lancer([adb, "shell", "ps", "-A"])
    ps_lu = "PID" in ps
    utiles = [l for l in ps.splitlines() if MOTIF_PROC_APPAREIL.search(l)]
    print("Processus d'installation ou de test sur l'émulateur :" if ps_lu else
          "Liste des processus de l'émulateur illisible : " + ps.strip()[:120])
    for l in utiles[:30]:
        print("  " + l.strip())
    # Le processus de l'appli elle-même, pas celui de l'APK de test (fr.lillite.partage.test).
    lancee = any(re.search(r"(^|\s)fr\.lillite\.partage(\s|$)", l) for l in utiles)
    demarre = test_demarre(os.path.join(dossier, "logcat.txt"))
    install_hote = any(re.search(r"(^|/)adb\s.*\binstall(-multiple|-multi-package)?\s", ligne) for _, _, ligne in procs)
    # Toutes les lignes de ps, pas seulement « utiles » : « cmd package install » (Android 9) et « abb »
    # n'y sont pas. installd est un service toujours présent : il ne compte pas (« \binstall\b » ne
    # le prend pas).
    en_installation = [l for l in ps.splitlines()[1:] if MOTIF_INSTALLATION_APPAREIL.search(l)]
    print("Commandes d'installation en cours sur l'émulateur :" + ("" if en_installation else " aucune"))
    for l in en_installation[:20]:
        print("  " + l.strip())
    install_appareil = bool(en_installation)
    # Seulement pour une série arrêtée faute de progrès (pas pour la durée maximale de la série).
    sans_suite = (install_hote and ps_lu and not install_appareil
                  and os.environ.get("VEILLE_MOTIF", "") == "sans-progres")
    etape = conclusion(etat, lancee, demarre, adb_repond, ps_lu, sans_suite)
    print("Étape bloquée : " + etape)
    # Pour tests-emulateur.sh : la même conclusion, lisible par un script.
    with open(os.path.join(dossier, "etape.txt"), "w", encoding="utf-8") as f:
        f.write(etape + "\n")
    return 0


if __name__ == "__main__":
    if len(sys.argv) != 2:
        print(__doc__, file=sys.stderr)
        sys.exit(2)
    sys.exit(principal(sys.argv[1]))
