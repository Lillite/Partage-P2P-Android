"""Tests du robot GitHub vers Discord (cahier SI, lot 3 : SI-60 à SI-63).

Lancer : python3 -m unittest discover -v -s .github/scripts/tests -p test_discord.py
"""
import datetime as dt
import importlib.util
import io
import json
import os
import pathlib
import re
import subprocess
import sys
import tempfile
import unittest
from unittest import mock

ICI = pathlib.Path(__file__).resolve().parent
SCRIPTS = ICI.parent
DEPOT = SCRIPTS.parent.parent

spec = importlib.util.spec_from_file_location("discord_robot", SCRIPTS / "discord.py")
D = importlib.util.module_from_spec(spec)
spec.loader.exec_module(D)

RELEASE = {"tag_name": "v1.0.0-alpha1-build.01283", "name": "Partage P2P 1.0.0-alpha1 (build 1283)", "prerelease": True, "draft": False,
           "html_url": "https://github.com/Lillite/Partage-P2P-Android/releases/tag/v1.0.0-alpha1-build.01283",
           "assets": [{"name": "PartageP2P-v1.0.0-alpha1-build.01283-arm64-v8a.apk", "digest": "sha256:" + "a" * 64},
                      {"name": "PartageP2P-v1.0.0-alpha1-build.01283-universal.apk", "digest": "sha256:" + "b" * 64},
                      {"name": "sbom.json", "digest": "sha256:" + "c" * 64}]}
WEBHOOK = "https://discord.com/api/webhooks/123456789012345678/abcDEF_ghi-JKL"


class Reponse:
    status = 200

    def __enter__(self):
        return self

    def __exit__(self, *a):
        return False


class FauxEnvoi:
    def __init__(self):
        self.requetes = []

    def __call__(self, req, timeout=None):
        self.requetes.append(req)
        return Reponse()


def ecrire_jsonl(f: pathlib.Path, lignes):
    f.parent.mkdir(parents=True, exist_ok=True)
    f.write_text("".join(json.dumps(l) + "\n" for l in lignes), encoding="utf-8")


