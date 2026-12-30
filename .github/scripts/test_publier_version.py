"""Publication de la version finale (RL-32 à RL-34) : publier_version.py, publier-version.yml, build.yml."""
import pathlib
import re
import subprocess
import sys
import unittest

ICI = pathlib.Path(__file__).resolve().parent
RACINE = ICI.parent.parent
sys.path.insert(0, str(ICI))
import publier_version as P  # noqa: E402
import releases as R  # noqa: E402

TAG = "v1.0.0-build.02400"


def release(tag=TAG, **champs):
    return {"id": 7, "tag_name": tag, "draft": False, "prerelease": True,
            "assets": [{"name": n, "digest": "sha256:" + "a" * 64} for n in P.attendus(tag)], **champs}


def runs(**changes):
    out = [{"id": i, "name": n, "status": "completed", "conclusion": "success"} for i, n in enumerate(P.OBLIGATOIRES)]
    return [{**x, **changes.get(x["name"], {})} for x in out]


class Candidate(unittest.TestCase):
    def test_RL32_version_a_un_seul_endroit(self):
        version = re.search(r"^partage\.version=(.+)$", (RACINE / "gradle.properties").read_text(encoding="utf-8"), re.M).group(1)
        self.assertRegex(version, r"^\d+\.\d+\.\d+(-alpha\d+)?$")
        for module in ("app", "extension-rar", "extension-python"):
            texte = (RACINE / module / "build.gradle.kts").read_text(encoding="utf-8")
            self.assertEqual(re.findall(r"versionName = (.*)", texte), ['providers.gradleProperty("partage.version").get()'])
        flux = (RACINE / ".github/workflows/build.yml").read_text(encoding="utf-8")
        commandes = set(re.findall(r"version=\$\((.*)\)\n", flux))
        self.assertEqual(len(commandes), 1)
        lue = subprocess.run(["bash", "-c", commandes.pop()], cwd=RACINE, capture_output=True, text=True, check=True).stdout.strip()
        self.assertEqual(lue, version)

    def test_RL33_etiquette_finale_lue_par_la_mise_a_jour_integree(self):
        tag = subprocess.run(["bash", str(ICI / "etiquette-release.sh"), "1.0.0", "2400"], capture_output=True, text=True, check=True).stdout.strip()
        self.assertEqual(tag, TAG)
        self.assertEqual(P.lire_etiquette(tag), ("1.0.0", 2400))
        self.assertEqual(R.version_code(tag), 3400)
        self.assertEqual(R.etiquette_triable(tag), tag)

    def test_RL33_seules_les_candidates(self):
        for tag in ("v1.0.0", "v1.0.0-alpha1-build.02400", "v1.0.0-build.240", "1.0.0-build.02400", "v1.0.0-build.02400x", "", None):
            self.assertIsNone(P.lire_etiquette(tag), tag)
        self.assertTrue(P.defauts_release(release("v1.0.0-alpha1-build.02400")))

    def test_RL33_choix(self):
        toutes = [release("v1.0.0-build.02399"), release(), release("v1.1.0-alpha1-build.02500"), release("v1.0.0-build.02600", draft=True)]
        self.assertEqual(P.choisir(toutes)["tag_name"], TAG)
        self.assertEqual(P.choisir(toutes, "v1.0.0-build.02399")["tag_name"], "v1.0.0-build.02399")
        with self.assertRaises(ValueError):
            P.choisir(toutes, "v9.9.9-build.00001")
        with self.assertRaises(ValueError):
            P.choisir([release("v1.0.0-alpha1-build.02304")])


