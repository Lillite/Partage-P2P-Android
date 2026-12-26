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
        self.assertIn("emitAbort$FlowKt__LimitKt(kotlinx.coroutines.flow.FlowCollector, java.lang.Object, "
                      "java.lang.Object, kotlin.coroutines.Continuation)", bloc.group(1))

    def test_le_diagnostic_de_la_comparaison_montre_la_signature(self):
        wf = (RACINE / ".github/workflows/reproductibilite.yml").read_text(encoding="utf-8")
        self.assertIn("signature-emitabort.py", wf)


import importlib.util  # noqa: E402

_spec = importlib.util.spec_from_file_location("signature_emitabort", RACINE / ".github/scripts/signature-emitabort.py")
sig = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(sig)

DEPLACEE = """org.jsoup.helper.Validate -> n26:
    22:24:java.lang.Object kotlinx.coroutines.flow.FlowKt__LimitKt.emitAbort$FlowKt__LimitKt(kotlinx.coroutines.flow.FlowCollector,java.lang.Object,java.lang.Object,kotlin.coroutines.Continuation):0 -> o
      # {"id":"com.android.tools.r8.residualsignature","signature":"(Lxx1;Ljava/lang/Object;Ljava/lang/Object;Lyq0;)V"}
    25:26:java.lang.Object autre():0 -> p
"""
GARDEE = """# compiler: R8
kotlinx.coroutines.flow.FlowKt__LimitKt -> kotlinx.coroutines.flow.a:
    java.lang.Object access$emitAbort$FlowKt__LimitKt(kotlinx.coroutines.flow.FlowCollector,java.lang.Object,java.lang.Object,kotlin.coroutines.Continuation) -> b
    1:3:java.lang.Object emitAbort$FlowKt__LimitKt(kotlinx.coroutines.flow.FlowCollector,java.lang.Object,java.lang.Object,kotlin.coroutines.Continuation):0:0 -> c
    4:5:void suivante():0 -> d
      # {"id":"com.android.tools.r8.residualsignature","signature":"()V"}
"""


class SignatureEmitAbort(unittest.TestCase):
    def test_deplacee_et_resserree_est_signalee(self):
        (classe, _, resid), = sig.analyser(DEPLACEE.splitlines(True))
        self.assertTrue(classe.startswith("org.jsoup.helper.Validate"))
        self.assertIn("Lyq0;", resid)

    def test_gardee_sans_residualsignature_la_ligne_suivante_n_est_pas_prise(self):
        (classe, ligne, resid), = sig.analyser(GARDEE.splitlines(True))
        self.assertTrue(classe.startswith(sig.CLASSE))
        self.assertIn("-> c", ligne)
        self.assertIsNone(resid)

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
