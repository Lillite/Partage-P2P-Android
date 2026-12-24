#!/usr/bin/env python3
"""Corrections de FORME d'une PR, postées comme correctif prêt à appliquer (cahier CI, point d).

Lancé par .github/workflows/forme.yml sur chaque PR du dépôt (jamais d'un fork). Les outils ont déjà
tourné sur la tête de la PR (docs/REGLAGES.md régénéré par reglages.py --ecrire, Detekt
--auto-correct avec les règles ktlint sur les fichiers Kotlin que la PR touche). Ce script :

  fichiers --base SHA
      écrit, séparés par « : » (format de --input de Detekt), les fichiers Kotlin que la PR ajoute,
      modifie ou renomme, limités au périmètre du contrôle « Qualité du code » : les dossiers de
      kotlinSources dans build.gradle.kts (sources des modules ; jamais les scripts Gradle .kts que
      Detekt ne contrôle pas, ni third-party). Un chemin avec « : » ou un saut de ligne est écarté.

  calculer --base SHA --sortie FICHIER
      garde seulement les corrections qui portent sur ce que la PR a changé : tout docs/REGLAGES.md,
      et, dans un fichier Kotlin, chaque bloc corrigé qui touche une ligne ajoutée ou modifiée par la
      PR. Les défauts anciens (ligne de base de Detekt) ne sont jamais reformatés : un reformatage
      du dépôt entier réécrit des centaines de fichiers (piège noté dans docs/ROBOTS.md). Le
      correctif obtenu est vérifié (git apply --check sur la tête de la PR), puis écrit, avec son
      contexte habituel, dans FICHIER (vide s'il n'y a rien à corriger).

  publier --patch FICHIER --pr N --sha SHA
      poste ou met à jour UN commentaire sur la PR (repéré par MARQUE) avec le correctif et la
      commande pour l'appliquer. Plus rien à corriger : le commentaire le dit (rien n'est effacé).
      Aucun robot ne pousse de code (choix du 22 déc.) : le fil de la PR applique le correctif.

Le correctif vient du code de la PR : il est mis dans un bloc de code (aucune mention ni lien actif)
et tronqué au-delà de MAX_COMMENTAIRE caractères.
"""
import collections
import importlib.util
import os
import re
import subprocess
import sys

ICI = os.path.dirname(os.path.abspath(__file__))
_spec = importlib.util.spec_from_file_location("verdict", os.path.join(ICI, "verdict.py"))
verdict = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(verdict)

MARQUE = "<!-- forme -->"
AUTEUR = "github-actions[bot]"
DOCS_GENERES = ("docs/REGLAGES.md",)
MAX_COMMENTAIRE = 60000
ENTETE = re.compile(r"^@@ -(\d+)(?:,(\d+))? \+(\d+)(?:,(\d+))? @@")


PERIMETRE = re.compile(r'val kotlinSources = listOf\(([^)]*)\)\s*\.flatMap \{ m -> listOf\(([^)]*)\)')


def perimetre(build_gradle):
    """Préfixes « module/src/ensemble/kotlin/ » contrôlés par Detekt, lus dans kotlinSources de
    build.gradle.kts. Forme inconnue : ValueError (le robot s'arrête en rouge plutôt que de
    corriger hors du périmètre)."""
    m = PERIMETRE.search(build_gradle)
    if not m:
        raise ValueError("kotlinSources introuvable dans build.gradle.kts : périmètre de Detekt inconnu")
    modules = re.findall(r'"([^"]+)"', m.group(1))
    ensembles = re.findall(r'"([^"]+)"', m.group(2))
    if not modules or not ensembles:
        raise ValueError("kotlinSources vide dans build.gradle.kts")
    return tuple(f"{mod}/src/{ens}/kotlin/" for mod in modules for ens in ensembles)


def fichiers_kotlin(noms, prefixes):
    """Noms (sortie de git diff -z) gardés : .kt/.kts sous un préfixe du périmètre, sans « : » ni
    saut de ligne."""
    return [n for n in noms if n.endswith((".kt", ".kts")) and n.startswith(prefixes) and ":" not in n and "\n" not in n]


def git(*args, entree=None):
    # core.quotePath=false : un chemin non ASCII reste lisible (pas de « "b/\\303\\251.kt" »)
    return subprocess.run(["git", "-c", "core.quotePath=false", *args], input=entree, capture_output=True,
                          text=True, check=True).stdout


