#!/usr/bin/env python3
"""Vitrine du site (cahier SI, lot 2 : SI-15, SI-16, SI-36, SI-54, SI-55).

Prépare, à partir des sorties de VitrineTest sur l'émulateur, le dossier « vitrine/ » gardé dans la
branche « tableaux » puis lu par site.py :

    vitrine/manifest.json             liste des fichiers, tailles, textes alternatifs FR et EN
    vitrine/captures/<écran>-<clair|sombre>-<langue>.png   réduites à LARGEUR pixels
    vitrine/vitrine.mp4               parcours filmé, H.264, sans son, compressé
    vitrine/affiche.jpg               image d'attente de la vidéo
    vitrine/sous-titres.fr.vtt, .en.vtt

    vitrine.py preparer --captures <sorties de test> [--video emulateur/vitrine.mp4] --sortie vitrine
    vitrine.py verifier --dossier vitrine

ffmpeg et ffprobe servent à réduire et compresser (installés par vitrine.yml) ; sans eux, les
captures ne sont pas réduites et « verifier » les refuse, la vidéo est laissée de côté. « verifier »
contrôle le poids et le format de tout (SI-55) : un dossier refusé n'est pas publié. Le manifeste ne
porte ni date ni commit : il ne change que si les fichiers changent.
Python standard seulement.
"""
from __future__ import annotations

import argparse
import hashlib
import html
import json
import pathlib
import re
import shutil
import struct
import subprocess
import sys


# Écrans de VitrineTest.ECRANS (le test croise les deux listes) et leurs textes alternatifs.
ECRANS = {
    "accueil": ("Accueil : état des réseaux, transferts et débits", "Home: network state, transfers and speeds"),
    "recherche": ("Recherche sur tous les réseaux à la fois", "Search across every network at once"),
    "flux": ("Flux RSS", "RSS feeds"),
    "torrents": ("Client BitTorrent", "BitTorrent client"),
    "emule": ("eMule : serveurs, Kad et transferts", "eMule: servers, Kad and transfers"),
    "plus": ("Panneau Plus : toutes les autres pages", "More panel: every other page"),
    "reglages": ("Réglages", "Settings"),
    "tous-les-reseaux": ("Réglages › Tous les réseaux : état réel de chaque réseau", "Settings › All networks: each network's real state"),
}
THEMES = {"clair": ("clair", "light"), "sombre": ("sombre", "dark")}
NOM_CAPTURE = re.compile(r"^(?P<ecran>[a-z-]+)-(?P<theme>clair|sombre)-(?P<langue>[a-z]{2})\.png$")

LARGEUR = 540                 # pixels d'une capture sur le site (agrandie : la même, sans réduction du navigateur)
IMAGE_MAX = 450_000           # octets par capture
VIDEO_MAX = 8_000_000         # octets de la vidéo
DUREE_MAX = 120.0             # secondes
AFFICHE_MAX = 200_000
VTT_MAX = 20_000
FICHIERS_PERMIS = re.compile(r"^(manifest\.json|vitrine\.mp4|affiche\.jpg|sous-titres\.(fr|en)\.vtt|captures/[a-z-]+-(clair|sombre)-[a-z]{2}\.png)$")


# ----------------------------------------------------------------------------- outils

def outil(nom: str) -> str | None:
    return shutil.which(nom)


def lancer(args: list[str]) -> bool:
    r = subprocess.run(args, capture_output=True, text=True)
    if r.returncode != 0:
        print(f"::warning::{args[0]} a échoué : {r.stderr.strip()[-300:]}")
    return r.returncode == 0


def taille_png(donnees: bytes) -> tuple[int, int] | None:
    """Largeur et hauteur d'un PNG (bloc IHDR), None si ce n'en est pas un."""
    if len(donnees) < 24 or donnees[:8] != b"\x89PNG\r\n\x1a\n" or donnees[12:16] != b"IHDR":
        return None
    return struct.unpack(">II", donnees[16:24])


def est_mp4(donnees: bytes) -> bool:
    return len(donnees) >= 12 and donnees[4:8] == b"ftyp"


def est_jpeg(donnees: bytes) -> bool:
    return donnees[:3] == b"\xff\xd8\xff"


