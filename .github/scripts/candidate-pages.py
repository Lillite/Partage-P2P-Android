#!/usr/bin/python3
"""Ouvre chaque page de l'appli sur l'APK publié (cahier « Vérification finale », VE-9 à VE-12).

Usage : candidate-pages.py <dossier de sortie> [saisie]
Les pages viennent du registre de l'appli (PageRegistry.kt) ; chacune est ouverte par « Rechercher partout » ou par son
onglet, puis descendue jusqu'en bas. Une page échoue si elle plante, reste vide, n'est pas trouvée, ou porte un bouton
sans nom lisible par TalkBack. « saisie » : un texte tapé doit rester après une rotation et après la fermeture de
l'écran par Android. Un texte coupé ne se voit pas ici : les captures sont gardées pour être regardées.
"""
import os
import re
import subprocess
import sys
import time
import unicodedata
import xml.etree.ElementTree as ET

PKG = "fr.lillite.partage"
REGISTRE = "app/src/main/kotlin/fr/lillite/partage/nav/PageRegistry.kt"
FERMER = ("Compris", "Got it", "Plus tard", "Later", "Passer", "Skip", "C'est noté")
FENETRES = ("Fermer", "Close", "Annuler", "Cancel")
MOT = "essai7"
sortie, saisie = sys.argv[1], "saisie" in sys.argv[2:]
os.makedirs(sortie, exist_ok=True)
echecs = []


def adb(*mots, attente=60):
    try:
        return subprocess.run(["adb", *mots], stdin=subprocess.DEVNULL, capture_output=True, timeout=attente).stdout
    except subprocess.TimeoutExpired:
        return b""


def shell(commande):
    return adb("shell", commande).decode("utf-8", "replace")


def ecran():
    """Les éléments affichés, ou None si l'écran ne se laisse pas lire (une animation sans fin)."""
    for _ in range(4):
        brut = adb("exec-out", "rm -f /sdcard/e.xml; uiautomator dump /sdcard/e.xml >/dev/null 2>&1; cat /sdcard/e.xml 2>/dev/null")
        try:
            return list(ET.fromstring(brut.decode("utf-8", "replace")).iter("node"))
        except ET.ParseError:
            time.sleep(1)
    return None


def textes(noeuds):
    return [t for n in noeuds or [] for t in (n.get("text"), n.get("content-desc")) if t]


def milieu(n):
    a, b, c, d = map(int, re.findall(r"-?\d+", n.get("bounds")))
    return (a + c) // 2, (b + d) // 2


def toucher(n):
    shell("input tap %d %d" % milieu(n))
    time.sleep(1.5)


def capture(nom):
    with open(os.path.join(sortie, nom + ".png"), "wb") as f:
        f.write(adb("exec-out", "screencap", "-p"))


def echec(page, quoi, noeuds=None):
    print(f"::error::{page} : {quoi}", flush=True)
    if noeuds:
        print("    à l'écran :", " | ".join(textes(noeuds))[:400], flush=True)
    capture(f"echec-{len(echecs) + 1:02d}")
    echecs.append(f"{page} : {quoi}")


def vivante(page):
    plantage = adb("logcat", "-b", "crash", "-d").decode("utf-8", "replace")
    if PKG in plantage:
        echec(page, "plantage")
        print(plantage[-4000:], flush=True)
        adb("logcat", "-b", "crash", "-c")
        return False
    return True


def degager():
    """Ferme ce qui s'ouvre par-dessus : nouveautés, aide d'une première visite."""
    for _ in range(4):
        vus = ecran()
        bouton = next((n for n in vus or [] if n.get("text") in FERMER), None)
        if bouton is None:
            return vus
        toucher(bouton)
    return ecran()


def refermer():
    """La fenêtre laissée par la page précédente, qui couvrirait la suivante."""
    for _ in range(3):
        bouton = next((n for n in ecran() or [] if n.get("text") in FENETRES), None)
        if bouton is None:
            return
        toucher(bouton)


def ascii_seul(texte):
    sans = unicodedata.normalize("NFD", texte)
    return re.sub(r"[^A-Za-z0-9-]+", " ", "".join(c for c in sans if not unicodedata.combining(c))).strip()


def pages():
    source = open(REGISTRE, encoding="utf-8").read()
    hotes = dict(re.findall(r'(\w+)\("([^"]+)"\)', source[source.index("enum class Host"):source.index("data class Place")]))
    noms = {"S": "SETTINGS", "BT": "BITTORRENT", "EM": "EMULE"}
    liste = []
    for genre, suite in re.findall(r"add\(\s*(tab|route)\((.*)", re.sub(r"\(\s*\n\s*", "(", source)):
        m = re.match(r'"([\w-]+)", "([^"]+)"', suite)
        if not m:
            continue
        lieux = re.findall(r'Place\(([\w.]+)(?:, "([^"]+)")?\)', suite)
        hote = lieux[-1][0].split(".")[-1]
        chemin = hotes[noms.get(hote, hote)] + (" › " + lieux[-1][1] if lieux[-1][1] else "")
        liste.append((genre, m[1], m[2], chemin))
    for ident, titre, famille in re.findall(r'Triple\("(\w+)", "([^"]+)", "([^"]+)"\)', source):
        liste.append(("route", ident, titre, "BitTorrent › Réglages › " + famille))
    return liste


