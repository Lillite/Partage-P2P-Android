#!/usr/bin/env python3
"""Tests du cahier RL-1 à RL-31 (ordre des releases et notes complètes). Un test par ligne du cahier.

Lancement : python3 -m unittest discover -s .github/scripts -p 'test_releases.py' -v
Aucun accès réseau : l'API GitHub est remplacée par un faux (FauxGitHub).
"""
from __future__ import annotations

import io
import json
import os
import re
import subprocess
import sys
import tempfile
import unittest
from contextlib import redirect_stdout
from pathlib import Path
from unittest import mock

sys.path.insert(0, str(Path(__file__).resolve().parent))
import releases as R  # noqa: E402

RACINE = Path(__file__).resolve().parents[2]
SCRIPT_ETIQUETTE = RACINE / ".github" / "scripts" / "etiquette-release.sh"
DEPOT_URL = "https://github.com/" + R.DEPOT


def rel(tag, jour, id_=None, assets=2, body="Texte d'origine.\n\nEmpreinte SHA-256 : `abc`", name=None, draft=False):
    return {"id": id_ or abs(hash(tag)) % 10**9, "tag_name": tag, "name": name or f"Partage P2P ({tag})",
            "created_at": jour, "draft": draft, "body": body, "target_commitish": "main",
            "assets": [{"name": f"PartageP2P-{tag}-{i}.apk", "size": 1000 + i, "digest": f"sha256:{i}"} for i in range(assets)]}


# Ordre réellement renvoyé par GitHub le 10 déc. 2026 (la 94 en tête).
AFFICHAGE_10_DEC = [rel("v1.0.0-alpha1-build." + n, "2026-12-09T%02d:00:00Z" % h) for n, h in
                    [("94", 5), ("452", 23), ("434", 22), ("399", 21), ("105", 5)]] + \
                   [rel("v1.0.0-alpha1-build.64", "2026-12-08T08:00:00Z"), rel("v0.3.3", "2026-12-06T02:51:00Z")]


class FauxGitHub:
    """Enregistre chaque appel ; ne supprime jamais rien (RL-4 le vérifie)."""

    def __init__(self, releases):
        self.releases = {r["id"]: json.loads(json.dumps(r)) for r in releases}
        self.refs = {r["tag_name"]: "sha-" + r["tag_name"] for r in releases}
        self.appels: list[tuple[str, str, dict | None]] = []
        self.refuse_commits: set[str] = set()

    def __call__(self, chemin, methode="GET", champs=None):
        self.appels.append((methode, chemin, champs))
        if methode == "DELETE":
            raise AssertionError("suppression interdite")
        m = re.search(r"/git/ref/tags/(.+)$", chemin)
        if m and methode == "GET":
            if m.group(1) not in self.refs:
                raise RuntimeError("404")
            return {"object": {"type": "commit", "sha": self.refs[m.group(1)]}}
        if chemin.endswith("/git/refs") and methode == "POST":
            if champs["sha"] in self.refuse_commits:
                # Comme le jeton d'Actions sur un ancien commit aux workflows différents (vu le 10 déc.).
                raise RuntimeError("gh: Resource not accessible by integration (HTTP 403)")
            self.refs[champs["ref"].removeprefix("refs/tags/")] = champs["sha"]
            return {}
        m = re.search(r"/releases/(\d+)$", chemin)
        if m and methode == "PATCH":
            r = self.releases[int(m.group(1))]
            if "tag_name" in champs and champs["tag_name"] not in self.refs:
                raise AssertionError("renommage vers une étiquette pas encore posée")
            r.update(champs)
            return r
        raise AssertionError(f"appel inattendu {methode} {chemin}")

    def liste(self):
        return list(self.releases.values())


class Etiquettes(unittest.TestCase):
    def etiquette(self, *args):
        return subprocess.run(["bash", str(SCRIPT_ETIQUETTE), *args], capture_output=True, text=True)

    def test_RL01_pre_version_sur_5_chiffres(self):
        self.assertEqual(self.etiquette("1.0.0-alpha1", "460").stdout.strip(), "v1.0.0-alpha1-build.00460")
        self.assertEqual(self.etiquette("1.0.0-alpha1", "94").stdout.strip(), "v1.0.0-alpha1-build.00094")
        self.assertEqual(self.etiquette("1.0.0-alpha1", "99999").stdout.strip(), "v1.0.0-alpha1-build.99999")
        self.assertNotEqual(self.etiquette("1.0.0-alpha1", "100000").returncode, 0)
        self.assertNotEqual(self.etiquette("1.0.0-alpha1", "abc").returncode, 0)
        # Ordre du texte = ordre des nombres : la cause du bug disparaît.
        noms = [self.etiquette("1.0.0-alpha1", str(n)).stdout.strip() for n in (94, 452, 1000, 39)]
        self.assertEqual(sorted(noms), [noms[3], noms[0], noms[1], noms[2]])
        self.assertEqual(R.etiquette_triable("v1.0.0-alpha1-build.94"), "v1.0.0-alpha1-build.00094")

    def test_RL02_mise_a_jour_integree_lit_le_meme_numero(self):
        # Même expression que UpdatePolicy.versionCode (Kotlin) : build\.(\d+)
        kotlin = re.compile(r"build\.(\d+)")
        for tag in ("v1.0.0-alpha1-build.94", "v1.0.0-alpha1-build.00094", "v1.0.0-alpha1-build.00460"):
            self.assertEqual(R.version_code(tag), 1000 + int(kotlin.search(tag).group(1)))
        self.assertEqual(R.version_code("v1.0.0-alpha1-build.00094"), R.version_code("v1.0.0-alpha1-build.94"))
        self.assertGreater(R.version_code("v1.0.0-alpha1-build.00460"), R.version_code("v1.0.0-alpha1-build.452"))
        politique = (RACINE / "app/src/main/kotlin/fr/lillite/partage/update/UpdatePolicy.kt").read_text(encoding="utf-8")
        self.assertIn('Regex("build\\\\.(\\\\d+)")', politique)

    def test_RL09_version_finale_inchangee(self):
        self.assertEqual(self.etiquette("1.0.0", "500").stdout.strip(), "v1.0.0-build.00500")  # RL-33
        self.assertEqual(R.etiquette_triable("v1.0.0"), "v1.0.0")
        self.assertIsNone(R.numero_build("v0.3.3"))


