"""La règle R8 de #332 (signature d'emitAbort gardée) reste dans app/proguard-rules.pro."""
import pathlib
import re
import unittest

RACINE = pathlib.Path(__file__).resolve().parents[3]


class RegleEmitAbort(unittest.TestCase):
    def test_la_regle_garde_la_signature_d_emitabort(self):
        texte = (RACINE / "app/proguard-rules.pro").read_text(encoding="utf-8")
        bloc = re.search(r"-keepclassmembers,allowobfuscation,allowshrinking class "
                         r"kotlinx\.coroutines\.flow\.FlowKt__LimitKt \{(.*?)\}", texte, re.S)
        self.assertIsNotNone(bloc, "règle de #332 absente")
        self.assertIn("*** emitAbort$FlowKt__LimitKt(kotlinx.coroutines.flow.FlowCollector, java.lang.Object, "
                      "java.lang.Object, kotlin.coroutines.Continuation)", bloc.group(1))
        self.assertIn("*** access$emitAbort$FlowKt__LimitKt(kotlinx.coroutines.flow.FlowCollector, java.lang.Object, "
                      "java.lang.Object, kotlin.coroutines.Continuation)", bloc.group(1))

    def test_le_diagnostic_de_la_comparaison_montre_la_signature(self):
        wf = (RACINE / ".github/workflows/reproductibilite.yml").read_text(encoding="utf-8")
        self.assertIn("signature-emitabort.py", wf)


import importlib.util  # noqa: E402

_spec = importlib.util.spec_from_file_location("signature_emitabort", RACINE / ".github/scripts/signature-emitabort.py")
sig = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(sig)

TYPES = """kotlin.coroutines.Continuation -> yq0:
kotlinx.coroutines.flow.FlowCollector -> yx1:
kotlinx.coroutines.flow.internal.Sœur -> zq0:
"""
DEPLACEE = TYPES + """org.jsoup.helper.Validate -> n26:
    22:24:java.lang.Object kotlinx.coroutines.flow.FlowKt__LimitKt.emitAbort$FlowKt__LimitKt(kotlinx.coroutines.flow.FlowCollector,java.lang.Object,java.lang.Object,kotlin.coroutines.Continuation):0 -> o
      # {"id":"com.android.tools.r8.residualsignature","signature":"(Lxx1;Ljava/lang/Object;Ljava/lang/Object;Lyq0;)V"}
    25:26:java.lang.Object autre():0 -> p
"""
GARDEE = """# compiler: R8
""" + TYPES + """kotlinx.coroutines.flow.FlowKt__LimitKt -> kotlinx.coroutines.flow.a:
    java.lang.Object access$emitAbort$FlowKt__LimitKt(kotlinx.coroutines.flow.FlowCollector,java.lang.Object,java.lang.Object,kotlin.coroutines.Continuation) -> b
    1:3:java.lang.Object emitAbort$FlowKt__LimitKt(kotlinx.coroutines.flow.FlowCollector,java.lang.Object,java.lang.Object,kotlin.coroutines.Continuation):0:0 -> c
      # {"id":"com.android.tools.r8.residualsignature","signature":"(Lyx1;Ljava/lang/Object;Ljava/lang/Object;Lyq0;)Ljava/lang/Object;"}
    4:5:void suivante():0 -> d
      # {"id":"com.android.tools.r8.residualsignature","signature":"()V"}
"""


