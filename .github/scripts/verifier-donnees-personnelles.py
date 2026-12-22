#!/usr/bin/env python3
"""Contrôle des données personnelles (règle du mainteneur, 10 déc. 2026, cahier DP).

Le dépôt est public : aucune donnée personnelle du mainteneur ni d'une autre personne réelle
liée au projet ne doit y apparaître (prénom, nom, adresse mail, etc.), ni dans les fichiers
(code, commentaires, tests, documentation, robots), ni dans le titre ou la description d'une
pull request, ni dans les messages et l'auteur de ses commits.

Ce contrôle n'écrit JAMAIS ces données dans le dépôt, pas même sous forme d'empreinte (un nom
ou une adresse hachés avec un sel public se retrouvent en hachant une liste de prénoms ou les
adresses visibles dans l'historique git) : tout vient de la variable d'environnement
PARTAGE_NOMS_PRIVES (secret du dépôt en CI, le même que celui du contrôle de la
documentation), mots séparés par des virgules, des points-virgules ou des retours à la ligne.
Un mot contenant « @ » est une adresse mail : l'adresse, sa partie avant « @ » et ses morceaux
contenant un chiffre sont cherchés.
Les messages ne citent jamais la donnée trouvée : seulement le fichier (chemin masqué si la
donnée est dans un nom de fichier ou de dossier), la ligne et la nature. En CI, chaque mot
privé est en plus masqué dans les journaux (::add-mask::).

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
  verifier-donnees-personnelles.py --commits-pousses F.json  idem, mais une adresse privée dans
                                                            les métadonnées (fusion faite sur le
                                                            site) n'est qu'un avertissement
  verifier-donnees-personnelles.py --pulls P.json --commentaires C.json --releases R.json
                                                            tout ce qui est déjà publié
  verifier-donnees-personnelles.py --texte FICHIER --nom NOM  un texte quelconque
Sortie : 0 si rien n'est trouvé, 1 sinon.
"""
import argparse
import json
import os
import re
import subprocess
import sys
import unicodedata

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
# Ce script et ses tests citent des adresses factices de messageries grand public : seule la
# règle FOURNISSEURS les épargne ; les noms et adresses du secret y sont cherchés comme partout.
SOI_MEME = {".github/scripts/verifier-donnees-personnelles.py", ".github/scripts/test_verifier_donnees_personnelles.py"}

TAILLE_MAX = 4 * 1024 * 1024
MAIL_RE = re.compile(r"(?<![\w.+-])([\w.+-]+)@([A-Za-z0-9-]+(?:\.[A-Za-z0-9-]+)+)")
REQUESTED_RE = re.compile(r"(?im)^\s*_?\s*requested by\b")
# Numéro de téléphone : formats français (« 0X XX XX XX XX », « +33 X XX XX XX XX ») et numéros
# internationaux écrits avec « + » et des séparateurs (10 à 15 chiffres). Sans séparateur, une
# suite de chiffres est une taille ou un identifiant : non retenue. Les vidages d'octets en
# hexadécimal (« 45 00 00 80 … » des spécifications et des tests) ne sont pas des numéros.
# Un octet voisin est un mot de deux caractères hexadécimaux qui contient un chiffre (« 4F », « 00 ») :
# « de », « fa » ou « be » restent des mots ordinaires.
_OCTET = r"(?:[0-9][0-9A-Fa-f]|[A-Fa-f][0-9])"
TEL_RE = re.compile(r"(?<![\w+.,/:-])(?<!\s" + _OCTET + r" )(?<!^" + _OCTET + r" )"
                    r"(?:(?:\+33[ .-]?|0)[1-9](?:[ .-]\d{2}){4}"
                    r"|\+(?!33|0)\d{1,3}(?:[ .-]\d{1,4}){3,6})(?![\w/-])(?![.,]\d)(?! " + _OCTET + r"\b)")
# Le code (blocs ``` et `…` du Markdown, <pre> et <code> du HTML produit) contient des vidages
# d'octets de la même forme : non lu par cette règle.
CODE_EN_LIGNE_RE = re.compile(r"`[^`]*`")
CODE_HTML_RE = re.compile(r"(?is)<(pre|code)\b[^>]*>.*?</\1>")
# Index de recherche du site (recherche.json) : texte brut des documents de docs/, code compris,
# déjà relus ici dans le dépôt, où le code est reconnu. La règle des numéros n'y est pas appliquée.
SANS_TELEPHONE = re.compile(r"(^|/)recherche\.json$")


