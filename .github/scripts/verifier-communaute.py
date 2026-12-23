#!/usr/bin/env python3
"""Fichiers de la communauté et présentation du dépôt (cahier DOC, lot 5).

Vérifie, sans dépendance extérieure (pas de PyYAML : les formulaires sont lus comme du texte) :
  - chaque robot de .github/workflows/ est décrit dans docs/ROBOTS.md et docs/ROBOTS.en.md ;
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
# Une case de confidentialité : obligatoire et qui nomme les trackers privés.
CONFIDENTIALITE = re.compile(r"-\s+label:[^\n]*tracker privé[^\n]*\n\s+required:\s*true")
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
LIEN = re.compile(r"\]\(\s*<?([^)\s>]+)>?\s*\)")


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
        for f in sorted(os.listdir(dossier)):
            if f.endswith((".yml", ".yaml")) and "`%s`" % f not in texte:
                erreurs.append("Robot .github/workflows/%s non décrit dans %s (tableau « Les robots »)" % (f, doc))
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


def formulaires_incomplets(racine):
    erreurs = []
    for dossier, discussion in ((FORMULAIRES, False), (DISCUSSIONS, True)):
        d = os.path.join(racine, dossier)
        if not os.path.isdir(d):
            erreurs.append("%s manquant" % dossier)
            continue
        for f in sorted(os.listdir(d)):
            if not f.endswith(".yml") or f == "config.yml":
                continue
            texte = lire(racine, os.path.join(dossier, f))
            nom = "%s/%s" % (dossier, f)
            if discussion and f[:-4] not in CATEGORIES_DISCUSSIONS:
                erreurs.append("%s : aucune catégorie de Discussions « %s » (catégories créées par GitHub : %s)"
                               % (nom, f[:-4], ", ".join(sorted(CATEGORIES_DISCUSSIONS))))
            if not re.search(r"^body:", texte, re.M):
                erreurs.append("%s : pas de rubrique body" % nom)
            if not CONFIDENTIALITE.search(texte):
                erreurs.append("%s : case de confidentialité obligatoire absente (tracker privé, passkey, adresse IP)" % nom)
            if re.search(r"options:\s*\[", texte):
                erreurs.append("%s : options en liste à tirets seulement (« [a, b] » coupe une option à la virgule)" % nom)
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
        for cible in LIEN.findall(texte):
            if re.match(r"[a-zA-Z][a-zA-Z0-9+.-]*:|#", cible):
                continue
            chemin = cible.split("#", 1)[0]
            if chemin and not os.path.exists(os.path.join(racine, chemin)):
                erreurs.append("%s : lien vers %s, fichier absent du dépôt" % (f, cible))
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
    for doc in ("docs/TRADUIRE.md", "docs/TRADUIRE.en.md"):
        texte = lire(racine, doc)
        if texte is None:
            erreurs.append("%s manquant" % doc)
            continue
        for m in modules_traduisibles(racine):
            if not re.search(r"(?<![\w-])%s(?![\w-])" % re.escape(m), texte):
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


CONTROLES = (robots_non_decrits, index_incomplet, modele_pr_incomplet, choix_du_ticket_incomplet,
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