class DiscordTest(unittest.TestCase):
    def setUp(self):
        self.resume = tempfile.NamedTemporaryFile("w+", delete=False, suffix=".md")
        self.resume.close()
        self.env = mock.patch.dict(os.environ, {"GITHUB_STEP_SUMMARY": self.resume.name}, clear=False)
        self.env.start()
        os.environ.pop("DISCORD_WEBHOOK_ANNONCES", None)
        os.environ.pop("DISCORD_WEBHOOK_ROBOTS", None)

    def tearDown(self):
        self.env.stop()
        os.unlink(self.resume.name)

    def lire_resume(self):
        return pathlib.Path(self.resume.name).read_text(encoding="utf-8")

    # --------------------------------------------------------------- SI-61 messages
    def test_si61_release_fr_en_lien_et_empreintes(self):
        m = D.message_release(RELEASE)
        self.assertIn("Partage P2P 1.0.0-alpha1 (build 1283)", m)
        self.assertIn("Nouvelle version disponible", m)
        self.assertIn("New version available", m)
        self.assertIn(RELEASE["html_url"], m)
        self.assertIn("pré-version / pre-release", m)
        self.assertIn("a" * 64, m)
        self.assertIn("b" * 64, m)
        self.assertNotIn("c" * 64, m)  # seulement les APK
        self.assertIn("telecharger.html", m)

    def test_si61_release_brouillon_ignoree(self):
        with tempfile.TemporaryDirectory() as t:
            f = pathlib.Path(t) / "ev.json"
            f.write_text(json.dumps({"release": dict(RELEASE, draft=True)}), encoding="utf-8")
            self.assertEqual(D.main(["release", "--evenement", str(f), "--racine", str(DEPOT)]), 0)
        self.assertIn("rien à annoncer", self.lire_resume())

    def test_si61_pr_fusionnees_seulement(self):
        m = D.message_pr([{"number": 160, "title": "Connexion lot 6f", "merged_at": "2026-12-21T10:00:00Z", "html_url": "https://github.com/x/y/pull/160"},
                          {"number": 161, "title": "Pas fusionnée", "merged_at": None, "html_url": "https://github.com/x/y/pull/161"}])
        self.assertIn("#160 Connexion lot 6f", m)
        self.assertNotIn("161", m)
        self.assertIsNone(D.message_pr([]))

    def test_si61_ticket_et_pas_les_pr(self):
        self.assertIn("#12 Plantage", D.message_ticket({"number": 12, "title": "Plantage\nau démarrage", "html_url": "https://github.com/x/y/issues/12"}).replace(" au démarrage", ""))
        self.assertIsNone(D.message_ticket({"number": 13, "title": "x", "pull_request": {}}))

    def test_si61_regression_interop_et_reproductible(self):
        with tempfile.TemporaryDirectory() as t:
            d = pathlib.Path(t)
            ok = {"client": "aMule", "scenario": "s1", "libelle": "Nous envoyons", "statut": "reussi"}
            ecrire_jsonl(d / "interop" / "historique.jsonl", [
                {"date": "2026-12-20T06:40:00+00:00", "cases": [ok, dict(ok, scenario="s2", statut="echec")]},
                {"date": "2026-12-21T06:40:00+00:00", "cases": [dict(ok, statut="echec"), dict(ok, scenario="s2", statut="echec")]}])
            ecrire_jsonl(d / "reproductible" / "historique.jsonl", [
                {"date": "2026-12-20T09:00:00+00:00", "reproductible": True}, {"date": "2026-12-21T07:00:00+00:00", "reproductible": False}])
            m = D.message_regression(d, dt.datetime(2026, 12, 21, 8, 15, tzinfo=dt.timezone.utc))
            self.assertIn("(1)", m)                      # s2 échouait déjà : pas une régression
            self.assertIn("aMule : Nous envoyons", m)
            self.assertIn("non reproductible", m)
            # Mesures trop anciennes : rien (pas de message répété chaque jour)
            self.assertIsNone(D.message_regression(d, dt.datetime(2026, 12, 23, 8, 15, tzinfo=dt.timezone.utc)))

    def test_si61_regression_regles_de_tableaux_py(self):
        with tempfile.TemporaryDirectory() as t:
            d = pathlib.Path(t)
            ecrire_jsonl(d / "interop" / "historique.jsonl", [
                [], 1,  # lignes valides mais pas des objets : ignorées
                {"date": "2026-12-20T06:40:00", "cases": [{"client": "x", "scenario": "s", "statut": "reussi"}]},
                {"date": "2026-12-21T06:40:00", "cases": [{"client": "Interop", "scenario": "execution", "libelle": "job tombé", "statut": "echec"}]}])
            # Double compilation non identique après une release identique : pas une régression de release.
            ecrire_jsonl(d / "reproductible" / "historique.jsonl", [
                {"date": "2026-12-20T09:00:00+00:00", "mode": "release", "reproductible": True},
                {"date": "2026-12-21T07:00:00+00:00", "mode": "double", "reproductible": False}])
            m = D.message_regression(d, dt.datetime(2026, 12, 21, 8, 15))  # dates sans fuseau : UTC
            self.assertIn("job tombé", m)
            self.assertNotIn("reproductible", m)
            ecrire_jsonl(d / "reproductible" / "historique.jsonl", [
                {"date": "2026-12-19T09:00:00+00:00", "mode": "release", "reproductible": True},
                {"date": "2026-12-20T09:00:00+00:00", "mode": "double", "reproductible": True},
                {"date": "2026-12-21T07:00:00+00:00", "mode": "release", "reproductible": False}])
            self.assertIn("non reproductible", D.message_regression(d, dt.datetime(2026, 12, 21, 8, 15)))
            # Une fois par jour : une mesure de plus de 24 h n'est pas annoncée une deuxième fois.
            self.assertIsNone(D.message_regression(d, dt.datetime(2026, 12, 22, 8, 15)))

    def test_si61_aucune_regression(self):
        with tempfile.TemporaryDirectory() as t:
            self.assertIsNone(D.message_regression(pathlib.Path(t), dt.datetime.now(dt.timezone.utc)))

    def test_si61_robot_branche_sur_les_bons_evenements(self):
        wf = (DEPOT / ".github" / "workflows" / "discord.yml").read_text(encoding="utf-8")
        for x in ("release:", "types: [published]", "push:", "issues:", "types: [opened]", "schedule:", "DISCORD_WEBHOOK_ANNONCES",
                  "DISCORD_WEBHOOK_ROBOTS", "persist-credentials: false", "discord.py release", "discord.py pr", "discord.py ticket", "discord.py regression"):
            self.assertIn(x, wf)
        self.assertNotIn("pull_request_target", wf)
        # Releases créées par le jeton du robot : annonce après « Compilation et tests » réussie,
        # retrouvée par son commit ; aucun groupe de concurrence (il annulerait des tickets).
        self.assertIn("workflows: ['Compilation et tests']", wf)
        self.assertIn("--sha \"$SHA\"", wf)
        # Quelle que soit la conclusion (un job annexe en échec n'empêche pas la release) ; une
        # release d'avant le début de l'exécution n'est pas reprise (relance d'un job).
        self.assertNotIn("workflow_run.conclusion", wf)
        self.assertIn('--etiquette "$ETIQUETTE" --depuis "$DEPUIS"', wf)
        self.assertIn("DEPUIS: ${{ github.event.workflow_run.run_started_at }}", wf)
        self.assertEqual(wf.count("DISCORD_NOMS_AUTOMOD: ${{ secrets.DISCORD_NOMS_AUTOMOD }}"), 4)
        self.assertNotRegex(wf, r"(?m)^concurrency:")
        self.assertIn("jq -r '.commits[].id'", wf)
        self.assertEqual(wf.count("PARTAGE_NOMS_PRIVES: ${{ secrets.PARTAGE_NOMS_PRIVES }}"), 4)
        self.assertIn("envoyer:", wf)
        self.assertRegex(wf, r"(?m)^defaults:\n  run:\n    shell: bash$")
        # La release est bien créée avec --target "$GITHUB_SHA" (ce que --sha cherche).
        build = (DEPOT / ".github" / "workflows" / "build.yml").read_text(encoding="utf-8")
        self.assertIn('--target "$GITHUB_SHA"', build)

    def test_si61_release_retrouvee_par_son_commit(self):
        with tempfile.TemporaryDirectory() as t:
            f = pathlib.Path(t) / "releases.json"
            f.write_text(json.dumps([dict(RELEASE, target_commitish="b" * 40, name="Autre"), dict(RELEASE, target_commitish="a" * 40)]), encoding="utf-8")
            self.assertEqual(D.main(["release", "--releases", str(f), "--sha", "a" * 40, "--racine", str(DEPOT), "--essai"]), 0)
            self.assertIn("build 1283", self.lire_resume())
            self.assertNotIn("Autre", self.lire_resume())
            self.assertEqual(D.main(["release", "--releases", str(f), "--sha", "c" * 40, "--racine", str(DEPOT)]), 0)
            self.assertIn("rien à annoncer", self.lire_resume())

    def test_si61_release_d_une_etiquette_v_et_pas_de_doublon_a_la_relance(self):
        # Étiquette v* poussée par le mainteneur : GitHub garde la branche par défaut en target_commitish.
        v = dict(RELEASE, tag_name="v1.0.0", target_commitish="main", created_at="2026-12-22T10:05:00Z")
        self.assertIs(D.release_du_commit([v], "a" * 40, "v1.0.0", "2026-12-22T10:00:00Z"), v)
        self.assertEqual(D.release_du_commit([v], "a" * 40, "main", "2026-12-22T10:00:00Z"), {})
        # Relance d'un job après la publication : la release est plus ancienne que l'exécution.
        self.assertEqual(D.release_du_commit([v], "a" * 40, "v1.0.0", "2026-12-22T11:00:00Z"), {})
        b = dict(RELEASE, target_commitish="a" * 40, created_at="2026-12-22T10:05:00Z")
        self.assertIs(D.release_du_commit([b], "a" * 40, "main", "2026-12-22T10:00:00Z"), b)
        self.assertEqual(D.release_du_commit([b], "a" * 40, "main", "2026-12-22T10:06:00Z"), {})
        self.assertEqual(D.release_du_commit(None, "a" * 40), {})

    def test_si61_beaucoup_de_pr_aucune_perdue_et_une_refusee_n_arrete_pas_les_autres(self):
        envoi = FauxEnvoi()
        prs = [{"number": i, "merged_at": "x", "title": "Titre assez long " * 10 + str(i),
                "html_url": f"https://github.com/x/y/pull/{i}"} for i in range(1, 31)]
        prs.append({"number": 99, "merged_at": "x", "title": "voir magnet:?xt=urn:btih:" + "a" * 40, "html_url": ""})
        code = D.publier_lignes("robots", D.message_pr(prs), False, DEPOT, env={"DISCORD_WEBHOOK_ROBOTS": WEBHOOK}, ouvrir=envoi)
        self.assertEqual(code, 0)
        corps = [json.loads(r.data)["content"] for r in envoi.requetes]
        self.assertGreater(len(corps), 1)
        self.assertTrue(all(len(c) <= D.LIMITE for c in corps))
        tout = "\n".join(corps)
        for i in range(1, 31):
            self.assertIn(f"#{i} ", tout)
        self.assertNotIn("#99", tout)
        self.assertIn("refusée", self.lire_resume())

    def test_si62_numero_entre_accents_graves_refuse(self):
        envoi = FauxEnvoi()
        texte = D.message_ticket({"number": 6, "title": "`+33" + " 6 39 98 00 00`", "html_url": ""})
        D.publier("robots", texte, False, DEPOT, env={"DISCORD_WEBHOOK_ROBOTS": WEBHOOK}, ouvrir=envoi, refus_bloquant=False)
        self.assertEqual(envoi.requetes, [])

    def test_si60_noms_du_secret_facultatif(self):
        env = {"DISCORD_NOMS_AUTOMOD": "Nom Factice Un, autrefactice"}
        self.assertTrue(D.interdit_par_automod("ticket sur nom  factice un", DEPOT, env))
        self.assertTrue(D.interdit_par_automod("AutreFactice ne marche pas", DEPOT, env))
        self.assertFalse(D.interdit_par_automod("AutreFactice ne marche pas", DEPOT, {}))

    def test_si62_coupure_reseau_ou_secret_invalide_sans_trace(self):
        def coupe(req, timeout=None):
            raise TimeoutError("lecture")
        code = D.publier("annonces", "Bonjour", False, DEPOT, env={"DISCORD_WEBHOOK_ANNONCES": WEBHOOK}, ouvrir=coupe)
        self.assertEqual(code, 4)
        self.assertIn("injoignable (TimeoutError)", self.lire_resume())
        code = D.publier("annonces", "Bonjour", False, DEPOT, env={"DISCORD_WEBHOOK_ANNONCES": "https://exemple.invalid/x"}, ouvrir=coupe)
        self.assertEqual(code, 4)
        self.assertNotIn("exemple.invalid", self.lire_resume())

    # --------------------------------------------------------------- SI-62 sans mention, contrôlé
    def test_si62_aucune_mention_ni_apercu(self):
        c = D.charge("Salut @everyone et @here, <@123456> <@&42> <#99>")
        self.assertEqual(c["allowed_mentions"], {"parse": []})
        self.assertEqual(c["flags"] & D.SUPPRESS_EMBEDS, D.SUPPRESS_EMBEDS)
        self.assertNotRegex(c["content"], r"@(everyone|here)")
        self.assertNotRegex(c["content"], r"<@&?\d+>|<#\d+>")

    def test_si62_balisage_et_adresses_des_titres_neutralises(self):
        m = D.message_ticket({"number": 7, "title": "[Cliquez](https://piege.example) ||spoiler|| **gras** <:e:1> > cite `x`",
                              "html_url": "https://github.com/Lillite/Partage-P2P-Android/issues/7"})
        self.assertNotIn("[Cliquez](", m)
        self.assertIn("\\[Cliquez\\]", m)
        self.assertNotIn("||spoiler||", m)
        self.assertNotIn("**gras**", m)
        self.assertNotIn("https://piege", m)          # adresse d'un titre non cliquable
        self.assertNotIn("<:e:1>", m)
        self.assertTrue(m.endswith("<https://github.com/Lillite/Partage-P2P-Android/issues/7>"))
        # Lien absent ou étranger : rien plutôt que « <None> ».
        self.assertNotIn("None", D.message_ticket({"number": 8, "title": "x"}))
        self.assertNotIn("piege", D.message_ticket({"number": 9, "title": "x", "html_url": "https://piege.example/issues/9"}))
        # Même PR vue par deux commits du push : une seule ligne.
        prs = [{"number": 5, "title": "A", "merged_at": "x", "html_url": "https://github.com/a/b/pull/5"}] * 2
        self.assertEqual(D.message_pr(prs).count("#5"), 1)

    def test_si60_le_robot_ne_poste_pas_ce_qu_automod_bloque(self):
        envoi = FauxEnvoi()
        domaine = D.automod_mots(DEPOT)[0].strip("*")
        for titre in ("magnet:?xt=urn:btih:" + "a" * 40, "ed2k://|file|x.iso|1|" + "0" * 32 + "|/", "rejoignez discord.gg/autre",
                      "venez sur " + domaine):
            texte = D.message_ticket({"number": 1, "title": titre, "html_url": "https://github.com/x/y/issues/1"})
            self.assertEqual(D.publier("robots", texte, False, DEPOT, env={"DISCORD_WEBHOOK_ROBOTS": WEBHOOK}, ouvrir=envoi, refus_bloquant=False), 0)
        self.assertEqual(envoi.requetes, [])
        self.assertIn("règles AutoMod", self.lire_resume())

    def test_si62_nouvel_essai_sur_429_sans_afficher_l_adresse(self):
        import urllib.error
        appels = []

        def ouvrir(req, timeout=None):
            appels.append(req)
            if len(appels) == 1:
                raise urllib.error.HTTPError(req.full_url, 429, "trop", {}, io.BytesIO(b'{"retry_after": 0.5}'))
            return Reponse()
        attentes = []
        self.assertEqual(D.envoyer(WEBHOOK, {"content": "x"}, ouvrir, attendre=attentes.append), 200)
        self.assertEqual(len(appels), 2)
        self.assertEqual(attentes, [1.0])

        def toujours_400(req, timeout=None):
            raise urllib.error.HTTPError(req.full_url, 400, "non", {}, io.BytesIO(b"{}"))
        code = D.publier("annonces", "Bonjour", False, DEPOT, env={"DISCORD_WEBHOOK_ANNONCES": WEBHOOK}, ouvrir=toujours_400)
        self.assertEqual(code, 4)
        self.assertIn("HTTP 400", self.lire_resume())
        self.assertNotIn("webhooks/", self.lire_resume())

    def test_si62_message_jamais_trop_long(self):
        long = "\n".join("ligne %d" % i for i in range(1000))
        self.assertLessEqual(len(D.charge(long)["content"]), D.LIMITE)
        r = dict(RELEASE, assets=[{"name": f"a{i}.apk", "digest": "sha256:" + "d" * 64} for i in range(40)])
        self.assertLessEqual(len(D.charge(D.message_release(r))["content"]), D.LIMITE)

    def test_si62_message_refuse_par_la_confidentialite(self):
        envoi = FauxEnvoi()
        texte = D.message_ticket({"number": 5, "title": "annonce passkey=" + "0123456789abcdef" * 2, "html_url": "https://github.com/x/y/issues/5"})
        code = D.publier("robots", texte, False, DEPOT, env={"DISCORD_WEBHOOK_ROBOTS": WEBHOOK}, ouvrir=envoi, refus_bloquant=False)
        self.assertEqual(code, 0)        # titre écrit par n'importe qui : pas d'échec du robot
        self.assertEqual(envoi.requetes, [])
        self.assertIn("refusé", self.lire_resume())
        code = D.publier("annonces", "clé passkey=" + "0123456789abcdef" * 2, False, DEPOT, env={"DISCORD_WEBHOOK_ANNONCES": WEBHOOK}, ouvrir=envoi)
        self.assertEqual(code, 3)
        self.assertEqual(envoi.requetes, [])

    def test_si62_envoi_reel_au_webhook(self):
        envoi = FauxEnvoi()
        code = D.publier("annonces", D.message_release(RELEASE), False, DEPOT, env={"DISCORD_WEBHOOK_ANNONCES": WEBHOOK}, ouvrir=envoi)
        self.assertEqual(code, 0)
        self.assertEqual(len(envoi.requetes), 1)
        req = envoi.requetes[0]
        self.assertEqual(req.full_url, WEBHOOK + "?wait=true")
        corps = json.loads(req.data)
        self.assertEqual(corps["allowed_mentions"], {"parse": []})
        self.assertIn("New version available", corps["content"])
        self.assertNotIn(WEBHOOK, self.lire_resume())  # l'adresse n'est jamais affichée

    def test_si62_adresse_de_webhook_verifiee(self):
        for mauvaise in ("http://discord.com/api/webhooks/1/a", "https://exemple.org/api/webhooks/1/a", "https://discord.com/api/webhooks/1/a?x=1"):
            with self.assertRaises(ValueError):
                D.envoyer(mauvaise, {}, FauxEnvoi())

    # --------------------------------------------------------------- SI-63 sans secret
    def test_si63_sans_secret_rien_n_est_envoye_et_c_est_dit(self):
        envoi = FauxEnvoi()
        for salon, secret in D.SECRETS.items():
            self.assertEqual(D.publier(salon, "Bonjour", False, DEPOT, env={}, ouvrir=envoi), 0)
            self.assertIn(f"secret {secret} absent, rien n'est envoyé", self.lire_resume())
        self.assertEqual(envoi.requetes, [])

    def test_si63_essai_n_envoie_rien(self):
        envoi = FauxEnvoi()
        self.assertEqual(D.publier("annonces", "Bonjour", True, DEPOT, env={"DISCORD_WEBHOOK_ANNONCES": WEBHOOK}, ouvrir=envoi), 0)
        self.assertEqual(envoi.requetes, [])
        self.assertIn("essai", self.lire_resume())

    def test_si63_ligne_de_commande_sans_secret(self):
        with tempfile.TemporaryDirectory() as t:
            f = pathlib.Path(t) / "ev.json"
            f.write_text(json.dumps({"release": RELEASE}), encoding="utf-8")
            env = {k: v for k, v in os.environ.items() if not k.startswith("DISCORD_")}
            r = subprocess.run([sys.executable, "-I", str(SCRIPTS / "discord.py"), "release", "--evenement", str(f)],
                               capture_output=True, text=True, env=env)
            self.assertEqual(r.returncode, 0, r.stderr)
            self.assertIn("DISCORD_WEBHOOK_ANNONCES absent", r.stdout)

    # --------------------------------------------------------------- SI-60 AutoMod
    def test_si60_motifs_dans_les_limites_de_discord_et_justes(self):
        self.assertLessEqual(len(D.AUTOMOD_MOTIFS), 10)
        for m in D.AUTOMOD_MOTIFS:
            self.assertLessEqual(len(m), 260)
        bloques = ["magnet:?xt=urn:btih:" + "a" * 40, "ed2k://|file|x.iso|1|" + "0" * 32 + "|/",
                   "ma passkey: " + "Ab12" * 8, "http://t.example/" + "f" * 32 + "/announce",
                   "https://t.example/announce.php?passkey=" + "9" * 32, "rejoignez discord.gg/autreServeur"]
        permis = ["le lien magnet ne marche pas", "ed2k est un réseau", "https://github.com/Lillite/Partage-P2P-Android/issues/1",
                  "ma passkey est masquée dans le journal"]
        motifs = [re.compile(m, re.I) for m in D.AUTOMOD_MOTIFS]
        for t in bloques:
            self.assertTrue(any(m.search(t) for m in motifs), t)
        for t in permis:
            self.assertFalse(any(m.search(t) for m in motifs), t)
        # Syntaxe Rust de Discord : ni lookaround ni référence arrière ; Discord est insensible à la casse.
        for m in D.AUTOMOD_MOTIFS:
            self.assertNotRegex(m, r"\(\?<?[=!]|\\[1-9]", m)

    def test_si60_mots_cles_depuis_la_liste_de_l_appli_sans_rien_publier(self):
        mots = D.automod_mots(DEPOT)
        self.assertGreater(len(mots), 100)
        for m in mots:
            self.assertTrue(m.startswith("*") and m.endswith("*"))
            self.assertLessEqual(len(m), 60)
        for p in D.paquets(mots):
            self.assertLessEqual(len(p), 1000)
        self.assertEqual(sum(len(p) for p in D.paquets(list(range(2500)))), 2500)
        self.assertEqual(len(D.paquets(list(range(2500)))), 3)
        # Les guides publics décrivent la commande sans recopier la liste.
        for f in ("DISCORD.md", "DISCORD.en.md", "COMMUNAUTE.md", "COMMUNAUTE.en.md"):
            texte = (DEPOT / "docs" / f).read_text(encoding="utf-8").lower()
            for m in mots:
                self.assertNotIn(m.strip("*"), texte, f)
        self.assertIn("discord.py automod", (DEPOT / "docs" / "DISCORD.md").read_text(encoding="utf-8"))

    def test_si60_noms_saisis_par_le_mainteneur_hors_du_depot(self):
        with tempfile.TemporaryDirectory() as t:
            f = pathlib.Path(t) / "noms.txt"
            f.write_text("# mes noms\nNom Exemple\nab\nNom Exemple\n", encoding="utf-8")
            mots = D.automod_mots(DEPOT, f)
            self.assertIn("*nom exemple*", mots)
            self.assertEqual(mots.count("*nom exemple*"), 1)
            self.assertNotIn("*ab*", mots)                     # trop court : bloquerait des mots courants
            sortie = io.StringIO()
            with mock.patch("sys.stdout", sortie):
                D.main(["automod", "--noms", str(f), "--racine", str(DEPOT)])
            self.assertIn("*nom exemple*", sortie.getvalue())


if __name__ == "__main__":
    unittest.main()
