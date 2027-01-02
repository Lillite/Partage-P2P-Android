"""Tests de tableaux.py et comparer-apk.py (un test par ligne du cahier qu'ils couvrent).

Lancer : python3 -m unittest discover -s .github/scripts/tests -v
"""
import importlib.util
import json
import pathlib
import re
import subprocess
import sys
import tempfile
import unittest
import zipfile

ICI = pathlib.Path(__file__).resolve().parent
SCRIPTS = ICI.parent


def charger(nom, fichier):
    spec = importlib.util.spec_from_file_location(nom, SCRIPTS / fichier)
    m = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(m)
    return m


T = charger("tableaux", "tableaux.py")
C = charger("comparer_apk", "comparer-apk.py")

JUNIT = """<?xml version="1.0"?>
<testsuite name="fr.lillite.partage.ed2k.AmuleInteropTest">
 <testcase classname="fr.lillite.partage.ed2k.AmuleInteropTest" name="hashesMatchAmule" time="1.5"/>
 <testcase classname="fr.lillite.partage.ed2k.AmuleInteropTest" name="amuleDownloadsFromUs" time="10"><failure message="Délai dépassé">pile</failure></testcase>
 <testcase classname="fr.lillite.partage.ed2k.AmuleInteropTest" name="amuleDownloadsFromUs" time="8"/>
 <testcase classname="fr.lillite.partage.ed2k.AmuleInteropTest" name="respectsDownloadLimit" time="3"><failure message="trop lent"/></testcase>
 <testcase classname="fr.lillite.partage.ed2k.EmuleAiInteropTest" name="downloadsFromALowIdEmuleAiThroughRendezvousAndUtp"><skipped message="EMULEAI_INTEROP absent"/></testcase>
 <testcase classname="fr.lillite.partage.core.AutreTest" name="pasInterop"/>
</testsuite>"""


def case(client, scenario, statut, **kw):
    d = {"reseau": "BitTorrent", "client": client, "scenario": scenario, "libelle": scenario, "statut": statut}
    d.update(kw)
    return d


