#!/usr/bin/env python3
"""Cas pièges du contrôle des suppressions récursives (verifier-suppressions.py)."""
import importlib.util
import pathlib
import unittest

ICI = pathlib.Path(__file__).resolve().parent
_spec = importlib.util.spec_from_file_location("verifier_suppressions", ICI / "verifier-suppressions.py")
vs = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(vs)


def cas(chemin, texte):
    return [raison for _, raison in vs.verifier(chemin, texte)]


class Kotlin(unittest.TestCase):
    def test_delete_recursively_sur_un_fichier_est_refuse(self):
        self.assertTrue(cas("a/X.kt", "    root.deleteRecursively()\n"))
        self.assertTrue(cas("a/X.kt", "File(t).apply { deleteRecursively(); mkdirs() }\n"))
        self.assertTrue(cas("a/X.kts", "dir.deleteRecursively()\n"))
        self.assertTrue(cas("a/X.java", "FilesKt.deleteRecursively(f);\n"))
        self.assertTrue(cas("a/X.kt", "dirs.forEach(File::deleteRecursively)\n"))
        self.assertTrue(cas("a/X.kt", 'val u = "http://x"; dir.deleteRecursively()\n'))

    def test_la_forme_sure_et_la_fonction_commune_sont_admises(self):
        self.assertFalse(cas("a/X.kt", "root.deleteTree()\n"))
        self.assertFalse(cas("a/X.kt", "runCatching { dir.toPath().deleteRecursively() }\n"))
        self.assertFalse(cas(next(iter(vs.DEFINITIONS)), "    runCatching { path.deleteRecursively() }\n"))

    def test_commentaires_et_imports_ignores(self):
        self.assertFalse(cas("a/X.kt", "// File.deleteRecursively() suit les liens\n"))
        self.assertFalse(cas("a/X.kt", " * deleteRecursively() follows links\n"))
        self.assertFalse(cas("a/X.kt", "import kotlin.io.path.deleteRecursively\n"))

    def test_parcours_qui_suivent_les_liens(self):
        self.assertTrue(cas("a/X.kt", "dir.walkBottomUp().forEach { it.delete() }\n"))
        self.assertFalse(cas("a/X.kt", "dir.walkTopDown().filter { it.isFile }.count()\n"))
        self.assertTrue(cas("a/X.kt", "dir.walkBottomUp()\n    .forEach { it.delete() }\n"))
        self.assertFalse(cas("a/X.kt", "n = dir.walkTopDown().count()\nother.deleteTree()\n"))
        self.assertTrue(cas("a/X.java", "Files.walk(p, FileVisitOption.FOLLOW_LINKS).forEach(Files::delete);\n"))


class Shell(unittest.TestCase):
    def test_variable_non_gardee_en_tete_refusee(self):
        self.assertTrue(cas("s.sh", 'rm -rf "$WORK/build"\n'))
        self.assertTrue(cas("s.sh", 'rm -rf "$WORK"/build-*\n'))
        self.assertTrue(cas("s.sh", "rm -r $DIR/x\n"))
        self.assertTrue(cas("s.sh", 'cd x || { rm -rf "$r/m"; exit 0; }\n'))
        self.assertTrue(cas(".github/workflows/w.yml", '        run: |\n          rm -rf "${sdk}/ndk"\n'))
        self.assertTrue(cas("s.sh", 'rm -rf "$1/build"\n'))
        self.assertTrue(cas("s.sh", 'rm -rf "${X:-}/build"\n'))
        self.assertTrue(cas("s.sh", 'rm -rf "$X$Y/z"\n'))
        self.assertTrue(cas(".github/workflows/w.yml", '          rm -rf "${{ runner.temp }}/x"\n'))

    def test_variable_gardee_ou_chemin_entier_admis(self):
        self.assertFalse(cas("s.sh", 'rm -rf "${WORK:?}/build"\n'))
        self.assertFalse(cas("s.sh", 'rm -rf "${WORK:?}"/build-*\n'))
        self.assertFalse(cas("s.sh", 'rm -rf "$out" && mkdir -p "$out"\n'))
        self.assertFalse(cas("s.sh", "trap 'rm -rf \"$T\"' EXIT\n"))
        self.assertFalse(cas("s.sh", 'rm -rf "mesures-main/$RUN"\n'))
        self.assertFalse(cas("s.sh", 'rm -f "$x/y"\n'))
        self.assertFalse(cas("s.sh", 'git rm -r --cached "$X/y"\n'))
        self.assertFalse(cas("s.sh", "rm -rf '$X/y'\n"))

    def test_lignes_de_suite_lues(self):
        texte = 'rm -rf "${A:?}"/x \\\n  "$B"/y\n'
        self.assertTrue(cas("s.sh", texte))

    def test_racine_et_dossier_personnel_refuses(self):
        for arg in ("/", "/*", "~", '"$HOME"'):
            with self.subTest(arg=arg):
                self.assertTrue(cas("s.sh", f"rm -rf {arg}\n"))
        self.assertTrue(cas("s.sh", "rm -rf --no-preserve-root /x\n"))

    def test_dockerfile_et_script_sans_extension(self):
        self.assertTrue(cas("reproductible/Dockerfile", 'RUN rm -rf "$D/x"\n'))
        self.assertTrue(cas("scripts/outil", '#!/bin/bash\nrm -rf "$D/x"\n'))


class Python(unittest.TestCase):
    def test_parcours_qui_suit_les_liens(self):
        self.assertTrue(cas("x.py", "for r, d, f in os.walk(p, followlinks=True): os.remove(r)\n"))
        self.assertFalse(cas("x.py", "shutil.rmtree(d, ignore_errors=True)\n"))


class Depot(unittest.TestCase):
    def test_le_depot_est_propre(self):
        import os
        import subprocess
        racine = ICI.parents[1]
        # Lancé d'un sous-dossier : tout le dépôt est lu quand même.
        r = subprocess.run(["python3", str(ICI / "verifier-suppressions.py")], cwd=racine / "docs",
                           capture_output=True, text=True, env={**os.environ})
        self.assertEqual(r.returncode, 0, r.stdout)


if __name__ == "__main__":
    unittest.main()
