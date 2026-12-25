"""Tests du diagnostic d'écart de dex (diagnostic-dex.py, ticket #332)."""
from __future__ import annotations

import importlib.util
import io
import os
import pathlib
import stat
import sys
import tempfile
import unittest
import zipfile
from contextlib import redirect_stdout

ICI = pathlib.Path(__file__).resolve().parent
spec = importlib.util.spec_from_file_location("diagnostic_dex", ICI.parent / "diagnostic-dex.py")
dd = importlib.util.module_from_spec(spec)
spec.loader.exec_module(dd)


def classe(nom: str, corps: str, adresse: str = "000150", index: str = "0001", idx: int = 3) -> str:
    return f"""Class #0 header:
class_idx           : {idx}
Class #0            -
  Class descriptor  : 'L{nom};'
  Access flags      : 0x0001 (PUBLIC)
  Direct methods    -
    #0              : (in L{nom};)
      name          : '<init>'
      code          -
{adresse}:                                        |[{adresse}] {nom}.<init>:()V
{adresse}: 7010 {index} 0000                         |0000: invoke-direct {{v0}}, Ljava/lang/Object;.<init>:()V // method@{index}
      {corps}
  source_file_idx   : {idx} ({nom}.java)
"""


def dump(*blocs: str) -> str:
    return "Processing 'classes.dex'...\nOpened 'classes.dex', DEX version '035'\n" + "".join(blocs)


class Decoupage(unittest.TestCase):
    def test_une_classe_par_bloc_sans_en_tete(self):
        c = dd.classes(dump(classe("A", "return-void"), classe("B", "return-void")))
        self.assertEqual([n for n, _ in c], ["LA;", "LB;"])
        self.assertNotIn("class_idx", c[0][1])

    def test_ligne_longue_des_donnees_de_switch(self):
        a = "0001a0: 0001 0300 0000 0100 0000 0200 0000 ...          |0010: packed-switch-data (10 units)"
        b = "0002f4: 0001 0300 0000 0100 0000 0200 0000 ...          |0010: packed-switch-data (10 units)"
        self.assertEqual(dd.normaliser(a), dd.normaliser(b))
        self.assertIn("packed-switch-data", dd.normaliser(a))

    def test_cible_d_appel_changee_a_index_egal_reste_visible(self):
        a = "000160: 7010 0100 0000 |0000: invoke-direct {v0}, La;.f:()V // method@0001"
        b = "000160: 7010 0100 0000 |0000: invoke-direct {v0}, La;.g:()V // method@0001"
        self.assertNotEqual(dd.normaliser(a), dd.normaliser(b))

    def test_empreinte_r8_du_fichier_source_ignoree(self):
        a = "  source_file_idx   : 7 (r8-map-id-" + "a" * 64 + ")"
        b = "  source_file_idx   : 7 (r8-map-id-" + "b" * 64 + ")"
        self.assertEqual(dd.normaliser(a), dd.normaliser(b))

    def test_decalages_ignores(self):
        a = dump(classe("A", "return-void", adresse="000150", index="0001", idx=3))
        b = dump(classe("A", "return-void", adresse="0001a0", index="00f2", idx=9))
        self.assertEqual(dd.classes(a), dd.classes(b))


class Comparaison(unittest.TestCase):
    def test_identiques(self):
        a = dump(classe("A", "return-void"), classe("B", "return-void"))
        lignes = dd.comparer_dumps(a, a)
        self.assertIn("ordre des classes communes : identique", lignes)
        self.assertIn("classes au contenu différent : 0", lignes)

    def test_code_change_nomme_la_classe_et_montre_le_diff(self):
        a = dump(classe("A", "return-void"), classe("B", "const/4 v0, #0"))
        b = dump(classe("A", "return-void"), classe("B", "const/4 v0, #1"))
        texte = "\n".join(dd.comparer_dumps(a, b))
        self.assertIn("classes au contenu différent : 1 : LB;", texte)
        self.assertIn("--- diff de LB;", texte)
        self.assertIn("-      const/4 v0, #0", texte)
        self.assertIn("+      const/4 v0, #1", texte)

    def test_ordre_different(self):
        a = dump(classe("A", "x"), classe("B", "x"))
        b = dump(classe("B", "x"), classe("A", "x"))
        texte = "\n".join(dd.comparer_dumps(a, b))
        self.assertIn("DIFFÉRENT à partir de la position 0 (LA; / LB;)", texte)

    def test_classe_d_un_seul_cote(self):
        a = dump(classe("A", "x"), classe("C", "x"))
        b = dump(classe("A", "x"))
        texte = "\n".join(dd.comparer_dumps(a, b))
        self.assertIn("seulement dans la passe 1 : 1 classe(s) : LC;", texte)

    def test_aucune_classe_changee_le_dit(self):
        a = dump(classe("A", "x"))
        texte = "\n".join(dd.comparer_dumps(a, a))
        self.assertIn("hors du code désassemblé", texte)

    def test_diff_borne(self):
        a = dump(classe("A", "\n".join(f"op{i}" for i in range(400))))
        b = dump(classe("A", "\n".join(f"autre{i}" for i in range(400))))
        lignes = dd.comparer_dumps(a, b)
        entete = next(l for l in lignes if l.startswith("--- diff de"))
        self.assertIn(f"{dd.LIGNES_DIFF} premières", entete)
        self.assertLessEqual(len(lignes), dd.LIGNES_DIFF + 10)