class Interop(unittest.TestCase):
    def preparer(self, d, cases, junit=JUNIT):
        r = pathlib.Path(d) / "res"
        r.mkdir(parents=True, exist_ok=True)
        (r / "TEST-a.xml").write_text(junit, encoding="utf-8")
        for i, c in enumerate(cases):
            (r / f"{i}.case.json").write_text(json.dumps(c), encoding="utf-8")
        return r

    def lancer(self, d, r, *extra):
        return T.main(["interop", "--resultats", str(r), "--donnees", str(pathlib.Path(d) / "data"), "--ecrire",
                       "--commit", "abc", "--execution", "https://exemple/run", *extra])

    # IO-7, IO-9 : cases eD2k tirées des tests existants ; relance marquée honnêtement
    def test_io7_io9_junit_et_relance(self):
        with tempfile.TemporaryDirectory() as d:
            cases = T.lire_junit(self.preparer(d, []))
            par = {c["scenario"]: c for c in cases}
            self.assertEqual(par["hashesMatchAmule"]["statut"], "reussi")
            self.assertEqual(par["amuleDownloadsFromUs"]["statut"], "reussi_relance")
            self.assertEqual(par["amuleDownloadsFromUs"]["essais"], 2)
            self.assertEqual(par["respectsDownloadLimit"]["statut"], "echec")
            self.assertIn("trop lent", par["respectsDownloadLimit"]["message"])
            self.assertEqual(par["downloadsFromALowIdEmuleAiThroughRendezvousAndUtp"]["client"], "eMuleAI")
            self.assertEqual(par["downloadsFromALowIdEmuleAiThroughRendezvousAndUtp"]["statut"], "ignore")
            self.assertNotIn("pasInterop", par)  # seules les classes d'interopérabilité comptent
            self.assertEqual(par["hashesMatchAmule"]["libelle"], "Empreintes MD4 et AICH identiques")

    # IO-8 : i2psnark reconnu
    def test_io8_i2psnark(self):
        x = JUNIT.replace("</testsuite>", '<testcase classname="fr.lillite.partage.bittorrent.i2p.I2psnarkInteropTest" name="ourDhtAndI2psnarkTalk"/></testsuite>')
        with tempfile.TemporaryDirectory() as d:
            cases = {c["scenario"]: c for c in T.lire_junit(self.preparer(d, [], x))}
            self.assertEqual(cases["ourDhtAndI2psnarkTalk"]["reseau"], "I2P")
            self.assertEqual(cases["ourDhtAndI2psnarkTalk"]["client"], "i2psnark")

    # TC-1, IO-10 : historique ajouté (jamais réécrit), derniers résultats, badge N/M
    def test_tc1_io10_historique_et_badge(self):
        with tempfile.TemporaryDirectory() as d:
            r = self.preparer(d, [case("qBittorrent", "S1", "reussi", version="5.1.2", debit_mo_s=42.0),
                                  case("WebTorrent", "S4", "na", message="pas de MSE")])
            self.assertEqual(self.lancer(d, r), 0)
            self.assertEqual(self.lancer(d, r), 0)
            data = pathlib.Path(d) / "data" / "interop"
            lignes = (data / "historique.jsonl").read_text().splitlines()
            self.assertEqual(len(lignes), 2)
            dernier = json.loads((data / "derniers.json").read_text())
            self.assertEqual(dernier["versions"]["qBittorrent"], "5.1.2")
            b = json.loads((data / "badge.json").read_text())
            self.assertEqual(b["schemaVersion"], 1)
            # testées = réussi + relance + échec : qBittorrent S1, aMule x3 (na et ignoré exclus)
            self.assertEqual(b["message"], "3/4 (1 non testée)")
            self.assertEqual(b["color"], "red")

    # IO-11, TC-8 : régression = réussi la veille, échec ce soir
    def test_io11_regression(self):
        with tempfile.TemporaryDirectory() as d:
            self.lancer(d, self.preparer(d, [case("Transmission", "S2", "reussi")]))
            data = pathlib.Path(d) / "data" / "interop"
            self.assertFalse((data / "regression.txt").exists())
            r2 = pathlib.Path(d) / "res2"
            r2.mkdir()
            (r2 / "a.case.json").write_text(json.dumps(case("Transmission", "S2", "echec", message="délai")))
            T.main(["interop", "--resultats", str(r2), "--donnees", str(pathlib.Path(d) / "data"), "--ecrire"])
            texte = (data / "regression.txt").read_text()
            self.assertIn("Transmission", texte)
            self.assertIn("délai", texte)

    # IO-10, IO-11 : un job tombé sans résultat compte comme un échec et est signalé
    def test_io11_job_sans_resultat(self):
        with tempfile.TemporaryDirectory() as d:
            c = case("aMule", "execution", "echec", message="Le job amule terminé (failure) sans aucun résultat.")
            c["reseau"] = "eD2k"
            self.lancer(d, self.preparer(d, [c]))
            data = pathlib.Path(d) / "data" / "interop"
            self.assertIn("aMule", (data / "regression.txt").read_text())
            b = json.loads((data / "badge.json").read_text())
            # 3 cases aMule du rapport JUnit + la case en échec ; la case eMuleAI sautée est signalée
            self.assertEqual(b["message"], "2/4 (1 non testée)")

    # IO-10 : une case sautée (Docker ou image absente) empêche le badge d'être vert
    def test_io10_case_sautee_jamais_verte(self):
        with tempfile.TemporaryDirectory() as d:
            junit = JUNIT.replace('<failure message="Délai dépassé">pile</failure>', "").replace('<failure message="trop lent"/>', "")
            self.lancer(d, self.preparer(d, [case("qBittorrent", "S1", "reussi")], junit=junit))
            b = json.loads((pathlib.Path(d) / "data" / "interop" / "badge.json").read_text())
            self.assertEqual(b["message"], "4/4 (1 non testée)")
            self.assertEqual(b["color"], "yellow")

    # IO-2 : un client impossible à préparer reste dans le tableau, en échec et signalé
    def test_io2_client_non_prepare(self):
        with tempfile.TemporaryDirectory() as d:
            c = case("WebTorrent", "preparation", "echec", message="construction de l'image impossible")
            self.lancer(d, self.preparer(d, [c]))
            data = pathlib.Path(d) / "data" / "interop"
            self.assertIn("WebTorrent", (data / "regression.txt").read_text())

    # TC-6 : aucune adresse IP réelle ni passkey dans un message publié
    def test_tc6_messages_nettoyes(self):
        m = T.nettoyer("pair 52.168.10.4:6881 et 127.0.0.1:80, v6 2001:db8:85a3::8a2e:370:7334, "
                       "cle 0123456789abcdef0123456789abcdef, version 1.37.0, à 08:42:39, hash " + "a" * 40)
        self.assertNotIn("52.168.10.4", m)
        self.assertNotIn("2001:db8", m)
        self.assertNotIn("0123456789abcdef0123456789abcdef", m)
        self.assertIn("127.0.0.1", m)
        self.assertIn("1.37.0", m)
        self.assertIn("08:42:39", m)
        self.assertIn("a" * 40, m)
        with tempfile.TemporaryDirectory() as d:
            r = self.preparer(d, [case("aria2", "S1", "echec", message="délai, pair 10.1.0.4")])
            self.assertIn("x.x.x.x", T.lire_cases_json(r)[0]["message"])

    # IO-3 : une case « non applicable » n'est jamais comptée comme réussie
    def test_io3_na_jamais_reussi(self):
        self.assertFalse(T.STATUTS["na"][3])
        self.assertFalse(T.STATUTS["ignore"][3])

    # IO-5 : cases JSON invalides ignorées sans tout casser
    def test_io5_cases_json_robustes(self):
        with tempfile.TemporaryDirectory() as d:
            r = pathlib.Path(d)
            (r / "x.case.json").write_text("{pas du json")
            (r / "y.case.json").write_text(json.dumps({"statut": "inconnu"}))
            (r / "z.case.json").write_text(json.dumps(case("aria2", "S1", "reussi")))
            self.assertEqual([c["client"] for c in T.lire_cases_json(r)], ["aria2"])

    # TC-3, IO-10 : page HTML autonome, accessible, sans script ni ressource externe
    def test_tc3_page_autonome(self):
        with tempfile.TemporaryDirectory() as d:
            self.lancer(d, self.preparer(d, [case("qBittorrent", "S1", "reussi", version="5")]))
            sortie = pathlib.Path(d) / "site"
            T.main(["site", "--donnees", str(pathlib.Path(d) / "data"), "--sortie", str(sortie)])
            for f in ["index.html", "interop/index.html", "performances/index.html", "reproductible/index.html"]:
                h = (sortie / f).read_text()
                self.assertTrue(h.startswith("<!DOCTYPE html>"), f)
                self.assertNotIn("<script", h)
                self.assertIsNone(re.search(r'(src|href)="(https?:)?//(?!github\.com)', h.replace('href="https://exemple/run"', "")), f)
                self.assertIn("prefers-color-scheme:dark", h)
                self.assertIn('lang="fr"', h)
            self.assertIn('scope="col"', (sortie / "interop/index.html").read_text())
            # IO-10 : matrice clients × scénarios
            self.assertIn('class="matrice"', (sortie / "interop/index.html").read_text())
            self.assertIn('<th scope="row">qBittorrent', (sortie / "interop/index.html").read_text())
            self.assertTrue((sortie / ".nojekyll").exists())
            self.assertTrue((sortie / "interop" / "badge.json").exists())
            # TC-1 : README lisible dans la branche de données
            self.assertIn("qBittorrent", (pathlib.Path(d) / "data" / "interop" / "README.md").read_text())

    # Échappement : un message de test ne peut pas injecter de HTML
    def test_tc6_echappement(self):
        with tempfile.TemporaryDirectory() as d:
            self.lancer(d, self.preparer(d, [case("qBittorrent", "S1", "echec", message="<img src=x onerror=alert(1)>")]))
            sortie = pathlib.Path(d) / "site"
            T.main(["site", "--donnees", str(pathlib.Path(d) / "data"), "--sortie", str(sortie)])
            h = (sortie / "interop/index.html").read_text()
            self.assertNotIn("<img", h)
            self.assertIn("&lt;img", h)

    # TC-1 : ligne abîmée de l'historique ignorée
    def test_tc1_jsonl_robuste(self):
        with tempfile.TemporaryDirectory() as d:
            f = pathlib.Path(d) / "h.jsonl"
            f.write_text('{"a":1}\nabîmé\n{"a":2}\n')
            self.assertEqual([e["a"] for e in T.lire_jsonl(f)], [1, 2])


