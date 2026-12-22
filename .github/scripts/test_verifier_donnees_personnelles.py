"""Tests du contrôle des données personnelles (cahier DP, un test par ligne au moins).

Tous les noms et adresses ici sont FACTICES : aucun ne désigne une personne réelle.
"""
import importlib.util
import io
import json
import os
import re
import subprocess
import sys
import tempfile
import unittest
from contextlib import redirect_stdout

ICI = os.path.dirname(os.path.abspath(__file__))
RACINE = os.path.dirname(os.path.dirname(ICI))
SCRIPT = os.path.join(ICI, "verifier-donnees-personnelles.py")
WORKFLOW = os.path.join(RACINE, ".github", "workflows", "donnees-personnelles.yml")
WORKFLOW_TEXTES = os.path.join(RACINE, ".github", "workflows", "donnees-personnelles-textes.yml")

spec = importlib.util.spec_from_file_location("vdp", SCRIPT)
vdp = importlib.util.module_from_spec(spec)
spec.loader.exec_module(vdp)

NOM = "Zéphyrin, Tartempion"
MAIL = "zephyrin.factice42@gmail.com"


def motifs(noms=NOM + ", " + MAIL):
    return vdp.Regles(noms)


VIDE = vdp.Regles("")


class AvecMailFactice(unittest.TestCase):
    pass


class DP1DepotPropre(unittest.TestCase):
    """DP-1 et DP-2 : le dépôt ne contient aucune donnée personnelle (noms du secret en CI,
    adresses mail privées par empreinte, adresses de messagerie grand public hors code tiers)."""

    def test_depot_sans_donnee_personnelle(self):
        # Seulement le nombre : un échec ne doit jamais afficher un chemin qui contiendrait un nom.
        self.assertEqual(0, len(vdp.parcourir(RACINE, vdp.regles_du_secret())))


class DP3Noms(unittest.TestCase):
    """DP-3 : un nom privé est trouvé quelle que soit son écriture."""

    def test_ecritures(self):
        m = motifs()
        for ligne in ["// règle de Zéphyrin (9 déc.)", "ZEPHYRIN a choisi", "Pseudo_Zephyrin", "valeurZephyrinTest",
                      "nick=zéphyrin", "M. Tartempion", "zephyrin-tartempion", "Zéphyrin  Tartempion",
                      "zephyrin42", "ZEPHYRINTest", "Tartempion\u2019s rule"]:
            self.assertTrue(vdp.examiner(ligne, "f", m), ligne)

    def test_pas_de_faux_positif(self):
        m = motifs()
        for ligne in ["zephyrinesque", "Tartempions", "le mainteneur a choisi", "pseudo=Exemple"]:
            self.assertEqual([], vdp.examiner(ligne, "f", m), ligne)

    def test_majuscule_interne_et_tiret_du_secret(self):
        m = motifs("MacFactice, Jean-Factice")
        for ligne in ["macfactice", "MACFACTICE", "MacFactice", "jean factice", "jean_factice", "JeanFactice", "jean-factice"]:
            self.assertTrue(vdp.examiner(ligne, "f", m), ligne)

    def test_expression_de_plusieurs_mots(self):
        m = motifs("Rue des Lilas Factices")
        for ligne in ["habite rue des lilas factices", "Rue-des-Lilas-Factices", "RUE DES LILAS FACTICES."]:
            self.assertTrue(vdp.examiner(ligne, "f", m), ligne)
        self.assertEqual([], vdp.examiner("rue des lilas", "f", m))

    def test_separateurs_du_secret(self):
        self.assertEqual({"zephyrin", "tartempion", "z t"}, vdp.Regles("Zéphyrin, Tartempion;\nZ T\n x ").phrases)


class DP4MailPrive(AvecMailFactice):
    """DP-4 : une adresse privée du secret est trouvée (complète, partie locale, morceau avec chiffre),
    même dans le code tiers ; aucune adresse ni empreinte n'est écrite dans le script."""

    def test_adresse_complete_et_morceaux(self):
        m = vdp.Regles(MAIL)
        for ligne in ["contact : " + MAIL, "Zephyrin.Factice42@GMAIL.com", "compte zephyrin.factice42", "id factice42",
                      "zephyrin.factice42@exemple-perso.fr", "x.factice42"]:
            self.assertTrue(vdp.examiner(ligne, "f", m, tiers=True), ligne)
        self.assertEqual([], vdp.examiner("le mot factice seul", "f", m))
        self.assertTrue(m.mail("ZEPHYRIN.FACTICE42@gmail.com"))
        self.assertFalse(m.mail("autre@example.org"))

    def test_rien_dans_le_script(self):
        with open(SCRIPT, encoding="utf-8") as f:
            texte = f.read()
        self.assertNotRegex(texte, r"[0-9a-f]{20,}")
        self.assertNotIn("EMPREINTES", texte)


