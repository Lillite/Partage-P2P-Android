#!/usr/bin/env python3
"""Fichiers de la communauté et présentation du dépôt (cahier DOC, lot 5).

Vérifie, sans dépendance extérieure (pas de PyYAML : les formulaires sont lus comme du texte) :
  - chaque robot de .github/workflows/ est décrit dans docs/ROBOTS.md et docs/ROBOTS.en.md ;
  - le tableau « Les robots » est rangé par nom de fichier, une ligne par fichier, dans le même ordre
    en français et en anglais (une PR qui ajoute un robot l'insère à sa place, pas en fin de
    tableau : deux PR parallèles ne se disputent plus la même dernière ligne) ;
  - chaque document de docs/ figure dans l'index docs/README.md (et sa version anglaise dans
    docs/README.en.md) ;
  - le modèle de pull request garde ses rubriques et ses cases obligatoires (INTERDITS.md, rien
    retiré, rien de privé) ;
  - le choix du ticket : ticket libre coupé, signalement privé des failles et Discussions proposés ;
  - chaque formulaire de ticket et de discussion a sa case de confidentialité obligatoire, des
    options en liste à tirets, et chaque formulaire de discussion vise une catégorie que GitHub crée ;
  - README.md et README.en.md se citent l'un l'autre, gardent le badge Scorecard, et leurs liens
    relatifs mènent à un fichier du dépôt ;
  - CONTRIBUTING, CODE_OF_CONDUCT, SUPPORT et SECURITY existent et renvoient à la documentation ;
  - FUNDING.yml n'active que des plateformes connues de GitHub ;
  - TRADUIRE.md (et .en.md) cite chaque module qui a des textes traduisibles ;
  - OPENSSF.md (et .en.md) répond à chaque critère du niveau « passing » d'OpenSSF Best Practices.

Lancé par .github/workflows/origines.yml ; tests : test_verifier_communaute.py.
"""
import os
import re
import sys

ROBOTS = ("docs/ROBOTS.md", "docs/ROBOTS.en.md")
MODELE_PR = ".github/pull_request_template.md"
FORMULAIRES = ".github/ISSUE_TEMPLATE"
DISCUSSIONS = ".github/DISCUSSION_TEMPLATE"
# Catégories créées par GitHub à l'activation des Discussions, par identifiant (nom du fichier du
# formulaire). « polls » n'accepte pas de formulaire.
CATEGORIES_DISCUSSIONS = {"announcements", "general", "ideas", "q-a", "show-and-tell"}
RUBRIQUES_PR = ("## Ce qui change", "## Comment c'est vérifié", "## Captures d'écran",
                "## Documentation mise à jour", "## Règles (obligatoire)", "## À savoir")
# Mots qui doivent figurer dans une case de la rubrique « Règles » du modèle de PR.
CASES_PR = ("INTERDITS.md", "retiré", "tracker privé")
# Une case de confidentialité : une option de cases à cocher qui nomme les trackers privés
# (français ou anglais) et porte « required: true » avant l'option suivante.
OPTION = re.compile(r"^(\s*)-\s+label:", re.M)
CONFIDENTIALITE = re.compile(r"tracker privé|private tracker", re.I)
FICHIERS_COMMUNAUTE = {
    ".github/CONTRIBUTING.md": "docs/CONTRIBUER.md",
    ".github/CODE_OF_CONDUCT.md": "docs/COMMUNAUTE.md",
    ".github/SUPPORT.md": "docs/DEMARRER.md",
    "SECURITY.md": "security/advisories/new",
}
# Clés du format FUNDING.yml de GitHub.
PLATEFORMES = {"github", "patreon", "open_collective", "ko_fi", "tidelift", "community_bridge",
               "liberapay", "issuehunt", "lfx_crowdfunding", "polar", "buy_me_a_coffee",
               "thanks_dev", "custom"}