class Ordre(unittest.TestCase):
    def lancer(self, faux, *args):
        with mock.patch.object(R, "gh", faux), mock.patch.object(R, "toutes_les_releases", faux.liste), \
                mock.patch.dict("os.environ", {"GITHUB_ACTIONS": "true"}), redirect_stdout(io.StringIO()) as out:
            code = R.main(["ordre", *args])
        return code, out.getvalue()

    def test_RL03_renommage_meme_release_memes_fichiers(self):
        faux = FauxGitHub(AFFICHAGE_10_DEC)
        code, _ = self.lancer(faux, "--corriger")
        self.assertEqual(code, 0)
        tags = sorted(r["tag_name"] for r in faux.liste())
        self.assertIn("v1.0.0-alpha1-build.00094", tags)
        self.assertIn("v1.0.0-alpha1-build.00452", tags)
        self.assertIn("v0.3.3", tags)
        self.assertEqual(len(faux.liste()), len(AFFICHAGE_10_DEC))
        # L'étiquette neuve est posée sur le commit exact AVANT le renommage.
        poses = [c for c in faux.appels if c[0] == "POST"]
        self.assertTrue(poses)
        for _, _, champs in poses:
            neuf = champs["ref"].removeprefix("refs/tags/")
            ancien = next(r["tag_name"] for r in AFFICHAGE_10_DEC if R.etiquette_triable(r["tag_name"]) == neuf)
            self.assertEqual(champs["sha"], "sha-" + ancien)
        premier_patch = next(i for i, c in enumerate(faux.appels) if c[0] == "PATCH")
        self.assertLess(next(i for i, c in enumerate(faux.appels) if c[0] == "POST"), premier_patch)

    def test_RL03_une_release_qui_resiste_n_arrete_pas_les_autres(self):
        faux = FauxGitHub(AFFICHAGE_10_DEC)
        faux.refuse_commits = {"sha-v1.0.0-alpha1-build.94"}
        code, out = self.lancer(faux, "--corriger")
        self.assertEqual(code, 1)
        self.assertIn("impossible à créer", out)
        self.assertIn("JETON_RELEASES", out)  # ce qu'il faut faire est dit clairement
        tags = {r["tag_name"] for r in faux.liste()}
        self.assertIn("v1.0.0-alpha1-build.94", tags)
        self.assertIn("v1.0.0-alpha1-build.00452", tags)
        flux = (RACINE / ".github/workflows/releases.yml").read_text(encoding="utf-8")
        notes = flux[flux.index("name: Notes complètes des releases"):]
        self.assertIn("if: ${{ !cancelled() && steps.tests.outcome == 'success' }}", notes[:300])
        self.assertIn("secrets.JETON_RELEASES || github.token", flux)
        build = (RACINE / ".github/workflows/build.yml").read_text(encoding="utf-8")
        self.assertNotIn("\n    tags:", build)  # RL-33 : une étiquette posée ne relance jamais build.yml

    def test_RL03_etiquette_deja_posee_sur_le_meme_commit(self):
        faux = FauxGitHub(AFFICHAGE_10_DEC[:1])
        faux.refs["v1.0.0-alpha1-build.00094"] = "sha-v1.0.0-alpha1-build.94"
        code, _ = self.lancer(faux, "--corriger")
        self.assertEqual(code, 0)
        self.assertFalse([c for c in faux.appels if c[0] == "POST"])
        self.assertEqual(faux.liste()[0]["tag_name"], "v1.0.0-alpha1-build.00094")

    def test_RL03_erreur_autre_que_404_jamais_prise_pour_absence(self):
        def panne(chemin, methode="GET", champs=None):
            raise RuntimeError("gh: Server Error (HTTP 502)")
        with mock.patch.object(R, "gh", panne):
            with self.assertRaises(RuntimeError):
                R.etiquette_existe("v1.0.0-alpha1-build.00094")

    def test_RL03_etiquette_deja_prise_par_un_autre_commit(self):
        faux = FauxGitHub(AFFICHAGE_10_DEC[:1])
        faux.refs["v1.0.0-alpha1-build.00094"] = "un-autre-commit"
        code, out = self.lancer(faux, "--corriger")
        self.assertEqual(code, 1)
        self.assertFalse([c for c in faux.appels if c[0] == "PATCH"])
        self.assertEqual(faux.liste()[0]["tag_name"], "v1.0.0-alpha1-build.94")

    def test_RL03_renommage_refuse_hors_actions(self):
        faux = FauxGitHub(AFFICHAGE_10_DEC)
        with mock.patch.object(R, "gh", faux), mock.patch.object(R, "toutes_les_releases", faux.liste), \
                mock.patch.dict("os.environ", {"GITHUB_ACTIONS": ""}), redirect_stdout(io.StringIO()):
            self.assertEqual(R.main(["ordre", "--corriger"]), 1)
        self.assertFalse([c for c in faux.appels if c[0] != "GET"])

    def test_RL04_rien_n_est_supprime(self):
        faux = FauxGitHub(AFFICHAGE_10_DEC)
        self.lancer(faux, "--corriger")
        self.assertFalse([c for c in faux.appels if c[0] == "DELETE"])
        # Les anciennes étiquettes existent toujours.
        self.assertIn("v1.0.0-alpha1-build.94", faux.refs)
        self.assertIn("v1.0.0-alpha1-build.00094", faux.refs)

    def test_RL05_sauvegarde_avant_toute_modification(self):
        faux = FauxGitHub(AFFICHAGE_10_DEC)
        with tempfile.TemporaryDirectory() as d:
            f = Path(d) / "sauvegarde.json"
            self.lancer(faux, "--corriger", "--sauvegarde", str(f))
            sauve = json.loads(f.read_text(encoding="utf-8"))
        self.assertEqual(sorted(r["tag_name"] for r in sauve), sorted(r["tag_name"] for r in AFFICHAGE_10_DEC))
        self.assertTrue(all("assets" in r and "body" in r for r in sauve))

    def test_RL06_controle_des_fichiers_apres_renommage(self):
        faux = FauxGitHub(AFFICHAGE_10_DEC[:1])
        original = faux.__call__

        def perd_un_fichier(chemin, methode="GET", champs=None):
            r = original(chemin, methode, champs)
            if methode == "PATCH":
                r = dict(r, assets=r["assets"][:1])
            return r
        with mock.patch.object(R, "gh", perd_un_fichier), mock.patch.object(R, "toutes_les_releases", faux.liste), \
                mock.patch.dict("os.environ", {"GITHUB_ACTIONS": "true"}), redirect_stdout(io.StringIO()):
            self.assertEqual(R.main(["ordre", "--corriger"]), 1)
        self.assertEqual(R.empreinte_apk(AFFICHAGE_10_DEC[0]), R.empreinte_apk(json.loads(json.dumps(AFFICHAGE_10_DEC[0]))))

    def test_RL07_ecart_d_ordre_signale(self):
        self.assertEqual(R.ecarts_ordre(AFFICHAGE_10_DEC),
                         ["v1.0.0-alpha1-build.94 (build 94) est affichée avant v1.0.0-alpha1-build.452 (build 452)"])
        bon = sorted(AFFICHAGE_10_DEC, key=lambda r: -(R.numero_build(r["tag_name"]) or 0))
        self.assertEqual(R.ecarts_ordre(bon), [])
        code, out = self.lancer(FauxGitHub(AFFICHAGE_10_DEC))
        self.assertEqual(code, 0)  # jamais bloquant
        self.assertIn("::warning::", out)

    def test_RL08_essai_ne_modifie_rien(self):
        faux = FauxGitHub(AFFICHAGE_10_DEC)
        code, out = self.lancer(faux, "--corriger", "--essai")
        self.assertEqual(code, 0)
        self.assertFalse([c for c in faux.appels if c[0] != "GET"])
        self.assertIn("build.94 → v1.0.0-alpha1-build.00094", out)
        flux = (RACINE / ".github/workflows/releases.yml").read_text(encoding="utf-8")
        self.assertIn("workflow_dispatch", flux)
        self.assertIn("ordre --corriger", flux)

    def test_RL10_latest_jamais_change(self):
        faux = FauxGitHub(AFFICHAGE_10_DEC)
        self.lancer(faux, "--corriger")
        for methode, _, champs in faux.appels:
            if methode == "PATCH":
                self.assertEqual(set(champs), {"tag_name"})
                self.assertNotIn("make_latest", champs)
                self.assertNotIn("prerelease", champs)


