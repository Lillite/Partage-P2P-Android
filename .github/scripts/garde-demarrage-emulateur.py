#!/usr/bin/env python3
"""Garde du démarrage de l'émulateur (ticket #352).

ReactiveCircus/android-emulator-runner attend la fin du démarrage en lançant toutes les 2 s
« adb -s emulator-5554 shell getprop sys.boot_completed ». Sa limite (emulator-boot-timeout) n'est
vérifiée qu'entre deux appels. Quand l'émulateur reste « offline », un seul de ces appels peut ne
jamais rendre la main : le 26 déc. 2026 (PR 351), le job a occupé sa machine 1 h 30, jusqu'à
la limite du job, sans rien dire.

Cette garde tourne en arrière-plan, lancée juste avant l'action. Elle n'appelle adb qu'une fois le
processus de l'émulateur (qemu-system) lancé, pour ne pas démarrer elle-même le serveur adb. Tant
que l'émulateur n'a pas fini de démarrer, elle arrête tout appel « getprop sys.boot_completed »
bloqué depuis plus de SEUIL secondes et note un diagnostic. L'action reprend alors son attente, et
sa propre limite fait échouer son étape, en le disant. Cette limite compte des appels (un toutes
les 2 s) et non des secondes : si les appels restent bloqués l'un après l'autre, la garde arrête
l'émulateur ESCALADE secondes après le premier blocage ; chaque appel suivant échoue alors aussitôt
et l'étape échoue en quelques minutes. Rien n'est masqué : un démarrage raté reste un échec, avec
en plus la trace de ce que la garde a vu. Elle s'arrête d'elle-même dès que le démarrage est fini,
ou au bout de DUREE secondes.

Second cas, vu le 31 déc. 2026 (job 163998470463, Android 9) : l'émulateur annonce « Boot completed »
en 33 s et adb le voit « device », mais chaque « adb shell » reste sans réponse (les appels de
l'action, et même ceux de l'émulateur lui-même). Arrêter les appels ne suffisait pas : le lien adb
restait figé jusqu'à l'arrêt de l'émulateur. Quand un appel bloqué est arrêté alors que l'état est
« device », la garde répare donc le lien une seule fois : elle arrête le serveur adb, et l'appel
suivant de l'action en relance un neuf (comme mise-a-jour-emulateur.sh). « adb reconnect » n'est pas
utilisé : pour un émulateur, il retire le lien sans le refaire. Si l'émulateur n'a vraiment pas
démarré, l'escalade reste la même. Le rapport tourne à chaque job (if: always()) : un blocage réparé
y reste visible en avertissement, un blocage non réparé en erreur.

  garde-demarrage-emulateur.py demarrer   lance la garde en arrière-plan (rend la main aussitôt)
  garde-demarrage-emulateur.py rapport    affiche ce qu'elle a vu (étape « if: failure() »)
"""
import os
import shutil
import signal
import subprocess
import sys
import time

SEUIL = 60          # un appel adb qui dure plus d'une minute est bloqué (normalement < 1 s)
ESCALADE = 900      # 15 min après le premier blocage sans démarrage : l'émulateur est arrêté
DUREE = 1800        # la garde ne vit jamais plus de 30 min
PAUSE = 10
SERIE = "emulator-5554"
MOTIF = ("adb", "-s", SERIE, "getprop", "sys.boot_completed")   # l'appel de l'action, pas attendre-android.sh
REPARATIONS = 1     # un seul nouveau serveur adb par démarrage


def journal_chemin():
    return os.path.join(os.environ.get("RUNNER_TEMP", "/tmp"), "garde-demarrage-emulateur.txt")


def adb():
    """Chemin absolu d'adb : le PATH du runner ne reçoit celui de l'action qu'après son lancement."""
    for racine in (os.environ.get("ANDROID_HOME"), os.environ.get("ANDROID_SDK_ROOT")):
        if racine and os.access(os.path.join(racine, "platform-tools", "adb"), os.X_OK):
            return os.path.join(racine, "platform-tools", "adb")
    return shutil.which("adb") or "adb"


