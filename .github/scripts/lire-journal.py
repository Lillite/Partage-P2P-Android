#!/usr/bin/env python3
"""Lit un diagnostic complet de l'appli et en tire la liste des problèmes (DG-76).

Usage : python3 -I lire-journal.py JOURNAL [--avant PRÉCÉDENT] [--depuis-build N | --depuis "MM-JJ hh:mm"]
                                   [--resume SORTIE.json] [--noms] [--tout]

JOURNAL et PRÉCÉDENT : fichier .txt ou .txt.gz créé par l'appli. PRÉCÉDENT peut aussi être un
résumé écrit par --resume. Un journal reprend les jours d'avant : avec --avant, seul ce qui suit
la fin du précédent est compté, puis comparé à lui (nouveau, en hausse, en baisse, disparu). --depuis
et --depuis-build font la même comparaison à l'intérieur d'un seul fichier.

Le fichier est lu en flux, jamais modifié, jamais envoyé. Noms, sites et adresses sont masqués dans
le rapport, sauf avec --noms. Même masqué, le rapport décrit l'usage d'une personne : il reste privé.
"""
import argparse
import bisect
import collections
import datetime
import gzip
import hashlib
import json
import math
import os
import re
import sys
import zlib
from multiprocessing import Pool

VERSION = 2
TRONQUES = set()        # fichiers compressés qui s'arrêtent avant leur fin
LIGNE_MAX = 4000        # caractères gardés par ligne : le fichier n'est pas digne de confiance
MODELES_MAX = 60_000    # au-delà, les modèles nouveaux vont dans « autres »
SUIVIS_MAX = 400_000    # évènements gardés pour les enchaînements (Appli et Santé : sans cette limite)
VUS_MAX = 5_000_000     # lignes gardées pour reconnaître les doublons
LIGNES_MAX = 60_000_000 # un vrai journal en a moins de dix millions
EVENEMENT = re.compile(r"^(\d\d)-(\d\d) (\d\d):(\d\d):(\d\d)\.(\d+) ([VDIWEF]) \[([^\]]*)\] ([^:]{1,40}): (.*)", re.S)
ANDROID = re.compile(r"^\d\d-\d\d \d\d:\d\d:\d\d\.\d+\s+\d+\s+\d+\s+(?:\d+\s+)?([VDIWEF]) (.{1,80}?)\s*: ?(.*)", re.S)
TITRE = re.compile(r"^={10,} (.+?) ={10,}$")
REPETE = re.compile(r"^\(répété (\d{1,9}) fois en \d+ s\) ")
SUSPECT = re.compile(r"échec|échou|impossible|refus|erreur|illisible|perdu|plus de réseau|sans internet|introuvable|non ouvert|: fermé|"
                     r"abîm|corromp|plein|pas assez|interromp|abandon|expir|failed|error|exception|unreachable|denied|timed? ?out", re.I)
DONNEES = re.compile(r"abîm|corromp|illisible|ENOSPC|no space left", re.I)
FIN = {1: "l'appli s'est fermée elle-même", 2: "arrêt par un signal", 3: "manque de mémoire du téléphone", 4: "plantage",
       5: "plantage natif", 6: "appli figée (ANR)", 7: "échec au lancement", 9: "trop de ressources utilisées",
       10: "arrêt demandé par l'utilisateur", 11: "utilisateur arrêté", 12: "dépendance arrêtée", 13: "arrêt par le téléphone",
       14: "gelée par le téléphone", 15: "changement d'état du paquet", 16: "mise à jour de l'appli"}
GENRES = {"java": 4, "natif": 5, "blocage": 6}      # rapport de l'appli : raison d'Android de la même fin
FIN_NORMALE = {10, 11, 16}
# Opérations qui ont un début et une fin : (étiquette, début, fin, délai en minutes)
PAIRES = [
    ("Réseaux", "Démarrage · ", "Démarrage terminé", 5), ("eMule", "Démarrage : ", "Démarrage terminé", 5),
    ("BitTorrent", "Démarrage : ", "Démarrage terminé", 5), ("Réseaux", "Test des ports lancé", "Test des ports : ", 10),
    ("Diagnostic", "Fichier demandé", "Fichier de ", 15), ("Mises à jour", "Installation de ", "Nouvelle version installée", 30),
]
GRAVITES = ["bloquant", "important", "à voir", "information"]
RUBRIQUES = [("plantages", "Plantages et arrêts"), ("mémoire", "Mémoire"), ("lenteurs", "Lenteurs et blocages"),
             ("coupures", "Réseau et coupures"), ("inachevé", "Opérations jamais finies"), ("téléphone", "Stockage et batterie"),
             ("état", "État au moment du diagnostic"), ("santé", "Anomalies relevées par l'appli"),
             ("erreurs", "Erreurs et avertissements"), ("répétitions", "Répétitions anormales")]


def lignes(chemin):
    """Les lignes du fichier, décompressé au besoin, en flux : jamais le fichier entier en mémoire."""
    with open(chemin, "rb") as brut, (gzip.open(brut) if brut.peek(2)[:2] == b"\x1f\x8b" else brut) as f:
        reste = False
        while True:
            try:
                l = f.readline(LIGNE_MAX * 4)
            except (EOFError, zlib.error, gzip.BadGzipFile):
                TRONQUES.add(chemin)
                return
            if not l:
                return
            if not reste:
                yield l
            reste = not l.endswith(b"\n")


def texte(brut):
    return propre(brut.decode("utf-8", "replace").rstrip("\r\n")[:LIGNE_MAX])


def propre(t):
    """Sans caractère de contrôle : une ligne du journal ne doit rien commander au terminal."""
    return re.sub(r"[\x00-\x08\x0b-\x1f\x7f-\x9f\u200e\u200f\u202a-\u202e\u2066-\u2069]", "", t)