def contexte_exemple(**k):
    base = dict(tag="v1.0.0-alpha1-build.00094", titre="", url_depot=DEPOT_URL,
                precedente={"tag_name": "v1.0.0-alpha1-build.00064"},
                commits=[{"sha": "76ef2dd9" + "0" * 32, "message": "Merge pull request #9 from x/y\n\nligne-deux-cachee", "url": DEPOT_URL + "/commit/76ef2dd"},
                         {"sha": "1234567" + "0" * 33, "message": "Correction hors PR", "url": DEPOT_URL + "/commit/1234567"}],
                prs=[{"number": 9, "title": "eMule : étapes 1 à 8", "body": "Texte de la PR", "html_url": DEPOT_URL + "/pull/9"}],
                texte_main=None, nouveautes_fr=[], nouveautes_en=[], manque_en=[], notes_github=None, noms=[])
    base.update(k)
    return R.Contexte(**base)


class NotesAnciennes(unittest.TestCase):
    TEXTES = sorted((RACINE / "docs" / "versions").glob("v*.md"))

    def test_RL11_d_ou_on_part_ou_on_arrive(self):
        t = R.rendu(contexte_exemple())
        self.assertIn("Version précédente : [build 64](" + DEPOT_URL + "/releases/tag/v1.0.0-alpha1-build.00064)", t)
        self.assertIn("cette version : **build 94**", t)
        self.assertIn(DEPOT_URL + "/compare/v1.0.0-alpha1-build.00064...v1.0.0-alpha1-build.00094", t)
        self.assertIn("1 pull request(s), 2 commit(s)", t)
        self.assertIn("Première version publiée", R.rendu(contexte_exemple(precedente=None)))

    def test_RL12_RL13_nouveautes_francais_et_anglais_pour_chaque_version(self):
        self.assertEqual(len(self.TEXTES), 27)
        for f in self.TEXTES:
            titre, texte = R.lire_texte_version(f.stem, f.parent)
            self.assertTrue(titre, f.name)
            self.assertRegex(texte, r"## (Nouveautés|Corrections)", f.name)
            self.assertIn("## What's new", texte, f.name)
            fr, en = texte.split("## What's new", 1)
            self.assertGreater(len(en.strip()), 150, f.name)
            self.assertGreater(len(fr.strip()), 150, f.name)
            self.assertIn(texte, R.rendu(contexte_exemple(texte_main=texte)))

    def test_RL14_corrections_a_part(self):
        for n in ("00043", "00051", "00064", "00127", "00162", "00190", "00360", "00388", "00396"):
            _, texte = R.lire_texte_version("v1.0.0-alpha1-build." + n)
            self.assertIn("## Corrections", texte, n)
        _, sigbus = R.lire_texte_version("v1.0.0-alpha1-build.127")
        self.assertIn("Cause", sigbus)

    def test_RL15_pull_requests_listees_sans_recopier_leur_texte(self):
        t = R.rendu(contexte_exemple())
        self.assertIn("## Pull requests incluses", t)
        self.assertIn("- #9 eMule : étapes 1 à 8 ([lien](" + DEPOT_URL + "/pull/9))", t)
        self.assertNotIn("Texte de la PR", t)
        self.assertEqual(R.numeros_pr(["Merge pull request #9 from a/b", "Titre (#29)", "Sans PR", "Merge pull request #9 from c"]), [9, 29])

    def test_RL16_tous_les_commits(self):
        t = R.rendu(contexte_exemple())
        self.assertIn("<details><summary>Tous les commits (2)</summary>", t)
        self.assertIn("[`76ef2dd`](" + DEPOT_URL + "/commit/76ef2dd) Merge pull request #9 from x/y", t)
        self.assertIn("Correction hors PR", t)
        self.assertNotIn("ligne-deux-cachee", t)  # seulement la première ligne du message

    def test_RL17_titre_complete_sans_rien_perdre(self):
        self.assertEqual(R.titre_complete("Partage P2P 1.0.0-alpha1 (build 94)", "eMule complet"),
                         "Partage P2P 1.0.0-alpha1 (build 94) · eMule complet")
        self.assertEqual(R.titre_complete("Partage P2P 0.3.3 · Parcourir", "autre"), "Partage P2P 0.3.3 · Parcourir")
        self.assertEqual(R.titre_complete("Partage P2P 0.3.2 – Stabilité", "autre"), "Partage P2P 0.3.2 – Stabilité")
        self.assertEqual(R.titre_complete("X · eMule complet", "eMule complet"), "X · eMule complet")
        self.assertEqual(R.titre_complete("X", None), "X")

    def test_RL18_passage_de_0_3_3_a_la_refonte_explique(self):
        _, t = R.lire_texte_version("v1.0.0-alpha1-build.39")
        self.assertIn("0.3.3", t)
        self.assertIn("refonte", R.lire_texte_version("v1.0.0-alpha1-build.39")[0])
        _, t = R.lire_texte_version("v0.3.3")
        self.assertIn("build 39", t)

    def test_RL19_historique_complet_dans_le_depot(self):
        sommaire = (RACINE / "docs" / "versions" / "README.md").read_text(encoding="utf-8")
        for f in self.TEXTES:
            self.assertIn(f"]({f.name})", sommaire)
        attendues = ["v1.0.0", "v0.1.0", "v0.2.0", "v0.3.0", "v0.3.1", "v0.3.2", "v0.3.3"] + \
            [R.etiquette_triable(f"v1.0.0-alpha1-build.{n}") for n in
             (39, 43, 51, 64, 94, 105, 127, 132, 162, 175, 190, 225, 296, 324, 360, 388, 396, 399, 434, 452)]
        self.assertEqual(sorted(f.stem for f in self.TEXTES), sorted(attendues))
        dates = re.findall(r"^\| (\d{4}-\d\d-\d\d) \|", sommaire, re.M)
        self.assertEqual(dates, sorted(dates, reverse=True))

    def test_RL37_notes_finales_ecrites_avant_de_connaitre_le_build(self):
        with tempfile.TemporaryDirectory() as d:
            dossier = Path(d)
            (dossier / "v1.0.0.md").write_text("---\ntitre: première stable\n---\n## Nouveautés\n", encoding="utf-8")
            self.assertEqual(R.lire_texte_version("v1.0.0-build.02600", dossier), ("première stable", "## Nouveautés"))
            for autre in ("v1.0.0-alpha1-build.02600", "v1.0.0-rc1-build.02600", "v1.0.1-build.02600"):
                self.assertEqual(R.lire_texte_version(autre, dossier), (None, None), autre)
            # un texte propre à ce build passe avant
            (dossier / "v1.0.0-build.02600.md").write_text("Exact", encoding="utf-8")
            self.assertEqual(R.lire_texte_version("v1.0.0-build.2600", dossier), (None, "Exact"))

    def test_RL20_texte_d_origine_garde_mot_pour_mot(self):
        origine = "APK de débogage construit depuis `76ef2dd`.\r\n\r\nEmpreinte SHA-256 : `5012b4`"
        bloc = R.DEBUT + "\nNouveau\n" + R.FIN
        fusion = R.fusionner(origine, bloc)
        self.assertTrue(fusion.startswith(R.DEBUT))
        self.assertIn(origine.replace("\r\n", "\n"), fusion)
        self.assertEqual(R.fusionner(None, bloc), bloc + "\n")