class DP5MailGrandPublic(unittest.TestCase):
    """DP-5 : une adresse de messagerie grand public est bloquée, sauf dans le code tiers."""

    def test_bloquee(self):
        self.assertTrue(vdp.examiner("écrire à quelquun@gmail.com", "app/x.kt", VIDE))
        self.assertTrue(vdp.examiner("a@outlook.fr", "docs/x.md", VIDE))

    def test_permise(self):
        self.assertEqual([], vdp.examiner("utilisateur.test@example.org", "f", VIDE))
        self.assertEqual([], vdp.examiner("49699333+dependabot[bot]@users.noreply.github.com", "f", VIDE))
        self.assertEqual([], vdp.examiner("auteur@gmail.com", "third-party/jed2k/LICENSE.txt", VIDE, tiers=vdp.est_tiers("third-party/jed2k/LICENSE.txt")))
        self.assertTrue(vdp.est_tiers("third-party/jed2k/src/A.java"))
        self.assertTrue(vdp.est_tiers("native/i2pd/LICENSE"))
        self.assertFalse(vdp.est_tiers("app/src/main/A.kt"))


class DP6RequestedBy(unittest.TestCase):
    """DP-6 : la ligne « Requested by » d'une description de PR est bloquée, le commentaire HTML reste permis."""

    def test_requested_by(self):
        corps = '<!-- claude-projects-attribution: {"github_login":"x"} -->\n_Requested by **Quelquun** · [project thread](https://x)_\n'
        trouves = vdp.verifier_evenement({"pull_request": {"title": "t", "body": corps}}, VIDE)
        self.assertEqual(1, len(trouves))
        self.assertEqual(2, trouves[0][1])
        propre = vdp.verifier_evenement({"pull_request": {"title": "t", "body": corps.splitlines()[0]}}, VIDE)
        self.assertEqual([], propre)


class DP7Commits(AvecMailFactice):
    """DP-7 : messages, auteurs et adresses des commits (format API et format push)."""

    def test_commits(self):
        api = [{"sha": "abcdef123", "commit": {"message": "Choix de Zéphyrin", "author": {"name": "x", "email": "x@example.org"}, "committer": {"name": "GitHub", "email": "noreply@github.com"}}}]
        push = [{"id": "1234567890", "message": "ok", "author": {"name": "Tartempion", "email": MAIL}, "committer": {"name": "GitHub", "email": "noreply@github.com"}}]
        t = vdp.verifier_commits(api, motifs())
        self.assertEqual(1, len(t))
        self.assertIn("abcdef1", t[0][0])
        t = vdp.verifier_commits(push, motifs())
        natures = " ".join(x[2] for x in t)
        self.assertIn("adresse mail privée", natures)
        self.assertIn("nom privé", natures)
        self.assertEqual([], vdp.verifier_commits([{"sha": "1", "commit": {"message": "propre", "author": {"name": "Claude", "email": "noreply@anthropic.com"}}}], motifs()))
        # Poussée sur main (fusion faite sur le site) : avertissement seulement pour les métadonnées.
        av = []
        self.assertEqual([], vdp.verifier_commits(push, motifs(), av))
        self.assertEqual(2, len(av))


class DP8TitreBrancheFichier(unittest.TestCase):
    """DP-8 : le titre, le nom de branche et les noms de fichiers sont vérifiés aussi."""

    def test_titre_branche(self):
        t = vdp.verifier_evenement({"pull_request": {"title": "Réglages de Zéphyrin", "body": "", "head": {"ref": "fix/tartempion"}}}, motifs())
        self.assertEqual({"titre de la PR", "nom de la branche"}, {x[0] for x in t})

    def test_nom_de_fichier(self):
        with tempfile.TemporaryDirectory() as d:
            with open(os.path.join(d, "ReglagesDeZephyrinTest.kt"), "w") as f:
                f.write("class A\n")
            os.makedirs(os.path.join(d, "Tartempion"))
            with open(os.path.join(d, "Tartempion", "a.md"), "w") as f:
                f.write("ok\n")
            t = vdp.parcourir(d, motifs())
            self.assertEqual(2, len(t))
            self.assertTrue(all("nom de fichier" in x[2] for x in t))
            # Le chemin affiché masque le morceau privé.
            self.assertEqual({"***", "***/a.md"}, {x[0] for x in t})


