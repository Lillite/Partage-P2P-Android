#!/usr/bin/python3
"""Page « Modifier un .torrent » de l'APK publié : ouvrir un fichier, tourner l'écran, en ouvrir un autre, l'enregistrer.
Le fichier enregistré est comparé à celui qui a été ouvert.

Usage : candidate-edition.py <dossier de sortie>
"""
import importlib.util
import os
import re
import subprocess
import sys
import time

ICI = os.path.dirname(os.path.abspath(__file__))
spec = importlib.util.spec_from_file_location("pages", os.path.join(ICI, "candidate-pages.py"))
p = importlib.util.module_from_spec(spec)
spec.loader.exec_module(p)
PAGE, DOSSIER = "Modifier un .torrent", "/sdcard/Download"


def bencoder(v):
    if isinstance(v, int):
        return b"i%de" % v
    if isinstance(v, dict):
        return b"d" + b"".join(bencoder(k) + bencoder(v[k]) for k in sorted(v)) + b"e"
    v = v.encode() if isinstance(v, str) else v
    return b"%d:%s" % (len(v), v)


def torrent(n):
    info = {"length": 16384, "name": f"essai-{n}.bin", "piece length": 16384, "pieces": os.urandom(20)}
    return bencoder({"announce": f"http://traceur-{n}.example/annonce", "comment": f"note-{n}", "created by": f"auteur-{n}", "info": info})


def trouver(*mots, essais=8, debut=False):
    for _ in range(essais):
        for n in p.ecran() or []:
            vus = [t for t in (n.get("text"), n.get("content-desc")) if t]
            if any(t == m or (debut and t.startswith(m)) for t in vus for m in mots):
                return n
        time.sleep(1.5)
    return None


def toucher_systeme(n):
    """La fenêtre de fichiers d'Android 11 ignore `input tap` : toucher alors l'écran de l'émulateur lui-même."""
    avant = p.textes(p.ecran())
    p.toucher(n)
    time.sleep(1)
    if p.textes(p.ecran()) == avant:
        tailles = [tuple(map(int, t)) for t in re.findall(r"(\d+)x(\d+)", p.shell("wm size"))]
        (pl, ph), (larg, haut) = tailles[0], tailles[-1]  # « wm size » peut changer l'écran d'origine
        e = min(pl / larg, ph / haut)
        x, y = p.milieu(n)
        x, y = round((pl - larg * e) / 2 + x * e), round((ph - haut * e) / 2 + y * e)
        print("Toucher matériel en", x, y, tailles, flush=True)
        for appui in (1, 0):
            p.adb("emu", "event", "mouse", str(x), str(y), "0", str(appui))
            time.sleep(0.1)
        time.sleep(2)


def ouvrir(n):
    bouton = trouver("Ouvrir un fichier .torrent")
    if bouton is None:
        return p.echec(PAGE, "bouton d'ouverture introuvable", p.ecran())
    p.toucher(bouton)
    nom = f"fichier-{n}.torrent"
    fichier = trouver(nom, essais=4)
    if fichier is None:  # le sélecteur s'ouvre parfois ailleurs que dans Téléchargements
        racines = trouver("Afficher les racines", "Show roots")
        if racines is not None:
            toucher_systeme(racines)
            dossier = trouver("Téléchargements", "Downloads", "Download")
            if dossier is not None:
                toucher_systeme(dossier)
        fichier = trouver(nom)
    if fichier is None:
        p.shell("input swipe 360 1200 360 500 400")
        fichier = trouver(nom, essais=3)
    if fichier is None:
        return p.echec(PAGE, f"{nom} introuvable dans le sélecteur", p.ecran())
    toucher_systeme(fichier)
    time.sleep(3)
    return True


def tourner(*sens):
    for x in sens:
        p.shell(f"settings put system user_rotation {x}")
        time.sleep(3)


def demander_enregistrement():
    bouton = trouver("Enregistrer sous…", essais=2)
    for _ in range(4):
        if bouton is not None:
            break
        p.shell("input swipe 360 1100 360 500 400")
        bouton = trouver("Enregistrer sous…", essais=1)
    if bouton is None:
        return p.echec(PAGE, "bouton d'enregistrement introuvable", p.ecran())
    p.toucher(bouton)
    return True


def valider():
    """Le contenu du fichier enregistré, retiré ensuite ; None s'il manque."""
    avant = set(p.shell(f"ls {DOSSIER}").split("\n"))
    bouton = trouver("Enregistrer", "ENREGISTRER", "Save", "SAVE")
    if bouton is None:
        return p.echec(PAGE, "sélecteur d'enregistrement illisible", p.ecran())
    toucher_systeme(bouton)
    time.sleep(5)
    nouveaux = [f.strip() for f in set(p.shell(f"ls {DOSSIER}").split("\n")) - avant if f.strip()]
    print("Enregistré :", nouveaux, flush=True)
    if len(nouveaux) != 1:
        return p.echec(PAGE, "fichier enregistré introuvable", p.ecran())
    return f"{DOSSIER}/{nouveaux[0]}"