class Mapping(unittest.TestCase):
    def test_identique(self):
        m = "# compiler: R8\n# compiler_version: 9.5.3\na.B -> a.a:\n"
        lignes = dd.comparer_mappings(m, m)
        self.assertIn("# compiler_version: 9.5.3", lignes)
        self.assertTrue(any("mapping.txt identique" in l for l in lignes))

    def test_empreintes_mises_a_part_et_classe_nommee(self):
        a = ("# compiler: R8\n# pg_map_id: aaa\n# pg_map_hash: SHA-256 aaa\n"
             "x.A -> a:\n    1:1:void x.W.invoke():180:180 -> m$1\ny.B -> b:\n    void f() -> f\n")
        b = ("# compiler: R8\n# pg_map_id: bbb\n# pg_map_hash: SHA-256 bbb\n"
             "x.A -> a:\n    1:1:void x.S.invoke():180:180 -> m$1\ny.B -> b:\n    void f() -> f\n")
        texte = "\n".join(dd.comparer_mappings(a, b))
        self.assertIn("pg_map_id / pg_map_hash différents", texte)
        self.assertIn("1 endroit(s) différent(s)", texte)
        self.assertIn("@@ dans « x.A -> a: »", texte)
        self.assertIn("-    1:1:void x.W.invoke():180:180 -> m$1", texte)
        self.assertIn("+    1:1:void x.S.invoke():180:180 -> m$1", texte)

    def test_ajout_en_fin_de_classe_nomme_cette_classe(self):
        a = "# pg_map_id: a\n# pg_map_hash: a\nx.X -> a:\n    void f() -> f\ny.Y -> b:\n    void g() -> g\n"
        b = "# pg_map_id: b\n# pg_map_hash: b\nx.X -> a:\n    void f() -> f\n    void h() -> h\ny.Y -> b:\n    void g() -> g\n"
        texte = "\n".join(dd.comparer_mappings(a, b))
        self.assertIn("@@ dans « x.X -> a: » (lignes après la ligne 4 / 5-5)", texte)

    def test_retrait_nomme_la_classe_et_les_vraies_lignes(self):
        a = "# pg_map_id: a\nx.X -> a:\n    void f() -> f\n    void h() -> h\ny.Y -> b:\n"
        b = "# pg_map_id: b\nx.X -> a:\n    void f() -> f\ny.Y -> b:\n"
        texte = "\n".join(dd.comparer_mappings(a, b))
        self.assertIn("@@ dans « x.X -> a: » (lignes 4-4 / après la ligne 3)", texte)

    def test_seules_les_empreintes_different(self):
        texte = "\n".join(dd.comparer_mappings("# pg_map_id: a\nx -> y:\n", "# pg_map_id: b\nx -> y:\n"))
        self.assertIn("mapping.txt identique (hors empreintes)", texte)

    def test_gros_bloc_resume(self):
        a = "x -> y:\n" + "".join(f"    l{i}\n" for i in range(50))
        texte = "\n".join(dd.comparer_mappings(a, "x -> y:\n"))
        self.assertIn("- … 42 ligne(s) de plus", texte)

    def test_noms_differents(self):
        texte = "\n".join(dd.comparer_mappings("a.B -> a.a:\n", "a.B -> a.b:\n"))
        self.assertIn("-a.B -> a.a:", texte)
        self.assertIn("+a.B -> a.b:", texte)