class DP9JamaisEnClair(unittest.TestCase):
    """DP-9 : la sortie ne cite jamais la donnée trouvée ; en CI, chaque variante est masquée."""

    def test_masques(self):
        v = motifs().masques()
        for x in ("Zéphyrin", "zephyrin", "ZÉPHYRIN", "Tartempion", MAIL):
            self.assertIn(x, v)
        with tempfile.TemporaryDirectory() as d:
            env = dict(os.environ, PARTAGE_NOMS_PRIVES=NOM, GITHUB_ACTIONS="true")
            r = subprocess.run([sys.executable, "-I", SCRIPT, "--arbre", d], capture_output=True, text=True, env=env)
            masques = [l for l in r.stdout.splitlines() if l.startswith("::add-mask::")]
            self.assertTrue(masques)
            self.assertNotIn("zephyrin", "\n".join(l for l in r.stdout.splitlines() if not l.startswith("::add-mask::")).lower())

    def test_sortie(self):
        with tempfile.TemporaryDirectory() as d:
            with open(os.path.join(d, "a.md"), "w") as f:
                f.write("Demandé par Zéphyrin Tartempion\n")
            # Hors CI (les lignes ::add-mask:: de la CI sont lues par GitHub, jamais affichées).
            env = dict(os.environ, PARTAGE_NOMS_PRIVES=NOM, GITHUB_ACTIONS="false")
            r = subprocess.run([sys.executable, "-I", SCRIPT, "--arbre", d], capture_output=True, text=True, env=env)
            self.assertEqual(1, r.returncode)
            sortie = (r.stdout + r.stderr).lower()
            self.assertIn("a.md:1", sortie)
            self.assertNotIn("zéphyrin", sortie)
            self.assertNotIn("zephyrin", sortie)
            self.assertNotIn("tartempion", sortie)


class DP10SansSecret(unittest.TestCase):
    """DP-10 : sans le secret, avertissement visible et succès sur un dépôt propre."""

    def test_sans_secret(self):
        with tempfile.TemporaryDirectory() as d:
            with open(os.path.join(d, "a.md"), "w") as f:
                f.write("Rien de personnel ici.\n")
            env = {k: v for k, v in os.environ.items() if k != "PARTAGE_NOMS_PRIVES"}
            r = subprocess.run([sys.executable, "-I", SCRIPT, "--arbre", d], capture_output=True, text=True, env=env)
            self.assertEqual(0, r.returncode)
            self.assertIn("::warning::", r.stdout)


class DP11Ignores(unittest.TestCase):
    """DP-11 : binaires et .git ignorés ; fichiers suivis vérifiés où qu'ils soient ; cible des liens,
    UTF-16 et ce script lui-même vérifiés ; gros fichiers signalés."""

    def test_suivis_par_git(self):
        with tempfile.TemporaryDirectory() as d:
            os.makedirs(os.path.join(d, "docs", "build"))
            with open(os.path.join(d, "docs", "build", "x.md"), "w") as f:
                f.write("Zephyrin\n")
            with open(os.path.join(d, "utf16.txt"), "wb") as f:
                f.write("\ufeffTartempion\n".encode("utf-16-le"))
            os.symlink("../Tartempion/secret", os.path.join(d, "lien"))
            subprocess.run(["git", "init", "-q", d], check=True)
            subprocess.run(["git", "-C", d, "add", "-A"], check=True)
            t = vdp.parcourir(d, motifs())
            self.assertEqual({"docs/build/x.md", "utf16.txt", "lien"}, {x[0] for x in t})

    def test_soi_meme_et_gros_fichier(self):
        with tempfile.TemporaryDirectory() as d:
            os.makedirs(os.path.join(d, ".github", "scripts"))
            with open(os.path.join(d, ".github", "scripts", "verifier-donnees-personnelles.py"), "w") as f:
                f.write("x = 'Zephyrin'\ny = 'a@gmail.com'\n")
            with open(os.path.join(d, "gros.txt"), "w") as f:
                f.write("a" * (vdp.TAILLE_MAX + 1))
            av = []
            t = vdp.parcourir(d, motifs(), av)
            self.assertEqual([(".github/scripts/verifier-donnees-personnelles.py", 1)], [x[:2] for x in t])
            self.assertEqual(1, len(av))

    def test_ignores(self):
        with tempfile.TemporaryDirectory() as d:
            with open(os.path.join(d, "image.png"), "wb") as f:
                f.write(b"\x89PNG\0\0Zephyrin")
            os.makedirs(os.path.join(d, ".git"))
            with open(os.path.join(d, ".git", "COMMIT_EDITMSG"), "w") as f:
                f.write("Zephyrin\n")
            dehors = tempfile.NamedTemporaryFile("w", suffix=".txt", delete=False)
            dehors.write("Zephyrin\n")
            dehors.close()
            try:
                # Le CONTENU visé par un lien n'est jamais lu (il peut sortir du dépôt) ; seule sa cible l'est.
                os.symlink(dehors.name, os.path.join(d, "lien.txt"))
                self.assertEqual([], vdp.parcourir(d, motifs()))
            finally:
                os.unlink(dehors.name)