MACRO = {"benchmarks": [
    {"name": "demarrageAvecProfil", "metrics": {"timeToInitialDisplayMs": {"median": 800.0}, "memoryHeapSizeMaxKb": {"median": 20480}}},
    {"name": "defilement", "sampledMetrics": {"frameDurationCpuMs": {"P50": 6.5}, "inconnue": {"P50": 1}}}]}
RELEASES = [
    {"tag_name": "v1.0.0-alpha1-build.00094", "published_at": "2026-12-09T05:19:53Z", "target_commitish": "main", "assets": [
        {"name": "PartageP2P-v1.0.0-alpha1-build.00094-arm64-v8a.apk", "size": 40174380},
        {"name": "PartageP2P-v1.0.0-alpha1-build.00094-universal.apk", "size": 70321784}]},
    {"tag_name": "v1.0.0-alpha1-build.452", "published_at": "2026-12-09T23:28:38Z", "assets": [
        {"name": "ExtensionRAR-v1.0.0-alpha1-build.452.apk", "size": 2223823},
        {"name": "ExtensionPython-v1.0.0-alpha1-build.452.apk", "size": 21000000},
        {"name": "PartageP2P-v1.0.0-alpha1-build.452-arm64-v8a.apk", "size": 43529988},
        {"name": "PartageP2P-v1.0.0-alpha1-build.452-reproduction.zip", "size": 100}]},
    {"tag_name": "v0.3.3", "assets": [{"name": "app.apk", "size": 1}]}]