def est_telephone(m):
    return 10 <= sum(c.isdigit() for c in m.group(0)) <= 15
SEP = r"[\s\-._'\u2019]*"
NATURE_NOM = "nom, adresse ou mot privé (secret PARTAGE_NOMS_PRIVES) : écrire « le mainteneur » ou une valeur d'exemple"


def sans_accents(texte):
    texte = unicodedata.normalize("NFKD", texte)
    return "".join(c for c in texte if not unicodedata.combining(c))


def normaliser(texte):
    """Minuscules sans accents ; « camelCase », « ACRONYMEMot » et « snake_case » coupés en mots."""
    texte = re.sub(r"(?<=[a-zà-ÿ0-9])(?=[A-ZÀ-Þ])", " ", texte)
    texte = re.sub(r"(?<=[A-ZÀ-Þ])(?=[A-ZÀ-Þ][a-zà-ÿ])", " ", texte)
    return re.sub(r"[_\s]+", " ", sans_accents(texte).lower())


def aplatir(texte):
    """Minuscules sans accents, sans couper le camelCase (« MacX » reste « macx »)."""
    return re.sub(r"[_\s]+", " ", sans_accents(texte).lower())


class Regles:
    """Mots privés du secret, compilés en une seule expression ; adresses privées à part."""

    def __init__(self, brut=""):
        self.mots = set()
        self.mails = set()
        phrases = set()
        for morceau in re.split(r"[,;\n]+", brut or ""):
            m = morceau.strip()
            if "@" in m:
                adresse = aplatir(m).strip()
                local = adresse.rpartition("@")[0]
                self.mails.add(adresse)
                if len(local) >= 3:
                    phrases.add(local)
                phrases.update(p for p in re.split(r"[.+_-]", local) if len(p) >= 4 and re.search(r"\d", p))
                self.mots.add(m)
            elif len(aplatir(m).strip()) >= 2:
                phrases.add(aplatir(m).strip())
                self.mots.add(m)
        self.phrases = phrases
        motifs = []
        for ph in sorted(phrases, key=len, reverse=True):
            mots = [w for w in re.split(r"[\s\-._'\u2019@]+", ph) if w]
            motifs.append(SEP.join(re.escape(w) for w in mots))
        self.rx = re.compile(r"(?<![a-z])(?:" + "|".join(motifs) + r")(?![a-z])") if motifs else None

    def __bool__(self):
        return bool(self.phrases)

    def nom(self, texte):
        if not self.rx:
            return False
        return bool(self.rx.search(normaliser(texte)) or self.rx.search(aplatir(texte)))

    def mail(self, adresse):
        a = aplatir(adresse).strip()
        return a in self.mails or (a.rpartition("@")[0] and self.nom(a.rpartition("@")[0]))

    def masques(self):
        """Variantes de chaque mot privé à masquer dans les journaux de GitHub Actions."""
        vues = set()
        for m in self.mots | self.phrases | self.mails:
            for v in (m, m.lower(), m.upper(), m.capitalize(), m.title(), sans_accents(m), aplatir(m)):
                if len(v) >= 2:
                    vues.add(v)
        return sorted(vues)


def regles_du_secret(env=None):
    return Regles((os.environ if env is None else env).get("PARTAGE_NOMS_PRIVES", ""))