def decouper(diff):
    """Un diff unifié en fichiers : [(chemin, en_tete, [(ancien_debut, ancien_nb, nouveau_debut,
    nouveau_nb, lignes_du_bloc)])]. Chemin = côté nouveau (b/…)."""
    fichiers, courant, bloc = [], None, None
    for ligne in lignes_de(diff):
        if ligne.startswith("diff --git "):
            courant = {"chemin": None, "entete": [ligne], "blocs": []}
            fichiers.append(courant)
            bloc = None
        elif courant is None:
            continue
        elif bloc is None and not ligne.startswith("@@"):
            courant["entete"].append(ligne)
            if ligne.startswith("+++ "):
                # git termine par une tabulation le chemin qui contient une espace
                chemin = ligne[4:].rstrip("\n").rstrip("\t")
                courant["chemin"] = chemin[2:] if chemin.startswith("b/") else chemin
        elif ligne.startswith("@@"):
            m = ENTETE.match(ligne)
            if m is None:  # en-tête illisible : le fichier entier est écarté
                courant["chemin"], bloc = None, None
                continue
            a, na, n, nn = int(m.group(1)), int(m.group(2) or 1), int(m.group(3)), int(m.group(4) or 1)
            bloc = [a, na, n, nn, [ligne]]
            courant["blocs"].append(bloc)
        elif bloc is not None:
            bloc[4].append(ligne)
    return [(f["chemin"], f["entete"], [tuple(b) for b in f["blocs"]]) for f in fichiers if f["chemin"]]


def lignes_de(texte):
    """Lignes avec leur fin, coupées sur « \\n » seulement, comme git (str.splitlines coupe aussi
    sur \\x0c, \\x85, U+2028…, ce qui décalerait les numéros de ligne)."""
    morceaux = texte.split("\n")
    lignes = [m + "\n" for m in morceaux[:-1]]
    return lignes + ([morceaux[-1]] if morceaux[-1] else [])


def lignes_changees(diff_pr):
    """Lignes (côté nouveau) ajoutées ou modifiées par la PR, par fichier, depuis un diff -U0."""
    changees = {}
    for chemin, _, blocs in decouper(diff_pr):
        s = changees.setdefault(chemin, set())
        for _, _, debut, nb, _ in blocs:
            s.update(range(debut, debut + nb))
    return changees


def touche(bloc, changees):
    """Un bloc de correction (diff -U0 de la tête vers le corrigé : côté ancien = tête de la PR)
    touche-t-il une ligne changée par la PR ? Une insertion pure (0 ligne retirée) est jugée sur
    la ligne qui la précède et celle qui la suit."""
    debut, nb = bloc[0], bloc[1]
    lignes = range(debut, debut + nb) if nb else (debut, debut + 1)
    return any(n in changees for n in lignes)


def que_des_imports(bloc):
    """Bloc qui ne retire ou n'ajoute que des lignes d'import (ou vides)."""
    lignes = [l[1:].strip() for l in bloc[4][1:] if l[:1] in "+-"]
    return any(l.startswith("import ") for l in lignes) and all(l == "" or l.startswith("import ") for l in lignes)


def blocs_gardes(chemin, blocs, changees):
    """Les blocs d'un fichier que le robot propose (voir calculer)."""
    if chemin in DOCS_GENERES:
        return list(blocs)
    if not chemin.endswith((".kt", ".kts")):
        return []  # aucun autre fichier n'est corrigé par ce robot
    garde = [b for b in blocs if touche(b, changees.get(chemin, set()))]
    if any(que_des_imports(b) for b in garde):
        # imports remis en ordre : un import déplacé est un retrait ici et un ajout là, en deux
        # blocs ; les garder tous les deux, sinon l'import disparaît et le code ne compile plus
        garde = [b for b in blocs if b in garde or que_des_imports(b)]
    return garde


def appliquer(lignes, blocs):
    """Les blocs -U0 appliqués sur les lignes de la tête, d'après leurs numéros côté ancien, du bas
    vers le haut : un bloc écarté plus haut ne décale jamais un bloc gardé (git apply --unidiff-zero
    place une insertion d'après le côté nouveau, qui compte aussi les blocs écartés)."""
    lignes = list(lignes)
    for debut, nb, _, _, texte in sorted(blocs, key=lambda b: b[0], reverse=True):
        nouvelles, precedent = [], None
        for l in texte[1:]:
            if l.startswith("\\"):
                # « \ No newline at end of file » : la ligne qui précède n'a pas de saut de ligne
                if precedent == "+":
                    nouvelles[-1] = nouvelles[-1].rstrip("\n")
            elif l.startswith("+"):
                nouvelles.append(l[1:])
            precedent = l[:1]
        i = debut - 1 if nb else debut  # une insertion pure va APRÈS la ligne « debut »
        lignes[i:i + nb] = nouvelles
    return lignes