class Performances(unittest.TestCase):
    def lancer(self, d, build, mesures=None, debits=None, releases=None, r8=None):
        args = ["performances", "--donnees", str(pathlib.Path(d) / "data"), "--ecrire", "--build", str(build), "--commit", f"c{build}"]
        if mesures:
            args += ["--mesures", str(mesures)]
        if debits:
            args += ["--debits", str(debits)]
        if releases:
            args += ["--releases", str(releases)]
        if r8:
            args += ["--taille-r8", str(r8)]
        return T.main(args)

    # TP-1 : toutes les mesures Macrobenchmark suivies sont lues (médiane et P50)
    def test_tp1_macrobenchmark(self):
        with tempfile.TemporaryDirectory() as d:
            m = pathlib.Path(d) / "m"
            m.mkdir()
            (m / "x-benchmarkData.json").write_text(json.dumps(MACRO))
            v = T.lire_macrobenchmark(m)
            self.assertEqual(v["demarrageAvecProfil.timeToInitialDisplayMs"], 800.0)
            self.assertEqual(v["defilement.frameDurationCpuMs"], 6.5)
            self.assertNotIn("defilement.inconnue", v)
            self.assertEqual(set(T.MESURES), {"timeToInitialDisplayMs", "timeToFullDisplayMs", "frameDurationCpuMs", "frameOverrunMs",
                                              "memoryHeapSizeMaxKb", "memoryHeapSizeLastKb", "memoryRssAnonMaxKb", "memoryRssAnonLastKb",
                                      "Partage.ongletMaxMs", "Partage.ongletAverageMs"})

    # TP-1 : mêmes mesures que le robot existant (rien d'ignoré)
    def test_tp1_memes_mesures_que_comparer(self):
        comp = charger("comparer_mesures", "comparer-mesures.py")
        self.assertEqual(set(comp.SUIVIES), set(T.MESURES))

    # TP-3 : tailles de toutes les releases déjà publiées, rattachées au build (zéros de tête compris)
    def test_pf_a15_taille_du_debogage_a_part(self):
        rel = [{"tag_name": "v1.0.0-alpha1-build.01600", "published_at": "2026-12-24T00:00:00Z", "assets": [
            {"name": "PartageP2P-v1.0.0-alpha1-build.01600-arm64-v8a.apk", "size": 30000000},
            {"name": "PartageP2P-v1.0.0-alpha1-build.01600-arm64-v8a-debug.apk", "size": 120000000}]}]
        v = T.tailles_releases(rel)[1600]["valeurs"]
        self.assertEqual(v["apk_arm64-v8a_octets"], 30000000)
        self.assertEqual(v["apk_debug_arm64-v8a_octets"], 120000000)
        self.assertEqual(T.libelle_mesure("apk_debug_arm64-v8a_octets")[0], "Taille de l'APK de débogage arm64-v8a (téléphones récents)")

    def test_tp3_historique_des_tailles(self):
        t = T.tailles_releases(RELEASES)
        self.assertEqual(sorted(t), [94, 452])
        self.assertEqual(t[94]["valeurs"]["apk_arm64-v8a_octets"], 40174380)
        self.assertEqual(t[452]["valeurs"]["apk_extension_rar_octets"], 2223823)
        self.assertEqual(t[452]["valeurs"]["apk_extension_python_octets"], 21000000)
        self.assertNotIn("apk_universal_octets", t[452]["valeurs"])

    # VT-M4 : chaque mesure des bancs a sa référence, son libellé et le même sens des deux côtés
    def test_vt_bancs_et_references(self):
        racine = pathlib.Path(__file__).resolve().parents[3]
        lignes = [ligne.split("|") for ligne in (racine / "config/vitesse.txt").read_text(encoding="utf-8").splitlines()
                  if ligne.strip() and not ligne.startswith("#")]
        references = {c[0].strip(): c[2].strip() for c in lignes}
        self.assertEqual(set(references), set(T.VITESSE))
        for cle, signe in references.items():
            self.assertEqual(T.sens(cle), 1 if signe == "+" else -1, cle)
        self.assertEqual(T.seuil("vt_bt_utp_perte_moyenne_mio_s"), 0.35)
        self.assertEqual(T.seuil("vt_bt_essaim_mio_s"), 0.25)
        self.assertEqual(T.seuil("utp_mbit_s"), 0.25)

    def test_vt_ecarts_avec_les_autres_logiciels(self):
        import runpy
        m = runpy.run_path(str(pathlib.Path(__file__).resolve().parents[1] / "ecarts-vitesse.py"))
        lignes = m["ecarts"]({"vt_bt_essaim_mio_s": 36, "vt_qb_essaim_mio_s": 9, "vt_ed2k_rapides_moyenne_mio_s": 30,
                              "vt_am_rapides_moyenne_mio_s": 300, "vt_em_rapides_moyenne_mio_s": 60, "vt_qb_muets_mio_s": 7, "cx_filtre_ip_ms": 3}, T.VITESSE)
        self.assertEqual([(x[1], round(x[4])) for x in lignes], [("aMule", -90), ("eMule sous Wine", -50), ("qBittorrent", 300)])
        self.assertIn("En retard sur 1 bancs : eMule, 20 sources sans limite.", m["tableau"](lignes))
        self.assertIn("Aucun retard sur les bancs finis.", m["tableau"](lignes[2:]))
        self.assertEqual(m["arretes"]({"vt_am_rapides_incomplet_mio_s": 297.2, "vt_qb_muets_incomplet_mio_s": 2}, T.VITESSE),
                         ["aMule n'a pas fini « eMule, 20 sources sans limite » (297.2 Mio/s).",
                          "qBittorrent n'a pas fini « BitTorrent, pairs muets, fichier entier » (2.0 Mio/s)."])
        # une comparaison en panne, même en partie, se voit
        appli = {c: 10 for c in T.VITESSE if c.endswith("_mio_s")}
        complet = appli | {p + c.removeprefix(n): 5 for c in appli for p, (_, n) in m["AUTRES"].items() if c.startswith(n)}
        self.assertEqual(m["absents"](complet, T.VITESSE), [])
        self.assertEqual(m["absents"]({c: v for c, v in complet.items() if not c.startswith("vt_em_")}, T.VITESSE), ["eMule sous Wine : non mesuré."])
        partiel = {c: v for c, v in complet.items() if c not in ("vt_em_egales_moyenne_mio_s", "vt_em_rapides_moyenne_mio_s", "vt_ed2k_compresse_moyenne_mio_s")}
        self.assertEqual(m["absents"](partiel | {"vt_em_rapides_incomplet_mio_s": 4}, T.VITESSE),
                         ["L'appli en eMule : pas de mesure pour « eMule, blocs compressés ».", "eMule sous Wine : pas de mesure pour « eMule, 40 sources égales »."])
        sans_nous = {"vt_em_egales_moyenne_mio_s": 8, "vt_em_rapides_moyenne_mio_s": 70}
        texte = m["tableau"](m["ecarts"](sans_nous, T.VITESSE), m["absents"](sans_nous, T.VITESSE))
        self.assertNotIn("Aucun retard", texte)
        self.assertIn("Aucune comparaison possible.\n- L'appli en BitTorrent : non mesuré.", texte)
        self.assertIn("- L'appli en eMule : non mesuré.", texte)
        self.assertEqual(m["reprises"]({"vt_em_egales_essais": 2}, T.VITESSE), ["eMule sous Wine a fini « eMule, 40 sources égales » à l'essai 2 seulement."])

    # TP-2, TP-3, TP-4, TP-6, TP-7 : ajout, rattrapage unique, dégradation, CSV, badges
    def test_tp_chaine_complete(self):
        with tempfile.TemporaryDirectory() as d:
            dd = pathlib.Path(d)
            m = dd / "m"
            m.mkdir()
            (m / "a.json").write_text(json.dumps(MACRO))
            deb = dd / "debits.json"
            deb.write_text(json.dumps({"tcp_pread_mbit_s": 1000, "utp_mbit_s": 800, "inconnu": 3}))
            rel = dd / "rel.json"
            rel.write_text(json.dumps(RELEASES))
            r8 = dd / "r8.apk"
            r8.write_bytes(b"x" * 1000)
            self.lancer(d, 500, m, deb, rel, r8)
            self.lancer(d, 501, m, deb, rel, "1100")  # releases déjà connues : pas de doublon ; taille en octets
            self.assertEqual(T.lire_jsonl(dd / "data/performances/historique.jsonl")[-1]["valeurs"]["apk_r8_arm64-v8a_octets"], 1100)
            h = T.lire_jsonl(dd / "data/performances/historique.jsonl")
            self.assertEqual([e["build"] for e in h], [94, 452, 500, 501])
            self.assertEqual(h[2]["valeurs"]["tcp_pread_mbit_s"], 1000)
            self.assertNotIn("inconnu", h[2]["valeurs"])
            self.assertEqual(h[2]["valeurs"]["apk_r8_arm64-v8a_octets"], 1000)
            self.assertFalse((dd / "data/performances/regression.txt").exists())
            # dégradation de plus de 25 % : démarrage plus lent, débit plus faible
            pire = json.loads(json.dumps(MACRO))
            pire["benchmarks"][0]["metrics"]["timeToInitialDisplayMs"]["median"] = 1200.0
            (m / "a.json").write_text(json.dumps(pire))
            deb.write_text(json.dumps({"tcp_pread_mbit_s": 500}))
            self.lancer(d, 502, m, deb)
            texte = (dd / "data/performances/regression.txt").read_text()
            self.assertIn("Démarrage", texte)
            self.assertIn("Débit", texte)
            self.assertTrue(T.lire_jsonl(dd / "data/performances/historique.jsonl")[-1]["degrade"])
            b = json.loads((dd / "data/performances/badge-demarrage.json").read_text())
            self.assertEqual(b["message"], "1200 ms")
            b2 = json.loads((dd / "data/performances/badge-taille.json").read_text())
            self.assertEqual(b2["message"], "43.5 Mo")
            sortie = dd / "site"
            T.main(["site", "--donnees", str(dd / "data"), "--sortie", str(sortie)])
            page = (sortie / "performances/index.html").read_text()
            self.assertIn("<svg", page)
            self.assertIn("<title>build 502", page)
            self.assertIn("émulateur", page)  # TP-5
            self.assertIn("meilleure", page)
            csv = (sortie / "performances/historique.csv").read_text().splitlines()
            self.assertEqual(csv[0], "build,mesure,valeur,date,commit")
            self.assertTrue(any(l.startswith("502,") for l in csv))

    def test_sens_des_mesures(self):
        self.assertEqual(T.sens("tcp_pread_mbit_s"), 1)
        self.assertEqual(T.sens("apk_arm64-v8a_octets"), -1)
        self.assertEqual(T.sens("demarrageAvecProfil.timeToInitialDisplayMs"), -1)