def examiner(texte, ou, regles, tiers=False, lignes=True):
    """Liste de (où, ligne, nature) ; ne renvoie jamais la donnée elle-même."""
    trouves = []
    bloc = False
    telephone = not SANS_TELEPHONE.search(ou)
    if lignes and ou.endswith((".html", ".htm")):
        # Le contenu des <pre> et <code> est vidé, ses retours à la ligne gardés (mêmes numéros de ligne).
        sans_code = CODE_HTML_RE.sub(lambda m: "\n" * m.group(0).count("\n"), texte).splitlines()
    else:
        sans_code = None
    for n, ligne in enumerate(texte.splitlines() if lignes else [texte], 1):
        if lignes and ligne.lstrip().startswith(("```", "~~~")):
            bloc = not bloc
        if regles.nom(ligne):
            trouves.append((ou, n, NATURE_NOM))
            continue
        if not tiers:
            for m in MAIL_RE.finditer(ligne):
                if m.group(2).lower() in FOURNISSEURS:
                    trouves.append((ou, n, "adresse mail personnelle (%s) : utiliser une adresse @example.org" % m.group(2).lower()))
                    break
            vue = sans_code[n - 1] if sans_code is not None and n - 1 < len(sans_code) else ligne
            if telephone and not bloc and any(est_telephone(m) for m in TEL_RE.finditer(CODE_EN_LIGNE_RE.sub(" ", vue))):
                trouves.append((ou, n, "numéro de téléphone : à retirer"))
    return trouves


def est_tiers(chemin):
    return chemin.startswith(TIERS) or FICHIERS_TIERS.search(chemin) is not None


def lister(racine):
    """Fichiers suivis par git (tous, où qu'ils soient) ; sans dépôt git, tout sauf .git."""
    if os.path.isdir(os.path.join(racine, ".git")):
        r = subprocess.run(["git", "-c", "safe.directory=*", "-C", racine, "ls-files", "-z"], capture_output=True)
        if r.returncode == 0:
            return sorted(p.decode("utf-8", "surrogateescape") for p in r.stdout.split(b"\0") if p)
    rels = []
    for dossier, sous, fichiers in os.walk(racine, followlinks=False):
        sous[:] = sorted(d for d in sous if d != ".git")
        rels += [os.path.relpath(os.path.join(dossier, f), racine).replace(os.sep, "/") for f in fichiers]
    return sorted(rels)


def decoder(brut):
    for bom, codec in ((b"\xff\xfe", "utf-16-le"), (b"\xfe\xff", "utf-16-be")):
        if brut.startswith(bom):
            return brut[2:].decode(codec, errors="replace")
    if b"\0" in brut[:8192]:
        return None  # binaire
    return brut.decode("utf-8", errors="replace")


def masquer_chemin(rel, regles):
    return "/".join("***" if regles.nom(seg) else seg for seg in rel.split("/"))


def parcourir(racine, regles, avertissements=None):
    trouves = []
    for rel in lister(racine):
        plein = os.path.join(racine, rel)
        affiche = masquer_chemin(rel, regles)
        if affiche != rel:
            trouves.append((affiche, 0, "nom de fichier ou de dossier : " + NATURE_NOM))
        tiers = est_tiers(rel) or rel in SOI_MEME
        if os.path.islink(plein):
            try:
                cible = os.readlink(plein)
            except OSError:
                continue
            trouves += [(affiche, 0, "cible du lien : " + t[2]) for t in examiner(cible, affiche, regles, tiers, lignes=False)]
            continue
        try:
            if not os.path.isfile(plein):
                continue
            if os.path.getsize(plein) > TAILLE_MAX:
                if avertissements is not None:
                    avertissements.append("%s : fichier de plus de 4 Mo non vérifié" % affiche)
                continue
            with open(plein, "rb") as f:
                texte = decoder(f.read())
        except OSError:
            continue
        if texte is not None:
            trouves += examiner(texte, affiche, regles, tiers=tiers)
    return trouves


def verifier_evenement(evenement, regles):
    pr = evenement.get("pull_request") or {}
    trouves = []
    if pr:
        trouves += [("titre de la PR", n, nat) for _, n, nat in examiner(pr.get("title") or "", "", regles)]
        corps = pr.get("body") or ""
        trouves += [("description de la PR", n, nat) for _, n, nat in examiner(corps, "", regles)]
        for n, ligne in enumerate(corps.splitlines(), 1):
            if REQUESTED_RE.search(ligne):
                trouves.append(("description de la PR", n, "ligne « Requested by » : la retirer (garder le commentaire HTML)"))
        branche = (pr.get("head") or {}).get("ref") or ""
        trouves += [("nom de la branche", 0, nat) for _, _, nat in examiner(branche, "", regles, lignes=False)]
    return trouves


