"""Cas pièges du robot « aucun texte en dur » (LG-10)."""
import importlib.util
import os
import tempfile
import unittest

_spec = importlib.util.spec_from_file_location(
    "textes_en_dur", os.path.join(os.path.dirname(os.path.abspath(__file__)), "textes-en-dur.py"))
robot = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(robot)


class TextesEnDur(unittest.TestCase):
    def test_un_texte_d_ecran_compte(self):
        self.assertEqual(["Annuler"], robot.textes_du_fichier('TextButton(onClick = x) { Text("Annuler") }'))
        self.assertEqual(["Ouvrir le menu"], robot.textes_du_fichier('Icon(i, contentDescription = "Ouvrir le menu")'))
        self.assertEqual(["Nom"], robot.textes_du_fichier('OutlinedTextField(v, f, label = { Text("Nom") })'))
        self.assertEqual(["Fini"], robot.textes_du_fichier('b.setContentTitle("Fini")'))
        self.assertEqual(["Copié"], robot.textes_du_fichier('Toast.makeText(ctx, "Copié", Toast.LENGTH_SHORT)'))

    def test_noms_propres_symboles_et_traductions_ne_comptent_pas(self):
        for code in ('Text("eMule")', 'Text("• $it")', 'Text("${t.label} ($n)")', 'Text("+30 min")',
                     'Text(appText(R.string.ok))', 'Text(stringResource(R.string.x))', 'Text("BitTorrent DHT")',
                     'Text("$k : $v")', 'Text("MD4 : ${k.md4Hex}")', 'Text("QR")', 'placeholder = "partagep2p://passage?…"'):
            self.assertEqual([], robot.textes_du_fichier(code), code)

    def test_un_type_mime_n_ouvre_pas_de_commentaire(self):
        code = 'launch(arrayOf("*/*"))\nText("Fermer")\n/* x */\nText("Ouvrir")'
        self.assertEqual(["Fermer", "Ouvrir"], robot.textes_du_fichier(code))

    def test_condition_et_messages_du_modele(self):
        self.assertEqual(["Pause"], robot.textes_du_fichier('Text(if (on) "Pause" else x)'))
        self.assertEqual(["Lien copié"], robot.textes_du_fichier('copyMessage("Lien copié")'))
        self.assertEqual(["Fini"], robot.textes_du_fichier('_message.value = "Fini"'))

    def test_commentaires_ignores(self):
        self.assertEqual([], robot.textes_du_fichier('// Text("Annuler")\n/* Text("Fermer") */'))

    def test_le_cliquet_bloque_un_ajout_et_signale_une_baisse(self):
        echecs, baisses = robot.comparer({"a.kt": 3, "b.kt": 1, "neuf.kt": 1}, {"a.kt": 2, "b.kt": 4})
        self.assertEqual([("a.kt", 3, 2), ("neuf.kt", 1, 0)], echecs)
        self.assertEqual([("b.kt", 1, 4)], baisses)
        self.assertEqual(([], []), robot.comparer({"a.kt": 2}, {"a.kt": 2}))

    def test_cliquet_relu_tel_qu_ecrit(self):
        with tempfile.TemporaryDirectory() as d:
            chemin = os.path.join(d, "c.txt")
            robot.ecrire_cliquet({"app/x.kt": 4, "app/a.kt": 1}, chemin)
            self.assertEqual({"app/x.kt": 4, "app/a.kt": 1}, robot.lire_cliquet(chemin))

    def test_le_depot_respecte_son_cliquet(self):
        echecs, _ = robot.comparer(robot.comptes(), robot.lire_cliquet())
        self.assertEqual([], echecs)


if __name__ == "__main__":
    unittest.main()