def ecrire(texte):
    with open(journal_chemin(), "a", encoding="utf-8") as f:
        f.write(texte.rstrip("\n") + "\n")


def processus():
    """(pid, âge en secondes, ligne de commande) de chaque processus lisible dans /proc."""
    tic = os.sysconf("SC_CLK_TCK")
    with open("/proc/uptime", encoding="ascii") as f:
        depuis_demarrage = float(f.read().split()[0])
    for nom in os.listdir("/proc"):
        if not nom.isdigit():
            continue
        try:
            with open(f"/proc/{nom}/cmdline", "rb") as f:
                ligne = f.read().replace(b"\0", b" ").decode("utf-8", "replace").strip()
            with open(f"/proc/{nom}/stat", encoding="utf-8", errors="replace") as f:
                champs = f.read().rsplit(")", 1)[1].split()
        except OSError:
            continue
        if champs[0] == "Z":   # déjà arrêté, en attente de son parent : ne compte plus
            continue
        age = depuis_demarrage - int(champs[19]) / tic   # champ 22 de stat : starttime
        yield int(nom), age, ligne


def bloques(liste, seuil=SEUIL, moi=None):
    """Les appels d'attente du démarrage qui durent depuis plus de seuil secondes."""
    moi = os.getpid() if moi is None else moi
    sortie = []
    for pid, age, ligne in liste:
        mots = ligne.split()
        if pid == moi or not mots or not os.path.basename(mots[0]) == "adb":
            continue
        if all(m in mots for m in MOTIF[1:]) and age > seuil:
            sortie.append((pid, age, ligne))
    return sortie


def commande(args, delai=10):
    try:
        p = subprocess.run(args, capture_output=True, text=True, timeout=delai)
        return (p.stdout + p.stderr).strip() or f"(rien, code {p.returncode})"
    except (OSError, subprocess.TimeoutExpired) as e:
        return f"({type(e).__name__})"


def demarre():
    sortie = commande([adb(), "-s", SERIE, "shell", "getprop", "sys.boot_completed"], 15)
    return sortie.strip() == "1"


def etat(lancer=subprocess.run):
    """État vu par adb (sortie standard seule, dernière ligne : « device », « offline »…)."""
    try:
        p = lancer([adb(), "-s", SERIE, "get-state"], capture_output=True, text=True, timeout=10)
    except (OSError, subprocess.TimeoutExpired) as e:
        return f"({type(e).__name__})"
    lignes = p.stdout.strip().splitlines()
    return lignes[-1].strip() if lignes else ""


def reparer(rang, faire=commande):
    """Répare un lien adb figé : nouveau serveur adb (l'action le relance à son appel suivant)."""
    return "adb kill-server : " + faire([adb(), "kill-server"], 20)


def emulateurs(liste):
    """Pid des processus de l'émulateur (qemu-system-…)."""
    return [pid for pid, _, ligne in liste if ligne and os.path.basename(ligne.split()[0]).startswith("qemu-system")]


def diagnostic():
    lignes = [
        "adb devices -l : " + commande([adb(), "devices", "-l"]),
        "adb get-state : " + commande([adb(), "-s", SERIE, "get-state"]),
        "processus de l'émulateur : " + commande(["pgrep", "-a", "-f", "qemu-system|emulator"]),
        "charge : " + commande(["cat", "/proc/loadavg"]),
        "mémoire : " + commande(["free", "-m"]),
        "/dev/kvm : " + commande(["ls", "-l", "/dev/kvm"]),
    ]
    return "\n".join("  " + l.replace("\n", "\n    ") for l in lignes)