# Niveau « passing » d'OpenSSF Best Practices (criteria.yml du projet best-practices-badge, niveau 0,
# critères ni retirés ni futurs) : 67 critères.
CRITERES_OPENSSF = (
    "description_good", "interact", "contribution", "contribution_requirements", "floss_license",
    "floss_license_osi", "license_location", "documentation_basics", "documentation_interface",
    "sites_https", "discussion", "english", "maintained", "repo_public", "repo_track",
    "repo_interim", "repo_distributed", "version_unique", "version_semver", "version_tags",
    "release_notes", "release_notes_vulns", "report_process", "report_tracker",
    "report_responses", "enhancement_responses", "report_archive", "vulnerability_report_process",
    "vulnerability_report_private", "vulnerability_report_response", "build", "build_common_tools",
    "build_floss_tools", "test", "test_invocation", "test_most", "test_continuous_integration",
    "test_policy", "tests_are_added", "tests_documented_added", "warnings", "warnings_fixed",
    "warnings_strict", "know_secure_design", "know_common_errors", "crypto_published",
    "crypto_call", "crypto_floss", "crypto_keylength", "crypto_working", "crypto_weaknesses",
    "crypto_pfs", "crypto_password_storage", "crypto_random", "delivery_mitm", "delivery_unsigned",
    "vulnerabilities_fixed_60_days", "vulnerabilities_critical_fixed", "no_leaked_credentials",
    "static_analysis", "static_analysis_common_vulnerabilities", "static_analysis_fixed",
    "static_analysis_often", "dynamic_analysis", "dynamic_analysis_unsafe",
    "dynamic_analysis_enable_assertions", "dynamic_analysis_fixed",
)
EXCLUS = {".git", "build", ".gradle", "node_modules", ".idea", "work", "out"}
LIEN = re.compile(r"\]\(\s*<?([^)\s>]+)>?(?:\s+\"[^\"]*\")?\s*\)|^\s{0,3}\[[^\]]+\]:\s*<?([^\s>]+)>?|href=\"([^\"]+)\"", re.M)
# Fichiers dont chaque lien relatif doit mener à un fichier du dépôt (casse comprise).
FICHIERS_A_LIENS = ("README.md", "README.en.md", "SECURITY.md", MODELE_PR, ".github/CONTRIBUTING.md",
                    ".github/CODE_OF_CONDUCT.md", ".github/SUPPORT.md")
try:  # PyYAML est présent sur les machines de GitHub ; sans lui, seuls les contrôles de texte tournent
    import yaml
except ImportError:  # pragma: no cover - dépend de la machine
    yaml = None


def lire(racine, chemin):
    p = os.path.join(racine, chemin)
    if not os.path.isfile(p):
        return None
    with open(p, encoding="utf-8") as f:
        return f.read()


def robots_non_decrits(racine):
    dossier = os.path.join(racine, ".github", "workflows")
    if not os.path.isdir(dossier):
        return []
    erreurs = []
    for doc in ROBOTS:
        texte = lire(racine, doc)
        if texte is None:
            erreurs.append("%s manquant" % doc)
            continue
        lignes = [l for l in texte.splitlines() if l.lstrip().startswith("|")]
        for f in sorted(os.listdir(dossier)):
            if f.endswith((".yml", ".yaml")) and not any("`%s`" % f in l for l in lignes):
                erreurs.append("Robot .github/workflows/%s non décrit dans %s (tableau « Les robots »)" % (f, doc))
    return erreurs


TETE_TABLEAU_ROBOTS = re.compile(r"^\| (?:Robot|Bot) \| (?:Fichier|File) \|")
FICHIER_ROBOT = re.compile(r"^\|[^|]*\| `([^`]+\.ya?ml)`")


def fichiers_du_tableau_des_robots(texte):
    """Fichiers de la 2e colonne du tableau « Les robots », dans l'ordre ; None sans tableau."""
    lignes = texte.splitlines()
    debut = next((i for i, l in enumerate(lignes) if TETE_TABLEAU_ROBOTS.match(l)), None)
    if debut is None:
        return None
    fichiers = []
    for ligne in lignes[debut + 2:]:
        if not ligne.startswith("|"):
            break
        m = FICHIER_ROBOT.match(ligne)
        fichiers.append(m.group(1) if m else "?")
    return fichiers