class DP12Workflow(unittest.TestCase):
    """DP-12 : le robot lit la PR comme des données, avec le script de main, sans jeton conservé."""

    def setUp(self):
        with open(WORKFLOW, encoding="utf-8") as f:
            self.wf = f.read()
        with open(WORKFLOW_TEXTES, encoding="utf-8") as f:
            self.textes = f.read()

    def test_securite(self):
        for wf in (self.wf, self.textes):
            # Jamais de contexte privilégié : pull_request_target est refusé par GitHub sur un
            # dépôt public (le job des textes n'a jamais tourné tant qu'il en dépendait).
            self.assertNotRegex(wf, r"(?m)^  pull_request_target:")
            self.assertNotIn("github.event.pull_request.head", wf)
            self.assertEqual(wf.count("uses: actions/checkout@"), wf.count("persist-credentials: false"))
            self.assertEqual(wf.count("python3 .github"), 0)
            # Le titre et la description ne passent jamais par une expression dans un script (injection).
            self.assertNotRegex(wf, r"\$\{\{\s*github\.event\.pull_request\.(title|body|head)")
            # Le secret n'est donné que par env:.
            for ligne in wf.splitlines():
                if "secrets.PARTAGE_NOMS_PRIVES" in ligne:
                    self.assertRegex(ligne, r"^\s*PARTAGE_NOMS_PRIVES: \$\{\{ secrets\.PARTAGE_NOMS_PRIVES \}\}$")
            self.assertRegex(wf, r"(?m)^permissions:\n  contents: read$")
        # Les textes sont lus avec le script de main, jamais avec celui de la PR.
        self.assertIn("ref: ${{ github.event.repository.default_branch }}", self.textes)
        self.assertEqual(1, self.textes.count("uses: actions/checkout@"))
        self.assertIn("--evenement \"$GITHUB_EVENT_PATH\" --commits", self.textes)
        self.assertIn("pulls/$NUMERO/commits?per_page=100&page=$page", self.textes)
        # Le workflow des fichiers ne relit plus les textes (sinon deux exécutions d'un même
        # workflow pour un commit, et le verdict ne lit que la dernière).
        self.assertNotIn("--evenement", self.wf)

    def test_declencheurs(self):
        for d in ("pull_request:", "push:", "schedule:", "workflow_dispatch:", "merge_group:"):
            self.assertIn(d, self.wf)
        # Sans « edited », un titre ou une description modifié après coup ne serait jamais relu.
        self.assertRegex(self.textes, r"(?m)^  pull_request:\n    types: \[opened, edited, reopened, synchronize, ready_for_review\]\n    branches: \[main\]$")

    def test_verdict(self):
        """Le verdict « Tous les robots » est recalculé à la fin de chacun des deux workflows."""
        with open(os.path.join(RACINE, ".github", "workflows", "verdict.yml"), encoding="utf-8") as f:
            verdict = f.read()
        for wf in (self.wf, self.textes):
            nom = re.search(r"(?m)^name: (.+)$", wf).group(1)
            self.assertIn("      - " + nom + "\n", verdict)


class DP19Documentation(unittest.TestCase):
    """DP-19 : le contrôle est documenté pour les contributeurs."""

    def test_documentation(self):
        with open(os.path.join(RACINE, "docs", "README.md"), encoding="utf-8") as f:
            doc = f.read()
        self.assertIn("donnees-personnelles.yml", doc)
        self.assertIn("PARTAGE_NOMS_PRIVES", doc)
        self.assertIn("le mainteneur", doc)


