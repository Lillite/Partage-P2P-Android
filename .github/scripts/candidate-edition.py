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
        return p.echec(PAGE, f"{nom} introuvable dans le sélecteur", p.ecran())
    toucher_systeme(fichier)
    time.sleep(3)
    return True


def main():
    p.shell("settings put system accelerometer_rotation 0; settings put system user_rotation 0")
    p.shell("for i in $(ime list -s); do ime disable $i; done")
    for n in ("un", "deux"):
        local = os.path.join(p.sortie, f"fichier-{n}.torrent")
        with open(local, "wb") as f:
            f.write(torrent(n))
        subprocess.run(["adb", "push", local, f"{DOSSIER}/fichier-{n}.torrent"], stdin=subprocess.DEVNULL, check=True)
    p.shell(f"content call --uri content://media --method scan_volume --arg external_primary; ls {DOSSIER}")
    p.degager()
    trouve, vus = p.chercher(PAGE, "BitTorrent › Outils")
    if not trouve:
        return p.echec(PAGE, "introuvable par « Rechercher partout »", vus)
    time.sleep(2)
    p.degager()
    if not ouvrir("un"):
        return None
    if not any("traceur-un" in t for t in p.textes(p.ecran())):
        return p.echec(PAGE, "le premier fichier ne s'affiche pas", p.ecran())
    for sens in (1, 0):
        p.shell(f"settings put system user_rotation {sens}")
        time.sleep(3)
    if not ouvrir("deux"):
        return None
    vus = p.textes(p.ecran())
    p.capture("second-fichier")
    print("Affiché :", " | ".join(vus)[:400], flush=True)
    if not any("essai-deux" in t for t in vus):
        return p.echec(PAGE, "le second fichier ne s'affiche pas")
    if any("traceur-un" in t or "note-un" in t for t in vus):
        p.echec(PAGE, "affichage inattendu (A)")
    bouton = trouver("Enregistrer sous…", essais=2)
    for _ in range(4):
        if bouton is not None:
            break
        p.shell("input swipe 360 1100 360 500 400")
        bouton = trouver("Enregistrer sous…", essais=1)
    if bouton is None:
        return p.echec(PAGE, "bouton d'enregistrement introuvable", p.ecran())
    avant = set(p.shell(f"ls {DOSSIER}").split("\n"))
    p.toucher(bouton)
    valider = trouver("Enregistrer", "ENREGISTRER", "Save", "SAVE")
    if valider is None:
        return p.echec(PAGE, "sélecteur d'enregistrement illisible", p.ecran())
    toucher_systeme(valider)
    time.sleep(5)
    nouveaux = [f for f in set(p.shell(f"ls {DOSSIER}").split("\n")) - avant if f.strip()]
    print("Enregistré :", nouveaux, flush=True)
    if len(nouveaux) != 1:
        return p.echec(PAGE, "fichier enregistré introuvable", p.ecran())
    octets = p.adb("exec-out", f"cat '{DOSSIER}/{nouveaux[0].strip()}'")
    if b"traceur-deux" not in octets or b"note-deux" not in octets or b"auteur-deux" not in octets:
        p.echec(PAGE, "fichier enregistré inattendu (B)")
    if b"traceur-un" in octets or b"note-un" in octets or b"auteur-un" in octets:
        p.echec(PAGE, "fichier enregistré inattendu (C)")
    return p.vivante(PAGE)


main()
if not p.echecs:
    print("ok : fichier enregistré conforme")
sys.exit(1 if p.echecs else 0)
