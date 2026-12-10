#!/usr/bin/env python3
"""Contrôle des données personnelles (règle du mainteneur, 10 déc. 2026, cahier DP).

Le dépôt est public : aucune donnée personnelle du mainteneur ni d'une autre personne réelle
liée au projet ne doit y apparaître (prénom, nom, adresse mail, etc.), ni dans les fichiers
(code, commentaires, tests, documentation, robots), ni dans le titre ou la description d'une
pull request, ni dans les messages et l'auteur de ses commits.

Ce contrôle n'écrit JAMAIS ces données dans le dépôt, pas même sous forme d'empreinte
devinable :
  - les noms et autres mots privés viennent de la variable d'environnement
    PARTAGE_NOMS_PRIVES (secret du dépôt en CI, le même que celui du contrôle de la
    documentation), séparés par des virgules, des points-virgules ou des retours à la ligne ;
    un nom haché avec un sel public se retrouverait en hachant une liste de prénoms courants ;
  - les adresses mail privées, qu'aucune liste ne permet de deviner, sont comparées par
    empreinte salée (EMPREINTES) : adresse complète et partie avant « @ ».
Les messages ne citent jamais la donnée trouvée : seulement le fichier, la ligne et la nature.

Règles génériques (sans secret) :
  - la ligne « Requested by … » d'une description de PR (elle nommait le demandeur) ;
  - une adresse mail personnelle d'un grand fournisseur (gmail.com, outlook…) dans un
    fichier hors code tiers (third-party/, LICENSE), un titre, une description ou un message
    de commit (les adresses de contact des auteurs de bibliothèques restent permises).

Utilisation :
  verifier-donnees-personnelles.py --arbre DOSSIER          tous les fichiers texte
  verifier-donnees-personnelles.py --evenement FICHIER.json titre et description de la PR
  verifier-donnees-personnelles.py --commits FICHIER.json   messages et auteurs des commits
                                                            (liste de l'API GitHub ou
                                                            « commits » d'un événement push)
  verifier-donnees-personnelles.py --pulls P.json --commentaires C.json --releases R.json
                                                            tout ce qui est déjà publié
  verifier-donnees-personnelles.py --texte FICHIER --nom NOM  un texte quelconque
Sortie : 0 si rien n'est trouvé, 1 sinon.
"""
import argparse
import hashlib
import json
import os
import re
import sys
import unicodedata

SEL = "partage-p2p-donnees-personnelles"
# Empreintes salées (SHA-256, 24 premiers caractères) des adresses mail privées et de leur
# partie avant « @ » (ou de ses morceaux distinctifs). Pour en ajouter une :
#   python3 verifier-donnees-personnelles.py --empreinte "adresse@exemple"
EMPREINTES = {
    "2f44ff690a4fbd6f8571eb53",
    "3e801e3770660fa7962f7db7",
    "095f1833f95c82c08735b44c",
    "d899b45ba905017a6cb36280",
}

# Fournisseurs de messagerie grand public : une adresse chez eux est presque toujours personnelle.
FOURNISSEURS = {
    "gmail.com", "googlemail.com", "outlook.com", "outlook.fr", "hotmail.com", "hotmail.fr",
    "live.com", "live.fr", "msn.com", "yahoo.com", "yahoo.fr", "icloud.com", "me.com", "mac.com",
    "aol.com", "proton.me", "protonmail.com", "pm.me", "gmx.com", "gmx.fr", "gmx.de", "laposte.net",
    "orange.fr", "wanadoo.fr", "free.fr", "sfr.fr", "neuf.fr", "bbox.fr", "yandex.ru", "mail.ru",
    "tutanota.com", "tuta.io", "zoho.com",
}
# Dossiers et fichiers de code tiers : les adresses de leurs auteurs sont publiques par choix.
TIERS = ("third-party/", "native/libtorrent/", "native/i2pd/")
FICHIERS_TIERS = re.compile(r"(^|/)(LICEN[CS]E|COPYING|NOTICE|AUTHORS|CONTRIBUTORS)[^/]*$", re.I)
# Ce fichier et ses tests parlent des règles elles-mêmes (exemples factices seulement).
SOI_MEME = {".github/scripts/verifier-donnees-personnelles.py", ".github/scripts/test_verifier_donnees_personnelles.py"}