class Automatisation(unittest.TestCase):
    def test_RL21_precedente_par_numero_jamais_par_affichage(self):
        rs = AFFICHAGE_10_DEC
        self.assertEqual(R.precedente(rs, "v1.0.0-alpha1-build.00452")["tag_name"], "v1.0.0-alpha1-build.434")
        self.assertEqual(R.precedente(rs, "v1.0.0-alpha1-build.105")["tag_name"], "v1.0.0-alpha1-build.94")
        self.assertEqual(R.precedente(rs, "v1.0.0-alpha1-build.00460")["tag_name"], "v1.0.0-alpha1-build.452")
        self.assertEqual(R.precedente(rs, "v1.0.0-alpha1-build.64")["tag_name"], "v0.3.3")
        self.assertIsNone(R.precedente(rs, "v0.3.3"))
        # La release elle-même, sous son ancien ou son nouveau nom, n'est jamais sa propre précédente.
        self.assertEqual(R.precedente(rs, "v1.0.0-alpha1-build.00094")["tag_name"], "v1.0.0-alpha1-build.64")
        # Une version finale sans numéro de build compte, à sa date.
        avec_finale = rs + [rel("v1.0.0", "2026-12-24T10:00:00Z")]
        self.assertEqual(R.precedente(avec_finale, "v1.0.0-alpha1-build.00600")["tag_name"], "v1.0.0")
        self.assertEqual(R.precedente(avec_finale, "v1.0.0")["tag_name"], "v1.0.0-alpha1-build.452")

    def test_RL22_nouveautes_ajoutees_depuis_la_precedente(self):
        avant = "## 2026-12-09\n# Accueil\n- Ligne A\n"
        apres = "## 2026-12-09\n# Accueil\n- Ligne A\n- Ligne B\n\n## 2026-12-10\n# Flux\n- Ligne C\n"
        s = R.nouveautes_ajoutees(avant, apres)
        self.assertEqual([(x.titre, x.date, x.lignes) for x in s],
                         [("Accueil", "2026-12-09", ["Ligne B"]), ("Flux", "2026-12-10", ["Ligne C"])])
        t = R.rendu(contexte_exemple(nouveautes_fr=s))
        self.assertIn("## Nouveautés\n\n### Accueil\n- Ligne B\n\n### Flux\n- Ligne C", t)
        self.assertIn("Pas de nouveauté visible", R.rendu(contexte_exemple()))

    def test_RL23_anglais_complet_et_manque_dit_franchement(self):
        # Textes d'exemple : un test sur les vrais fichiers bloquerait toute autre PR qui ajoute une
        # nouveauté sans sa traduction (ce manque n'est qu'un avertissement, RL-24).
        fr = "## 2026-12-09\n# Accueil\n- Ligne A\n- Ligne B\n\n## 2026-12-10\n# Flux\n- Ligne C\n"
        en = "## 2026-12-09\n# Home\n- Line A\n- Line B\n\n## 2026-12-10\n# Feeds\n- Line C\n"
        self.assertEqual(R.ecarts_traduction(fr, en), [])
        self.assertEqual([s.date for s in R.lire_sections(fr)], [s.date for s in R.lire_sections(en)])
        manque = R.ecarts_traduction(fr + "\n# Nouveau\n- x\n", en)
        self.assertEqual(manque, ["section « Nouveau » sans traduction anglaise"])
        s = [R.Section("Nouveau", None, ["x"])]
        self.assertIn("English translation not yet available for: section « Nouveau »",
                      R.rendu(contexte_exemple(nouveautes_fr=s, manque_en=manque)))

    def test_RL24_avertissement_traduction_jamais_bloquant(self):
        with tempfile.TemporaryDirectory() as d:
            fr, en = Path(d) / "fr.txt", Path(d) / "en.txt"
            fr.write_text("## 2026-12-10\n# A\n- un\n- deux\n", encoding="utf-8")
            en.write_text("## 2026-12-10\n# A\n- one\n", encoding="utf-8")
            with redirect_stdout(io.StringIO()) as out:
                code = R.main(["traduction", "--fr", str(fr), "--en", str(en)])
        self.assertEqual(code, 0)
        self.assertIn("::warning", out.getvalue())

    def test_RL25_liste_github_classee_et_masquee(self):
        gen = ("## What's Changed\n### Nouveautés\n* Ajout PassThePopcorn by @x in " + DEPOT_URL + "/pull/50\n\n"
               "**Full Changelog**: " + DEPOT_URL + "/compare/a...b")
        t = R.rendu(contexte_exemple(prs=[], notes_github=gen, noms=["PassThePopcorn"]))
        self.assertIn("## Pull requests incluses\n\n### Nouveautés", t)
        self.assertNotIn("What's Changed", t)
        self.assertNotIn("PassThePopcorn", t)
        self.assertIn(DEPOT_URL + "/pull/50", t)
        self.assertIn("1 pull request(s)", t)

    def test_RL26_commits_hors_pr_inclus(self):
        t = R.rendu(contexte_exemple(prs=[]))
        self.assertIn("Correction hors PR", t)
        self.assertIn("Tous les commits (2)", t)

    def test_RL27_trop_long_les_nouveautes_ne_sont_jamais_coupees(self):
        s = [R.Section("Gros", None, ["nouveauté %d" % i for i in range(500)])]
        commits = [{"sha": "%040d" % i, "message": "commit " + "x" * 200, "url": "u"} for i in range(1500)]
        t = R.rendu(contexte_exemple(nouveautes_fr=s, commits=commits))
        self.assertLessEqual(len(t), R.LIMITE)
        self.assertIn("nouveauté 499", t)
        self.assertIn("comparaison complète", t)
        self.assertTrue(t.rstrip().endswith(R.FIN))

    def test_RL27_liste_des_pr_geante_aussi_coupee(self):
        prs = [{"number": i, "title": "x" * 300, "body": "", "html_url": "u"} for i in range(800)]
        t = R.rendu(contexte_exemple(prs=prs))
        self.assertLessEqual(len(t), R.LIMITE)
        self.assertTrue(t.rstrip().endswith(R.FIN))
        geant = R.rendu(contexte_exemple(texte_main="y" * 200_000))
        self.assertLessEqual(len(geant), R.LIMITE)
        commits = [{"sha": "%040d" % i, "message": "c%d" % i, "url": "u"} for i in range(400)]
        t = R.rendu(contexte_exemple(commits=commits))
        self.assertIn("et 100 autres", t)

    def test_RL28_relance_sans_doublon(self):
        origine = "Texte d'origine."
        une = R.fusionner(origine, R.DEBUT + "\nv1\n" + R.FIN)
        deux = R.fusionner(une, R.DEBUT + "\nv2\n" + R.FIN)
        self.assertEqual(deux.count(R.DEBUT), 1)
        self.assertIn("v2", deux)
        self.assertNotIn("v1", deux)
        self.assertEqual(deux.count(origine), 1)
        self.assertEqual(R.fusionner(deux, R.DEBUT + "\nv2\n" + R.FIN), deux)

    def test_RL29_regeneration_en_essai_ne_publie_rien(self):
        faux = FauxGitHub(AFFICHAGE_10_DEC[:2])
        with mock.patch.object(R, "gh", faux), mock.patch.object(R, "toutes_les_releases", faux.liste), \
                mock.patch.object(R, "commits_entre", lambda b, t: []), mock.patch.object(R, "fichier_a", lambda r, c: ""), \
                mock.patch.object(R, "notes_generees", lambda *a: None), redirect_stdout(io.StringIO()) as out:
            R.main(["toutes", "--publier", "--essai"])
        self.assertFalse([c for c in faux.appels if c[0] != "GET"])
        self.assertIn("(essai)", out.getvalue())
        with mock.patch.object(R, "gh", faux), mock.patch.object(R, "toutes_les_releases", faux.liste), \
                mock.patch.object(R, "commits_entre", lambda b, t: []), mock.patch.object(R, "fichier_a", lambda r, c: ""), \
                mock.patch.object(R, "notes_generees", lambda *a: None), redirect_stdout(io.StringIO()):
            R.main(["toutes", "--publier"])
        patchs = [c for c in faux.appels if c[0] == "PATCH"]
        self.assertEqual(len(patchs), 2)
        self.assertTrue(all("Texte d'origine." in c[2]["body"] and set(c[2]) == {"body", "name"} for c in patchs))

    def test_RL29_passage_quotidien_econome_et_erreurs_isolees(self):
        rs = [rel("v1.0.0-alpha1-build.10", "2026-12-01T00:00:00Z", body=R.DEBUT + "x" + R.FIN),
              rel("v1.0.0-alpha1-build.11", "2026-12-02T00:00:00Z"),
              rel("v1.0.0-alpha1-build.12", "2026-12-09T00:00:00Z", body=R.DEBUT + "x" + R.FIN)]
        tags = [r["tag_name"] for r in R.a_traiter(rs, 3, None, "2026-12-10T00:00:00+00:00")]
        self.assertEqual(tags, ["v1.0.0-alpha1-build.11", "v1.0.0-alpha1-build.12"])
        self.assertEqual([r["tag_name"] for r in R.a_traiter(rs, None, 1, "2026-12-10T00:00:00+00:00")], ["v1.0.0-alpha1-build.12"])
        faux = FauxGitHub(rs[:2])

        def contexte_qui_echoue(tag, *a, **k):
            if tag.endswith(".10"):
                raise RuntimeError("API")
            return contexte_exemple(tag=tag)
        with mock.patch.object(R, "gh", faux), mock.patch.object(R, "toutes_les_releases", faux.liste), \
                mock.patch.object(R, "contexte", contexte_qui_echoue), redirect_stdout(io.StringIO()) as out:
            self.assertEqual(R.main(["toutes", "--publier"]), 0)
        self.assertIn("::warning::v1.0.0-alpha1-build.10", out.getvalue())
        self.assertEqual(len([c for c in faux.appels if c[0] == "PATCH"]), 1)

    def test_RL30_une_note_ratee_ne_bloque_jamais_l_apk(self):
        flux = (RACINE / ".github/workflows/build.yml").read_text(encoding="utf-8")
        self.assertTrue("releases.py notes" in flux, "build.yml n'appelle pas releases.py notes")
        i = flux.index("releases.py notes")
        bloc = flux[i - 300: i + 500]
        self.assertIn("if timeout 300 python3 .github/scripts/releases.py notes", bloc)
        self.assertIn('-lt 125000 ]', flux)  # jamais plus long que ce que GitHub accepte
        self.assertIn("&& github.ref == 'refs/heads/main')", flux)  # une remise en ordre ne republie jamais d'APK
        self.assertTrue(re.search(r"else\n\s+echo \"::warning::Notes complètes non générées", flux), "pas de repli")
        self.assertTrue("etiquette-release.sh" in flux, "build.yml ne calcule pas l'étiquette par le script")
        self.assertFalse("--generate-notes" in flux, "liste des PR publiée sans masque (RL-25, RL-31)")


