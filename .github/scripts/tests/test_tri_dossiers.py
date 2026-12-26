"""Tests de reproductible/tri-dossiers.c (ticket #332) : dans l'environnement figé, tout programme
voit les entrées d'un dossier triées par nom, sans qu'aucune ne soit ajoutée ni retirée.

La bibliothèque est compilée avec gcc, puis chargée par LD_PRELOAD dans Python, ls et Java (le JDK
lit les dossiers avec readdir, comme Gradle, AGP et R8). Sans gcc, les tests sont sautés.

python3 -m unittest discover -s .github/scripts/tests
"""
import os
import pathlib
import shutil
import subprocess
import sys
import tempfile
import unittest

RACINE = pathlib.Path(__file__).resolve().parents[3]
SOURCE = RACINE / "reproductible" / "tri-dossiers.c"
ESSAI = pathlib.Path(__file__).resolve().parent / "tri-dossiers-essai.c"
NOMS = ["zeta", "Alpha", "mu", "kappa", "beta", "omega", "delta", "_x", "10", "9", "é", "-moins", "+plus", "!x"]


@unittest.skipUnless(shutil.which("gcc"), "gcc absent")
class TriDossiers(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.dossier = pathlib.Path(tempfile.mkdtemp())
        cls.lib = cls.dossier / "libtri.so"
        subprocess.run(["gcc", "-O2", "-Wall", "-Wextra", "-Werror", "-shared", "-fPIC", "-o", str(cls.lib),
                        str(SOURCE), "-ldl", "-lpthread"], check=True)
        cls.d = cls.dossier / "d"
        cls.d.mkdir()
        for n in NOMS:
            (cls.d / n).touch()
        cls.essai = cls.dossier / "essai"
        subprocess.run(["gcc", "-O2", "-Wall", "-o", str(cls.essai), str(ESSAI), "-lpthread"], check=True)
        (cls.d / "sous").mkdir()
        for n in ("z", "a", "m"):
            (cls.d / "sous" / n).touch()

    @classmethod
    def tearDownClass(cls):
        shutil.rmtree(cls.dossier, ignore_errors=True)

    def avec(self, *cmd):
        env = dict(os.environ, LD_PRELOAD=str(self.lib), LC_ALL="C.UTF-8", LANG="C.UTF-8")
        return subprocess.run(list(cmd), env=env, capture_output=True, text=True, check=True).stdout

    def attendu(self, noms):
        return sorted(noms, key=lambda n: n.encode())

    def c(self, cas, dossier=None, avec=True):
        env = dict(os.environ, LC_ALL="C.UTF-8")
        if avec:
            env["LD_PRELOAD"] = str(self.lib)
        p = subprocess.run([str(self.essai), cas, str(dossier or self.d)], env=env, capture_output=True,
                           text=True, timeout=60)
        self.assertEqual(p.returncode, 0, p.stderr)
        return p.stdout.strip()

    def test_point_et_point_point_restent_en_tete_meme_devant_tiret_et_plus(self):
        vus = self.c("liste").split()
        self.assertEqual(vus[:2], [".", ".."])
        self.assertEqual(vus[2:], self.attendu(NOMS + ["sous"]))

    def test_temoin_sans_la_bibliotheque_l_ordre_n_est_pas_deja_trie(self):
        temoin = self.dossier / "temoin"
        temoin.mkdir(exist_ok=True)
        for i in range(60):
            (temoin / f"n{i:02d}").touch()
        brut = [n for n in self.c("liste", temoin, avec=False).split() if n not in (".", "..")]
        trie = [n for n in self.c("liste", temoin).split() if n not in (".", "..")]
        self.assertEqual(sorted(brut), trie, "même contenu")
        self.assertNotEqual(brut, trie, "le système de fichiers d'essai rend déjà les noms triés")

    def test_fdopendir_est_trie_aussi(self):
        self.assertEqual(self.c("fdopendir").split()[2:], self.attendu(NOMS + ["sous"]))

    def test_readdir_r_rend_toutes_les_entrees_triees(self):
        self.assertEqual(self.c("readdir_r").split(), self.c("liste").split())

    def test_telldir_et_seekdir_rejouent_la_meme_entree(self):
        premier, rejoue = self.c("telldir").split()
        self.assertEqual(premier, rejoue)
        self.assertEqual(premier, "..")

    def test_rewinddir_voit_un_fichier_cree_apres_l_ouverture(self):
        avant, apres = map(int, self.c("rewinddir").split())
        self.assertEqual(apres, avant + 1)

    def test_deux_fils_sur_le_meme_flux_ne_voient_chaque_entree_qu_une_fois(self):
        self.assertEqual(int(self.c("fils")), len(NOMS) + 1 + 2)

    def test_un_enfant_apres_fork_peut_lire_un_dossier(self):
        self.assertEqual(self.c("fork"), "enfant ok")

    def test_python_voit_les_noms_tries_et_tous(self):
        sortie = self.avec(sys.executable, "-c", f"import os; print('|'.join(os.listdir({str(self.d)!r})))")
        vus = sortie.strip().split("|")
        self.assertEqual(vus, self.attendu(NOMS + ["sous"]))

    def test_ls_sans_tri_voit_aussi_point_et_point_point_en_tete(self):
        vus = self.avec("ls", "-f", str(self.d / "sous")).split()
        self.assertEqual(vus, [".", "..", "a", "m", "z"])

    def test_python_par_descripteur(self):
        code = f"import os; fd=os.open({str(self.d)!r}, os.O_RDONLY); print('|'.join(os.listdir(fd)))"
        self.assertEqual(self.avec(sys.executable, "-c", code).strip().split("|"), self.attendu(NOMS + ["sous"]))

    def test_parcours_recursif_trie_a_chaque_niveau(self):
        code = ("import os\n"
                f"for r, ds, fs in os.walk({str(self.d)!r}):\n"
                "    print(os.path.basename(r) + ':' + ','.join(fs))\n")
        lignes = self.avec(sys.executable, "-c", code).splitlines()
        self.assertEqual(lignes[1], "sous:a,m,z")

    def test_un_dossier_vide_et_deux_lectures(self):
        vide = self.dossier / "vide"
        vide.mkdir(exist_ok=True)
        self.assertEqual(self.avec(sys.executable, "-c", f"import os; print(os.listdir({str(vide)!r}))").strip(), "[]")
        # scandir relu deux fois sur des flux différents : même ordre, même nombre.
        code = (f"import os\na=[e.name for e in os.scandir({str(self.d)!r})]\n"
                f"b=[e.name for e in os.scandir({str(self.d)!r})]\nprint(a==b, len(a))")
        self.assertEqual(self.avec(sys.executable, "-c", code).strip(), f"True {len(NOMS) + 1}")

    def test_beaucoup_d_entrees(self):
        grand = self.dossier / "grand"
        grand.mkdir(exist_ok=True)
        noms = [f"f{i:05d}" for i in range(5000)][::-1]
        for n in noms:
            (grand / n).touch()
        sortie = self.avec(sys.executable, "-c", f"import os; l=os.listdir({str(grand)!r}); print(len(l), l==sorted(l))")
        self.assertEqual(sortie.strip(), "5000 True")

    @unittest.skipUnless(shutil.which("java"), "java absent")
    def test_le_jdk_voit_les_noms_tries(self):
        prog = self.dossier / "Liste.java"
        prog.write_text(
            "import java.io.File; import java.nio.file.*;\n"
            "public class Liste { public static void main(String[] a) throws Exception {\n"
            "  System.out.println(String.join(\"|\", new File(a[0]).list()));\n"
            "  StringBuilder b = new StringBuilder();\n"
            "  try (var s = Files.newDirectoryStream(Path.of(a[0]))) { for (var p : s) b.append(p.getFileName()).append('|'); }\n"
            "  System.out.println(b);\n"
            "}}\n")
        lignes = [l for l in self.avec("java", str(prog), str(self.d)).splitlines() if not l.startswith("Picked up")]
        attendu = "|".join(self.attendu(NOMS + ["sous"]))
        self.assertEqual(lignes[0], attendu)
        self.assertEqual(lignes[1].rstrip("|"), attendu)


class BranchementDansLEnvironnement(unittest.TestCase):
    def test_l_image_compile_et_charge_la_bibliotheque(self):
        texte = (RACINE / "reproductible" / "Dockerfile").read_text()
        self.assertIn("COPY tri-dossiers.c /opt/partage/tri-dossiers.c", texte)
        self.assertIn("ENV LD_PRELOAD=/opt/partage/libtri-dossiers.so", texte)
        self.assertIn('= ". .. a b c "', texte, "l'image vérifie le tri dès sa construction")

    def test_l_etiquette_de_l_image_suit_aussi_le_source(self):
        texte = (RACINE / "reproductible" / "compiler.sh").read_text()
        self.assertIn('cat "$ici/Dockerfile" "$ici/tri-dossiers.c" | sha256sum', texte)
        for f in (RACINE / ".github" / "workflows").glob("*.yml"):
            for ligne in f.read_text().splitlines():
                if "hashFiles(" in ligne and "'reproductible/Dockerfile'" in ligne:
                    self.assertIn("'reproductible/tri-dossiers.c'", ligne, f"{f.name} : {ligne.strip()}")


if __name__ == "__main__":
    unittest.main()
