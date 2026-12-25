#!/usr/bin/env python3
"""Tests de origines_familles.py (docs/ORIGINES.md assemblé depuis docs/origines/<FAMILLE>.md) et des
contrôles de rangement de verifier-origines.py. L'exemple origines-exemple/ est aussi lu par
OriginsAssemblyTest (core), pour que l'assemblage de l'appli et celui des robots restent identiques."""
import importlib.util
import io
import os
import shutil
import tempfile
import unittest

ICI = os.path.dirname(os.path.abspath(__file__))
SCRIPTS = os.path.dirname(ICI)
EXEMPLE = os.path.join(ICI, "origines-exemple")


def charger(nom, fichier):
    spec = importlib.util.spec_from_file_location(nom, os.path.join(SCRIPTS, fichier))
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


of = charger("origines_familles", "origines_familles.py")
vo = charger("verifier_origines_familles", "verifier-origines.py")


def lire(chemin):
    with open(chemin, encoding="utf-8") as fh:
        return fh.read()


class Assemblage(unittest.TestCase):
    def test_exemple_assemble_comme_attendu(self):
        self.assertEqual(of.assembler(EXEMPLE), lire(os.path.join(EXEMPLE, "attendu.md")))

    def test_separer_puis_assembler_rend_le_meme_texte(self):
        attendu = lire(os.path.join(EXEMPLE, "attendu.md"))
        texte, familles = of.separer(attendu)
        self.assertEqual(texte, lire(os.path.join(EXEMPLE, "docs", "ORIGINES.md")))
        self.assertEqual(familles["AB"], lire(os.path.join(EXEMPLE, "docs", "origines", "AB.md")))
        self.assertEqual(of.assembler_texte(texte, familles.get), attendu)

    def test_vrai_depot_aller_retour(self):
        racine = os.path.dirname(os.path.dirname(SCRIPTS))
        complet = of.assembler(racine)
        texte, familles = of.separer(complet)
        self.assertEqual(texte, lire(os.path.join(racine, "docs", "ORIGINES.md")))
        for famille, contenu in familles.items():
            self.assertEqual(contenu, lire(os.path.join(racine, "docs", "origines", famille + ".md")), famille)
        self.assertEqual([l for l in complet.split("\n") if of.LIGNE_FAMILLE.match(l)], [])  # plus aucun renvoi

    def test_fichier_manquant_ou_sans_titre_refuse(self):
        with self.assertRaisesRegex(ValueError, "AB.md introuvable"):
            of.assembler_texte(lire(os.path.join(EXEMPLE, "docs", "ORIGINES.md")), lambda f: None)
        with self.assertRaisesRegex(ValueError, "doit commencer par"):
            of.assembler_texte(lire(os.path.join(EXEMPLE, "docs", "ORIGINES.md")), lambda f: "| AB-1 | x |\n")