def faire_apk(p: pathlib.Path, entrees, signature=b""):
    with zipfile.ZipFile(p, "w") as z:
        for nom, data, methode in entrees:
            i = zipfile.ZipInfo(nom, date_time=(1981, 1, 1, 1, 1, 2))
            i.compress_type = methode
            z.writestr(i, data)
    if signature:  # bloc de signature simulé : entre les entrées et le répertoire central
        data = p.read_bytes()
        fin = data.rfind(b"PK\x05\x06")
        import struct
        debut_cd = struct.unpack("<I", data[fin + 16:fin + 20])[0]
        nouveau = data[:debut_cd] + signature + data[debut_cd:fin] + data[fin:fin + 16] + struct.pack("<I", debut_cd + len(signature)) + data[fin + 20:]
        p.write_bytes(nouveau)


class Comparateur(unittest.TestCase):
    E = [("AndroidManifest.xml", b"m" * 100, zipfile.ZIP_DEFLATED), ("classes.dex", b"d" * 1000, zipfile.ZIP_STORED),
         ("lib/arm64-v8a/libtorrent4j.so", b"s" * 500, zipfile.ZIP_STORED)]

    # RP-8 : identiques signature mise à part (bloc de signature et fichiers v1 exclus)
    def test_rp8_signature_mise_a_part(self):
        with tempfile.TemporaryDirectory() as d:
            a, b = pathlib.Path(d, "a.apk"), pathlib.Path(d, "b.apk")
            faire_apk(a, self.E + [("META-INF/CERT.RSA", b"cle1", zipfile.ZIP_STORED)], b"SIGNATURE-A" * 10)
            faire_apk(b, self.E + [("META-INF/CERT.RSA", b"cle2-plus-longue", zipfile.ZIP_STORED)], b"SIG-B")
            self.assertEqual(C.comparer(a, b), [])

    # RP-8 : chaque différence est nommée
    def test_rp8_differences_nommees(self):
        with tempfile.TemporaryDirectory() as d:
            a, b = pathlib.Path(d, "a.apk"), pathlib.Path(d, "b.apk")
            faire_apk(a, self.E)
            e2 = list(self.E)
            e2[1] = ("classes.dex", b"d" * 999 + b"X", zipfile.ZIP_STORED)
            e2.append(("en-trop.txt", b"", zipfile.ZIP_STORED))
            faire_apk(b, e2)
            diffs = C.comparer(a, b)
            self.assertTrue(any("en-trop.txt" in x for x in diffs))
            faire_apk(b, e2[:3])
            diffs = C.comparer(a, b)
            self.assertTrue(any(x.startswith("classes.dex") and "contenu" in x for x in diffs), diffs)
            # ordre différent
            faire_apk(b, [self.E[1], self.E[0], self.E[2]])
            self.assertTrue(any("ordre" in x for x in C.comparer(a, b)))
            # méthode de compression différente
            faire_apk(b, [self.E[0], ("classes.dex", b"d" * 1000, zipfile.ZIP_DEFLATED), self.E[2]])
            self.assertTrue(any("compress_type" in x for x in C.comparer(a, b)))

    # RP-8, RP-9 : dossiers entiers et résultat JSON pour le tableau reproductible
    def test_rp9_dossiers_et_json(self):
        with tempfile.TemporaryDirectory() as d:
            da, db = pathlib.Path(d, "A"), pathlib.Path(d, "B")
            for x in (da, db):
                (x / "natif").mkdir(parents=True)
                (x / "natif/lib.so").write_bytes(b"abc")
            (db / "natif/autre.so").write_bytes(b"1")
            res = pathlib.Path(d, "r.json")
            res.write_text(json.dumps({"tag": "v1-build.1", "mode": "double"}))
            code = C.main(["--dossiers", "--json", str(res), str(da), str(db)])
            self.assertEqual(code, 1)
            r = json.loads(res.read_text())
            self.assertEqual(r["tag"], "v1-build.1")
            noms = {f["nom"]: f["identique"] for f in r["fichiers"]}
            self.assertEqual(noms, {"natif/lib.so": True, "natif/autre.so": False})
            # RP-9 : passage au tableau
            self.assertEqual(T.main(["reproductible", "--resultat", str(res), "--donnees", str(pathlib.Path(d, "data")), "--ecrire"]), 0)
            self.assertTrue(pathlib.Path(d, "data/reproductible/regression.txt").exists())
            self.assertEqual(T.main(["reproductible", "--resultat", str(res), "--donnees", str(pathlib.Path(d, "data")), "--strict"]), 2)

    # RP-9 : badge « reproductible : oui » pour une release identique
    def test_rp9_badge_release(self):
        with tempfile.TemporaryDirectory() as d:
            res = pathlib.Path(d, "r.json")
            res.write_text(json.dumps({"tag": "v1.0.0-alpha1-build.00500", "mode": "release",
                                       "fichiers": [{"nom": "a.apk", "identique": True}]}))
            T.main(["reproductible", "--resultat", str(res), "--donnees", str(pathlib.Path(d, "data")), "--ecrire"])
            b = json.loads(pathlib.Path(d, "data/reproductible/badge.json").read_text())
            self.assertEqual((b["message"], b["color"]), ("oui (v1.0.0-alpha1-build.00500)", "brightgreen"))
            self.assertFalse(pathlib.Path(d, "data/reproductible/regression.txt").exists())

    # RP-7 : retrait du bloc de signature v2/v3 (vrai format « APK Sig Block 42 »)
    def test_rp7_sans_signature(self):
        import struct
        with tempfile.TemporaryDirectory() as d:
            a, b, c = pathlib.Path(d, "a.apk"), pathlib.Path(d, "b.apk"), pathlib.Path(d, "c.apk")
            faire_apk(a, self.E)
            paires = struct.pack("<Q", 4 + 5) + struct.pack("<I", 0x7109871A) + b"sign!"
            taille = len(paires) + 8 + 16
            bloc = struct.pack("<Q", taille) + paires + struct.pack("<Q", taille) + b"APK Sig Block 42"
            faire_apk(b, self.E, bloc)
            self.assertNotEqual(a.read_bytes(), b.read_bytes())
            self.assertEqual(C.main(["--sans-signature", str(c), str(b)]), 0)
            self.assertEqual(c.read_bytes(), a.read_bytes())
            with zipfile.ZipFile(c) as z:
                self.assertIsNone(z.testzip())
            # sans bloc : copie identique
            self.assertFalse(C.sans_signature(a, c))
            self.assertEqual(c.read_bytes(), a.read_bytes())

    # RP-7 : un plantage de la comparaison est une erreur technique (2), jamais « différent » (1)
    def test_rp7_plantage_code_2(self):
        with tempfile.TemporaryDirectory() as d:
            r = subprocess.run([sys.executable, "-I", str(SCRIPTS / "comparer-apk.py"), "--sans-signature",
                                str(pathlib.Path(d) / "sortie.apk"), str(pathlib.Path(d) / "absent.apk")], capture_output=True, text=True)
            self.assertEqual(r.returncode, 2)
            self.assertIn("Comparaison impossible", r.stderr)

    # Le script se lance tel quel en ligne de commande
    def test_ligne_de_commande(self):
        r = subprocess.run([sys.executable, "-I", str(SCRIPTS / "comparer-apk.py"), __file__, __file__], capture_output=True, text=True)
        self.assertEqual(r.returncode, 0)
        self.assertIn("IDENTIQUE", r.stdout)


if __name__ == "__main__":
    unittest.main()