def tableau_des_robots_desordonne(racine):
    erreurs, ordres = [], {}
    for doc in ROBOTS:
        texte = lire(racine, doc)
        if texte is None:
            continue
        fichiers = fichiers_du_tableau_des_robots(texte)
        if fichiers is None:
            erreurs.append("%s : tableau « Les robots » (| Robot | Fichier | …) introuvable" % doc)
            continue
        ordres[doc] = fichiers
        if "?" in fichiers:
            erreurs.append("%s : une ligne du tableau « Les robots » n'a pas de fichier `….yml` en 2e colonne" % doc)
        doublons = sorted({f for f in fichiers if fichiers.count(f) > 1 and f != "?"})
        if doublons:
            erreurs.append("%s : robot décrit deux fois dans le tableau : %s" % (doc, ", ".join(doublons)))
        lus = [f for f in fichiers if f != "?"]
        rang = next((i for i in range(1, len(lus)) if lus[i - 1] > lus[i]), None)
        if rang is not None:
            erreurs.append("%s : tableau « Les robots » pas rangé par nom de fichier : `%s` doit venir avant `%s` "
                           "(insérer chaque robot à sa place)" % (doc, lus[rang], lus[rang - 1]))
    if len(ordres) == 2 and ordres[ROBOTS[0]] != ordres[ROBOTS[1]]:
        seuls = sorted(set(ordres[ROBOTS[0]]) ^ set(ordres[ROBOTS[1]]))
        erreurs.append("docs/ROBOTS.md et docs/ROBOTS.en.md ne décrivent pas les mêmes robots dans le même ordre"
                       + (" (d'un seul côté : %s)" % ", ".join(seuls) if seuls else ""))
    return erreurs


def index_incomplet(racine):
    docs = os.path.join(racine, "docs")
    fr, en = lire(racine, "docs/README.md"), lire(racine, "docs/README.en.md")
    if fr is None or en is None:
        return ["docs/README.md ou docs/README.en.md manquant"]
    erreurs = []
    for f in sorted(os.listdir(docs)):
        if not f.endswith(".md") or f.endswith(".en.md") or f == "README.md":
            continue
        if "(%s)" % f not in fr:
            erreurs.append("docs/%s absent de l'index docs/README.md" % f)
        anglais = f[:-3] + ".en.md"
        cible = anglais if os.path.isfile(os.path.join(docs, anglais)) else f
        if "(%s)" % cible not in en:
            erreurs.append("docs/%s absent de l'index docs/README.en.md" % cible)
    return erreurs


def modele_pr_incomplet(racine):
    texte = lire(racine, MODELE_PR)
    if texte is None:
        return ["%s manquant" % MODELE_PR]
    erreurs = ["Rubrique « %s » absente du modèle de PR" % r for r in RUBRIQUES_PR if r not in texte]
    regles = texte.split("## Règles (obligatoire)", 1)[-1].split("\n## ", 1)[0]
    cases = [l for l in regles.splitlines() if l.lstrip().startswith("- [ ]")]
    for mot in CASES_PR:
        if not any(mot in c for c in cases):
            erreurs.append("Modèle de PR : aucune case de la rubrique Règles ne cite « %s »" % mot)
    return erreurs


def choix_du_ticket_incomplet(racine):
    texte = lire(racine, os.path.join(FORMULAIRES, "config.yml"))
    if texte is None:
        return ["%s/config.yml manquant" % FORMULAIRES]
    erreurs = []
    if not re.search(r"^blank_issues_enabled:\s*false\s*$", texte, re.M):
        erreurs.append("config.yml : blank_issues_enabled doit être false (formulaires seulement)")
    if "/security/advisories/new" not in texte:
        erreurs.append("config.yml : lien du signalement privé des failles absent")
    if "/discussions" not in texte:
        erreurs.append("config.yml : lien vers les Discussions absent")
    return erreurs