def lire(chemin):
    return p.adb("exec-out", f"cat '{chemin}'")


def retirer(chemin):
    p.shell(f"rm -f '{chemin}'")
    balayer()  # sinon le fichier reste dans la liste du sélecteur et repousse les autres


def balayer():
    p.shell("content call --uri content://media --method scan_volume --arg external_primary")
    time.sleep(3)


def haut():
    p.shell("input swipe 360 500 360 1300 300; input swipe 360 500 360 1300 300")
    time.sleep(1)


def deux_fichiers(cas, rotation):
    """Un fichier ouvert, puis un autre : celui-ci est affiché, et enregistré, avec ses propres champs."""
    if not ouvrir("un"):
        return
    if not any("traceur-un" in t for t in p.textes(p.ecran())):
        p.echec(PAGE, f"le premier fichier ne s'affiche pas ({cas})", p.ecran())
        return
    if rotation:
        tourner(1, 0)
    if not ouvrir("deux"):
        return
    vus = p.textes(p.ecran())
    p.capture(f"second-fichier-{cas}")
    if not any("essai-deux" in t for t in vus):
        p.echec(PAGE, f"le second fichier ne s'affiche pas ({cas})", p.ecran())
        return
    if any("traceur-un" in t or "note-un" in t for t in vus):
        p.echec(PAGE, f"affichage inattendu (A, {cas})")
    chemin = demander_enregistrement() and valider()
    if not chemin:
        return
    octets = lire(chemin)
    if any(m not in octets for m in (b"traceur-deux", b"note-deux", b"auteur-deux")):
        p.echec(PAGE, f"fichier enregistré inattendu (B, {cas})")
    if any(m in octets for m in (b"traceur-un", b"note-un", b"auteur-un")):
        p.echec(PAGE, f"fichier enregistré inattendu (C, {cas})")
    retirer(chemin)
    haut()


def rotation_pendant_enregistrement(cas, avant, apres):
    """L'écran tourne pendant « Enregistrer sous » : un autre fichier ouvert ensuite n'est pas écrit à cette place."""
    if not ouvrir("un") or not demander_enregistrement():
        return
    time.sleep(2)
    tourner(*avant)
    chemin = valider()
    tourner(*apres)
    if not chemin:
        return
    haut()
    if not ouvrir("deux"):
        return
    time.sleep(3)
    if not any("traceur-deux" in t for t in p.textes(p.ecran())):
        return p.echec(PAGE, "le second fichier ne s'affiche pas après l'enregistrement", p.ecran())
    octets = lire(chemin)
    print(f"Rotation pendant l'enregistrement ({cas}) : {len(octets)} octets", flush=True)
    if b"-deux" in octets:
        p.echec(PAGE, f"fichier enregistré inattendu (D, {cas})")
    if not octets and apres:  # page refaite au retour : connu, corrigé en 1.0.1
        print("::warning::Fichier enregistré vide : écran encore tourné au retour de « Enregistrer sous »", flush=True)
    elif b"traceur-un" not in octets:
        p.echec(PAGE, f"fichier enregistré vide ou illisible ({cas})")
    retirer(chemin)
    haut()


def main():
    p.shell("settings put system accelerometer_rotation 0; settings put system user_rotation 0")
    p.shell("for i in $(ime list -s); do ime disable $i; done")
    for n in ("un", "deux"):
        local = os.path.join(p.sortie, f"fichier-{n}.torrent")
        with open(local, "wb") as f:
            f.write(torrent(n))
        subprocess.run(["adb", "push", local, f"{DOSSIER}/fichier-{n}.torrent"], stdin=subprocess.DEVNULL, check=True)
    balayer()
    p.degager()
    trouve, vus = p.chercher(PAGE, "BitTorrent › Outils")
    if not trouve:
        p.echec(PAGE, "introuvable par « Rechercher partout »", vus)
        return
    time.sleep(2)
    p.degager()
    deux_fichiers("de suite", rotation=False)
    deux_fichiers("écran tourné", rotation=True)
    rotation_pendant_enregistrement("écran remis droit avant", (1, 0), ())
    rotation_pendant_enregistrement("écran encore tourné", (1,), (0,))
    p.vivante(PAGE)


main()
if not p.echecs:
    print("ok : fichiers enregistrés conformes")
sys.exit(1 if p.echecs else 0)