class Discretion(unittest.TestCase):
    def test_RL31_les_sites_publics_ne_sont_pas_masques(self):
        noms = R.noms_sensibles()
        for public in ("DonTorrent", "DivxTotal", "TorLock", "MejorTorrent"):
            self.assertNotIn(public, noms)
        # Un tracker privé écrit dans un de ces fichiers échapperait au masque : chaque site y est public.
        for nom in sorted(R.FICHIERS_PUBLICS):
            code = (R.DOSSIER_TRACKERS / nom).read_text(encoding="utf-8")
            self.assertNotRegex(code, r'type\b[^\n]*=\s*"(?:semi-)?private"', nom)
            # PublicSite fixe le type « public » (final) : tout site de ces fichiers doit en venir.
            sites = re.findall(r"^(?:\w+ )*(?:object|class) (\w+)(?:\((?:[^()]|\([^()]*\))*\))?\s*(?::\s*(\w+))?", code, re.M)
            self.assertTrue(sites, nom)
            for site, base in sites:
                self.assertEqual("NativeTracker" if site == "PublicSite" else "PublicSite", base, f"{nom} : {site}")

    def test_RL31_aucun_tracker_prive_nomme_aucune_adresse(self):
        noms = R.noms_sensibles()
        self.assertGreaterEqual(len(noms), 40)
        for attendu in ("PassThePopcorn", "AvistaZ", "Redacted", "HDBits", "MyAnonamouse"):
            self.assertIn(attendu, noms)
        t = R.masquer("Ajout de PassThePopcorn, avistaz et https://exemple.org/x, 10.0.0.1:80, nyaa.si ; "
                      "build.yml, H.264, v1.0.0-alpha1, " + DEPOT_URL + "/pull/3", noms)
        self.assertEqual(t, "Ajout de tracker privé, tracker privé et [adresse], [adresse], [adresse] ; "
                         "build.yml, H.264, v1.0.0-alpha1, " + DEPOT_URL + "/pull/3")
        masques = {
            "SpeedCD : corrige": "tracker privé : corrige", "speedcd": "tracker privé", "Torrent Syndikat": "tracker privé",
            "secret-cinema": "tracker privé", "Broken Stones": "tracker privé", "PassThePopcornTracker": "tracker privé",
            "IPTorrentsTest": "tracker privé", "M-Team": "tracker privé", "PTP et MAM": "tracker privé et tracker privé",
            "red ops": "red ops", "secret-site.org/rss.xml": "[adresse]", "monsite.fr/liste.torrent": "[adresse]",
            "avistaz.to": "[adresse]", "[2001:db8::1]:6881": "[adresse]", "nouveautes.txt Ed2kUploads.kt": "nouveautes.txt Ed2kUploads.kt",
            DEPOT_URL + "-fork/x": "[adresse]", "Gazelle et UNIT3D": "Gazelle et UNIT3D",
        }
        for avant, apres in masques.items():
            self.assertEqual(R.masquer(avant, noms), apres, avant)
        for f in NotesAnciennes.TEXTES:
            self.assertEqual(R.sensibles_dans(f.read_text(encoding="utf-8"), noms), [], f.name)
        # Aucune information personnelle : prénom (par empreinte), e-mail, identifiant GitHub, auteurs des listes.
        with mock.patch.dict("os.environ", {"PARTAGE_NOMS_PRIVES": "Prenomfictif, Autre"}):
            perso = R.masquer("choix de Prenomfictif ; contact jean.dupont+x@exemple.fr ; merci @quelquun\n"
                              "* Ajout by @auteur-1 in " + DEPOT_URL + "/pull/5\n## New Contributors\n"
                              "* @auteur-1 made their first contribution\n", noms)
        self.assertNotIn("Prenomfictif", perso)
        self.assertIn("choix de le mainteneur", perso)
        self.assertNotIn("dupont", perso)
        self.assertNotIn("auteur-1", perso)
        self.assertNotIn("quelquun", perso)
        self.assertIn(DEPOT_URL + "/pull/5", perso)
        self.assertEqual(R.nettoyer_origine("sur un téléphone récent (OnePlus 15 compris), prendre"),
                         "sur un téléphone récent, prendre")
        # Texte d'origine des anciennes releases (vu le 11 déc. sur v0.2.0, v0.3.3 et build.00758).
        origine = ("La validation sur OnePlus physique reste à faire.\n"
                   "Sur `dchub://hub.exemple.cz:4111`, le moteur a reçu la liste.\n"
                   "* Robots de qualité by @un-robot in " + DEPOT_URL + "/pull/24\n"
                   "## New Contributors\n* @un-robot made their first contribution\n"
                   "Choix de Prenomfictif, joignable à quelqu.un@exemple.fr. Fichier `-sbom.cdx.json`.")
        with mock.patch.dict("os.environ", {"PARTAGE_NOMS_PRIVES": "Prenomfictif"}):
            net = R.nettoyer_origine(origine)
        for interdit in ("OnePlus", "hub.exemple", "@un-robot", "New Contributors", "Prenomfictif", "@exemple.fr"):
            self.assertNotIn(interdit, net)
        self.assertIn("sur téléphone physique", net)
        self.assertIn("`[adresse]`", net)
        self.assertIn("Robots de qualité : " + DEPOT_URL + "/pull/24", net)
        self.assertIn("Choix de le mainteneur", net)
        self.assertIn("`-sbom.cdx.json`", net)  # le reste du texte d'origine n'est pas touché

        self.assertNotIn("OnePlus", (RACINE / ".github/workflows/build.yml").read_text(encoding="utf-8"))
        for f in NotesAnciennes.TEXTES:
            texte = f.read_text(encoding="utf-8")
            self.assertNotRegex(texte, r"(?i)oneplus|@[a-z]", f.name)
            prives = R.noms_prives()  # secret du dépôt en CI, vide en local
            self.assertFalse([m for m in re.findall(r"[A-Za-z]+", texte) if R._norm(m) in prives], f.name)
        self.assertNotRegex((RACINE / ".github/scripts/releases.py").read_text(encoding="utf-8"), r"(?m)^_PERSONNEL\s*=")
        with tempfile.TemporaryDirectory() as d, self.assertRaises(RuntimeError):
            R.noms_sensibles(Path(d))  # jamais de masque vide en silence
        self.assertEqual(R.echapper("<!-- notes-completes:fin --> <details>"), "&lt;!-- notes-completes:fin --&gt; &lt;details&gt;")
        t = R.rendu(contexte_exemple(commits=[{"sha": "0" * 40, "message": "titre " + R.FIN, "url": "u"}]))
        self.assertEqual(t.count(R.FIN), 1)
        en = (RACINE / R.NOUVEAUTES_EN).read_text(encoding="utf-8")
        self.assertEqual(R.sensibles_dans(en, noms), [])
        for anglais in (False, True):  # base et fragments, tels que l'appli les affiche
            self.assertEqual(R.sensibles_dans(R.nouveautes_locales(anglais=anglais), noms), [])
        # Le masque s'applique aussi au texte écrit à la main et aux commits.
        c = contexte_exemple(texte_main="Voir HDBits", commits=[{"sha": "0" * 40, "message": "Corrige Redacted", "url": "u"}],
                             noms=noms)
        t = R.rendu(c)
        self.assertNotIn("HDBits", t)
        self.assertNotIn("Redacted", t)


    def test_RL31_paquets_gardes_adresses_masquees(self):
        m = R.masquer("Bump org.bouncycastle:bcutil from 1.85 by @dependabot[bot] in " + DEPOT_URL + "/pull/39, "
                      "com.squareup.wire:wire-runtime, androidx.compose.ui ; app.exemple.com, org.exemple.org, "
                      "net.tracker.ru, android.dev, jakarta.ee, io.tracker.app, org.prive.gg, com.exemple.com.br")
        self.assertIn("org.bouncycastle:bcutil from 1.85 : " + DEPOT_URL + "/pull/39", m)
        self.assertIn("com.squareup.wire:wire-runtime", m)
        self.assertIn("androidx.compose.ui", m)
        for adresse in ("app.exemple.com", "org.exemple.org", "net.tracker.ru", "android.dev", "jakarta.ee",
                        "io.tracker.app", "org.prive.gg", "com.exemple.com.br", "dependabot"):
            self.assertNotIn(adresse, m)

    def test_RL31_origine_sans_adresse_ni_auteur_ni_appareil(self):
        with mock.patch.dict("os.environ", {"PARTAGE_NOMS_PRIVES": "Jean Dupont\nAlice"}):
            net = R.nettoyer_origine("x.prive.cc 1.2.3.4 @quelquun ; jean.dupont et Jean  Dupont et ALICE ; "
                                     "One Plus 13, OnePlus15 ; fichiers `-sbom.cdx.json` et Partage-P2P-0.1.0-arm64.apk ; "
                                     + DEPOT_URL + "/releases")
        for interdit in ("prive.cc", "1.2.3.4", "@quelquun", "dupont", "Dupont", "ALICE", "Plus"):
            self.assertNotIn(interdit, net)
        self.assertIn("`-sbom.cdx.json`", net)
        self.assertIn("Partage-P2P-0.1.0-arm64.apk", net)
        self.assertIn(DEPOT_URL + "/releases", net)
        self.assertNotIn("OnePlus", R.masquer("OnePlus 15 here"))

    def test_RL31_masque_rapide_sur_textes_hostiles(self):
        import time
        for hostile in ("[" + ":" * 200000, "org." + "a." * 100000, "a" * 200000 + "@", "1." * 100000):
            debut = time.monotonic()
            R.masquer(hostile, ["X"])
            R.nettoyer_origine(hostile)
            self.assertLess(time.monotonic() - debut, 5, hostile[:20])