class DP13Publications(AvecMailFactice):
    """DP-13 : vérification quotidienne de toutes les PR, commentaires, tickets et notes de release."""

    def test_publications(self):
        pulls = [{"number": 7, "title": "ok", "body": "_Requested by **X**_"}, {"number": 8, "title": "ok", "body": "propre"}]
        coms = [{"id": 1, "body": "merci Zéphyrin"}, {"id": 2, "title": "Ticket de Tartempion", "body": ""}, {"id": 3, "body": "rien"}]
        rels = [{"tag_name": "v1", "name": "v1", "body": "écrire à " + MAIL}]
        t = vdp.verifier_publications(pulls, coms, rels, motifs())
        lieux = sorted(x[0] for x in t)
        self.assertEqual(["PR 7 (description de la PR)", "commentaire 1", "commentaire 2", "release v1"], lieux)

    def test_ligne_de_commande(self):
        with tempfile.TemporaryDirectory() as d:
            p = os.path.join(d, "p.json")
            with open(p, "w") as f:
                json.dump([{"number": 1, "title": "t", "body": "propre"}], f)
            with redirect_stdout(io.StringIO()):
                self.assertEqual(0, vdp.main(["--pulls", p]))


class DP14Normalisation(unittest.TestCase):
    """DP-14 : accents, majuscules, camelCase et snake_case sont normalisés."""

    def test_normaliser(self):
        self.assertEqual("pseudo zephyrin test", vdp.normaliser("Pseudo_ZéphyrinTest"))
        self.assertEqual("eleve", vdp.normaliser("ÉLÈVE"))


class DP15Concurrence(unittest.TestCase):
    """DP-15 : une poussée ou le passage quotidien n'est jamais annulé par le suivant."""

    def test_concurrence(self):
        with open(WORKFLOW, encoding="utf-8") as f:
            wf = f.read()
        self.assertIn("cancel-in-progress: ${{ github.event_name == 'pull_request' }}", wf)
        self.assertIn("${{ github.event_name }}-${{ github.event.pull_request.number || github.run_id }}", wf)
        self.assertIn("--commits-pousses", wf)
        self.assertIn("select(.pull_request == null)", wf)


class Telephone(unittest.TestCase):
    """Constat 23 de la relecture du lot 3 du site : un numéro de téléphone est une donnée personnelle.

    Les numéros sont factices et assemblés à l'exécution, pour que ce fichier ne soit pas signalé."""

    def trouve(self, texte):
        return [n for _, _, n in vdp.examiner(texte, "f.md", VIDE)]

    def test_numeros_signales(self):
        for t in ("Appeler le 01" + " 99 00 12 34.", "tel : 06" + "-39-98-00-00", "+33" + " 1 99 00 12 34",
                  "+33" + ".6.39.98.00.00", "+1" + " 202 555 0143", "numéro de 06" + " 39 98 00 00",
                  "fa 06" + " 39 98 00 00 de Paris"):
            self.assertIn("numéro de téléphone : à retirer", self.trouve(t), t)

    def test_le_numero_n_est_jamais_recopie(self):
        with tempfile.TemporaryDirectory() as d:
            f = os.path.join(d, "t.md")
            with open(f, "w", encoding="utf-8") as h:
                h.write("joindre le 06" + " 39 98 00 00\n")
            sortie = io.StringIO()
            with redirect_stdout(sortie):
                self.assertEqual(vdp.main(["--texte", f]), 1)
        self.assertIn("numéro de téléphone", sortie.getvalue())
        self.assertNotIn("39 98", sortie.getvalue())

    def test_pas_de_faux_positif(self):
        for t in ("taille 0639980000 octets", "version 1.06" + " 39 98 00 00", "2026-12-21 06:40:12",
                  "45 00 00 80 F6 04 40 00 01 11 D3 6B", "IP 192.0.2.10:6881", "ports 6881 6882 6883",
                  "`03" + " 07 00 00 00` : en-tête", "```\n03" + " 07 00 00 00\n```"):
            self.assertEqual(self.trouve(t), [], t)

    def test_html_produit_code_et_index_de_recherche(self):
        n = "06" + " 39 98 00 00"
        page = "<p>texte</p>\n<pre><code>03" + " 07 00 00 00\n45 00</code></pre>\n<p><code>" + n + "</code></p>\n<p>appeler le " + n + "</p>\n"
        self.assertEqual([l for _, l, _ in vdp.examiner(page, "docs/a.html", VIDE)], [5])
        self.assertEqual(vdp.examiner('[{"x": "03' + ' 07 00 00 00"}]', "en/recherche.json", VIDE), [])
        self.assertTrue(vdp.examiner('[{"x": "' + n + '"}]', "interop/donnees.json", VIDE))

    def test_tout_le_depot_sans_faux_positif(self):
        r = subprocess.run([sys.executable, SCRIPT, "--arbre", RACINE], capture_output=True, text=True,
                           env=dict(os.environ, PARTAGE_NOMS_PRIVES=""))
        self.assertNotIn("numéro de téléphone", r.stdout)

if __name__ == "__main__":
    unittest.main()
