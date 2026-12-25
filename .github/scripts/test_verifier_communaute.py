#!/usr/bin/env python3
"""Tests de verifier-communaute.py (cahier DOC, lot 5) : un cas piège par contrôle, et le vrai dépôt.

Lancés par .github/workflows/origines.yml :  python3 -m unittest discover -s .github/scripts -p "test_*.py"
"""
import importlib.util
import io
import os
import shutil
import tempfile
import unittest

ICI = os.path.dirname(os.path.abspath(__file__))
RACINE = os.path.abspath(os.path.join(ICI, "..", ".."))


def charger():
    spec = importlib.util.spec_from_file_location("verifier_communaute", os.path.join(ICI, "verifier-communaute.py"))
    mod = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(mod)
    return mod


vc = charger()

# Fichiers du vrai dépôt copiés dans le dépôt factice : chaque test en casse un.
COPIES = [
    "README.md", "README.en.md", "SECURITY.md", "LICENSE",
    ".github/pull_request_template.md", ".github/FUNDING.yml", ".github/CONTRIBUTING.md",
    ".github/CODE_OF_CONDUCT.md", ".github/SUPPORT.md",
]
DOSSIERS = [".github/ISSUE_TEMPLATE", ".github/DISCUSSION_TEMPLATE", ".github/workflows", "docs"]


class DepotFactice(unittest.TestCase):
    def setUp(self):
        self.env_ci = os.environ.pop("GITHUB_ACTIONS", None)
        self.tmp = tempfile.TemporaryDirectory()
        self.r = self.tmp.name
        for f in COPIES:
            os.makedirs(os.path.dirname(os.path.join(self.r, f)) or self.r, exist_ok=True)
            shutil.copy(os.path.join(RACINE, f), os.path.join(self.r, f))
        for d in DOSSIERS:
            shutil.copytree(os.path.join(RACINE, d), os.path.join(self.r, d))
        # textes traduisibles minimaux : un module Android et un moteur
        self.ecrire("app/src/main/res/values/strings.xml", "<resources/>\n")
        self.ecrire("core/src/main/resources/fr/lillite/partage/core/i18n/messages.properties", "a=b\n")

    def tearDown(self):
        self.tmp.cleanup()
        if self.env_ci is not None:
            os.environ["GITHUB_ACTIONS"] = self.env_ci

    def ecrire(self, chemin, texte):
        p = os.path.join(self.r, chemin)
        os.makedirs(os.path.dirname(p), exist_ok=True)
        with open(p, "w", encoding="utf-8") as f:
            f.write(texte)

    def lire(self, chemin):
        with open(os.path.join(self.r, chemin), encoding="utf-8") as f:
            return f.read()

    def remplacer(self, chemin, avant, apres):
        texte = self.lire(chemin)
        self.assertIn(avant, texte, chemin)
        self.ecrire(chemin, texte.replace(avant, apres))

    def erreurs(self):
        sortie = io.StringIO()
        code = vc.verifier(self.r, sortie=sortie)
        return code, sortie.getvalue()


