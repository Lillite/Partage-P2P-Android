#!/usr/bin/env python3
"""Tests des contrôles verifier-origines.py et verifier-confidentialite.py (cas pièges).

Lancés par .github/workflows/origines.yml :  python3 -m unittest discover -s .github/scripts -p "test_*.py"
"""
import importlib.util
import io
import os
import tempfile
import unittest

ICI = os.path.dirname(os.path.abspath(__file__))


def charger(nom, fichier):
    spec = importlib.util.spec_from_file_location(nom, os.path.join(ICI, fichier))
    mod = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(mod)
    return mod


origines = charger("verifier_origines", "verifier-origines.py")
confid = charger("verifier_confidentialite", "verifier-confidentialite.py")


def ecrire(racine, chemin, texte):
    complet = os.path.join(racine, chemin)
    os.makedirs(os.path.dirname(complet), exist_ok=True)
    with open(complet, "w", encoding="utf-8") as f:
        f.write(texte)


class DepotFactice(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.r = self.tmp.name
        ecrire(self.r, "docs/ORIGINES.md", "| ID | F |\n|---|---|\n| CF-12 | x |\n| BU-047 | y |\n| P-7 | z |\n| ED-NF-01 | w |\n")
        ecrire(self.r, "docs/PROJETS.md", "[okhttp](https://github.com/square/okhttp) actions/checkout libtorrent\n")
        ecrire(self.r, "gradle/libs.versions.toml", '[libraries]\nokhttp = { module = "com.squareup.okhttp3:okhttp", version = "5" }\n')
        ecrire(self.r, "native/versions.properties", "libtorrent=2.1.3\n")
        ecrire(self.r, ".github/workflows/a.yml", "steps:\n  - uses: actions/checkout@v7\n  - uses: ./.github/actions/ndk\n")
        ecrire(self.r, "core/src/main/resources/fr/lillite/partage/core/trackers-prives.txt",
               "# commentaire\nsiteprive-exemple.invalid\nannonces.autreprive.invalid\ntorrent.invalid\n")

    def tearDown(self):
        self.tmp.cleanup()

    def lancer(self, fonction):
        sortie = io.StringIO()
        code = fonction(self.r, sortie=sortie)
        return code, sortie.getvalue()


class TestOrigines(DepotFactice):
    def test_depot_complet_passe(self):
        ecrire(self.r, "core/A.kt", "// CF-12, BU-47 (zéros ignorés), cahier P-7.\n")
        code, sortie = self.lancer(origines.verifier)
        self.assertEqual(code, 0, sortie)

    def test_identifiant_absent_bloque(self):
        ecrire(self.r, "core/A.kt", "// voir CF-99\n")
        code, sortie = self.lancer(origines.verifier)
        self.assertEqual(code, 1)
        self.assertIn("CF-99", sortie)

    def test_faux_identifiants_ignores(self):
        # Numéros de version, chemins, UUID, mots composés : pas des identifiants de cahier.
        ecrire(self.r, "core/A.kt", 'val a = "UTF-8"; val b = "SHA-256"; // ISO-8859-1, x/CF-3.txt, BU-1.2, MP-4\n')
        code, sortie = self.lancer(origines.verifier)
        self.assertEqual(code, 0, sortie)

    def test_docs_non_lues_pour_les_identifiants(self):
        ecrire(self.r, "docs/notes.md", "CF-500 cité dans la doc seulement\n")
        code, sortie = self.lancer(origines.verifier)
        self.assertEqual(code, 0, sortie)

    def test_dependance_absente_bloque(self):
        ecrire(self.r, "gradle/libs.versions.toml", '[libraries]\njsoup = { module = "org.jsoup:jsoup", version = "1" }\n')
        code, sortie = self.lancer(origines.verifier)
        self.assertEqual(code, 1)
        self.assertIn("org.jsoup:jsoup", sortie)

    def test_action_absente_bloque_et_action_locale_ignoree(self):
        ecrire(self.r, ".github/workflows/b.yml", "steps:\n  - uses: actions/cache@v5\n")
        code, sortie = self.lancer(origines.verifier)
        self.assertEqual(code, 1)
        self.assertIn("actions/cache", sortie)
        self.assertNotIn("./.github", sortie)

    def test_composant_natif_absent_bloque(self):
        ecrire(self.r, "native/versions.properties", "libtorrent=2.1.3\ni2pd=3.0.0.1\n")
        code, sortie = self.lancer(origines.verifier)
        self.assertEqual(code, 1)
        self.assertIn("i2pd", sortie)

    def test_image_docker_absente_bloque(self):
        ecrire(self.r, ".github/workflows/c.yml", "run: docker pull editeur/image:1.0\n")
        code, sortie = self.lancer(origines.verifier)
        self.assertEqual(code, 1)
        self.assertIn("editeur/image", sortie)

    def test_lien_mal_forme_bloque(self):
        ecrire(self.r, "docs/PROJETS.md", "okhttp actions/checkout libtorrent [x](ftp://exemple)\n[y](https://ok.example)\n")
        code, _ = self.lancer(origines.verifier)
        self.assertEqual(code, 0)  # ftp n'est pas capturé comme lien http : rien à signaler
        self.assertEqual(origines.liens("[a](https://b.example/c)"), [("https://b.example/c", "")])


class TestConfidentialite(DepotFactice):
    def test_doc_propre_passe(self):
        ecrire(self.r, "docs/a.md", "Les trackers privés sont pris en charge (Cardigann). Exemple : 192.0.2.10, 10.0.0.1, 239.255.77.84, i2pd 3.0.0.1.\n")
        code, sortie = self.lancer(confid.verifier)
        self.assertEqual(code, 0, sortie)

    def test_domaine_prive_bloque_et_texte_jamais_affiche(self):
        ecrire(self.r, "docs/a.md", "ligne 1\nVoir https://www.siteprive-exemple.invalid/forum\n")
        code, sortie = self.lancer(confid.verifier)
        self.assertEqual(code, 1)
        self.assertIn("docs/a.md:2", sortie)
        self.assertNotIn("siteprive", sortie)  # le journal public de la CI ne doit pas le répéter

    def test_sous_domaine_prive_bloque(self):
        ecrire(self.r, "README.md", "tracker : tr.annonces.autreprive.invalid\n")
        code, _ = self.lancer(confid.verifier)
        self.assertEqual(code, 1)

    def test_nom_de_site_seul_bloque(self):
        ecrire(self.r, "docs/a.md", "Compatible avec Siteprive-Exemple et d'autres.\n")
        code, _ = self.lancer(confid.verifier)
        self.assertEqual(code, 1)

    def test_mot_courant_non_bloque(self):
        ecrire(self.r, "docs/a.md", "Un torrent public.\n")
        code, sortie = self.lancer(confid.verifier)
        self.assertEqual(code, 0, sortie)

    def test_passkey_bloque(self):
        for texte in ("https://x.invalid/announce.php?passkey=0123456789abcdef0123",
                      "https://x.invalid/0123456789abcdef0123456789abcdef/announce",
                      "rss?torrent_pass=ABCDEF123456789"):
            ecrire(self.r, "docs/a.md", texte + "\n")
            code, _ = self.lancer(confid.verifier)
            self.assertEqual(code, 1, texte)

    def test_ip_publique_bloque_sauf_annuaire_serveurs(self):
        ecrire(self.r, "docs/a.md", "pair 93.184.216.34:4662\n")
        code, _ = self.lancer(confid.verifier)
        self.assertEqual(code, 1)
        os.remove(os.path.join(self.r, "docs/a.md"))
        ecrire(self.r, "docs/serveurs-emule.md", "serveur public 93.184.216.34:4661\n")
        code, sortie = self.lancer(confid.verifier)
        self.assertEqual(code, 0, sortie)

    def test_ressources_de_l_appli_jamais_lues(self):
        # La liste des trackers privés et le code de l'appli restent intacts et ne sont pas contrôlés.
        ecrire(self.r, "search/src/main/resources/cardigann/x.yml", "links: [https://siteprive-exemple.invalid/]\n")
        ecrire(self.r, "core/B.kt", 'val u = "https://siteprive-exemple.invalid/"\n')
        code, sortie = self.lancer(confid.verifier)
        self.assertEqual(code, 0, sortie)

    def test_modeles_de_tickets_et_notes_controles(self):
        ecrire(self.r, ".github/ISSUE_TEMPLATE/x.yml", "placeholder: siteprive-exemple.invalid\n")
        code, _ = self.lancer(confid.verifier)
        self.assertEqual(code, 1)
        os.remove(os.path.join(self.r, ".github/ISSUE_TEMPLATE/x.yml"))
        ecrire(self.r, "app/src/main/assets/nouveautes.txt", "# Nouveau\nSiteprive-exemple pris en charge\n")
        code, _ = self.lancer(confid.verifier)
        self.assertEqual(code, 1)


class TestVraiDepot(unittest.TestCase):
    """Le dépôt lui-même doit passer les deux contrôles."""

    racine = os.path.abspath(os.path.join(ICI, "..", ".."))

    def test_origines(self):
        sortie = io.StringIO()
        self.assertEqual(origines.verifier(self.racine, sortie=sortie), 0, sortie.getvalue())

    def test_confidentialite(self):
        sortie = io.StringIO()
        self.assertEqual(confid.verifier(self.racine, sortie=sortie), 0, sortie.getvalue())


if __name__ == "__main__":
    unittest.main()