def chercher(titre, chemin):
    shell(f"am start -n {PKG}/.MainActivity --ez rechercher-partout true")
    time.sleep(2)
    if not any(n.get("class", "").endswith("EditText") for n in ecran() or []):
        degager()
        shell(f"am start -n {PKG}/.MainActivity --ez rechercher-partout true")
        time.sleep(2)
    shell("input text '%s'" % ascii_seul(titre).replace(" ", "%s"))
    vus = None
    for _ in range(6):
        time.sleep(1.5)
        vus = ecran() or []
        lignes = [(i, n) for i, n in enumerate(vus) if n.get("text") == titre and not n.get("class", "").endswith("EditText")]
        bonnes = [n for i, n in lignes if any(v.get("text") == chemin for v in vus[i + 1:i + 4])]
        if bonnes:
            toucher(bonnes[0])
            return True, vus
    return False, vus


def sans_nom(racines):
    """Ce qui se touche sans rien que TalkBack puisse lire (ni sur lui, ni dedans), hors du bord d'une liste qui défile :
    un élément à moitié sorti n'y montre pas encore son texte, et passera en entier au défilement suivant."""
    mauvais = []

    def voir(n, cadre):
        a, b, c, d = map(int, re.findall(r"-?\d+", n.get("bounds") or "[0,0][0,0]"))
        if n.get("scrollable") == "true":
            cadre = (a, b, c, d)
        gauche, haut, droite, bas = cadre
        coupe = b <= haut or d >= bas or ((a <= gauche) != (c >= droite))
        if n.get("package") == PKG and "true" in (n.get("clickable"), n.get("checkable")) and n.get("enabled") == "true" \
                and not coupe and not n.get("class", "").endswith("EditText") and not textes(n.iter("node")):
            mauvais.append(n.get("class", "") + n.get("bounds"))
        for e in n:
            voir(e, cadre)
    for n in racines:
        voir(n, (-1, -1, 99999, 99999))
    return mauvais


def descendre(page):
    haut = larg = 0
    m = re.findall(r"(\d+)x(\d+)", shell("wm size"))
    larg, haut = map(int, m[-1])
    vus, tous, muets = None, set(), {}
    for tour in range(12):
        avant, vus = vus, ecran()
        if vus is None:
            break
        tous.update(textes(vus))
        for x in sans_nom(vus[:1]):
            muets[x] = muets.get(x, 0) + 1
        if avant is not None and textes(avant) == textes(vus):
            break
        shell(f"input swipe {larg // 2} {haut * 7 // 10} {larg // 2} {haut * 3 // 10} 500")
        time.sleep(0.8)
    return vus, tous, muets


def garde(page, quand):
    time.sleep(3)
    vus = ecran()
    if vus is not None and not any(MOT in t for t in textes(vus)):
        time.sleep(3)
        vus = ecran()
    if vus is not None and not any(MOT in t for t in textes(vus)):
        echec(page, f"texte saisi perdu après {quand}", vus)
        return False
    return True


def saisir(page):
    champ = next((n for n in ecran() or [] if n.get("class", "").endswith("EditText") and n.get("enabled") == "true" and n.get("password") != "true"), None)
    if champ is None:
        return False
    toucher(champ)
    shell("input text " + MOT)
    time.sleep(1)
    if not any(MOT in t for t in textes(ecran())):
        print(f"::warning::{page} : rien ne s'écrit dans le premier champ, non contrôlé", flush=True)
        return False
    for sens in (1, 0):
        shell(f"settings put system user_rotation {sens}")
        time.sleep(3)
    if garde(page, "une rotation"):
        shell("input keyevent HOME")
        time.sleep(3)
        shell(f"am start -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n {PKG}/.MainActivity")
        garde(page, "la fermeture de l'écran par Android")
    return True


def main():
    shell("settings put system accelerometer_rotation 0; settings put system user_rotation 0")
    shell("for i in $(ime list -s); do ime disable $i; done")  # le clavier cacherait les résultats
    if saisie:
        shell("settings put global always_finish_activities 1")
    liste, saisies, illisibles = pages(), 0, []
    print(f"{len(liste)} pages", flush=True)
    degager()
    for rang, (genre, ident, titre, chemin) in enumerate(liste, 1):
        page = f"{titre} ({chemin})"
        debut = time.time()
        refermer()
        if genre == "tab":
            shell(f"am start -n {PKG}/.MainActivity --es onglet {ident}")
        else:
            trouve, vus = chercher(titre, chemin)
            if not trouve:
                echec(page, "introuvable par « Rechercher partout »", vus)
                continue
        time.sleep(2)
        degager()
        capture(f"{rang:02d}-{ident}")
        if saisie and saisir(page):
            saisies += 1
        vus, tous, muets = descendre(page)
        if not vivante(page):
            continue
        if vus is None:
            illisibles.append(page)
        elif len(tous) < 4:
            echec(page, "page vide", vus)
        for x in muets:
            echec(page, f"bouton sans nom : {x}")
        print(f"ok {rang:02d} {page} : {len(tous)} textes, {time.time() - debut:.0f} s", flush=True)
    print(f"{len(liste)} pages, {len(echecs)} échec(s), {saisies} pages à saisie, {len(illisibles)} illisible(s) : {illisibles}")
    if illisibles:
        print(f"::warning::{len(illisibles)} page(s) qui bougent sans cesse : textes et boutons non contrôlés, captures gardées.")
    for e in echecs:
        print(" -", e)
    sys.exit(1 if echecs else 0)


if __name__ == "__main__":
    main()