class JetonExpire(unittest.TestCase):
    def test_RL03_jeton_expire_repli_sur_le_jeton_d_actions(self):
        appels = []

        def faux_run(cmd, input=None, capture_output=True, text=True):
            appels.append(os.environ["GH_TOKEN"])
            ok = os.environ["GH_TOKEN"] == "actions"
            return subprocess.CompletedProcess(cmd, 0 if ok else 1, "{}" if ok else "", "" if ok else "gh: Bad credentials (HTTP 401)")
        with mock.patch.dict("os.environ", {"GH_TOKEN": "expire", "GH_TOKEN_SECOURS": "actions"}), \
                mock.patch.object(R.subprocess, "run", faux_run), redirect_stdout(io.StringIO()):
            self.assertEqual(R.gh("repos/x/y"), {})
            self.assertEqual(R.gh("repos/x/z"), {})
        self.assertEqual(appels, ["expire", "actions", "actions"])
        # Un vrai refus (403, 404) n'est jamais masqué par une bascule.
        appels.clear()

        def refus(cmd, input=None, capture_output=True, text=True):
            appels.append(os.environ["GH_TOKEN"])
            return subprocess.CompletedProcess(cmd, 1, "", "gh: Resource not accessible by integration (HTTP 403)")
        with mock.patch.dict("os.environ", {"GH_TOKEN": "jeton", "GH_TOKEN_SECOURS": "actions"}), \
                mock.patch.object(R.subprocess, "run", refus), redirect_stdout(io.StringIO()):
            with self.assertRaises(RuntimeError):
                R.gh("repos/x/y")
            self.assertEqual(R.fichier_a("main", "a.txt"), "")
        self.assertEqual(appels, ["jeton", "jeton"])
        # Chaque étape qui lit JETON_RELEASES reçoit aussi le jeton de secours, juste en dessous.
        flux = (RACINE / ".github/workflows/releases.yml").read_text(encoding="utf-8")
        self.assertEqual(len(re.findall(r"GH_TOKEN: \$\{\{ secrets\.JETON_RELEASES \|\| github\.token \}\}\n"
                                        r"(?: *#[^\n]*\n)* *GH_TOKEN_SECOURS: \$\{\{ github\.token \}\}", flux)), 2)