def sonder(video: pathlib.Path) -> dict:
    """Codec, dimensions et durée par ffprobe ({} sans ffprobe)."""
    if not outil("ffprobe"):
        return {}
    r = subprocess.run(["ffprobe", "-v", "error", "-select_streams", "v:0", "-show_entries",
                        "stream=codec_name,width,height:format=duration", "-of", "json", str(video)],
                       capture_output=True, text=True)
    if r.returncode != 0:
        return {"erreur": r.stderr.strip()[-200:]}
    j = json.loads(r.stdout or "{}")
    s = (j.get("streams") or [{}])[0]
    a = subprocess.run(["ffprobe", "-v", "error", "-select_streams", "a", "-show_entries", "stream=index", "-of", "csv=p=0", str(video)],
                       capture_output=True, text=True)
    return {"codec": s.get("codec_name"), "largeur": s.get("width"), "hauteur": s.get("height"),
            "duree": float((j.get("format") or {}).get("duration") or 0), "son": bool(a.stdout.strip())}


# ----------------------------------------------------------------------------- sous-titres

def horodatage(ms: int) -> str:
    ms = max(0, int(ms))
    h, ms = divmod(ms, 3_600_000)
    m, ms = divmod(ms, 60_000)
    s, ms = divmod(ms, 1000)
    return f"{h:02d}:{m:02d}:{s:02d}.{ms:03d}"


def ms(valeur) -> int:
    """Durée en millisecondes lue dans parcours.json ; une valeur illisible compte pour 0."""
    try:
        return int(valeur or 0)
    except (TypeError, ValueError):
        return 0


def vtt(etapes: list[dict], langue: str) -> str:
    """WebVTT d'une langue : une réplique par étape du parcours (début et fin mesurés par le test)."""
    lignes = ["WEBVTT", ""]
    n = 0
    for e in etapes:
        texte = " ".join(str(e.get(langue) or "").split())
        debut, fin = ms(e.get("debut_ms")), ms(e.get("fin_ms"))
        if not texte or fin <= debut:
            continue
        n += 1
        # Aucune balise : le texte est échappé (« < » et « & » ont un sens en WebVTT).
        lignes += [str(n), f"{horodatage(debut)} --> {horodatage(fin)}", html.escape(texte, quote=False), ""]
    return "\n".join(lignes)


# ----------------------------------------------------------------------------- préparation

def trouver(dossier: pathlib.Path) -> tuple[dict[str, pathlib.Path], pathlib.Path | None]:
    """Captures de vitrine (nom -> fichier) et parcours.json dans les sorties de test."""
    captures, parcours = {}, None
    for f in sorted(dossier.rglob("*")):
        if not f.is_file() or f.parent.name != "vitrine":
            continue
        m = NOM_CAPTURE.match(f.name)
        if m and m["ecran"] in ECRANS:
            captures[f.name] = f
        elif f.name == "parcours.json":
            parcours = f
    return captures, parcours


def reduire(src: pathlib.Path, dst: pathlib.Path) -> None:
    dst.parent.mkdir(parents=True, exist_ok=True)
    if outil("ffmpeg") and lancer(["ffmpeg", "-y", "-v", "error", "-i", str(src), "-vf", f"scale='min({LARGEUR},iw)':-2",
                                   "-compression_level", "9", str(dst)]):
        return
    shutil.copyfile(src, dst)


def compresser(src: pathlib.Path, video: pathlib.Path, affiche: pathlib.Path, jusqu_a_ms: int = 0) -> bool:
    """H.264 sans son, 30 images/s, largeur 480, démarrage rapide (faststart), puis l'image d'attente.

    screenrecord n'écrit une image que quand l'écran change : la dernière étape, immobile, n'a donc
    pas d'image après son affichage et la vidéo s'arrêterait avant la fin de son sous-titre. La
    dernière image est prolongée (tpad) jusqu'à `jusqu_a_ms`, fin de la dernière étape mesurée par le test.
    """
    if not outil("ffmpeg"):
        print("::warning::ffmpeg absent : la vitrine est publiée sans vidéo.")
        return False
    filtres = "scale=480:-2,fps=30"
    duree = []
    if jusqu_a_ms > 0:
        fin = f"{jusqu_a_ms / 1000:.3f}"
        filtres += f",tpad=stop_mode=clone:stop_duration={fin}"
        duree = ["-t", fin]
    ok = lancer(["ffmpeg", "-y", "-v", "error", "-i", str(src), "-an", "-c:v", "libx264", "-preset", "slow", "-crf", "30",
                 "-vf", filtres, *duree, "-pix_fmt", "yuv420p", "-movflags", "+faststart", str(video)])
    return ok and lancer(["ffmpeg", "-y", "-v", "error", "-ss", "3", "-i", str(video), "-frames:v", "1", "-q:v", "5", str(affiche)])