class TestDepotFactice(DepotFactice):
    def test_copie_du_depot_verte(self):
        code, sortie = self.erreurs()
        self.assertEqual(code, 0, sortie)

    def test_robot_non_decrit_bloque(self):
        self.ecrire(".github/workflows/nouveau-robot.yml", "name: Nouveau\non: push\n")
        code, sortie = self.erreurs()
        self.assertEqual(code, 1)
        self.assertIn("nouveau-robot.yml non décrit dans docs/ROBOTS.md", sortie)
        self.assertIn("nouveau-robot.yml non décrit dans docs/ROBOTS.en.md", sortie)

    def test_robot_ajoute_en_fin_de_tableau_bloque(self):
        for doc in ("docs/ROBOTS.md", "docs/ROBOTS.en.md"):
            texte = self.lire(doc)
            lignes = texte.splitlines()
            fichiers = vc.fichiers_du_tableau_des_robots(texte)
            debut = next(i for i, l in enumerate(lignes) if vc.TETE_TABLEAU_ROBOTS.match(l))
            fin = debut + 2 + len(fichiers)
            lignes.insert(fin, "| A | `aaa-robot.yml` | push | x |")
            self.ecrire(doc, "\n".join(lignes) + "\n")
        self.ecrire(".github/workflows/aaa-robot.yml", "name: A\non: push\n")
        code, sortie = self.erreurs()
        self.assertEqual(code, 1)
        self.assertIn("docs/ROBOTS.md : tableau « Les robots » pas rangé par nom de fichier : `aaa-robot.yml`", sortie)

    def test_robot_insere_a_sa_place_accepte(self):
        for doc in ("docs/ROBOTS.md", "docs/ROBOTS.en.md"):
            lignes = self.lire(doc).splitlines()
            debut = next(i for i, l in enumerate(lignes) if vc.TETE_TABLEAU_ROBOTS.match(l))
            lignes.insert(debut + 2, "| A | `aaa-robot.yml` | push | x |")
            self.ecrire(doc, "\n".join(lignes) + "\n")
        self.ecrire(".github/workflows/aaa-robot.yml", "name: A\non: push\n")
        code, sortie = self.erreurs()
        self.assertEqual(code, 0, sortie)

    def test_ordre_different_entre_francais_et_anglais_bloque(self):
        lignes = self.lire("docs/ROBOTS.en.md").splitlines()
        debut = next(i for i, l in enumerate(lignes) if vc.TETE_TABLEAU_ROBOTS.match(l))
        del lignes[debut + 2]
        self.ecrire("docs/ROBOTS.en.md", "\n".join(lignes) + "\n")
        code, sortie = self.erreurs()
        self.assertEqual(code, 1)
        self.assertIn("ne décrivent pas les mêmes robots dans le même ordre (d'un seul côté :", sortie)

    def test_robot_decrit_deux_fois_bloque(self):
        lignes = self.lire("docs/ROBOTS.md").splitlines()
        debut = next(i for i, l in enumerate(lignes) if vc.TETE_TABLEAU_ROBOTS.match(l))
        lignes.insert(debut + 3, lignes[debut + 2])
        self.ecrire("docs/ROBOTS.md", "\n".join(lignes) + "\n")
        code, sortie = self.erreurs()
        self.assertEqual(code, 1)
        self.assertIn("robot décrit deux fois dans le tableau", sortie)

    def test_document_absent_de_l_index_bloque(self):
        self.ecrire("docs/NOUVEAU.md", "# Nouveau\n")
        self.ecrire("docs/NOUVEAU.en.md", "# New\n")
        code, sortie = self.erreurs()
        self.assertEqual(code, 1)
        self.assertIn("docs/NOUVEAU.md absent de l'index docs/README.md", sortie)
        self.assertIn("docs/NOUVEAU.en.md absent de l'index docs/README.en.md", sortie)

    def test_case_interdits_du_modele_de_pr_exigee(self):
        texte = self.lire(".github/pull_request_template.md")
        lignes = [l for l in texte.splitlines() if not (l.startswith("- [ ]") and "INTERDITS.md" in l)]
        self.ecrire(".github/pull_request_template.md", "\n".join(lignes) + "\n")
        code, sortie = self.erreurs()
        self.assertEqual(code, 1)
        self.assertIn("ne cite « INTERDITS.md »", sortie)

    def test_rubrique_du_modele_de_pr_gardee(self):
        self.remplacer(".github/pull_request_template.md", "## À savoir", "## Autre")
        code, sortie = self.erreurs()
        self.assertEqual(code, 1)
        self.assertIn("Rubrique « ## À savoir » absente", sortie)

    def test_ticket_libre_refuse(self):
        self.remplacer(".github/ISSUE_TEMPLATE/config.yml", "blank_issues_enabled: false", "blank_issues_enabled: true")
        code, sortie = self.erreurs()
        self.assertEqual(code, 1)
        self.assertIn("blank_issues_enabled doit être false", sortie)

    def test_lien_securite_du_choix_du_ticket_exige(self):
        self.remplacer(".github/ISSUE_TEMPLATE/config.yml", "/security/advisories/new", "/issues")
        code, sortie = self.erreurs()
        self.assertEqual(code, 1)
        self.assertIn("signalement privé des failles absent", sortie)

    def test_case_de_confidentialite_obligatoire(self):
        texte = self.lire(".github/ISSUE_TEMPLATE/2-bug.yml")
        self.ecrire(".github/ISSUE_TEMPLATE/2-bug.yml", texte.split("  - type: checkboxes")[0])
        code, sortie = self.erreurs()
        self.assertEqual(code, 1)
        self.assertIn("2-bug.yml : case de confidentialité obligatoire absente", sortie)

    def test_case_facultative_ne_suffit_pas(self):
        self.remplacer(".github/DISCUSSION_TEMPLATE/q-a.yml", "required: true", "required: false")
        code, sortie = self.erreurs()
        self.assertEqual(code, 1)
        self.assertIn("q-a.yml : case de confidentialité obligatoire absente", sortie)

    def test_options_entre_crochets_refusees(self):
        self.remplacer(".github/ISSUE_TEMPLATE/1-plantage.yml", "      options:\n        - À chaque fois\n        - Souvent\n        - Une seule fois\n",
                       "      options: [À chaque fois, Souvent, Une seule fois]\n")
        code, sortie = self.erreurs()
        self.assertEqual(code, 1)
        self.assertIn("1-plantage.yml : options en liste à tirets seulement", sortie)

    def test_categorie_de_discussion_inconnue(self):
        shutil.copy(os.path.join(self.r, ".github/DISCUSSION_TEMPLATE/ideas.yml"), os.path.join(self.r, ".github/DISCUSSION_TEMPLATE/idees.yml"))
        code, sortie = self.erreurs()
        self.assertEqual(code, 1)
        self.assertIn("idees.yml : aucune catégorie de Discussions « idees »", sortie)

    def test_readme_lien_casse_et_renvoi(self):
        self.remplacer("README.md", "(README.en.md)", "(LISEZMOI.en.md)")
        code, sortie = self.erreurs()
        self.assertEqual(code, 1)
        self.assertIn("README.md ne renvoie pas à README.en.md", sortie)
        self.assertIn("README.md : lien vers LISEZMOI.en.md, fichier absent du dépôt", sortie)

    def test_readme_garde_le_badge_scorecard(self):
        self.remplacer("README.en.md", "api.scorecard.dev/projects/github.com/", "example.invalid/")
        code, sortie = self.erreurs()
        self.assertEqual(code, 1)
        self.assertIn("README.en.md : badge OpenSSF Scorecard absent", sortie)

    def test_fichier_de_communaute_manquant(self):
        os.remove(os.path.join(self.r, ".github/CODE_OF_CONDUCT.md"))
        code, sortie = self.erreurs()
        self.assertEqual(code, 1)
        self.assertIn(".github/CODE_OF_CONDUCT.md manquant", sortie)

    def test_delai_de_reponse_de_securite_exige(self):
        texte = self.lire("SECURITY.md").replace("14 jours", "quelques jours").replace("14 days", "a few days")
        self.ecrire("SECURITY.md", texte)
        code, sortie = self.erreurs()
        self.assertEqual(code, 1)
        self.assertIn("délai de première réponse (14 jours) absent", sortie)

    def test_plateforme_de_soutien_inconnue(self):
        self.ecrire(".github/FUNDING.yml", "# commentaire\ngithub: [quelquun]\nmaplateforme: moi\n")
        code, sortie = self.erreurs()
        self.assertEqual(code, 1)
        self.assertIn("plateforme « maplateforme » inconnue", sortie)
        self.assertNotIn("« github »", sortie)

    def test_funding_tout_en_commentaire_accepte(self):
        self.assertEqual(vc.financement_inconnu(self.r), [])

    def test_module_traduisible_non_cite(self):
        self.ecrire("net-dc/src/main/resources/fr/lillite/partage/dc/i18n/messages.properties", "a=b\n")
        self.ecrire("net-dc/src/main/res/values/strings_dc.xml", "<resources/>\n")
        self.assertEqual(vc.modules_traduisibles(self.r), ["app", "core", "net-dc"])
        code, sortie = self.erreurs()
        self.assertEqual(code, 1)
        self.assertIn("docs/TRADUIRE.md : le module net-dc a des textes à traduire", sortie)
        self.assertIn("docs/TRADUIRE.en.md : le module net-dc a des textes à traduire", sortie)

    def test_textes_de_test_ignores(self):
        self.ecrire("net-dc/src/test/resources/fr/lillite/partage/dc/i18n/messages.properties", "a=b\n")
        self.assertNotIn("net-dc", vc.modules_traduisibles(self.r))

    def test_critere_openssf_sans_reponse(self):
        texte = self.lire("docs/OPENSSF.md")
        lignes = [l for l in texte.splitlines() if not l.startswith("| `crypto_random` |")]
        self.ecrire("docs/OPENSSF.md", "\n".join(lignes) + "\n")
        code, sortie = self.erreurs()
        self.assertEqual(code, 1)
        self.assertIn("docs/OPENSSF.md : critère OpenSSF « crypto_random » sans réponse", sortie)

    def test_robot_cite_hors_du_tableau_ne_suffit_pas(self):
        texte = self.lire("docs/ROBOTS.en.md")
        lignes = [l for l in texte.splitlines() if "`etiquettes.yml`" not in l]
        self.ecrire("docs/ROBOTS.en.md", "\n".join(lignes) + "\nSee also `etiquettes.yml`.\n")
        code, sortie = self.erreurs()
        self.assertEqual(code, 1)
        self.assertIn("etiquettes.yml non décrit dans docs/ROBOTS.en.md", sortie)
        self.assertNotIn("etiquettes.yml non décrit dans docs/ROBOTS.md ", sortie + " ")

    def test_lien_discussions_du_choix_du_ticket_exige(self):
        texte = self.lire(".github/ISSUE_TEMPLATE/config.yml").replace("/discussions", "/wiki")
        self.ecrire(".github/ISSUE_TEMPLATE/config.yml", texte)
        code, sortie = self.erreurs()
        self.assertEqual(code, 1)
        self.assertIn("lien vers les Discussions absent", sortie)

    def test_cases_rien_retire_et_tracker_prive_exigees(self):
        texte = self.lire(".github/pull_request_template.md")
        lignes = [l for l in texte.splitlines() if not (l.startswith("- [ ]") and ("retiré" in l or "tracker privé" in l))]
        self.ecrire(".github/pull_request_template.md", "\n".join(lignes) + "\n")
        code, sortie = self.erreurs()
        self.assertEqual(code, 1)
        self.assertIn("ne cite « retiré »", sortie)
        self.assertIn("ne cite « tracker privé »", sortie)

    def test_fichier_de_communaute_sans_renvoi(self):
        self.remplacer(".github/CONTRIBUTING.md", "docs/CONTRIBUER.md", "docs/AUTRE.md")
        code, sortie = self.erreurs()
        self.assertEqual(code, 1)
        self.assertIn(".github/CONTRIBUTING.md ne cite pas docs/CONTRIBUER.md", sortie)

    def test_formulaire_sans_body(self):
        self.ecrire(".github/ISSUE_TEMPLATE/9-vide.yml", "name: Vide\ndescription: x\n")
        code, sortie = self.erreurs()
        self.assertEqual(code, 1)
        self.assertIn("9-vide.yml : pas de rubrique body", sortie)

    def test_formulaire_yaml_refuse(self):
        shutil.copy(os.path.join(self.r, ".github/ISSUE_TEMPLATE/3-idee.yml"), os.path.join(self.r, ".github/ISSUE_TEMPLATE/9-idee.yaml"))
        code, sortie = self.erreurs()
        self.assertEqual(code, 1)
        self.assertIn("9-idee.yaml : extension .yaml", sortie)

    @unittest.skipIf(vc.yaml is None, "PyYAML absent")
    def test_yaml_invalide_bloque(self):
        self.ecrire(".github/ISSUE_TEMPLATE/9-casse.yml", self.lire(".github/ISSUE_TEMPLATE/3-idee.yml") + "  - type: [\n")
        code, sortie = self.erreurs()
        self.assertEqual(code, 1)
        self.assertIn("9-casse.yml : YAML invalide", sortie)

    def test_case_anglaise_et_required_plus_bas_acceptees(self):
        self.ecrire(".github/DISCUSSION_TEMPLATE/general.yml", """body:
  - type: checkboxes
    id: rules
    attributes:
      label: Rules
      options:
        - label: >
            I named no private tracker.
          required: true
""")
        self.assertEqual(vc.formulaires_incomplets(self.r), [])

    def test_required_d_une_autre_option_ne_compte_pas(self):
        self.ecrire(".github/DISCUSSION_TEMPLATE/general.yml", """body:
  - type: checkboxes
    id: regles
    attributes:
      label: Règles
      options:
        - label: Aucun tracker privé.
        - label: J'accepte.
          required: true
""")
        self.assertIn("general.yml : case de confidentialité", "".join(vc.formulaires_incomplets(self.r)))

    def test_funding_liste_en_bloc_acceptee(self):
        self.ecrire(".github/FUNDING.yml", "custom:\n  - https://example.org/don\n  - https://example.org/autre\n")
        self.assertEqual(vc.financement_inconnu(self.r), [])

    def test_lien_avec_ancre_et_casse(self):
        self.remplacer("README.md", "(docs/DEMARRER.md)", "(docs/DEMARRER.md#1-installer)")
        self.assertEqual(vc.readme_incomplet(self.r), [])
        self.remplacer("README.md", "(docs/DEMARRER.md#1-installer)", "(docs/demarrer.md)")
        self.assertIn("README.md : lien vers docs/demarrer.md, fichier absent du dépôt", vc.readme_incomplet(self.r))

    def test_liens_des_fichiers_de_github_verifies(self):
        self.remplacer(".github/SUPPORT.md", "(../docs/DEMARRER.md)", "(../docs/ABSENT.md)")
        self.assertIn(".github/SUPPORT.md : lien vers ../docs/ABSENT.md, fichier absent du dépôt", vc.readme_incomplet(self.r))

    def test_annotations_en_ci(self):
        os.remove(os.path.join(self.r, ".github/SUPPORT.md"))
        os.environ["GITHUB_ACTIONS"] = "true"
        try:
            _, sortie = self.erreurs()
        finally:
            del os.environ["GITHUB_ACTIONS"]
        self.assertIn("::error::.github/SUPPORT.md manquant", sortie)


class TestListes(unittest.TestCase):
    def test_soixante_sept_criteres_sans_doublon(self):
        self.assertEqual(len(vc.CRITERES_OPENSSF), 67)
        self.assertEqual(len(set(vc.CRITERES_OPENSSF)), 67)

    def test_polls_sans_formulaire(self):
        self.assertNotIn("polls", vc.CATEGORIES_DISCUSSIONS)


class TestVraiDepot(unittest.TestCase):
    def test_communaute(self):
        sortie = io.StringIO()
        self.assertEqual(vc.verifier(RACINE, sortie=sortie), 0, sortie.getvalue())

    def test_robot_lance_le_controle(self):
        with open(os.path.join(RACINE, ".github", "workflows", "origines.yml"), encoding="utf-8") as f:
            self.assertIn("python3 .github/scripts/verifier-communaute.py", f.read())


if __name__ == "__main__":
    unittest.main()