def case_obligatoire(texte):
    """Vrai si une option de cases à cocher nomme les trackers privés et porte required: true."""
    debuts = [m.start() for m in OPTION.finditer(texte)] + [len(texte)]
    for a, b in zip(debuts, debuts[1:]):
        option = texte[a:b]
        option = re.split(r"\n\s*-\s+type:", option, maxsplit=1)[0]
        if CONFIDENTIALITE.search(option) and re.search(r"^\s+required:\s*true\s*$", option, re.M):
            return True
    return False


def formulaires_incomplets(racine):
    erreurs = []
    for dossier, discussion in ((FORMULAIRES, False), (DISCUSSIONS, True)):
        d = os.path.join(racine, dossier)
        if not os.path.isdir(d):
            erreurs.append("%s manquant" % dossier)
            continue
        for f in sorted(os.listdir(d)):
            if f.endswith(".yaml"):
                erreurs.append("%s/%s : extension .yaml, écrire .yml (même règle pour tous les formulaires)" % (dossier, f))
                continue
            if not f.endswith(".yml") or f == "config.yml":
                continue
            texte = lire(racine, os.path.join(dossier, f))
            nom = "%s/%s" % (dossier, f)
            if discussion and f[:-4] not in CATEGORIES_DISCUSSIONS:
                erreurs.append("%s : aucune catégorie de Discussions « %s » (catégories créées par GitHub : %s)"
                               % (nom, f[:-4], ", ".join(sorted(CATEGORIES_DISCUSSIONS))))
            if yaml is not None:
                try:
                    yaml.safe_load(texte)
                except yaml.YAMLError as e:
                    erreurs.append("%s : YAML invalide (%s)" % (nom, str(e).splitlines()[0]))
            if not re.search(r"^body:", texte, re.M):
                erreurs.append("%s : pas de rubrique body" % nom)
            if not case_obligatoire(texte):
                erreurs.append("%s : case de confidentialité obligatoire absente (tracker privé, passkey, adresse IP)" % nom)
            if re.search(r"options:\s*\[", texte):
                erreurs.append("%s : options en liste à tirets seulement (« [a, b] » coupe une option à la virgule)" % nom)
    return erreurs


def existe_casse_comprise(racine, chemin):
    """Comme os.path.exists, mais chaque élément du chemin doit avoir la même casse (Windows, macOS)."""
    courant = racine
    for morceau in os.path.normpath(chemin).replace(os.sep, "/").split("/"):
        if morceau in ("", "."):
            continue
        if morceau == "..":
            courant = os.path.dirname(courant)
            continue
        if not os.path.isdir(courant) or morceau not in os.listdir(courant):
            return False
        courant = os.path.join(courant, morceau)
    return True


def liens_casses(racine, fichier, texte):
    erreurs = []
    dossier = os.path.dirname(fichier)
    for groupes in LIEN.findall(texte):
        cible = next(g for g in groupes if g)
        if re.match(r"[a-zA-Z][a-zA-Z0-9+.-]*:|#", cible):
            continue
        chemin = cible.split("#", 1)[0]
        if chemin and not existe_casse_comprise(racine, os.path.join(dossier, chemin)):
            erreurs.append("%s : lien vers %s, fichier absent du dépôt" % (fichier, cible))
    return erreurs


def readme_incomplet(racine):
    erreurs = []
    for f, autre in (("README.md", "README.en.md"), ("README.en.md", "README.md")):
        texte = lire(racine, f)
        if texte is None:
            erreurs.append("%s manquant" % f)
            continue
        if "(%s)" % autre not in texte:
            erreurs.append("%s ne renvoie pas à %s" % (f, autre))
        if "api.scorecard.dev/projects/github.com/" not in texte:
            erreurs.append("%s : badge OpenSSF Scorecard absent" % f)
    for f in FICHIERS_A_LIENS:
        texte = lire(racine, f)
        if texte is not None:
            erreurs += liens_casses(racine, f, texte)
    return erreurs