def verifier_publications(pulls, commentaires, releases, regles):
    """Vérification quotidienne de tout ce qui est déjà publié : titres et descriptions de
    toutes les PR (ouvertes et fermées), tickets, commentaires, avis, notes de release."""
    trouves = []
    for pr in pulls:
        trouves += [("PR %s (%s)" % (pr.get("number"), o), n, nat)
                    for o, n, nat in verifier_evenement({"pull_request": pr}, regles)]
    for c in commentaires:
        ou = "commentaire %s" % c.get("id")
        texte = (c.get("title") or "") + "\n" + (c.get("body") or "")
        trouves += [(ou, n, nat) for _, n, nat in examiner(texte, "", regles)]
    for r in releases:
        ou = "release %s" % r.get("tag_name")
        trouves += [(ou, n, nat) for _, n, nat in examiner((r.get("name") or "") + "\n" + (r.get("body") or ""), "", regles)]
    return trouves


def verifier_commits(commits, regles, avertissements=None):
    """Messages et métadonnées des commits. Avec avertissements (poussées sur main), une adresse
    privée dans les métadonnées n'est qu'un avertissement : la fusion est déjà faite."""
    trouves = []
    for c in commits:
        sha = (c.get("sha") or c.get("id") or "?")[:7]
        info = c.get("commit") or c
        message = info.get("message") or ""
        trouves += [("message du commit " + sha, n, nat) for _, n, nat in examiner(message, "", regles)]
        for role in ("author", "committer"):
            p = info.get(role) or {}
            meta = []
            mail = (p.get("email") or "").strip()
            if "@" in mail and regles.mail(mail):
                meta.append("%s : adresse mail privée dans les métadonnées (activer « Keep my email addresses private » sur GitHub)" % role)
            if regles.nom(p.get("name") or ""):
                meta.append("%s : nom privé dans les métadonnées" % role)
            for m in meta:
                if avertissements is None:
                    trouves.append(("commit " + sha, 0, m))
                else:
                    avertissements.append("commit %s : %s" % (sha, m))
    return trouves


def main(argv=None):
    ap = argparse.ArgumentParser()
    ap.add_argument("--arbre")
    ap.add_argument("--evenement")
    ap.add_argument("--commits")
    ap.add_argument("--commits-pousses")
    ap.add_argument("--pulls")
    ap.add_argument("--commentaires")
    ap.add_argument("--releases")
    ap.add_argument("--texte")
    ap.add_argument("--nom", default="texte")
    a = ap.parse_args(argv)
    regles = regles_du_secret()
    if os.environ.get("GITHUB_ACTIONS") == "true":
        for v in regles.masques():
            print("::add-mask::" + v)
    if not regles:
        print("::warning::Secret PARTAGE_NOMS_PRIVES absent ou vide : les noms et adresses privés ne sont pas vérifiés (seulement les messageries grand public et la ligne « Requested by »).")

    def lire(chemin):
        if not chemin:
            return []
        with open(chemin, encoding="utf-8") as f:
            return json.load(f)

    trouves, avertissements = [], []
    if a.arbre:
        trouves += parcourir(a.arbre, regles, avertissements)
    if a.evenement:
        with open(a.evenement, encoding="utf-8") as f:
            trouves += verifier_evenement(json.load(f), regles)
    if a.commits:
        trouves += verifier_commits(lire(a.commits), regles)
    if a.commits_pousses:
        trouves += verifier_commits(lire(a.commits_pousses), regles, avertissements)
    if a.pulls or a.commentaires or a.releases:
        trouves += verifier_publications(lire(a.pulls), lire(a.commentaires), lire(a.releases), regles)
    if a.texte:
        with open(a.texte, encoding="utf-8") as f:
            trouves += examiner(f.read(), a.nom, regles)
    for av in avertissements:
        print("::warning::" + av)
    for ou, n, nature in trouves:
        print("%s:%d: %s" % (ou, n, nature) if n else "%s: %s" % (ou, nature))
    if trouves:
        print("::error::%d donnée(s) personnelle(s) trouvée(s). Remplacer par « le mainteneur » ou une valeur d'exemple, sans rien retirer de fonctionnel." % len(trouves))
        return 1
    print("Aucune donnée personnelle trouvée.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