def signes(texte):
    """Le code sans sa forme : ni blancs, ni « ; », ni « , »."""
    return "".join(c for c in texte if not c.isspace() and c not in ";,")


def meme_code(avant, apres, ordre=True):
    """Vrai si seule la forme change : mêmes caractères (sans compter blancs, « ; » et « , »), dans
    le même ordre. Sans ordre (imports remis en ordre seulement), mêmes caractères en tout : une
    accolade déplacée garde le même compte mais change la portée du code (PR 250 et 256 :
    « val accept » passé dans le bloc précédent)."""
    if ordre:
        return signes(avant) == signes(apres)
    return collections.Counter(signes(avant)) == collections.Counter(signes(apres))


def meme_programme(avant, apres):
    """Vrai si le fichier entier ne change que de forme : hors imports, le même code dans le même
    ordre ; les imports, dans n'importe quel ordre. Dernier garde-fou après l'application des
    blocs gardés, qui sont jugés un par un."""
    def parts(texte):
        # imports : seulement l'en-tête du fichier (avant la première déclaration), jamais une
        # ligne « import » d'une chaîne multiligne
        lignes, entete = texte.splitlines(), 0
        for i, l in enumerate(lignes):
            t = l.strip()
            if t and not t.startswith(("import ", "package ", "@file:", "//", "/*", "*")):
                break
            entete = i + 1
        imports = sorted(signes(l) for l in lignes[:entete] if l.strip().startswith("import "))
        reste = [l for l in lignes[:entete] if not l.strip().startswith("import ")] + lignes[entete:]
        return imports, signes("\n".join(reste))
    return parts(avant) == parts(apres)


def cote(bloc, signe):
    return "".join(l[1:] for l in bloc[4][1:] if l.startswith(signe))


def forme_seulement(blocs):
    """Les blocs qui ne changent que la forme, jugés un par un (un bloc qui réécrit du code, comme
    « { return x } » en « = x », est écarté seul, le reste du fichier reste proposé). Les blocs
    d'imports sont jugés ensemble : un import déplacé est retiré dans l'un, ajouté dans l'autre."""
    imports = [b for b in blocs if que_des_imports(b)]
    garde = [b for b in blocs if b not in imports and meme_code(cote(b, "-"), cote(b, "+"))]
    if imports and meme_code("".join(cote(b, "-") for b in imports), "".join(cote(b, "+") for b in imports), ordre=False):
        garde += imports
    return garde


def filtrer(diff_correction, changees, lire_tete):
    """{chemin: contenu proposé} : pour chaque fichier, les blocs gardés appliqués sur la tête."""
    proposes = {}
    for chemin, _, blocs in decouper(diff_correction):
        garde = blocs_gardes(chemin, blocs, changees)
        if not garde:
            continue
        if chemin not in DOCS_GENERES:
            nb = len(garde)
            garde = forme_seulement(garde)
            if len(garde) < nb:
                print("::warning::%s : %d bloc(s) écarté(s), ils ne changent pas que la forme" % (chemin, nb - len(garde)))
        if not garde:
            continue
        avant = lire_tete(chemin)
        apres = "".join(appliquer(lignes_de(avant), garde))
        if chemin not in DOCS_GENERES and not meme_programme(avant, apres):
            print("::warning::%s : correctif écarté, il changerait le code et pas seulement sa forme" % chemin)
            continue
        if apres != avant:
            proposes[chemin] = apres
    return proposes


def calculer(base, chemin_sortie):
    changees = lignes_changees(git("diff", "-U0", "--no-color", "--no-ext-diff", base + "...HEAD"))
    correction = git("diff", "-U0", "--no-color", "--no-ext-diff")
    git("checkout", "--", ".")  # retour à la tête de la PR

    def lire_tete(chemin):
        with open(chemin, encoding="utf-8", newline="") as fh:
            return fh.read()

    proposes = filtrer(correction, changees, lire_tete)
    texte = ""
    if proposes:
        for chemin, contenu in proposes.items():
            with open(chemin, "w", encoding="utf-8", newline="") as fh:
                fh.write(contenu)
        texte = git("diff", "--no-color", "--no-ext-diff")
        git("checkout", "--", ".")
        git("apply", "--check", "-", entree=texte)
    with open(chemin_sortie, "w", encoding="utf-8") as fh:
        fh.write(texte)
    nb = len(decouper(texte))
    print("Corrections de forme : %s." % ("%d fichier(s)" % nb if nb else "rien à corriger"))
    return 0