def fichiers_communaute_incomplets(racine):
    erreurs = []
    for f, attendu in FICHIERS_COMMUNAUTE.items():
        texte = lire(racine, f)
        if texte is None:
            erreurs.append("%s manquant (reconnu par GitHub dans l'onglet Communauté)" % f)
        elif attendu not in texte:
            erreurs.append("%s ne cite pas %s" % (f, attendu))
    securite = lire(racine, "SECURITY.md") or ""
    if not re.search(r"\b14 (jours|days)\b", securite):
        erreurs.append("SECURITY.md : délai de première réponse (14 jours) absent")
    return erreurs


def financement_inconnu(racine):
    texte = lire(racine, ".github/FUNDING.yml")
    if texte is None:
        return [".github/FUNDING.yml manquant"]
    erreurs = []
    for ligne in texte.splitlines():
        # suite d'une liste en bloc (« custom: » puis « - https://… ») : pas une clé
        if ligne[:1].isspace() or ligne.lstrip().startswith("-"):
            continue
        ligne = ligne.split("#", 1)[0].strip()
        if not ligne:
            continue
        cle = ligne.partition(":")[0].strip()
        if cle not in PLATEFORMES:
            erreurs.append("FUNDING.yml : plateforme « %s » inconnue de GitHub" % cle)
    return erreurs


def modules_traduisibles(racine):
    """Modules (dossier de premier niveau) qui ont des textes de base à traduire."""
    modules = set()
    for dossier, sous, fichiers in os.walk(racine):
        sous[:] = [s for s in sous if s not in EXCLUS]
        rel = os.path.relpath(dossier, racine).replace(os.sep, "/")
        base = any(re.fullmatch(r"strings(_[a-z0-9_]+)?\.xml", f) for f in fichiers) and rel.endswith("/res/values")
        props = "messages.properties" in fichiers and rel.endswith("/i18n")
        if (base or props) and "/src/main/" in rel + "/":
            modules.add(rel.split("/", 1)[0])
    return sorted(modules)


def traduction_incomplete(racine):
    erreurs = []
    modules = modules_traduisibles(racine)
    for doc in ("docs/TRADUIRE.md", "docs/TRADUIRE.en.md"):
        texte = lire(racine, doc)
        if texte is None:
            erreurs.append("%s manquant" % doc)
            continue
        for m in modules:
            # le module doit être cité comme dossier : « app/src/… », « `core` », « extension-rar/… »
            if not re.search(r"(?<![\w/-])%s(?:/src/|`)" % re.escape(m), texte):
                erreurs.append("%s : le module %s a des textes à traduire mais n'est pas cité" % (doc, m))
    return erreurs


def openssf_incomplet(racine):
    erreurs = []
    for doc in ("docs/OPENSSF.md", "docs/OPENSSF.en.md"):
        texte = lire(racine, doc)
        if texte is None:
            erreurs.append("%s manquant" % doc)
            continue
        lignes = {m.group(1) for m in re.finditer(r"^\|\s*`([a-z0-9_]+)`\s*\|", texte, re.M)}
        for c in CRITERES_OPENSSF:
            if c not in lignes:
                erreurs.append("%s : critère OpenSSF « %s » sans réponse" % (doc, c))
    return erreurs


CONTROLES = (robots_non_decrits, tableau_des_robots_desordonne, index_incomplet, modele_pr_incomplet, choix_du_ticket_incomplet,
             formulaires_incomplets, readme_incomplet, fichiers_communaute_incomplets,
             financement_inconnu, traduction_incomplete, openssf_incomplet)


def verifier(racine, sortie=sys.stdout):
    erreurs = []
    for controle in CONTROLES:
        erreurs += controle(racine)
    for e in erreurs:
        print("::error::" + e if os.environ.get("GITHUB_ACTIONS") else e, file=sortie)
    if not erreurs:
        print("Fichiers de la communauté à jour : %d contrôles." % len(CONTROLES), file=sortie)
    return 1 if erreurs else 0


if __name__ == "__main__":
    sys.exit(verifier(os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))))
