#!/usr/bin/env python3
"""Tests du résumé des échecs posté sur la PR (resume-echecs.py), un test par règle du cahier."""
import importlib.util
import os
import unittest
from unittest import mock

ICI = os.path.dirname(os.path.abspath(__file__))
spec = importlib.util.spec_from_file_location("resume_echecs", os.path.join(ICI, "resume-echecs.py"))
re_ = importlib.util.module_from_spec(spec)
spec.loader.exec_module(re_)

JOURNAL = """2026-12-22T02:19:07.3395959Z > Task :core:test
2026-12-22T02:19:08.1000000Z CatalogTest > lit une liste FAILED
2026-12-22T02:19:08.2000000Z     java.lang.AssertionError: attendu 3, obtenu 2
2026-12-22T02:19:08.2000000Z     java.lang.AssertionError: attendu 3, obtenu 2
2026-12-22T02:19:09.0000000Z \x1b[31mFAILURE: Build failed with an exception.\x1b[0m
2026-12-22T02:19:09.1000000Z * What went wrong:
2026-12-22T02:19:10.0000000Z ##[error]Process completed with exit code 1.
2026-12-22T02:19:10.0000000Z rien d'utile ici
"""


def robot(nom="Compilation et tests", jobs=None):
    return {"nom": nom, "conclusion": "failure", "url": "https://github.com/o/d/actions/runs/1",
            "jobs": jobs if jobs is not None else [{"nom": "build", "url": "https://github.com/o/d/actions/runs/1/job/2",
                                                    "annotations": [], "lignes": re_.lignes_erreur(JOURNAL)}]}