class SignatureEmitAbort(unittest.TestCase):
    def test_deplacee_et_resserree_est_signalee(self):
        (classe, _, resid), = sig.analyser(DEPLACEE.splitlines(True))
        self.assertTrue(classe.startswith("org.jsoup.helper.Validate"))
        self.assertIn("Lyq0;", resid)

    def test_accesseur_deplace_est_vu(self):
        (classe, _, _), = sig.analyser(DEPLACEE.replace(".emitAbort$", ".access$emitAbort$").splitlines(True))
        self.assertTrue(classe.startswith("org.jsoup.helper.Validate"))

    def test_gardee_noms_raccourcis_seulement_et_ligne_suivante_non_prise(self):
        lignes = GARDEE.splitlines(True)
        (_, accesseur, _), (classe, ligne, resid) = sig.analyser(lignes)
        self.assertIn("access$", accesseur)
        self.assertTrue(classe.startswith(sig.CLASSE))
        self.assertIn("-> c", ligne)
        self.assertIsNone(sig.types_changes(resid, sig.noms_raccourcis(lignes), ligne))

    def test_accesseur_resserre_est_signale(self):
        """#366 : seul l'accesseur changeait encore, et rien ne le disait."""
        accesseur = "kotlin.coroutines.Continuation) -> b\n"
        lignes = GARDEE.replace(accesseur, accesseur + '      # {"id":"com.android.tools.r8.residualsignature",'
                                '"signature":"(Lyx1;Ljava/lang/Object;Ljava/lang/Object;Lzq0;)Ljava/lang/Object;"}\n').splitlines(True)
        (_, ligne, resid), _ = sig.analyser(lignes)
        self.assertIn("internal/Sœur", sig.types_changes(resid, sig.noms_raccourcis(lignes), ligne))

    def test_continuation_resserree_sur_une_classe_soeur_est_vue(self):
        lignes = DEPLACEE.splitlines(True)
        (_, ligne, resid), = sig.analyser(lignes)
        resid = resid.replace("Lyq0;)V", "Lzq0;)Ljava/lang/Object;")
        self.assertIn("internal/Sœur", sig.types_changes(resid, sig.noms_raccourcis(lignes), ligne))

    def test_sans_residualsignature_rien_ne_change(self):
        self.assertIsNone(sig.types_changes(None, {}, ""))

    def test_descripteurs_tableaux_primitifs_et_classes_imbriquees(self):
        ligne = "    1:2:int[] f(a.B$C[][],long,java.lang.Object):0 -> c"
        self.assertEqual(sig.origine(ligne), "([[La/B$C;JLjava/lang/Object;)[I")
        table = sig.noms_raccourcis(["a.B$C -> d:\n", "# x -> y:\n"])
        self.assertEqual(table, {"d": "a.B$C"})
        resid = '# {"id":"com.android.tools.r8.residualsignature","signature":"([[Ld;JLjava/lang/Object;)[I"}'
        self.assertIsNone(sig.types_changes(resid, table, ligne))

    def test_commentaire_illisible_compte_comme_un_changement(self):
        for resid in ("# [1]", "# pas du json", '# {"id":"x"}'):
            self.assertEqual(sig.types_changes(resid, {}, "    f() -> a"), resid)

    def test_types_changes_sous_la_bonne_classe_avertit(self):
        import contextlib, io, os, tempfile  # noqa: E401
        texte = GARDEE.replace("Lyq0;)Ljava/lang/Object;", "Lzq0;)Ljava/lang/Object;")
        with tempfile.TemporaryDirectory() as d:
            chemin = os.path.join(d, "m")
            with open(chemin, "w", encoding="utf-8") as f:
                f.write(texte)
            sortie = io.StringIO()
            with contextlib.redirect_stdout(sortie):
                sig.main([chemin])
        self.assertIn("avec types changés", sortie.getvalue())

    def test_avertissement_seulement_si_la_regle_ne_s_applique_plus(self):
        import contextlib, io, os, tempfile  # noqa: E401
        with tempfile.TemporaryDirectory() as d:
            for nom, texte in (("a", DEPLACEE), ("b", GARDEE)):
                with open(os.path.join(d, nom), "w", encoding="utf-8") as f:
                    f.write(texte)
            for nom, attendu in (("a", True), ("b", False), ("absent", False)):
                sortie = io.StringIO()
                with contextlib.redirect_stdout(sortie):
                    self.assertEqual(sig.main([os.path.join(d, nom)]), 0)
                self.assertEqual("::warning::" in sortie.getvalue(), attendu, nom)


if __name__ == "__main__":
    unittest.main()