IGNORES = {".git", ".gradle", "build", "node_modules", ".idea", ".kotlin"}
TAILLE_MAX = 4 * 1024 * 1024
MAIL_RE = re.compile(r"(?<![\w.+-])([\w.+-]+)@([A-Za-z0-9-]+(?:\.[A-Za-z0-9-]+)+)")
REQUESTED_RE = re.compile(r"(?im)^\s*_?\s*requested by\b")


def empreinte(texte):
    return hashlib.sha256((SEL + texte.strip().lower()).encode("utf-8")).hexdigest()[:24]


def normaliser(texte):
    """Minuscules sans accents ; « camelCase » et « snake_case » coupés en mots."""
    texte = re.sub(r"(?<=[a-zà-ÿ0-9])(?=[A-ZÀ-Þ])", " ", texte)
    texte = unicodedata.normalize("NFKD", texte)
    texte = "".join(c for c in texte if not unicodedata.combining(c))
    return re.sub(r"[_\s]+", " ", texte.lower())


def noms_prives(env=None):
    brut = (os.environ if env is None else env).get("PARTAGE_NOMS_PRIVES", "")
    noms = set()
    for morceau in re.split(r"[,;\n]+", brut):
        n = " ".join(normaliser(morceau).split())
        if len(n) >= 2:
            noms.add(n)
    return noms


def motifs_noms(noms):
    return [re.compile(r"(?<![a-z0-9])" + re.escape(n).replace(r"\ ", r"[\s\-.]+") + r"(?![a-z0-9])") for n in sorted(noms)]


def mail_prive(local, domaine):
    adresse = (local + "@" + domaine).lower()
    if empreinte(adresse) in EMPREINTES or empreinte(local) in EMPREINTES:
        return True
    return any(empreinte(m) in EMPREINTES for m in re.split(r"[.+_-]", local.lower()) if len(m) >= 5)


def mots_prives(texte):
    """Morceaux distinctifs d'une adresse privée écrits seuls (sans « @ »)."""
    for m in re.finditer(r"[A-Za-z0-9][A-Za-z0-9.+_-]{4,}", texte):
        jeton = m.group(0).strip(".-_+")
        if empreinte(jeton) in EMPREINTES:
            return True
    return False


def examiner(texte, ou, motifs, tiers=False, lignes=True):
    """Liste de (où, ligne, nature) ; ne renvoie jamais la donnée elle-même."""
    trouves = []
    for n, ligne in enumerate(texte.splitlines() if lignes else [texte], 1):
        if motifs:
            norm = normaliser(ligne)
            if any(rx.search(norm) for rx in motifs):
                trouves.append((ou, n, "nom ou mot privé (liste PARTAGE_NOMS_PRIVES) : écrire « le mainteneur »"))
                continue
        nature = None
        for m in MAIL_RE.finditer(ligne):
            local, domaine = m.group(1), m.group(2).lower()
            if mail_prive(local, domaine):
                nature = "adresse mail privée"
                break
            if not tiers and domaine in FOURNISSEURS:
                nature = "adresse mail personnelle (%s) : utiliser une adresse @example.org" % domaine
                break
        if nature is None and mots_prives(ligne):
            nature = "morceau d'adresse mail privée"
        if nature:
            trouves.append((ou, n, nature))
    return trouves


def est_tiers(chemin):
    return chemin.startswith(TIERS) or FICHIERS_TIERS.search(chemin) is not None


def parcourir(racine, motifs):
    trouves = []
    for dossier, sous, fichiers in os.walk(racine, followlinks=False):
        sous[:] = sorted(d for d in sous if d not in IGNORES)
        for nom in sorted(fichiers):
            plein = os.path.join(dossier, nom)
            rel = os.path.relpath(plein, racine).replace(os.sep, "/")
            if rel in SOI_MEME or os.path.islink(plein):
                continue
            try:
                if os.path.getsize(plein) > TAILLE_MAX:
                    continue
                with open(plein, "rb") as f:
                    brut = f.read()
            except OSError:
                continue
            if b"\0" in brut[:8192]:
                continue  # binaire
            texte = brut.decode("utf-8", errors="replace")
            trouves += examiner(texte, rel, motifs, tiers=est_tiers(rel))
            # Le nom du fichier lui-même.
            trouves += [(rel, 0, "nom de fichier : " + t[2]) for t in examiner(rel, rel, motifs, tiers=True, lignes=False)]
    return trouves