class TestResumeEchecs(unittest.TestCase):
    def test_le_script_affiche_d_une_etape_n_est_pas_une_erreur(self):
        journal = ("2026-12-24T07:18:44.3400000Z ##[group]Run version=$(…)\n"
                   "2026-12-24T07:18:44.3466513Z \x1b[36;1mtest -n \"$v\" || { echo \"::error::ndkVersion absent\"; exit 1; }\x1b[0m\n"
                   "2026-12-24T07:18:44.3474385Z \x1b[36;1mecho \"::error::NDK $v impossible\"; exit 1\x1b[0m\n"
                   "2026-12-24T07:18:44.3500000Z ##[endgroup]\n"
                   "2026-12-24T07:37:30.5284630Z ##[error]The process '/usr/bin/sh' failed with exit code 1\n")
        self.assertEqual(re_.lignes_erreur(journal), ["##[error]The process '/usr/bin/sh' failed with exit code 1"])
        # sans horodatage aussi
        sans = "\n".join(l.split(" ", 1)[1] for l in journal.splitlines())
        self.assertEqual(re_.lignes_erreur(sans), ["##[error]The process '/usr/bin/sh' failed with exit code 1"])

    def test_une_erreur_en_cyan_hors_du_script_affiche_reste(self):
        # un outil qui colore lui-même son erreur en cyan, pendant l'étape : gardée
        journal = "##[group]Run ./gradlew\n\x1b[36;1m./gradlew build\x1b[0m\n##[endgroup]\n\x1b[36;1mError: disque plein\x1b[0m\n"
        self.assertEqual(re_.lignes_erreur(journal), ["Error: disque plein"])

    def test_lignes_d_erreur_dans_l_ordre_sans_doublon_ni_horodatage(self):
        l = re_.lignes_erreur(JOURNAL)
        self.assertEqual(l[0], "CatalogTest > lit une liste FAILED")
        self.assertEqual(l.count("java.lang.AssertionError: attendu 3, obtenu 2"), 1)
        self.assertIn("* What went wrong:", l)
        self.assertIn("##[error]Process completed with exit code 1.", l)
        self.assertNotIn("rien d'utile ici", l)
        self.assertFalse(any(x.startswith("2026-") for x in l))

    def test_couleurs_retirees(self):
        self.assertIn("FAILURE: Build failed with an exception.", re_.lignes_erreur(JOURNAL))

    def test_au_plus_douze_lignes(self):
        long = "\n".join(f"##[error]erreur {i}" for i in range(50))
        self.assertEqual(len(re_.lignes_erreur(long)), re_.MAX_LIGNES)

    def test_ligne_tronquee(self):
        self.assertEqual(len(re_.nettoyer("x" * 1000)), re_.MAX_LONGUEUR)

    def test_texte_du_journal_ne_peut_pas_fermer_le_bloc_de_code(self):
        # Le journal vient du code de la PR : ni ``` (sortie du bloc, liens, @mentions actives).
        l = re_.lignes_erreur("##[error]``` @quelquun [lien](https://exemple.invalid)")
        corps = re_.corps_echec("a" * 40, [robot(jobs=[{"nom": "j", "url": "u", "annotations": [], "lignes": l}])], "v")
        self.assertNotIn("```  @", corps)
        bloc = corps.split("```text", 1)[1].split("```", 1)[0]
        self.assertIn("@quelquun", bloc)  # reste dans le bloc de code : aucune mention envoyée

    def test_corps_d_echec_nomme_robot_job_lien_et_marque(self):
        corps = re_.corps_echec("0123456789abcdef", [robot()], "https://lien/verdict")
        self.assertTrue(corps.startswith(re_.MARQUE))
        self.assertIn("`0123456789`", corps)
        self.assertIn("**`Compilation et tests`** : `failure` ([exécution](https://github.com/o/d/actions/runs/1))", corps)
        self.assertIn("- `build` ([journal](https://github.com/o/d/actions/runs/1/job/2))", corps)
        self.assertIn("CatalogTest > lit une liste FAILED", corps)
        self.assertIn("scripts/resultats-ci.sh", corps)

    def test_robot_sans_job_lisible_le_dit(self):
        corps = re_.corps_echec("a" * 40, [robot(jobs=[])], "v")
        self.assertIn("aucun job en échec lisible", corps)

    def test_job_sans_ligne_reconnue_le_dit(self):
        corps = re_.corps_echec("a" * 40, [robot(jobs=[{"nom": "j", "url": "u", "annotations": [], "lignes": []}])], "v")
        self.assertIn("aucune ligne d'erreur reconnue", corps)

    def test_annotations_avant_les_lignes(self):
        j = {"nom": "j", "url": "u", "annotations": ["[a.kt:3] Detekt MagicNumber"], "lignes": ["##[error]x"]}
        corps = re_.corps_echec("a" * 40, [robot(jobs=[j])], "v")
        self.assertLess(corps.index("Detekt MagicNumber"), corps.index("##[error]x"))

    def test_jobs_au_dela_de_six_comptes(self):
        jobs = [{"nom": f"j{i}", "url": "u", "annotations": [], "lignes": []} for i in range(9)]
        corps = re_.corps_echec("a" * 40, [robot(jobs=jobs)], "v")
        self.assertIn("et 3 autre(s) job(s)", corps)
        self.assertNotIn("`j7`", corps)

    def test_vert_garde_le_dernier_resume_replie(self):
        ancien = re_.corps_echec("a" * 40, [robot()], "v")
        vert = re_.corps_vert("b" * 40, ancien)
        self.assertTrue(vert.startswith(re_.MARQUE))
        self.assertIn("Tous les robots sont verts sur `bbbbbbbbbb`", vert)
        self.assertIn("<details><summary>Dernier résumé d'échec</summary>", vert)
        self.assertIn("CatalogTest > lit une liste FAILED", vert)
        self.assertEqual(vert.count(re_.MARQUE), 1)

    def test_vert_deux_fois_ne_perd_pas_le_resume(self):
        vert = re_.corps_vert("b" * 40, re_.corps_echec("a" * 40, [robot()], "v"))
        encore = re_.corps_vert("c" * 40, vert)
        self.assertIn("CatalogTest > lit une liste FAILED", encore)

    def test_verdict_en_attente_ne_touche_a_rien(self):
        with mock.patch.dict(os.environ, {"DEPOT": "o/d", "SHA": "a" * 40, "ETAT": "pending", "GH_TOKEN": "x"}), \
                mock.patch.object(re_.verdict, "api") as api:
            self.assertEqual(re_.principal(), 0)
            api.assert_not_called()

    def _lancer(self, etat, commentaires, rouges=None, tete_a_l_ecriture="a" * 40):
        appels = []

        def api(methode, chemin, corps=None):
            appels.append((methode, chemin, corps))
            if chemin.endswith("/pulls"):
                return [{"number": 7, "state": "open", "head": {"sha": "a" * 40}}]
            if chemin == "repos/o/d/pulls/7":
                return {"head": {"sha": tete_a_l_ecriture}}
            if "/comments?" in chemin:
                return commentaires
            return {}
        env = {"DEPOT": "o/d", "SHA": "a" * 40, "ETAT": etat, "GH_TOKEN": "x"}
        with mock.patch.dict(os.environ, env), mock.patch.object(re_.verdict, "api", side_effect=api), \
                mock.patch.object(re_, "robots_rouges", return_value=rouges or [robot()]):
            re_.principal()
        return [a for a in appels if a[0] in ("POST", "PATCH")]

    def test_echec_cree_un_seul_commentaire(self):
        ecrits = self._lancer("failure", [])
        self.assertEqual(len(ecrits), 1)
        self.assertEqual(ecrits[0][:2], ("POST", "repos/o/d/issues/7/comments"))
        self.assertIn("Robots en échec", ecrits[0][2]["body"])

    def test_echec_suivant_met_a_jour_le_meme_commentaire(self):
        ancien = {"id": 99, "body": re_.MARQUE + "\n### Robots en échec sur `x`", "user": {"login": "github-actions[bot]", "type": "Bot"}}
        ecrits = self._lancer("failure", [ancien])
        self.assertEqual(ecrits[0][:2], ("PATCH", "repos/o/d/issues/comments/99"))

    def test_commentaire_d_une_personne_avec_la_marque_n_est_pas_repris(self):
        humain = {"id": 5, "body": re_.MARQUE, "user": {"login": "quelquun", "type": "User"}}
        ecrits = self._lancer("failure", [humain])
        self.assertEqual(ecrits[0][0], "POST")

    def test_vert_sans_echec_precedent_ne_poste_rien(self):
        self.assertEqual(self._lancer("success", []), [])

    def test_vert_apres_echec_met_a_jour(self):
        ancien = {"id": 99, "body": re_.corps_echec("a" * 40, [robot()], "v"), "user": {"login": "github-actions[bot]", "type": "Bot"}}
        ecrits = self._lancer("success", [ancien])
        self.assertEqual(ecrits[0][0], "PATCH")
        self.assertIn("Tous les robots sont verts", ecrits[0][2]["body"])

    def test_commentaire_d_un_autre_robot_avec_la_marque_n_est_pas_repris(self):
        autre = {"id": 6, "body": re_.MARQUE, "user": {"login": "autre-app[bot]", "type": "Bot"}}
        self.assertEqual(self._lancer("failure", [autre])[0][0], "POST")

    def test_nom_de_robot_ou_de_job_ne_peut_rien_injecter(self):
        # Une PR choisit les noms de ses workflows : lien, mention, image, HTML restent du code en ligne.
        piege = "R](https://piege.invalid) @x ![i](https://piege.invalid/i.png) <b>`x`</b>\nligne"
        corps = re_.corps_echec("a" * 40, [robot(nom=piege, jobs=[{"nom": piege, "url": "u", "annotations": [], "lignes": []}])], "v")
        for ligne in corps.splitlines():
            if "piege.invalid" in ligne:
                self.assertRegex(ligne, r"^(\*\*|- )`[^`]*piege\.invalid[^`]*`")
        self.assertNotIn("\nligne", corps.replace("\nligne`", ""))

    def test_retour_chariot_au_milieu_ne_sort_pas_du_bloc(self):
        l = re_.lignes_erreur("##[error]debut\r```\r[lien](https://piege.invalid)")
        self.assertEqual(len(l), 1)
        self.assertNotIn("\r", l[0])
        self.assertNotIn("```", l[0])
        corps = re_.corps_echec("a" * 40, [robot(jobs=[{"nom": "j", "url": "u", "annotations": ["a\rb"], "lignes": l}])], "v")
        bloc = corps.split("```text", 1)[1].split("```", 1)[0]
        dehors = corps.replace(bloc, "")
        self.assertNotIn("piege.invalid", dehors)
        self.assertTrue(all(x.startswith("  ") for x in bloc.strip("\n").splitlines()))

    def test_caracteres_bidirectionnels_et_invisibles_neutralises(self):
        for c in ("\u202e", "\u2066", "\u200b", "\u200f", "\ufeff", "\u061c", "\x85", "\u2028"):
            self.assertNotIn(c, re_.nom_sur("a" + c + "b"))
            self.assertNotIn(c, re_.nettoyer("##[error]a" + c + "b"))
        self.assertEqual(re_.nom_sur("évènement à 100 %"), "`évènement à 100 %`")  # le reste est gardé

    def test_ancien_commit_plus_lent_n_ecrase_pas_le_nouveau_resume(self):
        ecrits = self._lancer("failure", [], tete_a_l_ecriture="b" * 40)
        self.assertEqual(ecrits, [])

    def test_panne_de_l_api_ne_fait_pas_echouer_le_verdict(self):
        import urllib.error

        def api(methode, chemin, corps=None):
            raise urllib.error.HTTPError(chemin, 502, "Bad Gateway", {}, None)
        with mock.patch.dict(os.environ, {"DEPOT": "o/d", "SHA": "a" * 40, "ETAT": "failure", "GH_TOKEN": "x"}), \
                mock.patch.object(re_.verdict, "api", side_effect=api):
            self.assertEqual(re_.principal(), 0)

    def test_annotations_d_echec_seules_et_au_plus_cinq(self):
        lot = [{"annotation_level": "warning", "message": "avertissement", "path": "a", "start_line": 1}] * 3 + \
              [{"annotation_level": "failure", "message": f"échec {i}\nsuite", "path": "b.kt", "start_line": i, "title": "T"}
               for i in range(8)]
        with mock.patch.object(re_.verdict, "api", return_value=lot):
            a = re_.annotations("o/d", 1)
        self.assertEqual(len(a), re_.MAX_ANNOTATIONS)
        self.assertEqual(a[0], "[b.kt:0] T échec 0")

    def test_journal_lu_sans_le_jeton_apres_la_redirection(self):
        import email.message
        import urllib.error
        entete = email.message.Message()
        entete["Location"] = "https://stockage.invalid/journal?signature=1"
        vus = []

        class Reponse:
            def __enter__(self):
                return self

            def __exit__(self, *a):
                return False

            def read(self):
                return "##[error]x".encode()

        class Ouvreur:
            def open(self, req, timeout=None):
                vus.append(("api", req.get_header("Authorization")))
                raise urllib.error.HTTPError(req.full_url, 302, "Found", entete, None)

        def urlopen(url, timeout=None):
            vus.append(("stockage", url))
            return Reponse()
        with mock.patch.dict(os.environ, {"GH_TOKEN": "jeton"}), \
                mock.patch.object(re_.urllib.request, "build_opener", return_value=Ouvreur()), \
                mock.patch.object(re_.urllib.request, "urlopen", side_effect=urlopen):
            self.assertEqual(re_.journal("o/d", 3), "##[error]x")
        self.assertEqual(vus[0], ("api", "Bearer jeton"))
        self.assertEqual(vus[1], ("stockage", "https://stockage.invalid/journal?signature=1"))  # une URL seule : aucun en-tête

    def test_journal_disparu_donne_vide(self):
        import urllib.error

        class Ouvreur:
            def open(self, req, timeout=None):
                raise urllib.error.HTTPError(req.full_url, 410, "Gone", {}, None)
        with mock.patch.dict(os.environ, {"GH_TOKEN": "x"}), \
                mock.patch.object(re_.urllib.request, "build_opener", return_value=Ouvreur()):
            self.assertEqual(re_.journal("o/d", 3), "")

    def test_pr_de_fork_trouvee_par_la_recherche(self):
        def api(methode, chemin, corps=None):
            if chemin.endswith("/pulls"):
                return []  # commit resté dans le fork
            if chemin.startswith("search/issues"):
                return {"items": [{"number": 9}]}
            if chemin == "repos/o/d/pulls/9":
                return {"number": 9, "state": "open", "head": {"sha": "a" * 40}}
            raise AssertionError(chemin)
        with mock.patch.object(re_.verdict, "api", side_effect=api):
            self.assertEqual([p["number"] for p in re_.tete_de_pr("o/d", "a" * 40)], [9])

    def test_pr_trouvee_par_la_recherche_mais_tete_differente_ignoree(self):
        def api(methode, chemin, corps=None):
            if chemin.endswith("/pulls"):
                return []
            if chemin.startswith("search/issues"):
                return {"items": [{"number": 9}]}
            return {"number": 9, "state": "open", "head": {"sha": "b" * 40}}
        with mock.patch.object(re_.verdict, "api", side_effect=api):
            self.assertEqual(re_.tete_de_pr("o/d", "a" * 40), [])

    def test_commit_qui_n_est_plus_la_tete_de_la_pr_ignore(self):
        def api(methode, chemin, corps=None):
            if chemin.endswith("/pulls"):
                return [{"number": 7, "state": "open", "head": {"sha": "b" * 40}}]
            if chemin.startswith("search/issues"):
                return {"items": []}
            raise AssertionError("aucun autre appel attendu")
        with mock.patch.dict(os.environ, {"DEPOT": "o/d", "SHA": "a" * 40, "ETAT": "failure", "GH_TOKEN": "x"}), \
                mock.patch.object(re_.verdict, "api", side_effect=api):
            self.assertEqual(re_.principal(), 0)


if __name__ == "__main__":
    unittest.main()
