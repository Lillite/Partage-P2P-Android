#!/usr/bin/env python3
"""Lance une commande et l'arrête seulement si elle n'avance plus (ticket #111).

tests-emulateur.sh s'en sert pour la série des tests Android. Avant, une limite fixe de 20 minutes
coupait toute la série. Elle a grandi (108 tests, chacun dans son propre processus avec
l'orchestrateur), et elle dure maintenant 11 à 20 minutes. Les séries lentes, sur Android 9 surtout,
étaient donc coupées en pleine course et annoncées « bloquées », alors qu'un test venait de finir
quelques secondes avant.

Ce script regarde ce qui avance vraiment :
- chaque ligne écrite par la commande (Gradle) ;
- chaque nouvelle ligne du journal surveillé (le logcat de l'émulateur) qui correspond au motif,
  c'est-à-dire un test qui démarre ou qui finit (« TestRunner: started / finished »).

Il arrête la commande dans deux cas seulement :
- rien n'a avancé depuis --sans-progres secondes : c'est un vrai blocage ;
- la commande dure plus de --total secondes : c'est le garde-fou de la durée du job.

Il envoie alors SIGTERM à tout le groupe de processus, puis SIGKILL 60 s plus tard, comme le faisait
« timeout --kill-after=60 », écrit la raison en annotation d'erreur et rend 124. Sinon, il rend le
code de sortie de la commande. La sortie de la commande est recopiée telle quelle sur la sortie
standard et dans --sortie, comme le faisait « tee ».

Usage : veille-progression.py --journal logcat.txt --sortie tests.txt \
          --sans-progres 480 --total 2400 [--motif REGEX] -- commande arguments…
"""
import argparse
import os
import re
import shlex
import signal
import subprocess
import sys
import threading
import time

MOTIF_TESTS = r"TestRunner: (run started|started|finished|failed|run finished)"
BLOQUE = 124


class Progres:
    """Heure du dernier signe de vie, partagée entre le fil de lecture et la boucle principale."""

    def __init__(self):
        self._verrou = threading.Lock()
        self._dernier = time.monotonic()
        self.quoi = "lancement de la commande"

    def vu(self, quoi):
        with self._verrou:
            self._dernier = time.monotonic()
            self.quoi = quoi

    def depuis(self):
        with self._verrou:
            return time.monotonic() - self._dernier, self.quoi


def recopier(flux, sortie, progres, erreurs):
    """Recopie la sortie de la commande, ligne par ligne, et compte chaque ligne comme un progrès.

    Le fichier est réécrit à chaque lancement, comme avec « tee » : tests-emulateur.sh y cherche
    « System has crashed » après la seconde tentative, l'ancienne sortie ne doit pas y rester."""
    try:
        with open(sortie, "wb") as f:
            for ligne in iter(flux.readline, b""):
                sys.stdout.buffer.write(ligne)
                sys.stdout.buffer.flush()
                f.write(ligne)
                f.flush()
                texte = ligne.decode("utf-8", "replace").strip()
                if texte:
                    progres.vu("sortie : " + texte[:160])
    except Exception as e:  # noqa: BLE001 : toute erreur doit remonter à la boucle principale
        erreurs.append(f"{type(e).__name__} : {e}")


class Journal:
    """Lit seulement ce qui a été ajouté au journal depuis la lecture précédente."""

    def __init__(self, chemin, motif):
        self.chemin = chemin
        self.motif = re.compile(motif)
        self.position = 0
        self.reste = b""

    def nouvelles_lignes_utiles(self):
        try:
            taille = os.path.getsize(self.chemin)
        except OSError:
            return []
        if taille < self.position:  # le fichier du journal a été recréé plus court : on repart du début
            self.position, self.reste = 0, b""
        if taille == self.position:
            return []
        with open(self.chemin, "rb") as f:
            f.seek(self.position)
            bloc = f.read(taille - self.position)
        self.position = taille
        lignes = (self.reste + bloc).split(b"\n")
        self.reste = lignes.pop()  # dernière ligne pas encore finie
        trouvees = []
        for brute in lignes:
            texte = brute.decode("utf-8", "replace")
            if self.motif.search(texte):
                trouvees.append(texte.strip())
        return trouvees


def arreter(proc, delai_kill):
    """SIGTERM au groupe, puis SIGKILL après delai_kill secondes si la commande vit encore."""
    try:
        os.killpg(proc.pid, signal.SIGTERM)
    except ProcessLookupError:
        return
    try:
        proc.wait(timeout=delai_kill)
    except subprocess.TimeoutExpired:
        try:
            os.killpg(proc.pid, signal.SIGKILL)
        except ProcessLookupError:
            pass
        proc.wait()


def avant_arret(commande, duree_max, motif="sans-progres"):
    """Diagnostic de la série bloquée, pendant qu'elle vit encore ; jamais d'exception.

    VEILLE_MOTIF dit au diagnostic pourquoi la série est arrêtée : « sans-progres », « duree » ou
    « copie » (etape-bloquee.py ne conclut à une installation perdue que sur « sans-progres »)."""
    print("::group::Où la série attendait (relevé avant l'arrêt)", flush=True)
    try:
        subprocess.run(shlex.split(commande), timeout=duree_max, check=False,
                       env=dict(os.environ, VEILLE_MOTIF=motif))
    except subprocess.TimeoutExpired:
        print(f"::warning::Le relevé avant l'arrêt a dépassé {minutes(duree_max)} : il a été arrêté.", flush=True)
    except OSError as e:
        print(f"::warning::Le relevé avant l'arrêt n'a pas pu être lancé ({e}).", flush=True)
    print("::endgroup::", flush=True)