class Rangement(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.mkdtemp()
        shutil.copytree(os.path.join(EXEMPLE, "docs"), os.path.join(self.tmp, "docs"))
        with open(os.path.join(self.tmp, "docs", "PROJETS.md"), "w", encoding="utf-8") as fh:
            fh.write("projets\n")

    def tearDown(self):
        shutil.rmtree(self.tmp)

    def remplacer(self, chemin, avant, apres):
        p = os.path.join(self.tmp, chemin)
        texte = lire(p)
        self.assertIn(avant, texte)
        with open(p, "w", encoding="utf-8") as fh:
            fh.write(texte.replace(avant, apres))

    def erreurs(self):
        return vo.familles_mal_rangees(self.tmp)

    def test_exemple_bien_range(self):
        self.assertEqual(self.erreurs(), [])

    def test_familles_pas_rangees_refusees(self):
        self.remplacer("docs/ORIGINES.md", "## AB\n\nLignes de cette famille : [origines/AB.md](origines/AB.md).\n\n## CD\n\n"
                       "Lignes de cette famille : [origines/CD.md](origines/CD.md).\n",
                       "## CD\n\nLignes de cette famille : [origines/CD.md](origines/CD.md).\n\n## AB\n\n"
                       "Lignes de cette famille : [origines/AB.md](origines/AB.md).\n")
        self.assertTrue(any("« ## AB » doit venir avant « ## CD »" in e for e in self.erreurs()), self.erreurs())

    def test_resume_pas_range_refuse(self):
        self.remplacer("docs/ORIGINES.md", "| [AB](#ab) | cahier AB |\n| [CD](#cd) | cahier CD |\n",
                       "| [CD](#cd) | cahier CD |\n| [AB](#ab) | cahier AB |\n")
        self.assertTrue(any("Résumé" in e and "AB doit venir avant CD" in e for e in self.erreurs()), self.erreurs())

    def test_lignes_ecrites_dans_origines_md_refusees(self):
        self.remplacer("docs/ORIGINES.md", "Lignes de cette famille : [origines/CD.md](origines/CD.md).\n",
                       "Lignes de cette famille : [origines/CD.md](origines/CD.md).\n| CD-3 | w | Fait |\n")
        self.assertTrue(any("famille CD : sous son titre" in e for e in self.erreurs()), self.erreurs())

    def test_fichier_de_famille_orphelin_refuse(self):
        with open(os.path.join(self.tmp, "docs", "origines", "EF.md"), "w", encoding="utf-8") as fh:
            fh.write("# Famille EF de docs/ORIGINES.md\n\n| EF-1 | x | Fait |\n")
        self.assertTrue(any("EF.md n'est renvoyé par aucun titre" in e for e in self.erreurs()), self.erreurs())

    def test_titre_dans_un_fichier_de_famille_refuse(self):
        self.remplacer("docs/origines/CD.md", "| CD-2 | z | Écarté |\n", "| CD-2 | z | Écarté |\n\n## Autre\n")
        self.assertTrue(any("titre « ## Autre » interdit" in e for e in self.erreurs()), self.erreurs())

    def test_lien_relatif_mal_ecrit_ou_casse_refuse(self):
        self.remplacer("docs/origines/AB.md", "(../PROJETS.md)", "(PROJETS.md)")
        self.assertTrue(any("« PROJETS.md » à écrire depuis docs/origines/" in e for e in self.erreurs()), self.erreurs())
        self.remplacer("docs/origines/AB.md", "(PROJETS.md)", "(../ABSENT.md)")
        self.assertTrue(any("Lien cassé dans docs/origines/AB.md : ../ABSENT.md" in e for e in self.erreurs()), self.erreurs())

    def test_ligne_de_fonction_n_importe_ou_dans_origines_md_refusee(self):
        self.remplacer("docs/ORIGINES.md", "## Fonctions écartées\n", "## Fonctions écartées\n\n| ID | F | Statut |\n|---|---|---|\n| CD-9 | w | Fait |\n")
        self.assertTrue(any("ligne de fonction « | CD-9 |" in e for e in self.erreurs()), self.erreurs())

    def test_famille_a_cinq_lettres_controlee_aussi(self):
        self.remplacer("docs/ORIGINES.md", "## Fonctions écartées\n", "## ABCDE\n\nrien\n\n## Fonctions écartées\n")
        self.assertTrue(any("famille ABCDE : sous son titre" in e for e in self.erreurs()), self.erreurs())

    def test_ancre_absente_dans_une_famille_refusee(self):
        self.remplacer("docs/origines/AB.md", "(../PROJETS.md)", "(../PROJETS.md#nexiste-pas)")
        self.assertTrue(any("Ancre absente dans docs/origines/AB.md" in e for e in self.erreurs()), self.erreurs())

    def test_lien_entre_chevrons_ou_reference_refuse(self):
        self.remplacer("docs/origines/AB.md", "(../PROJETS.md)", "(<../PROJETS.md>)")
        self.assertTrue(any("lien entre < >" in e for e in self.erreurs()), self.erreurs())
        self.remplacer("docs/origines/AB.md", "(<../PROJETS.md>)", "[p]\n\n[p]: ../PROJETS.md\n")
        self.assertTrue(any("lien entre < >" in e for e in self.erreurs()), self.erreurs())

    def test_titre_dans_un_bloc_de_code_accepte(self):
        self.remplacer("docs/origines/CD.md", "| CD-2 | z | Écarté |\n", "| CD-2 | z | Écarté |\n\n```\n# commentaire\n```\n")
        self.assertEqual(self.erreurs(), [])

    def test_fins_de_ligne_crlf_assemblees_comme_lf(self):
        texte = lire(os.path.join(EXEMPLE, "docs", "ORIGINES.md")).replace("\n", "\r\n")
        familles = {f: lire(os.path.join(EXEMPLE, "docs", "origines", f + ".md")).replace("\n", "\r\n") for f in ("AB", "CD")}
        self.assertEqual(of.assembler_texte(texte, familles.get), lire(os.path.join(EXEMPLE, "attendu.md")))

    def test_verifier_lit_le_document_assemble(self):
        sortie = io.StringIO()
        vo.verifier(self.tmp, sortie=sortie)
        self.assertNotIn("AB.md introuvable", sortie.getvalue())
        self.assertIn("| AB | 1 | 1 |", sortie.getvalue())  # comptes calculés depuis docs/origines/AB.md
        os.remove(os.path.join(self.tmp, "docs", "origines", "AB.md"))
        sortie = io.StringIO()
        self.assertEqual(vo.verifier(self.tmp, sortie=sortie), 1)
        self.assertIn("docs/origines/AB.md introuvable", sortie.getvalue())


if __name__ == "__main__":
    unittest.main()