class Controles(unittest.TestCase):
    def test_RL33_release_complete(self):
        self.assertEqual(P.defauts_release(release()), [])
        self.assertTrue(P.defauts_release(release(draft=True)))
        self.assertTrue(P.defauts_release(release(prerelease=False)))

    def test_RL34_version_optimisee_absente_refusee(self):
        # noms-release.py : sans R8, le débogage prend les noms habituels et aucun « -debug » n'existe.
        r = release()
        r["assets"] = [a for a in r["assets"] if not a["name"].endswith("-debug.apk")]
        defauts = P.defauts_release(r)
        self.assertEqual(len(defauts), 4)
        self.assertIn("version optimisée en échec", defauts[0])

    def test_RL33_robots(self):
        self.assertEqual(P.defauts_robots(runs()), [])
        for c in ("failure", "cancelled", "skipped", None):
            etat = {"status": "completed" if c else "in_progress", "conclusion": c}
            self.assertEqual(len(P.defauts_robots(runs(**{"Tests sur Android": etat}))), 1, c)
        self.assertEqual(len(P.defauts_robots(runs()[1:])), 1)
        # Un robot facultatif : sauté accepté, rouge refusé ; seule sa dernière exécution compte.
        autre = {"id": 50, "name": "Site du projet", "status": "completed", "conclusion": "failure"}
        self.assertEqual(len(P.defauts_robots([*runs(), autre])), 1)
        self.assertEqual(P.defauts_robots([*runs(), {**autre, "id": 51, "conclusion": "success"}, autre]), [])
        self.assertEqual(P.defauts_robots([*runs(), {**autre, "conclusion": "skipped"}]), [])

    def test_RL33_les_robots_obligatoires_existent_et_tournent_sur_main(self):
        flux = {}
        for f in (RACINE / ".github/workflows").glob("*.yml"):
            t = f.read_text(encoding="utf-8")
            flux[re.search(r"^name:\s*(.+?)\s*$", t, re.M).group(1).strip("'\"")] = t
        for nom in P.OBLIGATOIRES:
            self.assertRegex(flux[nom], r"\n  push:\n(    #.*\n)*    branches: \[main\]", nom)

    def test_RL33_apk(self):
        def badging(code="3400", nom="1.0.0+build.2400", plus=""):
            return f"package: name='fr.lillite.partage' versionCode='{code}' versionName='{nom}'\n{plus}"
        apk = f"PartageP2P-{TAG}-universal.apk"
        self.assertEqual(P.defauts_apk(apk, badging(), TAG), [])
        self.assertTrue(P.defauts_apk(apk, badging(code="3399"), TAG))
        self.assertTrue(P.defauts_apk(apk, badging(nom="1.0.0-alpha1+build.2400"), TAG))
        self.assertTrue(P.defauts_apk(apk, badging(plus="application-debuggable"), TAG))
        self.assertEqual(P.defauts_apk(f"ExtensionRAR-{TAG}.apk", badging(plus="application-debuggable"), TAG), [])
        self.assertTrue(P.defauts_apk(apk, "", TAG))

    def test_RL33_empreinte(self):
        self.assertIsNone(P.defaut_empreinte({"name": "x", "digest": "sha256:ab"}, "ab"))
        self.assertTrue(P.defaut_empreinte({"name": "x", "digest": "sha256:ab"}, "ac"))
        self.assertTrue(P.defaut_empreinte({"name": "x"}, "ac"))  # sans empreinte publiée : refusé

    def test_RL33_la_publication_ne_change_ni_etiquette_ni_fichiers(self):
        self.assertEqual(P.champs(release()), {"name": "Partage P2P 1.0.0", "prerelease": "false", "make_latest": "true"})


class Flux(unittest.TestCase):
    bouton = (RACINE / ".github/workflows/publier-version.yml").read_text(encoding="utf-8")
    build = (RACINE / ".github/workflows/build.yml").read_text(encoding="utf-8")

    def test_RL33_le_bouton_seulement_a_la_main_par_le_proprietaire(self):
        on = self.bouton.split("\non:\n")[1].split("\npermissions:")[0]
        self.assertEqual(re.findall(r"^  (\w+):", on, re.M), ["workflow_dispatch"])
        self.assertIn("github.actor == github.repository_owner && github.triggering_actor == github.repository_owner", self.bouton)
        # Sans confirmation : essai. Les contrôles passent avant la publication, jamais tolérés en échec.
        etapes = self.bouton.split("      - name: ")
        noms = [e.split("\n")[0] for e in etapes]
        i = next(n for n, e in enumerate(noms) if e.startswith("Contrôles"))
        j = noms.index("Publication")
        self.assertLess(i, j)
        self.assertNotIn("continue-on-error", etapes[i])
        self.assertIn("if: inputs.confirmer != ''", etapes[j])

    def test_RL33_une_etiquette_ne_publie_plus_rien(self):
        push = self.build.split("\n  push:\n")[1].split("\n  pull_request:")[0]
        self.assertNotRegex(push, r"(?m)^    tags")
        self.assertIn("github.ref == 'refs/heads/main'", self.build.split("\n  release:\n")[1].split("runs-on")[0])

    def test_RL34_les_notes_disent_ce_qui_est_publie(self):
        self.assertIn("${genre} depuis", self.build)
        self.assertIn("compgen -G 'dist/PartageP2P-*-debug.apk'", self.build)


if __name__ == "__main__":
    unittest.main()