def minutes(secondes):
    return f"{secondes / 60:g} min"


def principal(argv=None):
    p = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    p.add_argument("--journal", required=True, help="Le journal à surveiller, ici le logcat.")
    p.add_argument("--sortie", required=True, help="Le fichier qui reçoit une copie de la sortie de la commande.")
    p.add_argument("--sans-progres", type=float, required=True,
                   help="Le nombre de secondes sans progrès avant l'arrêt.")
    p.add_argument("--total", type=float, required=True, help="La durée maximale, en secondes.")
    p.add_argument("--motif", default=MOTIF_TESTS, help="Les lignes du journal qui comptent comme un progrès.")
    p.add_argument("--intervalle", type=float, default=5.0,
                   help="Le nombre de secondes entre deux lectures du journal.")
    p.add_argument("--delai-kill", type=float, default=60.0,
                   help="Le nombre de secondes entre SIGTERM et SIGKILL.")
    p.add_argument("--avant-arret", default="",
                   help="Commande de diagnostic lancée quand la série est bloquée, AVANT de l'arrêter "
                        "(les piles de Gradle et d'UTP ne valent qu'avant l'arrêt). Durée bornée par "
                        "--avant-arret-max ; son échec ne change rien au code rendu.")
    p.add_argument("--avant-arret-max", type=float, default=300.0,
                   help="Le nombre de secondes laissées à la commande --avant-arret.")
    p.add_argument("commande", nargs=argparse.REMAINDER)
    a = p.parse_args(argv)
    commande = a.commande[1:] if a.commande[:1] == ["--"] else a.commande
    if not commande:
        p.error("la commande manque après --")
    # Un seuil nul, négatif ou incohérent désactiverait la veille ou la déclencherait tout de suite.
    if a.sans_progres <= 0 or a.total <= 0 or a.intervalle <= 0 or a.delai_kill <= 0 or a.avant_arret_max <= 0:
        p.error("les durées doivent être positives")
    if a.sans_progres > a.total:
        p.error("--sans-progres ne peut pas dépasser --total")

    journal = Journal(a.journal, a.motif)
    journal.nouvelles_lignes_utiles()  # ce qui était déjà écrit avant le lancement ne compte pas
    progres = Progres()
    debut = time.monotonic()
    proc = subprocess.Popen(commande, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, start_new_session=True)
    erreurs = []
    lecteur = threading.Thread(target=recopier, args=(proc.stdout, a.sortie, progres, erreurs), daemon=True)
    lecteur.start()
    raison = None
    motif = "sans-progres"
    while proc.poll() is None:
        time.sleep(a.intervalle)
        if proc.poll() is not None:  # finie pendant l'attente : rien à arrêter
            break
        for ligne in journal.nouvelles_lignes_utiles():
            progres.vu("journal : " + ligne[-160:])
        silence, dernier = progres.depuis()
        if silence >= a.sans_progres:
            motif = "sans-progres"
            raison = (f"Les tests sur l'émulateur n'avancent plus depuis {minutes(a.sans_progres)} : aucun test "
                      f"n'a démarré ni fini, et Gradle n'a rien écrit. Dernier signe de vie : {dernier}")
        elif time.monotonic() - debut >= a.total:
            motif = "duree"
            raison = (f"Les tests sur l'émulateur durent depuis plus de {minutes(a.total)}, la limite de la série "
                      f"(une série normale dure 11 à 20 min). Ils avançaient encore : {dernier}")
        if erreurs:
            motif = "copie"
            raison = f"La veille ne peut plus recopier la sortie des tests ({erreurs[0]}) : la série est arrêtée."
        if raison:
            break
    if raison is None:
        # Un processus lancé par la commande peut garder la sortie ouverte après sa fin : on ne
        # l'attend pas plus d'une minute, puis on arrête tout le groupe.
        lecteur.join(timeout=a.delai_kill)
        if lecteur.is_alive():
            print("::warning::Un processus lancé par les tests gardait leur sortie ouverte après la fin : "
                  "il a été arrêté.", flush=True)
            try:
                os.killpg(proc.pid, signal.SIGKILL)
            except ProcessLookupError:
                pass
            lecteur.join(timeout=10)
        if erreurs:
            print(f"::error::La veille n'a pas pu recopier toute la sortie des tests ({erreurs[0]}).", flush=True)
            return proc.returncode or 1
        return proc.returncode
    print(f"::error::{raison}", flush=True)
    if a.avant_arret:
        avant_arret(a.avant_arret, a.avant_arret_max, motif)
    arreter(proc, a.delai_kill)
    lecteur.join(timeout=10)
    return BLOQUE


if __name__ == "__main__":
    code = principal()
    sys.stdout.flush()
    # Sortie immédiate : un fil de lecture encore bloqué ne doit pas changer le code rendu.
    os._exit(code if code >= 0 else 128 - code)