def veiller(duree=DUREE, pause=PAUSE, seuil=SEUIL, escalade=ESCALADE, lister=processus, tuer=os.kill,
            est_demarre=demarre, horloge=time.monotonic, dormir=time.sleep, diag=diagnostic, noter=ecrire,
            lire_etat=etat, reparer_lien=reparer, reparations_max=REPARATIONS):
    """Boucle de la garde. Rend le nombre d'appels arrêtés."""
    debut, arretes, premier, arrete_emulateur = horloge(), 0, None, False
    reparations = 0
    while horloge() - debut < duree:
        liste = list(lister())
        if not emulateurs(liste):   # émulateur pas encore lancé : aucun appel à adb
            dormir(pause)
            continue
        arretes_ici = 0
        for pid, age, ligne in bloques(liste, seuil):
            try:
                tuer(pid, signal.SIGKILL)
            except OSError:
                continue
            arretes += 1
            arretes_ici += 1
            premier = horloge() if premier is None else premier
            noter(f"{time.strftime('%H:%M:%S', time.gmtime())} UTC : appel bloqué depuis {int(age)} s "
                  f"arrêté (pid {pid}) : {ligne}\n{diag()}")
        if arretes_ici and not arrete_emulateur and reparations < reparations_max and lire_etat() == "device":
            noter(f"L'émulateur est « device » mais adb shell ne répond plus : réparation du lien "
                  f"{reparations + 1}/{reparations_max}. {reparer_lien(reparations)}")
            reparations += 1
        if premier is not None and not arrete_emulateur and horloge() - premier >= escalade:
            for pid in emulateurs(liste):
                try:
                    tuer(pid, signal.SIGKILL)
                except OSError:
                    continue
            arrete_emulateur = True
            noter(f"Toujours pas démarré {escalade} s après le premier blocage : émulateur arrêté, "
                  f"l'étape de l'action va échouer.\n{diag()}")
        if not arrete_emulateur and est_demarre():
            if arretes:
                noter(f"Démarrage fini après {arretes} appel(s) bloqué(s) arrêté(s).")
            return arretes
        dormir(pause)
    noter(f"Garde arrêtée au bout de {duree} s, démarrage jamais fini ({arretes} appel(s) arrêté(s)).")
    return arretes


def rapport():
    chemin = journal_chemin()
    sortie = chemin + ".sortie"
    if os.path.exists(sortie) and os.path.getsize(sortie):
        with open(sortie, encoding="utf-8", errors="replace") as f:
            print("::warning::La garde du démarrage a écrit sur sa sortie (erreur possible de la garde) :")
            print(f.read())
    if not os.path.exists(chemin):
        print("Garde du démarrage de l'émulateur : rien à signaler.")
        return 0
    with open(chemin, encoding="utf-8") as f:
        texte = f.read()
    if "arrêté (pid" in texte and "Démarrage fini après" in texte and "émulateur arrêté" not in texte:
        print("::warning::L'émulateur a démarré, mais la garde du démarrage a dû arrêter une attente "
              "bloquée d'adb (#352). Détail ci-dessous.")
    elif "arrêté (pid" in texte or "émulateur arrêté" in texte:
        print("::error::L'émulateur n'a pas démarré normalement : la garde du démarrage a dû arrêter une "
              "attente bloquée d'adb (#352). Détail ci-dessous.")
    else:
        print("::warning::La garde du démarrage n'a vu aucun blocage, mais pas non plus la fin du démarrage :")
    print(texte)
    return 0


def main(args):
    if args == ["demarrer"]:
        for vieux in (journal_chemin(), journal_chemin() + ".sortie"):
            if os.path.exists(vieux):
                os.remove(vieux)
        with open(os.devnull, "rb") as rien, open(journal_chemin() + ".sortie", "ab") as sortie:
            subprocess.Popen([sys.executable, "-I", os.path.abspath(__file__), "veiller"], stdin=rien,
                             stdout=sortie, stderr=sortie, start_new_session=True)
        print("Garde du démarrage de l'émulateur lancée (#352).")
        return 0
    if args == ["veiller"]:
        veiller()
        return 0
    if args == ["rapport"]:
        return rapport()
    print(__doc__, file=sys.stderr)
    return 2


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