def empreinte(f: pathlib.Path) -> str:
    return hashlib.sha256(f.read_bytes()).hexdigest()


def preparer(captures_dir: pathlib.Path, video: pathlib.Path | None, sortie: pathlib.Path) -> dict:
    if sortie.exists():
        shutil.rmtree(sortie)
    (sortie / "captures").mkdir(parents=True)
    captures, parcours = trouver(captures_dir)
    liste = []
    for nom, f in sorted(captures.items()):
        m = NOM_CAPTURE.match(nom)
        dst = sortie / "captures" / nom
        reduire(f, dst)
        dims = taille_png(dst.read_bytes()) or (0, 0)
        theme_fr, theme_en = THEMES[m["theme"]]
        alt_fr, alt_en = ECRANS[m["ecran"]]
        liste.append({"ecran": m["ecran"], "theme": m["theme"], "langue": m["langue"], "fichier": "captures/" + nom,
                      "largeur": dims[0], "hauteur": dims[1], "octets": dst.stat().st_size, "sha256": empreinte(dst),
                      "alt": {"fr": f"{alt_fr} (thème {theme_fr})", "en": f"{alt_en} ({theme_en} theme)"}})
    manifeste = {"version": 1, "captures": liste, "video": None}
    etapes = []
    if parcours:
        try:
            etapes = [e for e in json.loads(parcours.read_text(encoding="utf-8")).get("etapes", []) if isinstance(e, dict)]
        except (ValueError, AttributeError):
            etapes = []
    fin_ms = max((ms(e.get("fin_ms")) for e in etapes), default=0)
    if video and video.is_file() and etapes and compresser(video, sortie / "vitrine.mp4", sortie / "affiche.jpg", fin_ms):
        for langue in ("fr", "en"):
            (sortie / f"sous-titres.{langue}.vtt").write_text(vtt(etapes, langue), encoding="utf-8")
        info = sonder(sortie / "vitrine.mp4")
        manifeste["video"] = {"fichier": "vitrine.mp4", "affiche": "affiche.jpg",
                              "sous_titres": {"fr": "sous-titres.fr.vtt", "en": "sous-titres.en.vtt"},
                              "largeur": info.get("largeur"), "hauteur": info.get("hauteur"), "duree_s": round(info.get("duree") or 0, 1),
                              "octets": (sortie / "vitrine.mp4").stat().st_size, "sha256": empreinte(sortie / "vitrine.mp4")}
    else:
        for f in ("vitrine.mp4", "affiche.jpg"):
            (sortie / f).unlink(missing_ok=True)
    (sortie / "manifest.json").write_text(json.dumps(manifeste, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    return manifeste


# ----------------------------------------------------------------------------- contrôle (SI-55)

def verifier(dossier: pathlib.Path, sonde=sonder) -> list[str]:
    """Erreurs de poids et de format ; liste vide si le dossier peut être publié."""
    erreurs = []
    m = dossier / "manifest.json"
    if not m.is_file():
        return ["manifest.json absent"]
    try:
        manifeste = json.loads(m.read_text(encoding="utf-8"))
    except ValueError:
        return ["manifest.json illisible"]
    for f in sorted(dossier.rglob("*")):
        if f.is_file() and not FICHIERS_PERMIS.match(f.relative_to(dossier).as_posix()):
            erreurs.append(f"fichier inattendu : {f.relative_to(dossier).as_posix()}")
    def chemin_permis(x) -> bool:
        return isinstance(x, str) and FICHIERS_PERMIS.match(x) is not None and x != "manifest.json"

    for c in manifeste.get("captures") or []:
        if not isinstance(c, dict) or not chemin_permis(c.get("fichier")) or not all(
                isinstance(c.get(k), int) for k in ("largeur", "hauteur")):
            erreurs.append(f"capture mal décrite dans manifest.json : {str(c)[:80]}")
            continue
        f = dossier / str(c.get("fichier", ""))
        if not f.is_file():
            erreurs.append(f"capture absente : {c.get('fichier')}")
            continue
        d = f.read_bytes()
        dims = taille_png(d)
        if not dims:
            erreurs.append(f"{c['fichier']} n'est pas un PNG")
        elif dims[0] > LARGEUR:
            erreurs.append(f"{c['fichier']} : {dims[0]} pixels de large (au plus {LARGEUR})")
        if len(d) > IMAGE_MAX:
            erreurs.append(f"{c['fichier']} : {len(d)} octets (au plus {IMAGE_MAX})")
        if not (c.get("alt") or {}).get("fr") or not (c.get("alt") or {}).get("en"):
            erreurs.append(f"{c['fichier']} : texte alternatif FR ou EN manquant")
    v = manifeste.get("video")
    if v and (not isinstance(v, dict) or not all(chemin_permis(x) for x in (v.get("fichier"), v.get("affiche"),
                                                                           *(v.get("sous_titres") or {}).values()))
              or not all(isinstance(v.get(k), (int, type(None))) for k in ("largeur", "hauteur"))):
        erreurs.append("vidéo mal décrite dans manifest.json")
        v = None
    if v:
        f = dossier / str(v.get("fichier", ""))
        d = f.read_bytes() if f.is_file() else b""
        if not est_mp4(d):
            erreurs.append("vidéo absente ou pas au format MP4")
        if len(d) > VIDEO_MAX:
            erreurs.append(f"vidéo : {len(d)} octets (au plus {VIDEO_MAX})")
        info = sonde(f) if d else {}
        if info and not info.get("erreur"):
            if info.get("codec") != "h264":
                erreurs.append(f"vidéo : codec {info.get('codec')} (attendu h264, lu par tous les navigateurs)")
            if info.get("son"):
                erreurs.append("vidéo : piste son présente (la vidéo est muette)")
            if not 0 < (info.get("duree") or 0) <= DUREE_MAX:
                erreurs.append(f"vidéo : durée {info.get('duree')} s (au plus {DUREE_MAX})")
        a = dossier / str(v.get("affiche", ""))
        if not a.is_file() or not est_jpeg(a.read_bytes()) or a.stat().st_size > AFFICHE_MAX:
            erreurs.append("image d'attente absente, pas en JPEG ou trop lourde")
        for langue in ("fr", "en"):
            s = dossier / str((v.get("sous_titres") or {}).get(langue, ""))
            texte = s.read_text(encoding="utf-8") if s.is_file() else ""
            if not texte.startswith("WEBVTT") or "-->" not in texte or len(texte) > VTT_MAX:
                erreurs.append(f"sous-titres {langue} absents ou invalides")
    return erreurs


def main(argv=None) -> int:
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    sp = p.add_subparsers(dest="quoi", required=True)
    a = sp.add_parser("preparer")
    a.add_argument("--captures", required=True, type=pathlib.Path)
    a.add_argument("--video", type=pathlib.Path)
    a.add_argument("--sortie", required=True, type=pathlib.Path)
    b = sp.add_parser("verifier")
    b.add_argument("--dossier", required=True, type=pathlib.Path)
    args = p.parse_args(argv)
    if args.quoi == "preparer":
        m = preparer(args.captures, args.video, args.sortie)
        print(f"Vitrine : {len(m['captures'])} capture(s), vidéo {'oui' if m['video'] else 'non'}.")
        if not m["captures"]:
            print("::error::Aucune capture de vitrine dans les sorties de test.")
            return 1
    erreurs = verifier(args.sortie if args.quoi == "preparer" else args.dossier)
    for e in erreurs:
        print(f"::error::Vitrine : {e}")
    if not erreurs:
        print("Vitrine conforme (poids et formats).")
    return 1 if erreurs else 0


if __name__ == "__main__":
    sys.exit(main())