def bloc_code(texte):
    """Bloc ```diff qui ne peut pas être refermé par le texte lui-même."""
    clotures = re.findall(r"`{3,}", texte)
    barrieres = "`" * max([3] + [len(c) + 1 for c in clotures])
    return "%sdiff\n%s%s%s" % (barrieres, texte, "" if texte.endswith("\n") else "\n", barrieres)


def nom_sur(chemin):
    """Nom de fichier affiché hors du bloc de code : il vient de la PR, rien ne doit en sortir
    (accent grave, balise, mention)."""
    return "".join(c if c.isalnum() or c in "._/+-" else "?" for c in chemin)[:200]


def corps(patch, sha):
    if not patch:
        return "\n".join([MARQUE, "### Forme : plus rien à corriger sur `%s`" % sha[:10], "",
                          "Les réglages documentés et le style ktlint des lignes de cette PR sont à jour."])
    fichiers = [nom_sur(c) for c, _, _ in decouper(patch)]
    t = [MARQUE, "### Corrections de forme pour `%s`" % sha[:10], "",
         "Forme seulement (réglages documentés, style ktlint des lignes que la PR change) : aucun comportement "
         "ne change. Fichiers : %s." % ", ".join("`%s`" % f for f in fichiers), "",
         "Pour l'appliquer : enregistrer le bloc ci-dessous dans `forme.patch` à la racine du dépôt, puis "
         "`git apply forme.patch`, et pousser.", ""]
    bloc = bloc_code(patch)
    reste = MAX_COMMENTAIRE - len("\n".join(t)) - 200
    if len(bloc) > reste:
        t.append("Correctif trop long pour un commentaire (%d caractères) : le relancer en local avec "
                 "`python3 .github/scripts/reglages.py --ecrire` et Detekt `--auto-correct` sur ces fichiers." % len(patch))
    else:
        t.append(bloc)
    return "\n".join(t)


def commentaire_existant(depot, pr):
    page = 1
    while True:
        lot = verdict.api("GET", "repos/%s/issues/%s/comments?per_page=100&page=%d" % (depot, pr, page))
        for c in lot:
            # au début seulement : le texte de la PR, dans le corps, pourrait contenir la marque
            if (c.get("body") or "").startswith(MARQUE) and c.get("user", {}).get("login") == AUTEUR:
                return c
        if len(lot) < 100:
            return None
        page += 1


def publier(depot, pr, sha, chemin_patch):
    with open(chemin_patch, encoding="utf-8") as fh:
        patch = fh.read()
    if verdict.api("GET", "repos/%s/pulls/%s" % (depot, pr)).get("head", {}).get("sha") != sha:
        print("PR %s : un commit plus récent est arrivé, son propre passage publiera." % pr)
        return 0
    ancien = commentaire_existant(depot, pr)
    if not patch and ancien is None:
        print("PR %s : rien à corriger." % pr)
        return 0
    texte = corps(patch, sha)
    if ancien is None:
        verdict.api("POST", "repos/%s/issues/%s/comments" % (depot, pr), {"body": texte})
    elif ancien["body"] != texte:
        verdict.api("PATCH", "repos/%s/issues/comments/%s" % (depot, ancien["id"]), {"body": texte})
    print("PR %s : %s." % (pr, "correctif de forme publié" if patch else "plus rien à corriger"))
    return 0


def principal(argv):
    if len(argv) >= 1 and argv[0] == "fichiers":
        opts = dict(zip(argv[1::2], argv[2::2]))
        with open("build.gradle.kts", encoding="utf-8") as fh:
            prefixes = perimetre(fh.read())
        noms = git("diff", "--name-only", "-z", "--diff-filter=AMR", "%s...HEAD" % opts["--base"]).split("\0")
        print(":".join(fichiers_kotlin([n for n in noms if n], prefixes)))
        return 0
    if len(argv) >= 1 and argv[0] == "calculer":
        opts = dict(zip(argv[1::2], argv[2::2]))
        return calculer(opts["--base"], opts["--sortie"])
    if len(argv) >= 1 and argv[0] == "publier":
        opts = dict(zip(argv[1::2], argv[2::2]))
        return publier(os.environ["DEPOT"], opts["--pr"], opts["--sha"], opts["--patch"])
    print(__doc__)
    return 2


if __name__ == "__main__":
    sys.exit(principal(sys.argv[1:]))