MASQUES = [
    (re.compile(r"\b[a-z][a-z0-9+.-]{1,12}:(?://|\?)\S+", re.I), "<lien>"),
    (re.compile(r"«(?:[^«»]|«[^«»]*»)*(?:»|$)"), "«…»"), (re.compile(r"“[^”]*(?:”|$)"), "«…»"), (re.compile(r'"[^"]*(?:"|$)'), "«…»"),
    (re.compile(r"(?:/storage|/sdcard|/data|/mnt|/media)/.*"), "<chemin>"),
    (re.compile(r"\bhote=[^\s}]+"), "hote=<site>"),
    (re.compile(r"\b(\w{0,20}(?:cle|clé|key|token|jeton|auth|passwd|password|secret))=[^\s}&]+", re.I), r"\1=<clé>"),
    (re.compile(r"[\w.+-]+@[\w-]+\.[\w.-]+"), "<adresse>"),
    (re.compile(r"\[[0-9a-fA-F]*:[0-9a-fA-F:.%\w]*\]|(?<![\w:])(?:[0-9a-fA-F]{0,4}:){2,}[0-9a-fA-F.:]*(?:%\w+)?"), "<ip>"),
    (re.compile(r"\b\d{1,3}(?:\.\d{1,3}){3}\b"), "<ip>"),
    (re.compile(r"(?<![\w.-])(?:[\w-]{1,63}\.){1,8}(?:[^\W\d_A-Z][^\W_A-Z-]{1,23}|xn--[a-z0-9-]{1,40})(?![\w.-]*\w)(?:/[^\s})]*)?"), "<site>"),
    (re.compile(r"(?<![\w.-])(?:[A-Z0-9-]{1,63}\.){1,8}[A-Z]{2,24}(?![\w.-]*\w)(?:/[^\s})]*)?"), "<site>"),
    (re.compile(r"\b(?=[0-9a-fA-F]*\d)(?=[0-9a-fA-F]*[a-fA-F])[0-9a-fA-F]{6,}\b|\b0x[0-9a-f]+"), "<id>"),
]
NOMS = [
    (re.compile(r"^((?:Connexion (?:au serveur|secondaire à))) .*"), r"\1 <nom>"),
    (re.compile(r"^(Serveur(?: secondaire)?) (?!.*\bserveurs?\b.*:).*?( fermé.*| · .*|$)"), r"\1 <nom>\2"),
    (re.compile(r"^(Pas de réponse de) .*?( en \d.*|$)"), r"\1 <nom>\2"),
    (re.compile(r"^(Source) .*?( sans réponse.*|$)"), r"\1 <nom>\2"),
    (re.compile(r"^(.{0,60}sans réponse pour le cross-seed) : .*"), r"\1 : <noms>"),
    (re.compile(r"^(Pas assez de place pour) .*?( : \d.*|$)"), r"\1 <nom>\2"),
    (re.compile(r"^(.{0,40}added torrent:) .*"), r"\1 <nom>"),
    (re.compile(r"^.+?( (?:checked|paused|resumed|finished|removed|deleted|moved)\b.*)"), r"<nom>\1"),
    (re.compile(r"^(Définition) \S+"), r"\1 <nom>"),
    (re.compile(r"^(Ajouté|Supprimé|Copié|Terminé|Retiré) : .*"), r"\1 : <nom>"),
]


def masquer(etiquette, message):
    """Le message sans nom, site, adresse ni nombre : deux lignes du même genre donnent le même modèle."""
    message = message[:600]
    if etiquette == "Réglages":
        cle = re.match(r"[\w.-]{1,60}(?==)", message)
        return f"{cle[0]}=…" if cle else "…"
    if etiquette in ("Direct", "Recherche"):       # « Source : message »
        message = re.sub(r"^[^:{]{1,60} : (?:[^:{]{1,60} : (?=réponse ))?", "<source> : ", message)
    if etiquette == "BitTorrent trackers" and message.startswith("« "):      # alerte citée en entier : garder sa raison
        message = re.sub(r" »(?= |$)", "", message[2:], count=1)
    for motif, par in NOMS + MASQUES:
        message = motif.sub(par, message)
    return re.sub(r"\d+", "#", message).strip()[:170]


class Dates:
    """Heures du journal (sans année) en secondes ; un mois après celui du diagnostic est de l'année d'avant."""

    def __init__(self, creation):
        self.creation, self.jours = creation, {}

    def secondes(self, mois, jour, h, m, s):
        cle = (mois, jour)
        if cle not in self.jours:
            annee = self.creation.year - (1 if (int(mois), int(jour)) > ((self.creation + datetime.timedelta(days=1)).month,
                                                                         (self.creation + datetime.timedelta(days=1)).day)
                                          and self.creation.date() != datetime.date(self.creation.year, 12, 31) else 0)
            try:
                self.jours[cle] = datetime.date(annee, int(mois), int(jour)).toordinal() * 86400
            except ValueError:
                self.jours[cle] = None
        base = self.jours[cle]
        return None if base is None else base + int(h) * 3600 + int(m) * 60 + int(s)