class Fragments(unittest.TestCase):
    """Nouveautés en fragments (un fichier par changement) : même assemblage que WhatsNew.assemble."""

    def setUp(self):
        R._NOUVEAUTES_LUES.clear()  # textes lus une fois par passage : chaque test part de zéro
        self.addCleanup(R._NOUVEAUTES_LUES.clear)

    def test_un_fragment_liste_mais_illisible_arrete_la_release(self):
        fichiers = {R.FRAGMENTS + "/fr": '[{"name": "2026-12-25-a.txt", "type": "file"}]'}
        with mock.patch.object(R, "fichier_a", lambda ref, chemin: fichiers.get(chemin, "")):
            with self.assertRaises(RuntimeError):
                R.nouveautes_a("sha")

    def test_chaque_texte_lu_une_fois_par_passage(self):
        appels = []
        def lire(ref, chemin):
            appels.append((ref, chemin))
            return "## 2026-12-24\n# Base\n- b\n" if chemin == R.NOUVEAUTES else ""
        with mock.patch.object(R, "fichier_a", lire):
            R.nouveautes_a("sha")
            R.nouveautes_a("sha")
            R.nouveautes_a("sha", anglais=True)
        self.assertEqual(len(appels), 4)  # base et dossier, en français puis en anglais

    def test_traduction_d_un_seul_fichier_francais_garde_la_base_anglaise(self):
        with tempfile.TemporaryDirectory() as d:
            fr = Path(d) / "fr.txt"
            fr.write_text((RACINE / R.NOUVEAUTES).read_text(encoding="utf-8"), encoding="utf-8")
            with redirect_stdout(io.StringIO()) as out:
                R.main(["traduction", "--fr", str(fr)])
        attendu = len(R.ecarts_traduction((RACINE / R.NOUVEAUTES).read_text(encoding="utf-8"),
                                          (RACINE / R.NOUVEAUTES_EN).read_text(encoding="utf-8")))
        self.assertIn("complète." if not attendu else f"{attendu} écart(s).", out.getvalue())

    def test_sans_fragment_la_base_octet_pour_octet(self):
        for chemin in (R.NOUVEAUTES, R.NOUVEAUTES_EN):
            base = (RACINE / chemin).read_text(encoding="utf-8")
            self.assertEqual(R.assembler_nouveautes(base, []), base)
        self.assertEqual(R.assembler_nouveautes("", []), "")
        self.assertEqual(R.assembler_nouveautes("# A\n- a", []), "# A\n- a")

    def test_fragments_apres_la_base_dans_l_ordre_des_noms(self):
        base = "## 2026-12-24\n# Base\n- une ligne\n"
        t = R.assembler_nouveautes(base, [("2026-12-26-b.txt", "## 2026-12-26\n# Deux\n- d\n\n"),
                               ("2026-12-25-a.txt", "## 2026-12-25\n# Un\n- u")])
        # exactement le texte de WhatsNewTest.fragmentsComeAfterTheBaseInNameOrder
        self.assertEqual(t, base + "\n## 2026-12-25\n# Un\n- u\n\n## 2026-12-26\n# Deux\n- d\n")
        self.assertEqual([(s.titre, s.date) for s in R.lire_sections(t)],
                         [("Base", "2026-12-24"), ("Un", "2026-12-25"), ("Deux", "2026-12-26")])
        self.assertEqual(R.assembler_nouveautes("# Base\n- x", [("2026-12-25-a.txt", "## 2026-12-25\n# Un\n- u")]),
                         "# Base\n- x\n\n## 2026-12-25\n# Un\n- u\n")

    def test_nouveautes_d_un_commit_lit_ses_fragments(self):
        fichiers = {
            R.NOUVEAUTES: "## 2026-12-24\n# Base\n- b\n",
            R.FRAGMENTS + "/fr": '[{"name": "2026-12-25-b.txt", "type": "file"}, {"name": "2026-12-25-a.txt", "type": "file"},'
                                 ' {"name": "LISEZMOI.md", "type": "file"}, {"name": "x.txt", "type": "dir"}]',
            R.FRAGMENTS + "/fr/2026-12-25-a.txt": "## 2026-12-25\n# A\n- a\n",
            R.FRAGMENTS + "/fr/2026-12-25-b.txt": "## 2026-12-25\n# B\n- b\n",
        }
        with mock.patch.object(R, "fichier_a", lambda ref, chemin: fichiers.get(chemin, "")):
            self.assertEqual([s.titre for s in R.lire_sections(R.nouveautes_a("sha"))], ["Base", "A", "B"])
            self.assertEqual(R.nouveautes_a("sha", anglais=True), "")  # dossier absent à ce commit : la base seule
        # Lignes ajoutées entre deux versions : celles des fragments comptent comme celles de la base.
        avant = "## 2026-12-24\n# Base\n- b\n"
        with mock.patch.object(R, "fichier_a", lambda ref, chemin: fichiers.get(chemin, "")):
            neuves = R.nouveautes_ajoutees(avant, R.nouveautes_a("sha"))
        self.assertEqual([(s.titre, s.lignes) for s in neuves], [("A", ["a"]), ("B", ["b"])])

    def test_dossier_illisible_ou_inattendu_sans_fragment(self):
        for brut in ("", "pas du json", '{"message": "Not Found"}', "null"):
            with mock.patch.object(R, "fichier_a", lambda ref, chemin, b=brut: b if chemin.endswith("/fr") else ""):
                self.assertEqual(R.fragments_a("sha", "fr"), [])

    def test_sources_locales(self):
        with tempfile.TemporaryDirectory() as d:
            r = Path(d)
            (r / R.NOUVEAUTES).parent.mkdir(parents=True)
            (r / R.NOUVEAUTES).write_text("## 2026-12-24\n# Base\n- b\n", encoding="utf-8")
            self.assertEqual(R.nouveautes_locales(r), "## 2026-12-24\n# Base\n- b\n")
            (r / R.FRAGMENTS / "fr").mkdir(parents=True)
            (r / R.FRAGMENTS / "fr" / "2026-12-25-a.txt").write_text("## 2026-12-25\n# A\n- a\n", encoding="utf-8")
            (r / R.FRAGMENTS / "fr" / "notes.md").write_text("# non\n", encoding="utf-8")
            self.assertEqual([s.titre for s in R.lire_sections(R.nouveautes_locales(r))], ["Base", "A"])
            self.assertEqual(R.nouveautes_locales(r, anglais=True), "")

    def test_traduction_lit_base_et_fragments(self):
        with mock.patch.object(R, "nouveautes_locales", lambda racine=None, anglais=False:
                               "## 2026-12-25\n# A\n- a\n" if not anglais else ""), redirect_stdout(io.StringIO()) as out:
            R.main(["traduction"])
        self.assertIn("sans traduction anglaise", out.getvalue())
        self.assertIn("fragment anglais du même nom", out.getvalue())


if __name__ == "__main__":
    unittest.main()