class BoutABout(unittest.TestCase):
    """APK factices et faux dexdump : le script lit les dex des deux APK et les décrit."""

    def setUp(self):
        self.tmp = pathlib.Path(tempfile.mkdtemp())
        self.faux = self.tmp / "dexdump"
        # Le faux dexdump renvoie le contenu du dex : les dex de test SONT des sorties de dexdump.
        self.faux.write_text('#!/bin/sh\n[ "$1 $2" = "-d -a" ] || exit 9\ncat "$3"\n')
        self.faux.chmod(self.faux.stat().st_mode | stat.S_IEXEC)

    def apk(self, nom: str, **dex: str) -> pathlib.Path:
        p = self.tmp / nom
        with zipfile.ZipFile(p, "w") as z:
            for n, t in dex.items():
                z.writestr(n + ".dex", t)
            z.writestr("res/a.xml", "<a/>")
        return p

    def lancer(self, *args: str) -> str:
        sortie = io.StringIO()
        with redirect_stdout(sortie):
            self.assertEqual(dd.main(list(args)), 0)
        return sortie.getvalue()

    def test_seul_le_dex_change_est_detaille(self):
        same = dump(classe("A", "x"))
        a = self.apk("1.apk", classes=same, classes2=dump(classe("B", "op1")))
        b = self.apk("2.apk", classes=same, classes2=dump(classe("B", "op2")))
        texte = self.lancer("--dexdump", str(self.faux), str(a), str(b))
        self.assertIn("classes.dex : identique", texte)
        self.assertIn("classes2.dex : DIFFÉRENT", texte)
        self.assertIn("classes au contenu différent : 1 : LB;", texte)

    def test_dex_d_un_seul_cote(self):
        a = self.apk("1.apk", classes="x", classes3="y")
        b = self.apk("2.apk", classes="x")
        texte = self.lancer("--dexdump", str(self.faux), str(a), str(b))
        self.assertIn("classes3.dex : seulement dans la passe 1", texte)

    def test_echec_de_dexdump_ecrit_et_le_reste_continue(self):
        casse = self.tmp / "casse"
        casse.write_text("#!/bin/sh\necho 'version de dex inconnue' >&2\nexit 3\n")
        casse.chmod(casse.stat().st_mode | stat.S_IEXEC)
        a = self.apk("1.apk", classes="x", classes2="z")
        b = self.apk("2.apk", classes="y", classes2="w")
        texte = self.lancer("--dexdump", str(casse), str(a), str(b))
        self.assertEqual(texte.count("détail impossible : dexdump a échoué (code 3) : version de dex inconnue"), 2)

    def test_mapping_ecrit_avant_les_dex(self):
        a = self.apk("1.apk", classes=dump(classe("A", "op1")))
        b = self.apk("2.apk", classes=dump(classe("A", "op2")))
        ma, mb = self.tmp / "m1.txt", self.tmp / "m2.txt"
        ma.write_text("a.B -> a.a:\n")
        mb.write_text("a.B -> a.b:\n")
        texte = self.lancer("--dexdump", str(self.faux), "--mapping", str(ma), str(mb), str(a), str(b))
        self.assertLess(texte.index("mapping.txt :"), texte.index("classes.dex : DIFFÉRENT"))

    def test_mappings(self):
        a = self.apk("1.apk", classes="x")
        b = self.apk("2.apk", classes="x")
        ma, mb = self.tmp / "m1.txt", self.tmp / "m2.txt"
        ma.write_text("a.B -> a.a:\n")
        mb.write_text("a.B -> a.b:\n")
        texte = self.lancer("--dexdump", str(self.faux), "--mapping", str(ma), str(mb), str(a), str(b))
        self.assertIn("+a.B -> a.b:", texte)

    def test_mapping_absent_dit_lequel(self):
        a = self.apk("1.apk", classes="x")
        texte = self.lancer("--mapping", str(self.tmp / "absent.txt"), str(self.tmp / "absent2.txt"), str(a), str(a))
        self.assertIn("mapping.txt absent d'une passe", texte)

    def test_sans_dexdump_le_dit(self):
        a = self.apk("1.apk", classes="x")
        b = self.apk("2.apk", classes="y")
        ancien = dict(os.environ)
        try:
            os.environ["PATH"] = str(self.tmp / "vide")
            os.environ.pop("ANDROID_HOME", None)
            os.environ.pop("ANDROID_SDK_ROOT", None)
            texte = self.lancer(str(a), str(b))
        finally:
            os.environ.clear()
            os.environ.update(ancien)
        self.assertIn("dexdump introuvable", texte)

    def test_apk_abime_ne_fait_pas_echouer(self):
        mauvais = self.tmp / "abime.apk"
        mauvais.write_bytes(b"pas un zip")
        texte = self.lancer(str(mauvais), str(mauvais))
        self.assertIn("diagnostic impossible", texte)


if __name__ == "__main__":
    unittest.main()