def en_date(t, annee=False):
    j = datetime.date.fromordinal(int(t) // 86400)
    s = int(t) % 86400
    return (f"{j.year}-" if annee else "") + f"{j.month:02d}-{j.day:02d} {s // 3600:02d}:{s // 60 % 60:02d}"


def duree(s):
    s = max(0, s)
    if s < 1:
        return f"{round(s * 1000)} ms"
    if s < 90:
        return f"{s:.1f} s".replace(".0 s", " s").replace(".", ",")
    return f"{s / 60:.0f} min" if s < 5400 else f"{s / 3600:.1f} h".replace(".", ",")


def nombre(n):
    return f"{n:,}".replace(",", " ") if isinstance(n, int) else f"{n:.1f}".replace(".", ",")


def cle_modele(niveau, etiquette, modele):
    return f"{niveau} {etiquette}/{modele}"


def condense(cle):
    """Une clé de comparaison illisible : le résumé n'a pas à redire tous les messages."""
    return hashlib.sha256(cle.encode()).hexdigest()[:16]


class Modele:
    __slots__ = ("n", "premier", "dernier", "heures", "builds", "ms", "exemple", "horsligne")

    def __init__(self):
        self.n = self.horsligne = 0
        self.premier, self.dernier, self.exemple = math.inf, 0, ""
        self.heures, self.builds, self.ms = collections.Counter(), collections.Counter(), None


DUREES = re.compile(r"(?:\b(?:en|total|après|pendant|dure) |\bms=)(\d{1,9})(?: ms\b|(?=[\s}]|$))")
DUREES_S = re.compile(r"\b(?:terminé|trouvé|prêt|fini|chargé)\w*\b[^{]{0,80}? en (\d{1,7}) s\b")


def duree_de(etiquette, message):
    """Durée en millisecondes annoncée par la ligne, ou rien."""
    if etiquette == "Interface" and message.startswith("Premier écran"):
        # lancé en arrière-plan, le délai depuis le lancement ne veut rien dire : celui de l'écran seulement
        m = re.search(r"\bms=(\d{1,9})", message) if "pourEcran=true" in message else re.search(r"ecranMs=(\d{1,9})", message)
        return int(m[1]) if m else None
    m = DUREES.search(message)
    if m and ("ms" in m[0] or " ms" in message[m.end() - 3:m.end() + 3]):
        return int(m[1])
    m = DUREES_S.search(message)
    return int(m[1]) * 1000 if m else None


def percentile(liste, p):
    return sorted(liste)[min(len(liste) - 1, int(len(liste) * p))] if liste else 0


class Lecture:
    """Une lecture complète du fichier : compte chaque ligne, garde ce qui sert aux constats."""

    def __init__(self, chemin, debut=None, fin=None, depuis_build=None, avant_build=None):
        self.chemin = chemin
        self.entete()
        if depuis_build is not None or avant_build is not None:
            b = avant_build if depuis_build is None else depuis_build
            t = [x for x, n in self.lancements if n >= b]
            if not t:
                raise SystemExit(f"Aucun lancement du build {b} ou d'un suivant dans ce journal.")
            debut, fin = (None, min(t) - 1) if depuis_build is None else (min(t) - 1, None)
        self.debut, self.fin = debut, fin
        self.modeles, self.cache = {}, {}
        self.minutes, self.suivis, self.vus, self.derniere = set(), [], set(), 0
        self.hotes = collections.Counter()
        self.couverture = collections.Counter()
        self.texte_inconnu = collections.Counter()
        self.rapports, self.sections = [], collections.defaultdict(list)
        self.android = collections.Counter()
        self.images = []
        self.autres, self.limites = 0, set()
        self.lire()

    def entete(self):
        """Premier passage : date du diagnostic, lancements (donc build de chaque ligne) et moments sans réseau."""
        self.creation, self.version, self.complet, self.nettoye = None, "?", False, False
        trouves, reseau = set(), []
        for i, l in enumerate(lignes(self.chemin)):
            if i < 200:
                t = texte(l)
                m = re.match(r"Diagnostic .*?(\d{4}-\d\d-\d\d \d\d:\d\d:\d\d)", t)
                if m and not self.creation:
                    self.creation = datetime.datetime.strptime(m[1], "%Y-%m-%d %H:%M:%S")
                if t.startswith("Nettoyé des données personnelles : oui"):
                    self.nettoye = True
                m = re.match(r"Partage P2P (\S{1,60}) · .*Android", t)
                if m and self.version == "?":
                    self.version = m[1]
            if l.startswith(b"=====") and "Journal complet".encode() in l:
                self.complet = True
            if b"] Appli: Lancement " in l or b"] Connexion: " in l:
                m = EVENEMENT.match(texte(l))
                if m and m[9] == "Appli" and (b := re.search(r"build\.(\d{1,9})", m[10])):
                    trouves.add((m.groups()[:5], int(b[1])))
                elif m and m[9] == "Connexion":
                    reseau.append((m.groups()[:5], float("0." + m[6]), REPETE.sub("", m[10])))
        if not self.creation:
            raise SystemExit("Ce fichier n'est pas un diagnostic de l'appli (première ligne sans date).")
        self.dates = Dates(self.creation)
        self.lancements = sorted((t, b) for d, b in trouves if (t := self.dates.secondes(*d)) is not None)
        self.debuts = [t for t, _ in self.lancements]
        b = re.search(r"build\.(\d{1,9})", self.version)
        self.seul = int(b[1]) if b and not self.lancements else 0      # aucun lancement écrit : le build du diagnostic
        # Sans réseau : de « Plus de réseau » au premier signe de retour, ou du lancement à la première connexion
        ordre = sorted([(t + ms, m) for d, ms, m in reseau if (t := self.dates.secondes(*d)) is not None]
                       + [(t, None) for t in self.debuts], key=lambda e: e[0])
        self.coupes, debut, lance = [], None, False
        for t, m in ordre:
            if m is None:
                if debut is not None and not lance:
                    self.coupes.append((debut, t))
                debut, lance = t, True
            elif m.startswith("Plus de réseau"):
                debut, lance = (t, False) if debut is None or lance and t - debut < 30 else (debut, False)
            elif m.startswith(("Réseau par défaut", "Adresses changées", "Internet est là")) and debut is not None:
                if not lance or t - debut >= 30:
                    self.coupes.append((debut, t))
                debut, lance = None, False
        if debut is not None and not lance:
            self.coupes.append((debut, math.inf))
        self.debuts_coupes = [a for a, _ in self.coupes]

    def build(self, t):
        i = bisect.bisect_right(self.debuts, t) - 1
        return self.lancements[i][1] if i >= 0 else self.seul

    def sans_reseau(self, t):
        i = bisect.bisect_right(self.debuts_coupes, t) - 1
        return i >= 0 and t < self.coupes[i][1]

    def lire(self):
        section, sous, rapport, precedent = "en-tête", "", None, None
        for l in lignes(self.chemin):
            if self.couverture["lignes"] >= LIGNES_MAX:
                self.limites.add("lignes")
                return
            self.couverture["lignes"] += 1
            t = texte(l)
            if not t.strip():
                self.couverture["vides"] += 1
                continue
            if t.startswith("=====") and (m := TITRE.match(t)):
                section, sous, rapport, precedent = m[1], "", None, None
                self.couverture["titres"] += 1
                continue
            if section == "Journal Android de l'appli":
                self.ligne_android(t)
                continue
            if t.startswith("--- "):
                self.couverture["titres"] += 1
                precedent = None
                if section == "Rapports de plantage":
                    m = re.match(r"--- (\d{8})-(\d{6})-([\w-]{1,30})\.txt", t)
                    if m:
                        rapport = {"quand": m[1] + m[2], "genre": m[3], "lignes": []}
                        if len(self.rapports) < 2000:
                            self.rapports.append(rapport)
                        sous = ""
                    else:
                        sous = t[4:]
                continue
            m = EVENEMENT.match(t)
            if m:
                self.couverture["évènements"] += 1
                precedent = (m[7], m[9])
                # le journal complet contient déjà les extraits des autres parties
                extrait = section != "Journal complet de l'appli"
                if not (extrait and self.complet):
                    self.evenement(m, extrait)
                continue
            if rapport is not None and not sous:
                self.couverture["rapports"] += 1
                if len(rapport["lignes"]) < 120 or len(rapport["lignes"]) < 200 and t.startswith(("Signature : ", "Survenu : ", "Date : ")):
                    rapport["lignes"].append(t)
            elif precedent:
                self.couverture["suites"] += 1
            elif section in ("Journal complet de l'appli", "Dernières lignes du journal") or rapport is not None and "journal" in sous:
                self.couverture["non reconnues"] += 1
                if len(self.texte_inconnu) < 2000:
                    self.texte_inconnu[masquer("", t)] += 1
            else:
                self.couverture["sections"] += 1
                if len(self.sections[section]) < 3000:
                    self.sections[section].append(t)

    def ligne_android(self, t):
        m = ANDROID.match(t)
        if not m:
            self.couverture["sections" if t.startswith("-----") else "suites"] += 1
            return
        self.couverture["évènements Android"] += 1
        if i := re.search(r"Skipped (\d{1,6}) frames|Davey! duration=(\d{1,8})ms", m[3]):
            self.images.append(int(i[1]) * 1000 // 60 if i[1] else int(i[2]))
        if m[1] in "WEF" and len(self.android) < 5000:
            self.android[m[1], masquer("", m[2])[:40], masquer("", m[3])] += 1

    def evenement(self, m, dedoubler):
        t = self.dates.secondes(*m.groups()[:5])
        if t is None or self.debut is not None and t <= self.debut or self.fin is not None and t > self.fin:
            return
        niveau, etiquette, message = m[7], m[9], m[10]
        if dedoubler or niveau != "D":
            cle = hash((m[0]))
            if cle in self.vus:
                self.couverture["en double"] += 1
                return
            if len(self.vus) < VUS_MAX:
                self.vus.add(cle)
            else:
                self.limites.add("doublons")
        fois = 1
        if r := REPETE.match(message):      # « (répété N fois…) » suit la première : N de plus
            fois, message = int(r[1]), message[r.end():]
        self.minutes.add(t // 60)
        self.derniere = max(self.derniere, t)
        if niveau != "D" and etiquette in SUIVIES or niveau == "D" and message.startswith(("Mémoire {", "Relevé {")):
            if len(self.suivis) < SUIVIS_MAX or etiquette in ("Appli", "Santé") and len(self.suivis) < 2 * SUIVIS_MAX:
                self.suivis.append((t, etiquette, message))
            else:
                self.limites.add("enchaînements")
        sans_chiffres = hash((niveau, etiquette, re.sub(r"\d+", "#", message)))
        cle = self.cache.get(sans_chiffres)
        if cle is None:
            if len(self.cache) > 200_000:
                self.cache.clear()
            cle = self.cache[sans_chiffres] = (niveau, etiquette, masquer(etiquette, message))
        mod = self.modeles.get(cle)
        if mod is None:
            if len(self.modeles) >= MODELES_MAX:
                self.autres += fois
                self.limites.add("modèles")
                return
            mod = self.modeles[cle] = Modele()
            mod.exemple = message[:300]
        mod.n += fois
        mod.premier, mod.dernier = min(mod.premier, t), max(mod.dernier, t)
        mod.heures[t // 3600] += fois
        mod.builds[self.build(t)] += fois
        if self.coupes and self.sans_reseau(t):
            mod.horsligne += fois
        ms = duree_de(etiquette, message)
        if ms is not None:
            mod.ms = mod.ms if mod.ms is not None else []
            if len(mod.ms) < 20_000:
                mod.ms.append(ms)
        if etiquette == "HTTP" and message.startswith("Échec") and (h := re.search(r"hote=([^\s}]+)", message)):
            if h[1] in self.hotes or len(self.hotes) < 20_000:
                self.hotes[h[1]] += fois

    @property
    def heures(self):
        return len(self.minutes) / 60


RESEAU = {"HTTP", "DNS", "RSS", "Direct", "CrossSeed", "Recherche", "Cardigann", "eMule", "eMule serveur", "eMule Kad", "eMule client",
          "BitTorrent", "BitTorrent trackers", "IRC", "I2P", "Tribler", "Mises à jour"}
SUIVIES = {"Appli", "Connexion", "Batterie", "Interface", "Santé", "Réseaux", "BitTorrent", "eMule", "eMule Kad", "Diagnostic",
           "Mises à jour", "Plantage", "Service"}


def champs(message):
    """Les valeurs « {clé=valeur …} » en fin de ligne."""
    m = re.search(r"\{([^{}]*)\}\s*$", message)
    return dict(p.split("=", 1) for p in m[1].split(" ") if "=" in p) if m else {}


def entier(v):
    return int(v) if v and re.fullmatch(r"-?\d{1,15}", v) else None


class Constats:
    """Les problèmes, avec un identifiant stable pour les comparer d'un journal à l'autre."""

    def __init__(self, lecture, noms=False):
        self.l, self.noms, self.liste = lecture, noms, []
        lecture.suivis.sort(key=lambda e: e[0])
        for f in (self.plantages, self.fins, self.memoire, self.lenteurs, self.coupures, self.inacheve, self.telephone,
                  self.etat, self.sante, self.erreurs, self.repetitions):
            f()
        self.liste.sort(key=lambda c: (GRAVITES.index(c["gravite"]), -c["n"]))

    def ajouter(self, rubrique, cle, gravite, titre, n=1, detail="", dernier=None):
        self.liste.append({"id": f"{rubrique}:{cle}", "rubrique": rubrique, "gravite": gravite, "titre": titre, "n": n,
                           "detail": detail, "dernier": en_date(dernier) if dernier else ""})

    def suivis(self, etiquette, *debuts):
        return [(t, m) for t, e, m in self.l.suivis if e == etiquette and m.startswith(debuts)]

    def plantages(self):
        groupes = collections.defaultdict(list)
        for r in self.l.rapports:
            corps = "\n".join(r["lignes"])
            q = re.search(r"^(?:Survenu|Date) : (\d{4})-(\d\d)-(\d\d) (\d\d):(\d\d):(\d\d)", "\n".join(
                sorted(r["lignes"], key=lambda x: not x.startswith("Survenu"))), re.M)
            t = None
            if q:
                try:
                    t = datetime.date(int(q[1]), int(q[2]), int(q[3])).toordinal() * 86400 + int(q[4]) * 3600 + int(q[5]) * 60
                except ValueError:
                    pass
            if t is not None and (self.l.debut is not None and t <= self.l.debut or self.l.fin is not None and t > self.l.fin):
                continue
            s = re.search(r"^Signature : (\S{1,40})(?: · (.*))?", corps, re.M)
            b = re.search(r"build\.(\d{1,9})", corps)
            voisin = "exit_self" in corps
            groupes[r["genre"], s[1] if s else "sans signature"].append((t or 0, s[2] if s and s[2] else "", b[1] if b else "?",
                                                                         voisin, "OutOfMemoryError" in corps))
        self.dates_rapports = [(genre, c[0]) for (genre, _), g in groupes.items() for c in g]
        for (genre, signature), cas in groupes.items():
            cas.sort()
            t, nom, _, voisin, oom = cas[-1]
            nom = nom[:120]     # classe et méthode du code, rien de personnel
            builds = ", ".join(sorted({c[2] for c in cas}))
            if voisin:
                self.ajouter("plantages", signature, "information", "Un processus de l'appli s'est fermé lui-même", len(cas),
                             f"build {builds}", t)
            elif genre not in ("java", "natif", "blocage", "demarrage-bloque"):      # signal, memoire, ressources, arrière-plan
                self.ajouter("plantages", signature, "important", "Arrêt de l'appli, rapport « " + genre + " »", len(cas),
                             f"signature {signature}, build {builds}", t)
            else:
                titre = {"blocage": "Appli figée", "demarrage-bloque": "Démarrage bloqué"}.get(genre, f"Plantage {genre}") + (f" : {nom}" if nom and nom != "Plantage" else "")
                self.ajouter("plantages", signature, "bloquant", titre + (" (manque de mémoire)" if oom else ""), len(cas),
                             f"signature {signature}, build {builds}", t)

    def fins(self):
        fins, vues = collections.defaultdict(list), set()
        for t, m in self.suivis("Appli", "Fin précédente du processus"):
            r = re.search(r"raison (\d{1,3}) \((.*?)\) · (\d{4}-[01]\d-[0-3]\d [0-2]\d:[0-5]\d:[0-5]\d)", m)
            if not r or (r[1], r[3]) in vues:
                continue
            vues.add((r[1], r[3]))
            code = int(r[1])
            # une appli figée que l'utilisateur ferme est notée « demandé par l'utilisateur » par Android
            if re.search(r"dispatching timed out|not responding|\bANR\b", m, re.I):
                code = 6
            # la fin est écrite au lancement suivant : c'est sa propre date qui compte
            quand = datetime.datetime.strptime(r[3], "%Y-%m-%d %H:%M:%S")
            quand = quand.toordinal() * 86400 + quand.hour * 3600 + quand.minute * 60 + quand.second
            if self.l.debut is not None and quand <= self.l.debut or self.l.fin is not None and quand > self.l.fin:
                continue
            if any(abs(quand - d) <= 90 and GENRES.get(genre) == code for genre, d in self.dates_rapports):
                continue        # déjà compté avec son rapport
            fins[code, "exit_self" in r[2]].append(quand)
        if self.l.fin is None:
            for (niveau, etiquette, modele), n in self.l.android.items():
                if re.match(r"FATAL EXCEPTION|Fatal signal|ANR in", modele):
                    self.ajouter("plantages", "android-" + modele[:40], "bloquant", f"Journal Android : {modele}", n)
        for (code, voisin), quand in fins.items():
            if code in FIN_NORMALE:
                continue
            gravite = "information" if voisin or code == 1 else "bloquant" if code in (4, 5, 6) else "important"
            titre = "Processus secondaire qui s'est fermé lui-même" if voisin else "Fin de l'appli : " + FIN.get(code, f"raison {code}")
            self.ajouter("plantages", f"fin-{code}{'-soi' if voisin else ''}", gravite, titre, len(quand), f"raison {code} d'Android", quand[-1])

    def memoire(self):
        parts = collections.defaultdict(list)
        for t, m in self.suivis("Appli", "Mémoire {"):
            c = champs(m)
            tas, natif, maxi = (entier(c.get(k)) for k in ("tas", "natif", "max"))
            if tas is not None and maxi:
                parts[bisect.bisect_right(self.l.debuts, t)].append((t, tas, natif or 0, maxi))
        self.releves = []
        for i, r in sorted(parts.items()):
            b = self.l.lancements[i - 1][1] if i else 0
            tas = [x[1] for x in r]
            h = (r[-1][0] - r[0][0]) / 3600
            self.releves.append({"build": b, "debut": r[0][0], "heures": h, "median": percentile(tas, .5), "max": max(tas),
                                 "limite": r[0][3], "natif": max(x[2] for x in r)})
            if h < 2 or len(r) < 12:
                continue
            quart = len(r) // 4
            for nom, k in (("Java", 1), ("native", 2)):
                a, z = percentile([x[k] for x in r[quart:2 * quart]], .5), percentile([x[k] for x in r[-quart:]], .5)
                if z - a >= 20 and z >= a * 1.3:
                    self.ajouter("mémoire", f"hausse-{nom}-{b}", "important", f"Mémoire {nom} en hausse continue sur un lancement", 1,
                                 f"{a} puis {z} Mo en {duree((r[-1][0] - r[0][0]) * 0.625)}, build {b}", r[-1][0])
        hauts = [x for x in self.releves if x["max"] >= x["limite"] * .9]
        if hauts:
            self.ajouter("mémoire", "pleine", "important", "Mémoire Java à plus de 90 % de la limite", len(hauts),
                         f"jusqu'à {max(x['max'] for x in hauts)} sur {hauts[0]['limite']} Mo, en nombre de lancements", hauts[-1]["debut"])

    def lenteurs(self):
        for (niveau, etiquette, modele), m in self.l.modeles.items():
            if not m.ms:
                continue
            p95, pire = percentile(m.ms, .95), max(m.ms)
            reseau = etiquette in ("HTTP", "DNS", "Recherche", "Direct", "RSS", "Flux", "CrossSeed", "Cardigann")
            if "pair" in modele and "DHT" in etiquette or modele.startswith("(répété"):
                continue
            if pire < (30_000 if reseau else 5_000) and p95 < (20_000 if reseau else 2_000) or reseau and len(m.ms) < 20:
                continue
            if reseau and p95 < 10_000:
                continue
            detail = f"médiane {duree(percentile(m.ms, .5) / 1000)}, 95 % sous {duree(p95 / 1000)}, pire {duree(pire / 1000)}"
            self.ajouter("lenteurs", f"{cle_modele(niveau, etiquette, modele)}", "information" if reseau else "à voir", f"{etiquette} : {modele}", m.n, detail, m.dernier)
        if self.l.images and (self.l.fin is None):
            self.ajouter("lenteurs", "images", "à voir", "Images sautées, d'après Android", len(self.l.images),
                         f"pire blocage {duree(max(self.l.images) / 1000)}, à la fin du journal seulement")

    def coupures(self):
        dans = [(a, b) for a, b in self.l.coupes if (self.l.debut is None or a > self.l.debut) and (self.l.fin is None or a <= self.l.fin)]
        if dans:
            d = [min(b, max(self.l.minutes, default=0) * 60 + 60) - a for a, b in dans]
            self.ajouter("coupures", "reseau", "information", "Téléphone sans réseau", len(d),
                         f"{duree(sum(d))} en tout, médiane {duree(percentile(d, .5))}, pire {duree(max(d))}", dans[-1][0])
        for (niveau, etiquette, modele), m in self.l.modeles.items():
            if m.horsligne >= 50 and m.horsligne >= m.n * .2 and etiquette in RESEAU and "Minutage" not in modele:
                self.ajouter("coupures", f"acharnement-{cle_modele(niveau, etiquette, modele)}", "important", f"Continue sans réseau : {etiquette} : {modele}",
                             m.horsligne, f"{m.horsligne} fois sur {m.n} pendant une coupure", m.dernier)
        for etiquette, perdu, trouve, nom in (("eMule Kad", "Kad : buddy perdu", "Kad : buddy trouvé", "Relais Kad"),):
            p = self.suivis(etiquette, perdu)
            g = [t for t, _ in self.suivis(etiquette, trouve)]
            tenues = [t - g[i - 1] for t, _ in p if (i := bisect.bisect_right(g, t))]
            if tenues:
                self.ajouter("coupures", nom, "à voir", f"{nom} perdu", len(p),
                             f"gardé {duree(percentile(tenues, .5))} en médiane, {duree(min(tenues))} au moins", p[-1][0])
        sans = self.suivis("Connexion", "Connecté, mais sans Internet")
        if sans:
            self.ajouter("coupures", "sans-internet", "à voir", "Connecté, mais sans Internet", len(sans), "", sans[-1][0])
        # Trous : minutes sans aucune ligne alors que l'appli n'a pas été relancée ensuite
        minutes, trous = sorted(self.l.minutes), []
        for a, b in zip(minutes, minutes[1:]):
            if b - a > 20 and bisect.bisect_right(self.l.debuts, b * 60 + 59) == bisect.bisect_right(self.l.debuts, a * 60 + 59):
                trous.append((b - a, a * 60))
        if trous and self.l.complet:
            self.ajouter("coupures", "trous", "à voir", "Silence du journal sans relance de l'appli", len(trous),
                         f"{duree(sum(x[0] for x in trous) * 60)} en tout, le plus long {duree(max(trous)[0] * 60)} dès {en_date(max(trous)[1])}",
                         trous[-1][1])

    def inacheve(self):
        for etiquette, debut, fin, delai in PAIRES:
            d, f = self.suivis(etiquette, debut), [t for t, _ in self.suivis(etiquette, fin)]
            limite = max(self.l.minutes, default=0) * 60
            rates = []
            for t, m in d:
                i = bisect.bisect_left(f, t)
                if t + delai * 60 <= limite and not (i < len(f) and f[i] - t <= delai * 60):
                    rates.append(t)
            if rates:
                relance = sum(1 for t in rates if (i := bisect.bisect_right(self.l.debuts, t)) < len(self.l.debuts)
                              and self.l.debuts[i] - t <= delai * 60)
                self.ajouter("inachevé", f"{etiquette}/{debut.strip()}", "à voir", f"{etiquette} : « {debut.strip(' :·')} » sans fin sous {delai} min",
                             len(rates), f"sur {len(d)}, dont {relance} coupés par une relance de l'appli", rates[-1])

    def telephone(self):
        libre = [(v, t) for t, m in self.suivis("Batterie", "Stockage") if (v := entier(champs(m).get("libreMio"))) is not None]
        if libre and min(libre)[0] < 2048:
            self.ajouter("téléphone", "stockage", "à voir", "Stockage presque plein", len(libre), f"au plus bas {min(libre)[0]} Mio libres", libre[-1][1])
        usage = {"true": [0, 0.0], "false": [0, 0.0]}
        avant = None
        for t, m in self.suivis("Batterie", "Relevé {"):
            c = champs(m)
            charge = entier(c.get("chargeMicroAh"))
            if avant and charge is not None and c.get("branche") == "false" == avant[2] and 0 < t - avant[0] <= 1800 and avant[1] >= charge \
                    and bisect.bisect_right(self.l.debuts, t) == avant[4] and avant[3] in usage:
                usage[avant[3]][0] += avant[1] - charge
                usage[avant[3]][1] += (t - avant[0]) / 3600
            avant = (t, charge, c.get("branche"), c.get("ecran"), bisect.bisect_right(self.l.debuts, t)) if charge is not None else None
        for ecran, nom in (("true", "allumé"), ("false", "éteint")):
            micro, h = usage[ecran]
            if h >= .5:
                self.ajouter("téléphone", f"batterie-{nom}", "information", f"Batterie, écran {nom} (tout le téléphone)", 1,
                             f"{micro / 1000 / h:.0f} mAh par heure sur {duree(h * 3600)} sans chargeur")

    def etat(self):
        if self.l.fin is not None:
            return
        for l in self.l.sections["Réseaux"]:
            if "en marche : false" in l or re.search(r"pas joignable|Port entrant fermé|Aucun serveur\b", l):
                court = masquer("", re.split(r" · (?:Pour ouvrir|Ce que cela coûte)", l.strip())[0])
                self.ajouter("état", court, "à voir", court)

        for l in self.l.sections["État de l'appli"]:
            if re.match(r"(BitTorrent|eMule) : (?!en marche)", l):
                self.ajouter("état", masquer("", l), "à voir", masquer("", l), detail="voulu si ce réseau est coupé dans les réglages")

    def sante(self):
        noms = collections.defaultdict(list)
        for t, m in self.suivis("Santé", "Anomalie « "):
            noms[m[11:].split(" »")[0][:60]].append(t)
        for nom, quand in noms.items():
            grave = re.search(r"figé|mémoire|perdu|abîm", nom)
            self.ajouter("santé", nom, "important" if grave else "à voir", f"« {nom} »", len(quand), "", quand[-1])

    def erreurs(self):
        for (niveau, etiquette, modele), m in self.l.modeles.items():
            if etiquette == "Santé":
                continue
            if niveau == "D" and etiquette in ("libtorrent", "jed2k"):      # déjà redit par les étiquettes BitTorrent et eMule
                continue
            if niveau in "WEF" or SUSPECT.search(modele):
                grave = "important" if niveau in "EF" or DONNEES.search(modele) and niveau == "W" and etiquette not in ("RSS", "HTTP", "Direct") \
                    else "à voir" if niveau == "W" else "information"
                pic = max(m.heures.values())
                self.ajouter("erreurs", f"{cle_modele(niveau, etiquette, modele)}", grave, f"{etiquette} : {modele}" + (f" — ex. : {m.exemple}" if self.noms else ""),
                             m.n, f"niveau {niveau}, {nombre(pic)} au plus en une heure", m.dernier)

    def repetitions(self):
        total = sum(m.n for m in self.l.modeles.values()) or 1
        seuils = {"W": 60, "E": 20, "F": 1, "I": 300}
        for (niveau, etiquette, modele), m in self.l.modeles.items():
            if etiquette == "Santé":        # déjà comptées dans leur partie
                continue
            pic = max(m.heures.values())
            if pic >= seuils.get(niveau, math.inf) or niveau in "DV" and m.n >= 2000 and m.n >= total * .05:
                self.ajouter("répétitions", f"{cle_modele(niveau, etiquette, modele)}", "à voir" if niveau in "WEF" else "information", f"{etiquette} : {modele}",
                             m.n, f"niveau {niveau}, {nombre(pic)} en une heure le {en_date(m.heures.most_common(1)[0][0] * 3600)}, "
                             f"{100 * m.n / total:.1f} % des évènements".replace(".", ","), m.dernier)


def resumer(chemin, noms=False, **fenetre):
    """Le résumé d'un journal : tout ce qu'il faut pour le rapport et pour la comparaison suivante."""
    l = Lecture(chemin, **fenetre)
    c = Constats(l, noms)
    if not l.minutes:
        raise SystemExit("Aucun évènement du journal dans la période demandée.")
    bornes = (min(l.minutes) * 60, max(l.minutes) * 60)
    usage = collections.Counter(l.build(m * 60) for m in l.minutes)
    lances = [b for t, b in l.lancements if (l.debut is None or t > l.debut) and (l.fin is None or t <= l.fin)]
    return {"version": VERSION, "appli": l.version, "cree": l.creation.isoformat(sep=" "), "complet": l.complet, "tronque": chemin in TRONQUES, "nettoye": l.nettoye,
            "noms": noms, "limites": sorted(l.limites), "etats": l.fin is None, "derniere": l.derniere, "debut": bornes[0], "fin": bornes[1], "heures": l.heures, "lancements": len(lances),
            "builds": {str(b): round(n / 60, 2) for b, n in sorted(usage.items())},
            "memoire": c.releves if l.minutes else [], "constats": c.liste, "couverture": dict(l.couverture), "modeles": len(l.modeles), "autres": l.autres,
            "comptes": {condense(cle_modele(*k)): x.n for k, x in l.modeles.items()},
            "inconnus": l.texte_inconnu.most_common(20), "android": [[*k, n] for k, n in l.android.most_common(40)],
            "sites": {"nombre": len(l.hotes), "echecs": sum(l.hotes.values()), "pires": l.hotes.most_common(15) if noms else
                      [["site " + str(i), n] for i, (_, n) in enumerate(l.hotes.most_common(5), 1)]}}


def modele_de(ident):
    return condense(re.sub(r"^acharnement-", "", ident.split(":", 1)[1]))


def comparer(avant, apres):
    """Statut de chaque constat, à durée d'usage égale. Rien n'est dit « disparu » si l'usage est trop court pour le voir."""
    a = {c["id"]: c for c in avant["constats"]}
    ha, hb = max(avant["heures"], 1 / 60), max(apres["heures"], 1 / 60)
    vus = set()
    for c in apres["constats"]:
        vus.add(c["id"])
        v = a.get(c["id"])
        if not v and c["rubrique"] == "état" and not avant["etats"]:
            continue        # début d'un même fichier : son état d'alors n'est pas écrit
        if not v:
            # un message déjà connu, mais trop rare ou trop rapide avant pour être signalé, n'est pas nouveau
            connu = avant["comptes"].get(modele_de(c["id"]))
            c["statut"] = "devenu fréquent ou lent" if connu and c["rubrique"] in ("lenteurs", "répétitions", "coupures") else "nouveau"
            if connu:
                c["avant"] = connu
            continue
        c["avant"] = v["n"]
        r = (c["n"] / hb) / (v["n"] / ha)
        # un état (port fermé…) est vu une fois par diagnostic : sa fréquence ne veut rien dire
        c["statut"] = "en hausse" if r >= 2 and c["n"] >= 10 else "en baisse" if r <= .5 and v["n"] * hb / ha >= 10 else "toujours là"
    partis = [c for k, c in a.items() if k not in vus and not k.startswith("état:")]
    restes = [c for c in partis if apres["comptes"].get(modele_de(c["id"]))]      # encore là, sous le seuil : pas disparu
    partis = [c for c in partis if c not in restes]
    return ([c for c in partis if c["n"] * hb / ha >= 3], [c for c in partis if c["n"] * hb / ha < 3],
            [c for k, c in a.items() if k not in vus and k.startswith("état:")], restes)


def rapport(r, avant=None, partis=None, tout=False, noms=False):
    limite = 10_000 if tout else 12
    s = [f"# Lecture du journal · {r['appli']}", "",
         "**Privé : ne pas publier.** " + ("Noms et sites visibles (--noms)." if noms else "Noms, sites et adresses masqués au mieux ; l'usage reste lisible."), "",
         f"Créé le {r['cree']}. Période lue : {en_date(r['debut'], True)} à {en_date(r['fin'], True)}, {nombre(float(r['heures']))} h d'activité, "
         f"{r['lancements']} lancement(s)."]
    if r["tronque"]:
        s.append("\n**Attention : fichier incomplet**, la fin manque (téléchargement ou copie coupés).")
    if not r["complet"]:
        s.append("\n**Attention : ce fichier n'a pas le « Journal complet ».** Seules les dernières lignes sont lues, l'absence d'un défaut ne prouve rien.")
    builds = list(r["builds"].items())
    s.append("Activité par build : " + ", ".join(f"{b if b != '0' else 'inconnu'} ({nombre(float(h))} h)" for b, h in builds[-10:])
             + (f", et {len(builds) - 10} plus anciens" if len(builds) > 10 else "") + ".")
    figee = any(c["rubrique"] == "santé" and "figé" in c["titre"] for c in r["constats"])
    graves = [c for c in r["constats"] if c["gravite"] == "bloquant"]
    s += ["", "## Verdict", "", (f"**{len(graves)} constat(s) bloquant(s)** : " + " ; ".join(f"{c['titre']} ({c['n']} fois, dernier {c['dernier'] or '?'})" for c in graves[:8]) + ".")
          if graves else "**Aucun plantage, aucune appli figée** dans la période lue." if not figee else
          "**Aucun plantage**, mais l'écran s'est figé : voir les anomalies relevées par l'appli."]
    if r["limites"]:
        s.append("\n**Attention : limite atteinte (" + ", ".join(r["limites"]) + ").** Une partie du fichier n'est pas comptée en détail, un défaut peut manquer.")
    importants = [c for c in r["constats"] if c["gravite"] == "important"]
    if importants:
        s += ["", f"Important ({len(importants)}) :"] + [puce(c) for c in importants[:limite]] + reste(importants, limite)
    if avant:
        s += ["", "## Par rapport au journal précédent", "",
              f"Précédent : {avant['appli']}, {en_date(avant['debut'])} à {en_date(avant['fin'])}, {nombre(float(avant['heures']))} h d'activité. Comparaison à durée d'activité égale."]
        if r["heures"] < 2:
            s.append("\nPériode nouvelle très courte : les hausses et les disparitions sont peu sûres.")
        deja = {x["titre"] for x in r["constats"] if x["rubrique"] == "erreurs"}
        for nom in ("nouveau", "en hausse", "devenu fréquent ou lent"):
            c = [x for x in r["constats"] if x.get("statut") == nom and not (x["rubrique"] == "répétitions" and x["titre"] in deja)]
            s += ["", f"### {nom.capitalize()} ({len(c)})", ""] + ([puce(x) for x in c[:limite * 2]] + reste(c, limite * 2) or ["Rien."])
        surs, courts, etats, restes = partis
        s += ["", f"### Disparu ({len(surs)})", ""] + ([puce(x) for x in sorted(surs, key=lambda c: (GRAVITES.index(c["gravite"]), -c["n"]))[:limite]]
                                                     + reste(surs, limite) or ["Rien."])
        if courts:
            s.append(f"\n{len(courts)} autres ne sont pas revenus, mais la période est trop courte pour conclure"
                     + (" : " + " ; ".join(c["titre"] for c in courts if c["gravite"] in ("bloquant", "important"))[:600]
                        if any(c["gravite"] in ("bloquant", "important") for c in courts) else "") + ".")
        if restes:
            s.append(f"\n{len(restes)} sont passés sous le seuil de signalement sans disparaître.")
        if etats:
            s.append("\nÉtats qui ne sont plus affichés : " + " ; ".join(c["titre"] for c in etats[:8]) + ".")
        baisse = [x for x in r["constats"] if x.get("statut") == "en baisse"]
        s.append(f"\nEn baisse : {len(baisse)}. Toujours là : {sum(1 for x in r['constats'] if x.get('statut') == 'toujours là')}.")
    for cle, titre in RUBRIQUES:
        c = [x for x in r["constats"] if x["rubrique"] == cle]
        if cle == "mémoire" and r["memoire"]:
            s += ["", f"## {titre}", "", "| Lancement | Build | Durée | Java médiane | Java max | Native max |", "|---|---|---|---|---|---|"]
            longs = sorted(sorted(r["memoire"], key=lambda m: -m["heures"])[:limite], key=lambda m: m["debut"])
            s += [f"| {en_date(m['debut'])} | {m['build'] or '?'} | {duree(m['heures'] * 3600)} | {m['median']} Mo | {m['max']} / {m['limite']} Mo | {m['natif']} Mo |" for m in longs]
            s += [""] + [puce(x) for x in c]
        elif c:
            s += ["", f"## {titre} ({len(c)})", ""] + [puce(x) for x in c[:limite]] + reste(c, limite)
    if r["sites"]["nombre"]:
        s += ["", "## Sites en échec", "", f"{nombre(r['sites']['echecs'])} échecs sur {r['sites']['nombre']} sites. Les pires : "
              + ", ".join(f"{h} ({nombre(n)})" for h, n in r["sites"]["pires"]) + "."]
    if r["android"]:
        s += ["", "## Journal Android de l'appli", "", "Avertissements et erreurs d'Android à la fin du journal, souvent sans effet :"]
        s += [f"- **{nombre(n)}** · {code(f'{niveau} {etiquette} : {m}')}" for niveau, etiquette, m, n in r["android"][:limite]]
    cv = r["couverture"]
    total, inconnues = cv["lignes"], cv.get("non reconnues", 0)
    s += ["", "## Couverture", "", f"{nombre(total)} lignes lues, {100 * (total - inconnues) / max(total, 1):.3f} % rattachées à un modèle ou à une partie, "
          f"{nombre(inconnues)} non reconnues. {nombre(r['modeles'])} modèles de message"
          + (f", {nombre(r['autres'])} évènements au-delà de la limite des modèles" if r["autres"] else "") + "."]
    s += [f"- non reconnue ({n}) : {code(t)}" for t, n in r["inconnus"][:5]]
    s += ["", "Ce que ce script ne voit pas : un défaut que l'appli n'écrit pas dans son journal, une cause, un affichage faux, et ce qui se passe quand l'appli est arrêtée."]
    return "\n".join(s) + "\n"


def code(t):
    return "`" + t.replace("`", "'") + "`"


def puce(c):
    statut = f" [{c['statut']}{', ' + nombre(c['avant']) + ' avant' if 'avant' in c else ''}]" if c.get("statut") else ""
    titre = c["titre"].replace("<", "‹").replace(">", "›").replace("`", "'")
    return f"- **{nombre(c['n'])}** · {titre}{statut}" + (f" ({c['detail']})" if c["detail"] else "") + (f", dernier {c['dernier']}" if c["dernier"] else "")


def reste(liste, limite):
    return [f"- et {len(liste) - limite} autres (--tout)"] if len(liste) > limite else []


def _resumer(a):
    try:
        return resumer(a[0], a[1], **a[2])
    except SystemExit as e:     # dans un processus à part, il l'arrêterait sans rien dire et l'autre attendrait toujours
        return str(e)


def main(argv=None):
    p = argparse.ArgumentParser(description="Lit un diagnostic complet de l'appli et liste ses problèmes.")
    p.add_argument("journal")
    p.add_argument("--avant", help="journal précédent, ou son résumé .json")
    g = p.add_mutually_exclusive_group()
    g.add_argument("--depuis", help="comparer avant et après « MM-JJ hh:mm »")
    g.add_argument("--depuis-build", type=int, help="comparer avant et après le premier lancement de ce build")
    p.add_argument("--resume", help="écrire le résumé JSON, pour la comparaison suivante")
    p.add_argument("--noms", action="store_true", help="montrer noms et sites (rapport à ne donner à personne)")
    p.add_argument("--tout", action="store_true", help="ne rien abréger")
    o = p.parse_args(argv)
    avant = None
    if o.avant and (o.depuis or o.depuis_build is not None):
        p.error("--avant et --depuis ne vont pas ensemble")
    if o.resume and os.path.exists(o.resume) and any(os.path.samefile(o.resume, x) for x in (o.journal, o.avant) if x):
        p.error("--resume écraserait un des fichiers lus")
    if o.avant:
        if o.avant.endswith(".json"):
            with open(o.avant, encoding="utf-8") as f:
                avant = json.load(f)
            if avant.get("version") != VERSION:
                raise SystemExit("Résumé écrit par une autre version du script : donner le journal lui-même.")
            if avant["noms"] and not o.noms:
                raise SystemExit("Ce résumé contient des noms (--noms) : ajouter --noms, ou le refaire sans.")
        else:
            avant = resumer(o.avant, o.noms)
        r = resumer(o.journal, o.noms, debut=avant["derniere"])
    elif o.depuis or o.depuis_build is not None:
        if o.depuis:
            m = re.fullmatch(r"(\d\d)-(\d\d) ([01]\d|2[0-3]):([0-5]\d)", o.depuis)
            if not m:
                p.error("--depuis attend « MM-JJ hh:mm »")
            t = Lecture.__new__(Lecture)
            t.chemin = o.journal
            t.entete()
            t = t.dates.secondes(*m.groups(), 0)
            if t is None:
                p.error("--depuis : cette date n'existe pas")
            f = [{"fin": t}, {"debut": t}]
        else:
            f = [{"avant_build": o.depuis_build}, {"depuis_build": o.depuis_build}]
        with Pool(2) as pool:
            avant, r = pool.map(_resumer, [(o.journal, o.noms, x) for x in f])
        for x in (avant, r):
            if isinstance(x, str):
                raise SystemExit(x)
        avant["appli"] = "même fichier, avant " + (o.depuis or f"le build {o.depuis_build}")
    else:
        r = resumer(o.journal, o.noms)
    partis = comparer(avant, r) if avant else None
    sys.stdout.write(rapport(r, avant, partis, o.tout, o.noms))
    if o.resume:
        with open(o.resume, "w", encoding="utf-8") as f:
            json.dump(r, f, ensure_ascii=False)
    return 0


if __name__ == "__main__":
    sys.exit(main())