def verifier_evenement(evenement, motifs):
    pr = evenement.get("pull_request") or {}
    trouves = []
    if pr:
        trouves += [("titre de la PR", n, nat) for _, n, nat in examiner(pr.get("title") or "", "", motifs)]
        corps = pr.get("body") or ""
        trouves += [("description de la PR", n, nat) for _, n, nat in examiner(corps, "", motifs)]
        for n, ligne in enumerate(corps.splitlines(), 1):
            if REQUESTED_RE.search(ligne):
                trouves.append(("description de la PR", n, "ligne « Requested by » : la retirer (garder le commentaire HTML)"))
        branche = (pr.get("head") or {}).get("ref") or ""
        trouves += [("nom de la branche", 0, nat) for _, _, nat in examiner(branche, "", motifs, lignes=False)]
    return trouves


def verifier_publications(pulls, commentaires, releases, motifs):
    """Vérification quotidienne de tout ce qui est déjà publié : titres et descriptions de
    toutes les PR (ouvertes et fermées), commentaires, notes de release."""
    trouves = []
    for pr in pulls:
        trouves += [("PR %s (%s)" % (pr.get("number"), o), n, nat)
                    for o, n, nat in verifier_evenement({"pull_request": pr}, motifs)]
    for c in commentaires:
        ou = "commentaire %s" % c.get("id")
        texte = (c.get("title") or "") + "\n" + (c.get("body") or "")
        trouves += [(ou, n, nat) for _, n, nat in examiner(texte, "", motifs)]
    for r in releases:
        ou = "release %s" % r.get("tag_name")
        trouves += [(ou, n, nat) for _, n, nat in examiner((r.get("name") or "") + "\n" + (r.get("body") or ""), "", motifs)]
    return trouves


def verifier_commits(commits, motifs):
    trouves = []
    for c in commits:
        sha = (c.get("sha") or c.get("id") or "?")[:7]
        info = c.get("commit") or c
        message = info.get("message") or ""
        trouves += [("message du commit " + sha, n, nat) for _, n, nat in examiner(message, "", motifs)]
        for role in ("author", "committer"):
            p = info.get(role) or {}
            mail = (p.get("email") or "").strip()
            if "@" in mail:
                local, _, domaine = mail.rpartition("@")
                if mail_prive(local, domaine):
                    trouves.append(("commit " + sha, 0, "%s : adresse mail privée dans les métadonnées (activer « Keep my email addresses private » sur GitHub)" % role))
            nom = p.get("name") or ""
            if motifs and any(rx.search(normaliser(nom)) for rx in motifs):
                trouves.append(("commit " + sha, 0, "%s : nom privé dans les métadonnées" % role))
    return trouves


def main(argv=None):
    ap = argparse.ArgumentParser()
    ap.add_argument("--arbre")
    ap.add_argument("--evenement")
    ap.add_argument("--commits")
    ap.add_argument("--pulls")
    ap.add_argument("--commentaires")
    ap.add_argument("--releases")
    ap.add_argument("--texte")
    ap.add_argument("--nom", default="texte")
    ap.add_argument("--empreinte")
    a = ap.parse_args(argv)
    if a.empreinte:
        print(empreinte(a.empreinte))
        return 0
    noms = noms_prives()
    motifs = motifs_noms(noms)
    if not noms:
        print("::warning::Secret PARTAGE_NOMS_PRIVES absent ou vide : les noms ne sont pas vérifiés (seulement les adresses mail et la ligne « Requested by »).")
    trouves = []
    if a.arbre:
        trouves += parcourir(a.arbre, motifs)
    if a.evenement:
        with open(a.evenement, encoding="utf-8") as f:
            trouves += verifier_evenement(json.load(f), motifs)
    if a.commits:
        with open(a.commits, encoding="utf-8") as f:
            trouves += verifier_commits(json.load(f), motifs)
    if a.pulls or a.commentaires or a.releases:
        def lire(chemin):
            if not chemin:
                return []
            with open(chemin, encoding="utf-8") as f:
                return json.load(f)
        trouves += verifier_publications(lire(a.pulls), lire(a.commentaires), lire(a.releases), motifs)
    if a.texte:
        with open(a.texte, encoding="utf-8") as f:
            trouves += examiner(f.read(), a.nom, motifs)
    for ou, n, nature in trouves:
        if n:
            print("%s:%d: %s" % (ou, n, nature))
        else:
            print("%s: %s" % (ou, nature))
    if trouves:
        print("::error::%d donnée(s) personnelle(s) trouvée(s). Remplacer par « le mainteneur » ou une valeur d'exemple, sans rien retirer de fonctionnel." % len(trouves))
        return 1
    print("Aucune donnée personnelle trouvée.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
