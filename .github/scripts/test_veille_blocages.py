#!/usr/bin/env python3
"""Tests de veille-blocages.py (tout ce qui s'arrête reçoit un message), sans réseau."""
import importlib.util
import io
import pathlib
import unittest
from contextlib import redirect_stdout

ICI = pathlib.Path(__file__).resolve().parent
spec = importlib.util.spec_from_file_location("veille_blocages", ICI / "veille-blocages.py")
V = importlib.util.module_from_spec(spec)
spec.loader.exec_module(V)

DEPOT = "o/d"
T0 = V.instant("2026-12-30T12:00:00Z")


def heure(minutes):
    import datetime as dt
    return dt.datetime.fromtimestamp(T0 + minutes * 60, dt.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")


def pr(n, sha=None, draft=False, etat="clean", fork=False):
    return {"number": n, "draft": draft, "mergeable_state": etat, "head": {"sha": sha or (str(n) * 40)[:40],
            "repo": {"full_name": "x/fork" if fork else DEPOT}}, "base": {"ref": "main"}}


class FausseApi:
    def __init__(self, prs, fichiers=None, statuts=None, controles=None, commits=None, commentaires=None,
                 runs=None, tickets=None):
        self.prs = {p["number"]: p for p in prs}
        self.fichiers = fichiers or {}
        self.statuts = statuts or {}
        self.controles = controles or {}
        self.commits = commits or {}
        self.commentaires = commentaires or {}
        self.runs = runs or []
        self.tickets = tickets or []
        self.postes, self.modifs = [], []

    def __call__(self, methode, chemin, corps=None):
        if methode == "POST":
            self.postes.append((chemin, corps))
            return {}
        if methode == "PATCH":
            self.modifs.append((chemin, corps))
            return {}
        page1 = "page=1" in chemin or "page=" not in chemin
        if "/pulls?state=open&base=main" in chemin:
            return list(self.prs.values()) if page1 else []
        if "/files" in chemin:
            return self.fichiers.get(int(chemin.split("/")[-2].split("?")[0]), []) if page1 else []
        if "/statuses" in chemin:
            return self.statuts.get(chemin.split("/")[-2], [])
        if "/check-runs" in chemin:
            sha = chemin.split("/")[-2]
            if "page=2" in chemin:
                return {"check_runs": getattr(self, "page2", {}).get(sha, [])}
            return {"check_runs": self.controles.get(sha, []) if page1 else []}
        if "/comments" in chemin:
            return self.commentaires.get(int(chemin.split("/")[-2]), []) if page1 else []
        if "/actions/workflows/build.yml/runs" in chemin:
            return {"workflow_runs": self.runs}
        if "/issues?state=open" in chemin:
            return self.tickets if page1 else []
        if "/commits/" in chemin:
            return self.commits.get(chemin.split("/")[-1], {})
        return self.prs[int(chemin.split("/")[-1])]


def lancer(f, minutes):
    with redirect_stdout(io.StringIO()):
        return V.principal(DEPOT, api=f, maintenant=T0 + minutes * 60)


def vert(sha, minutes):
    return {sha: [{"context": "Tous les robots", "state": "success", "updated_at": heure(minutes), "description": "15 robots verts"}]}


def ligne(id_):
    return {"filename": "docs/origines/DG.md", "patch": f"@@ -1 +1,2 @@\n ancien\n+| {id_} | fonction | x |"}


class Identifiants(unittest.TestCase):
    def test_meme_identifiant_seule_la_pr_la_plus_recente_change(self):
        f = FausseApi([pr(1, draft=True), pr(2)], fichiers={1: [ligne("DG-66")], 2: [ligne("DG-66"), ligne("DG-65")]})
        lancer(f, 0)
        textes = {c.split("/")[-2]: b["body"] for c, b in f.postes}
        self.assertEqual(list(textes), ["2"])
        self.assertIn("`DG-66` est aussi ajouté par la PR plus ancienne #1", textes["2"])
        self.assertIn("dans cette PR-ci", textes["2"])
        self.assertNotIn("DG-65", textes["2"])
        self.assertIn("prochain-identifiant.py DG", textes["2"])

    def test_nouveau_commit_ne_redit_pas_le_meme_double(self):
        f = FausseApi([pr(1), pr(2)], fichiers={1: [ligne("DG-66")], 2: [ligne("DG-66")]})
        lancer(f, 0)
        f.commentaires[2] = [f.postes[0][1]]
        f.postes.clear()
        f.prs[2]["head"]["sha"] = "9" * 40
        lancer(f, 5)
        self.assertEqual(f.postes, [])

    def test_deux_pr_qui_modifient_la_meme_ligne_ne_sont_pas_un_double(self):
        modif = {"filename": "docs/origines/DG.md", "patch": "-| DG-5 | a | x |\n+| DG-5 | b | x |"}
        f = FausseApi([pr(1), pr(2)], fichiers={1: [modif], 2: [dict(modif)]})
        lancer(f, 0)
        self.assertEqual(f.postes, [])

    def test_diff_trop_gros_est_signale_dans_le_journal(self):
        msgs = []
        V.ids_ajoutes([{"filename": "docs/origines/DG.md", "status": "modified"}], avertir=msgs.append)
        self.assertIn("non relus", msgs[0])

    def test_apres_un_verdict_les_identifiants_ne_sont_pas_relus(self):
        f = FausseApi([pr(1), pr(2)], fichiers={1: [ligne("DG-66")], 2: [ligne("DG-66")]})
        with redirect_stdout(io.StringIO()):
            V.principal(DEPOT, api=f, maintenant=T0, tete="2" * 40)
        self.assertEqual(f.postes, [])

    def test_une_ligne_seulement_modifiee_ou_hors_origines_ne_compte_pas(self):
        autre = {"filename": "docs/ROBOTS.md", "patch": "+| DG-66 | x |"}
        retiree = {"filename": "docs/origines/DG.md", "patch": "-| DG-66 | x |\n | DG-66 | y |"}
        f = FausseApi([pr(1), pr(2)], fichiers={1: [autre], 2: [retiree]})
        lancer(f, 0)
        self.assertEqual(f.postes, [])

    def test_pas_de_doublon_d_un_passage_a_l_autre(self):
        f = FausseApi([pr(1), pr(2)], fichiers={1: [ligne("DG-66")], 2: [ligne("DG-66")]})
        lancer(f, 0)
        for chemin, corps in f.postes:
            f.commentaires.setdefault(int(chemin.split("/")[-2]), []).append(corps)
        f.postes.clear()
        lancer(f, 5)
        self.assertEqual(f.postes, [])


class Blocages(unittest.TestCase):
    def test_prete_verte_non_fusionnee_apres_45_min(self):
        p = pr(5)
        f = FausseApi([p], statuts=vert(p["head"]["sha"], 0))
        lancer(f, 30)
        self.assertEqual(f.postes, [])
        lancer(f, 50)
        self.assertEqual(len(f.postes), 1)
        self.assertIn("pas fusionnée", f.postes[0][1]["body"])

    def test_verte_mais_pas_fusionnable_n_est_pas_prete_non_fusionnee(self):
        p = pr(5, etat="blocked")
        f = FausseApi([p], statuts=vert(p["head"]["sha"], 0))
        lancer(f, 120)
        self.assertEqual(f.postes, [])

    def test_brouillon_vert_jamais_relance(self):
        p = pr(5, draft=True)
        f = FausseApi([p], statuts=vert(p["head"]["sha"], 0))
        lancer(f, 120)
        self.assertEqual(f.postes, [])

    def test_aucun_controle_30_min_apres_le_commit(self):
        p = pr(6)
        sha = p["head"]["sha"]
        f = FausseApi([p], commits={sha: {"commit": {"committer": {"date": heure(0)}}}})
        lancer(f, 20)
        self.assertEqual(f.postes, [])
        lancer(f, 40)
        self.assertIn("Aucun contrôle en cours", f.postes[0][1]["body"])

    def test_pr_en_conflit_sans_controle_n_a_que_le_message_de_conflit(self):
        p = pr(6, etat="dirty")
        sha = p["head"]["sha"]
        f = FausseApi([p], commits={sha: {"commit": {"committer": {"date": heure(0)}}}})
        lancer(f, 120)
        self.assertEqual(f.postes, [])

    def test_verdict_en_attente_sans_contole_actif_est_signale(self):
        p = pr(6)
        sha = p["head"]["sha"]
        statut = {sha: [{"context": "Tous les robots", "state": "pending", "updated_at": heure(0),
                         "description": "PR en brouillon"}]}
        sautes = {sha: [{"name": "Android 9", "status": "completed", "conclusion": "skipped", "started_at": heure(0)}]}
        f = FausseApi([p], statuts=statut, controles=sautes)
        lancer(f, 20)
        self.assertEqual(f.postes, [])
        lancer(f, 40)
        self.assertIn("Aucun contrôle en cours", f.postes[0][1]["body"])
        f2 = FausseApi([p], statuts=statut, controles={sha: [{"name": "Lint", "status": "in_progress", "started_at": heure(30)}]})
        lancer(f2, 40)
        self.assertEqual(f2.postes, [])

    def test_fusion_automatique_attend_3_h_avant_le_message(self):
        p = dict(pr(5), auto_merge={"merge_method": "squash"})
        f = FausseApi([p], statuts=vert(p["head"]["sha"], 0))
        lancer(f, 120)
        self.assertEqual(f.postes, [])
        lancer(f, 200)
        self.assertIn("pas fusionnée", f.postes[0][1]["body"])

    def test_verdict_a_retester_n_est_pas_redit(self):
        p = pr(8)
        sha = p["head"]["sha"]
        f = FausseApi([p], statuts={sha: [{"context": "Tous les robots", "state": "failure", "updated_at": heure(0),
                                           "description": "à retester : règles Detekt changées sur main"}]})
        lancer(f, 1)
        self.assertEqual(f.postes, [])

    def test_controles_lus_sur_plusieurs_pages(self):
        p = pr(7)
        sha = p["head"]["sha"]
        fini = [{"name": f"j{i}", "status": "completed", "started_at": heure(0)} for i in range(100)]
        bloque = [{"name": "Android 17", "status": "in_progress", "started_at": heure(0)}]
        f = FausseApi([p], controles={sha: fini}, statuts={sha: [{"context": "Tous les robots", "state": "pending", "updated_at": heure(0)}]})
        f.page2 = {sha: bloque}
        lancer(f, 200)
        self.assertIn("`Android 17`", " ".join(b["body"] for _, b in f.postes))

    def test_controle_bloque_plus_de_3_h(self):
        p = pr(7)
        sha = p["head"]["sha"]
        f = FausseApi([p], controles={sha: [{"name": "Android 9", "status": "in_progress", "started_at": heure(0)},
                                            {"name": "Lint", "status": "completed", "started_at": heure(0)}]},
                      statuts={sha: [{"context": "Tous les robots", "state": "pending", "updated_at": heure(0)}]})
        lancer(f, 120)
        self.assertEqual(f.postes, [])
        lancer(f, 200)
        corps = f.postes[0][1]["body"]
        self.assertIn("Contrôle bloqué", corps)
        self.assertIn("`Android 9`", corps)
        self.assertNotIn("Lint", corps)

    def test_verdict_rouge_signale_une_fois_par_tete(self):
        p = pr(8)
        sha = p["head"]["sha"]
        f = FausseApi([p], statuts={sha: [{"context": "Tous les robots", "state": "failure", "updated_at": heure(0),
                                           "description": "1 robot en échec : Lint"},
                                          {"context": "Tous les robots", "state": "pending", "updated_at": heure(-5)}]})
        lancer(f, 1)
        self.assertIn("1 robot en échec : Lint", f.postes[0][1]["body"])
        f.commentaires[8] = [f.postes[0][1]]
        f.postes.clear()
        lancer(f, 2)
        self.assertEqual(f.postes, [])

    def test_les_pr_de_fork_sont_laissees(self):
        p = pr(9, fork=True)
        f = FausseApi([p], statuts=vert(p["head"]["sha"], 0))
        lancer(f, 120)
        self.assertEqual(f.postes, [])

    def test_le_robot_ne_fait_que_commenter(self):
        p = pr(5)
        f = FausseApi([p], statuts=vert(p["head"]["sha"], 0))
        lancer(f, 60)
        self.assertTrue(all(c.endswith("/issues/5/comments") for c, _ in f.postes))
        self.assertEqual(f.modifs, [])


class Main(unittest.TestCase):
    def run_(self, conclusion, status="completed", minutes=0, sha="f" * 40):
        return {"id": 77, "run_number": 2310, "head_sha": sha, "status": status, "conclusion": conclusion,
                "created_at": heure(minutes), "html_url": "https://x/run/77"}

    def test_main_en_echec_ouvre_un_ticket_puis_le_complete(self):
        f = FausseApi([], runs=[self.run_("failure")])
        lancer(f, 10)
        chemin, corps = f.postes[0]
        self.assertTrue(chemin.endswith("/issues"))
        self.assertEqual(corps["title"], "Compilation de main arrêtée")
        self.assertIn(V.MARQUE_TICKET, corps["body"])
        ticket = {"number": 50, "body": corps["body"]}
        f2 = FausseApi([], runs=[self.run_("failure")], tickets=[ticket])
        lancer(f2, 20)
        self.assertEqual(f2.postes, [])  # même commit, même exécution : déjà dit
        f3 = FausseApi([], runs=[dict(self.run_("cancelled", sha="e" * 40), id=78)], tickets=[ticket])
        lancer(f3, 30)
        self.assertTrue(f3.postes[0][0].endswith("/issues/50/comments"))

    def test_main_bloquee_plus_de_3_h_puis_en_echec_est_dit_deux_fois(self):
        f = FausseApi([], runs=[self.run_(None, status="in_progress", minutes=0)])
        lancer(f, 100)
        self.assertEqual(f.postes, [])
        lancer(f, 200)
        self.assertIn("en cours depuis plus de 3 h", f.postes[0][1]["body"])
        ticket = {"number": 50, "body": f.postes[0][1]["body"]}
        f2 = FausseApi([], runs=[self.run_("failure")], tickets=[ticket])
        lancer(f2, 230)
        self.assertIn("**failure**", f2.postes[0][1]["body"])

    def test_ticket_retrouve_sans_son_etiquette(self):
        ticket = {"number": 50, "body": V.MARQUE_TICKET, "labels": []}
        f = FausseApi([], runs=[self.run_("success")], tickets=[ticket])
        lancer(f, 10)
        self.assertEqual(len(f.modifs), 1)

    def test_main_de_nouveau_verte_ferme_le_ticket(self):
        ticket = {"number": 50, "body": V.MARQUE_TICKET}
        f = FausseApi([], runs=[self.run_("success")], tickets=[ticket])
        lancer(f, 10)
        self.assertIn("de nouveau verte", f.postes[0][1]["body"])
        self.assertEqual(f.modifs, [("repos/o/d/issues/50", {"state": "closed", "state_reason": "completed"})])

    def test_main_verte_sans_ticket_ne_dit_rien(self):
        f = FausseApi([], runs=[self.run_("success")])
        lancer(f, 10)
        self.assertEqual((f.postes, f.modifs), ([], []))


if __name__ == "__main__":
    unittest.main()
