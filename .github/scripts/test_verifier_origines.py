#!/usr/bin/env python3
"""Tests des contrôles verifier-origines.py et verifier-confidentialite.py (cas pièges).

Lancés par .github/workflows/origines.yml :  python3 -m unittest discover -s .github/scripts -p "test_*.py"
"""
import importlib.util
import io
import os
import shutil
import tempfile
import unittest

ICI = os.path.dirname(os.path.abspath(__file__))


def charger(nom, fichier):
    spec = importlib.util.spec_from_file_location(nom, os.path.join(ICI, fichier))
    mod = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(mod)
    return mod


origines = charger("verifier_origines", "verifier-origines.py")
familles_mod = charger("origines_familles", "origines_familles.py")
confid = charger("verifier_confidentialite", "verifier-confidentialite.py")


def ecrire(racine, chemin, texte):
    if chemin == "docs/ORIGINES.md":
        # Écrit comme dans le dépôt : chaque section « ## XX » dans docs/origines/XX.md (origines_familles).
        texte, familles = familles_mod.separer(texte)
        shutil.rmtree(os.path.join(racine, "docs", "origines"), ignore_errors=True)  # le document remplace tout
        for famille, contenu in familles.items():
            ecrire(racine, "docs/origines/%s.md" % famille, contenu)
    complet = os.path.join(racine, chemin)
    os.makedirs(os.path.dirname(complet), exist_ok=True)
    with open(complet, "w", encoding="utf-8") as f:
        f.write(texte)


class DepotFactice(unittest.TestCase):
    def setUp(self):
        # Les sorties sont comparées au format local ; le format des annotations a son propre test.
        self.env_ci = os.environ.pop("GITHUB_ACTIONS", None)
        # La règle des versions anglaises a ses propres tests (TestVersionsAnglaises) ; les autres
        # tests écrivent des documents français seuls et ne doivent pas en dépendre.
        self.vraies_versions = origines.versions_anglaises_manquantes
        origines.versions_anglaises_manquantes = lambda racine: []
        self.tmp = tempfile.TemporaryDirectory()
        self.r = self.tmp.name
        ecrire(self.r, "docs/ORIGINES.md", "## CF\n\n| ID | F |\n|---|---|\n| CF-12 | x |\n| BU-047 | y |\n| P-7 | z |\n| ED-NF-01 | w |\n")
        ecrire(self.r, "docs/PROJETS.md", "[okhttp](https://github.com/square/okhttp) actions/checkout libtorrent\n")
        ecrire(self.r, "gradle/libs.versions.toml", '[libraries]\nokhttp = { module = "com.squareup.okhttp3:okhttp", version = "5" }\n')
        ecrire(self.r, "native/versions.properties", "libtorrent=2.1.3\n")
        ecrire(self.r, ".github/workflows/a.yml", "steps:\n  - uses: actions/checkout@v7\n  - uses: ./.github/actions/ndk\n")
        ecrire(self.r, "core/src/main/resources/fr/lillite/partage/core/trackers-prives.txt",
               "# commentaire\nsiteprive-exemple.invalid\nannonces.autreprive.invalid\ntorrent.invalid\n"
               "nomcompose.org.invalid\nvenom.invalid\nqzt.invalid\n")

    def tearDown(self):
        origines.versions_anglaises_manquantes = self.vraies_versions
        self.tmp.cleanup()
        if self.env_ci is not None:
            os.environ["GITHUB_ACTIONS"] = self.env_ci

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

    def test_famille_nouvelle_lue_dans_les_titres(self):
        # Une famille ajoutée par une section « ## ZZ » est contrôlée sans toucher au script.
        ecrire(self.r, "docs/ORIGINES.md", "## ZZ\n\n| ID | F |\n|---|---|\n| ZZ-1 | x |\n")
        ecrire(self.r, "core/A.kt", "// ZZ-1 documenté, ZZ-2 non\n")
        code, sortie = self.lancer(origines.verifier)
        self.assertEqual(code, 1)
        self.assertIn("Identifiant ZZ-2 ", sortie)
        self.assertNotIn("Identifiant ZZ-1 ", sortie)

    def test_titre_famille_avec_espaces_compte_aussi(self):
        # Même règle que le résumé : « ##  ZZ » (espaces en trop) est une famille contrôlée.
        ecrire(self.r, "docs/ORIGINES.md", "##  ZZ \n\n| ID | F |\n|---|---|\n| ZZ-1 | x |\n")
        self.assertIn("ZZ", origines.familles_cherchees(open(os.path.join(self.r, "docs/ORIGINES.md"), encoding="utf-8").read()))

    def test_famille_sans_section_non_cherchee(self):
        # Sans section « ## ZZ », ZZ-2 n'est pas un identifiant de cahier.
        ecrire(self.r, "core/A.kt", "// ZZ-2\n")
        code, sortie = self.lancer(origines.verifier)
        self.assertEqual(code, 0, sortie)

    def test_familles_historiques_toujours_cherchees(self):
        # Même sans leur section, les familles déjà contrôlées le restent (jamais d'affaiblissement).
        self.assertEqual(origines.familles_cherchees(""), sorted(origines.FAMILLES_HISTORIQUES))
        ecrire(self.r, "core/A.kt", "// voir VF-99\n")
        code, sortie = self.lancer(origines.verifier)
        self.assertEqual(code, 1)
        self.assertIn("VF-99", sortie)

    def test_familles_des_titres_du_vrai_document(self):
        # Les titres non familles (Résumé, Colonnes…) et P (expression à part) sont écartés ;
        # une famille courte contenue dans une autre (T dans BT) ne capture pas l'autre.
        racine = os.path.normpath(os.path.join(ICI, "..", ".."))
        with open(os.path.join(racine, "docs", "ORIGINES.md"), encoding="utf-8") as fh:
            texte = fh.read()
        familles = origines.familles_cherchees(texte)
        self.assertNotIn("P", familles)
        self.assertTrue(set(origines.FAMILLES_HISTORIQUES) <= set(familles))
        self.assertTrue(set(origines.sections_familles(texte)) - {"P"} <= set(familles))
        motif = origines.id_re(familles)
        self.assertEqual([m.groups() for m in motif.finditer("MOD-3 BEP-52 T-4 CX-12 BT-4 OPT-2")],
                         [("MOD", "3"), ("BEP", "52"), ("T", "4"), ("CX", "12"), ("BT", "4"), ("OPT", "2")])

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

    def test_lien_non_chiffre_ou_mal_forme_bloque(self):
        for cible in ("ftp://exemple.invalid/x", "http://exemple.invalid/x", "javascript:alert(1)"):
            ecrire(self.r, "docs/PROJETS.md", "okhttp actions/checkout libtorrent [x](%s)\n" % cible)
            code, sortie = self.lancer(origines.verifier)
            self.assertEqual(code, 1, cible)
            self.assertIn("https exigé", sortie)

    def test_liens_relatifs_et_parentheses_acceptes(self):
        ecrire(self.r, "docs/PROJETS.md", "okhttp actions/checkout libtorrent [o](ORIGINES.md) [w](https://fr.wikipedia.org/wiki/Kad_(réseau))\n")
        code, sortie = self.lancer(origines.verifier)
        self.assertEqual(code, 0, sortie)
        self.assertEqual(origines.liens("[a](https://b.example/c_(d))"), ["https://b.example/c_(d)"])

    def test_identifiant_en_fin_de_phrase_controle(self):
        ecrire(self.r, "core/A.kt", "// voir CF-77.\n")
        code, sortie = self.lancer(origines.verifier)
        self.assertEqual(code, 1)
        self.assertIn("CF-77", sortie)


class TestCorrectifsEtAdr(DepotFactice):
    def test_fichier_isole_dans_patches_ignore(self):
        ecrire(self.r, "native/patches/README.md", "notes\n")
        code, sortie = self.lancer(origines.verifier)
        self.assertEqual(code, 0, sortie)

    def test_correctif_sans_section_bloque(self):
        ecrire(self.r, "native/patches/libtorrent/0001-exemple.patch", "diff\n")
        code, sortie = self.lancer(origines.verifier)
        self.assertEqual(code, 1)
        self.assertIn("0001-exemple", sortie)
        ecrire(self.r, "docs/CORRECTIFS.md", "# C\n\n### 0001-exemple\n\ntexte\n")
        code, sortie = self.lancer(origines.verifier)
        self.assertEqual(code, 0, sortie)

    def test_adr_incomplete_bloque(self):
        ecrire(self.r, "docs/adr/0001-choix.md", "# ADR\n\n## Contexte\n\n## Décision\n\n## Conséquences\n")
        code, sortie = self.lancer(origines.verifier)
        self.assertEqual(code, 1)
        self.assertIn("Options écartées", sortie)
        ecrire(self.r, "docs/adr/0001-choix.md", "# ADR\n\n## Contexte\n\n## Décision\n\n## Conséquences\n\n## Options écartées\n")
        ecrire(self.r, "docs/adr/README.md", "# index sans rubriques\n")
        code, sortie = self.lancer(origines.verifier)
        self.assertEqual(code, 0, sortie)

    def test_extension_de_protocole_sans_specification_bloque(self):
        ecrire(self.r, "net-ed2k/src/main/kotlin/X.kt",
               'const val TAG_A = "PPzz"\nconst val OP_NOUVEAU = 0xE9.toByte()\nconst val OP_EDONKEYPROT = 0xE3\n'
               'const val OP_STANDARD = 0x4E.toByte()\nconst val MAGIC: Byte = 0xB1.toByte()\n'
               'const val OP_TYPE: Byte = 0xEA.toByte()\nconst val OP_NATT_ENDPOINT_HINT: Byte = 0xAA.toByte()\n'
               'val m = "PPSIG".toByteArray()\nval fichier = "PPTX"\nclass Directory {\n const val KEYWORD = "motcle"\n}\n')
        code, sortie = self.lancer(origines.verifier)
        self.assertEqual(code, 1)
        for attendu in ("PPzz", "0xE9", "0xEA", "0xB1", "PPSIG", "motcle"):
            self.assertIn(attendu, sortie)
        for ignore in ("0xE3", "0x4E", "0xAA", "PPTX"):
            self.assertNotIn(ignore, sortie)
        ecrire(self.r, "docs/specs/PP-99.md", "Tag `PPzzz`, opcode `0xE9FE`.\n")
        code, sortie = self.lancer(origines.verifier)
        self.assertIn("PPzz", sortie)  # un nom plus long ne couvre pas le tag
        self.assertIn("0xE9 ", sortie)  # une valeur plus longue ne couvre pas l'opcode
        ecrire(self.r, "docs/specs/PP-99.md", "Tag `PPzz`, opcodes `0xe9` et `0xEA`, tête `0xB1`, signature `PPSIG`, mot-clé `motcle`.\n")
        code, sortie = self.lancer(origines.verifier)
        self.assertEqual(code, 0, sortie)


class TestResume(DepotFactice):
    # Le résumé n'a que Famille et Source : les comptes sont calculés par le contrôle (et par la page
    # « Origines » de l'appli), jamais écrits. Un nombre écrit est refusé, et s'il est faux, dit faux.
    LIGNES = ("\n\n## AB\n\n| ID | F | S | e | b | o | p | c | m | l | Statut |\n|---|---|---|---|---|---|---|---|---|---|---|\n"
              "| AB-1 | x | | | | | | | | | Fait, PR 1 |\n| AB-2 | x | | | | | | | | | À faire (AB-9) |\n| AB-3 | x | | | | | | | | | Écarté |\n"
              "| AB-4 | x | | | | | | | | | Partiel |\n| AB-5 | x | | | | | | | | | Validé le 9 déc., prévu |\n")
    RESUME = "## Résumé\n\n| Famille | Source |\n|---|---|\n| [AB](#ab) | cahier |" + LIGNES
    RESUME_CHIFFRE = ("## Résumé\n\n| Famille | Source | Fonctions | Faites | En cours | Prévues | Autres |\n|---|---|---|---|---|---|---|\n"
                      "| [AB](#ab) | cahier | %s |\n| **Total** | | %s |" + LIGNES)

    def test_resume_juste_passe(self):
        ecrire(self.r, "docs/ORIGINES.md", self.RESUME)
        code, sortie = self.lancer(origines.verifier)
        self.assertEqual(code, 0, sortie)
        self.assertEqual(origines.comptes(self.RESUME), ([("AB", 5, 1, 1, 2, 1)], (5, 1, 1, 2, 1)))
        self.assertEqual(origines.comptes_reels(self.RESUME), {"AB": [5, 1, 1, 2, 1]})

    def test_resume_faux_bloque(self):
        ecrire(self.r, "docs/ORIGINES.md", self.RESUME_CHIFFRE % ("5 | 2 | 1 | 1 | 1", "**6** | **1** | **1** | **2** | **1**"))
        code, sortie = self.lancer(origines.verifier)
        self.assertEqual(code, 1)
        self.assertIn("Résumé d'ORIGINES.md faux pour AB", sortie)
        self.assertIn("Total du résumé d'ORIGINES.md faux", sortie)
        self.assertIn("deux colonnes", sortie)

    def test_nombre_juste_ecrit_a_la_main_bloque_aussi(self):
        ecrire(self.r, "docs/ORIGINES.md", self.RESUME_CHIFFRE % ("5 | 1 | 1 | 2 | 1", "**5** | **1** | **1** | **2** | **1**"))
        code, sortie = self.lancer(origines.verifier)
        self.assertEqual(code, 1)
        self.assertNotIn("faux pour AB", sortie)
        self.assertIn("deux colonnes", sortie)

    def test_identifiants_a_lettre_de_section_comptes(self):
        # PF-A1, PF-C11 : une lettre de section avant le numéro ; ces lignes comptent comme les autres.
        texte = ("## Résumé\n\n| Famille | Source |\n|---|---|\n| [PF](#pf) | cahier |\n\n## PF\n\n"
                 "| ID | F | S | e | b | o | p | c | m | l | Statut |\n|---|---|---|---|---|---|---|---|---|---|---|\n"
                 "| PF-A1 | x | | | | | | | | | Fait, PR 51 |\n| PF-C11 | x | | | | | | | | | En cours, lot 2 |\n"
                 "| PF-I10 | x | | | | | | | | | Prévu, lot 4 |\n")
        self.assertEqual(origines.comptes_reels(texte), {"PF": [3, 1, 1, 1, 0]})
        # LIGNE_FONCTION (sections_familles, comptes, resume_faux) : les trois lignes sont lues, statuts compris.
        self.assertEqual(origines.sections_familles(texte), {"PF": ["Fait, PR 51", "En cours, lot 2", "Prévu, lot 4"]})
        self.assertEqual(origines.comptes(texte), ([("PF", 3, 1, 1, 1, 0)], (3, 1, 1, 1, 0)))

    def test_famille_absente_du_resume_bloque(self):
        ecrire(self.r, "docs/ORIGINES.md", self.RESUME
               + "\n## CD\n\n| ID | F | S | e | b | o | p | c | m | l | Statut |\n|---|---|---|---|---|---|---|---|---|---|---|\n| CD-1 | x | | | | | | | | | Fait |\n")
        code, sortie = self.lancer(origines.verifier)
        self.assertEqual(code, 1)
        self.assertIn("Famille CD d'ORIGINES.md absente du résumé", sortie)
        self.assertNotIn("Famille AB", sortie)

    def test_categories(self):
        for statut, attendu in (("Fait, PR 9", 0), ("Mesuré, PR 20", 0), ("Couvert par LSD", 0), ("En cours, PR 24", 1),
                                ("Partiel (BU-67)", 1), ("Dans le moteur ; à vérifier", 1), ("Compilé, à activer", 1),
                                ("Caché après l'ajout", 1), ("À afficher (BU-50)", 1), ("Prévu, lot 3", 2), ("À faire, priorité basse", 2),
                                ("Validé le 9 déc., prévu", 2), ("Proposé (plus tard)", 2), ("Écarté", 3), ("Reporté", 3), ("Non fait dans la PR 29", 3),
                                ("Abandonné", 3), ("**Fait**", 0)):
            self.assertEqual(origines.INDICES[origines.categorie(statut)], attendu, statut)
        self.assertIsNone(origines.categorie("Fiat, PR 3"))


class TestVersionsAnglaises(DepotFactice):
    def setUp(self):
        super().setUp()
        origines.versions_anglaises_manquantes = self.vraies_versions
        lien = lambda nom: "# T\n\n*English version: [%s](%s).*\n" % (nom, nom)
        for nom in ("ORIGINES", "PROJETS"):
            chemin = os.path.join(self.r, "docs", nom + ".md")
            with open(chemin, encoding="utf-8") as f:
                texte = f.read()
            ecrire(self.r, "docs/%s.md" % nom, lien(nom + ".en.md") + texte)
            ecrire(self.r, "docs/%s.en.md" % nom, "# Guide\n\n*Version française : [%s.md](%s.md).*\n" % (nom, nom))

    def test_depot_bilingue_passe(self):
        code, sortie = self.lancer(origines.verifier)
        self.assertEqual(code, 0, sortie)

    def test_document_sans_version_anglaise_bloque(self):
        ecrire(self.r, "docs/adr/0001-choix.md", "# ADR\n\n## Contexte\n\n## Décision\n\n## Conséquences\n\n## Options écartées\n")
        code, sortie = self.lancer(origines.verifier)
        self.assertEqual(code, 1)
        self.assertIn("docs/adr/0001-choix.md sans version anglaise 0001-choix.en.md", sortie)

    def test_version_anglaise_sans_lien_bloque(self):
        ecrire(self.r, "docs/specs/PP-01.md", "# PP-01\n")
        ecrire(self.r, "docs/specs/PP-01.en.md", "# PP-01\n\n[fr](PP-01.md)\n")
        code, sortie = self.lancer(origines.verifier)
        self.assertEqual(code, 1)
        self.assertIn("docs/specs/PP-01.md sans lien vers sa version anglaise", sortie)
        ecrire(self.r, "docs/specs/PP-01.md", "# PP-01\n\n*English version: [PP-01.en.md](PP-01.en.md#pp-01).*\n")
        code, sortie = self.lancer(origines.verifier)
        self.assertEqual(code, 0, sortie)

    def test_lien_dans_du_code_ne_compte_pas(self):
        ecrire(self.r, "docs/specs/PP-01.md", "# PP-01\n\n```\n[PP-01.en.md](PP-01.en.md)\n```\n")
        ecrire(self.r, "docs/specs/PP-01.en.md", "# PP-01\n\n*Version française : [PP-01.md](PP-01.md).*\n")
        code, sortie = self.lancer(origines.verifier)
        self.assertEqual(code, 1)
        self.assertIn("docs/specs/PP-01.md sans lien vers sa version anglaise", sortie)

    def test_version_anglaise_sans_lien_retour_bloque(self):
        ecrire(self.r, "docs/specs/PP-01.md", "# PP-01\n\n*English version: [PP-01.en.md](PP-01.en.md).*\n")
        ecrire(self.r, "docs/specs/PP-01.en.md", "# PP-01\n")
        code, sortie = self.lancer(origines.verifier)
        self.assertEqual(code, 1)
        self.assertIn("docs/specs/PP-01.en.md sans lien vers son original français PP-01.md", sortie)

    def test_version_anglaise_orpheline_bloque(self):
        ecrire(self.r, "docs/ANCIEN.en.md", "# Old\n")
        code, sortie = self.lancer(origines.verifier)
        self.assertEqual(code, 1)
        self.assertIn("docs/ANCIEN.en.md sans document français", sortie)

    def test_documents_bilingues_exemptes(self):
        ecrire(self.r, "docs/INTERDITS.md", "# Interdits / Forbidden\n\n## Règle\n\n## Rule\n")
        ecrire(self.r, "docs/serveurs-emule.md", "| a | b |\n")
        code, sortie = self.lancer(origines.verifier)
        self.assertEqual(code, 0, sortie)

    def test_adr_anglaise_a_ses_rubriques_anglaises(self):
        ecrire(self.r, "docs/adr/0001-choix.md", "# ADR\n\n*English version: [0001-choix.en.md](0001-choix.en.md).*\n\n"
               "## Contexte\n\n## Décision\n\n## Conséquences\n\n## Options écartées\n")
        ecrire(self.r, "docs/adr/0001-choix.en.md", "# ADR\n\n[fr](0001-choix.md)\n\n## Contexte\n\n## Décision\n\n## Conséquences\n\n## Options écartées\n")
        code, sortie = self.lancer(origines.verifier)
        self.assertEqual(code, 1)
        self.assertIn("0001-choix.en.md sans rubrique « ## Rejected options »", sortie)
        ecrire(self.r, "docs/adr/0001-choix.en.md", "# ADR\n\n[fr](0001-choix.md)\n\n## Context\n\n## Decision\n\n## Consequences\n\n## Rejected options\n")
        code, sortie = self.lancer(origines.verifier)
        self.assertEqual(code, 0, sortie)


class TestLiensInternes(DepotFactice):
    def test_lien_relatif_casse_bloque(self):
        ecrire(self.r, "docs/a.md", "Voir [b](b.md) et [adr](adr/0009-x.en.md#context).\n")
        code, sortie = self.lancer(origines.verifier)
        self.assertEqual(code, 1)
        self.assertIn("Lien cassé dans docs/a.md : b.md", sortie)
        self.assertIn("adr/0009-x.en.md#context", sortie)
        ecrire(self.r, "docs/a.md", "![capture](captures/absente.png)\n")
        code, sortie = self.lancer(origines.verifier)
        self.assertEqual(code, 1)
        self.assertIn("captures/absente.png", sortie)

    def test_formes_de_liens_controlees(self):
        # Titre, chevrons, référence, image dans un lien, racine du dépôt, encodage % : tous lus.
        for texte, attendu in (('[t](b.md "titre")', "b.md"), ("[x](<c d.md>)", "c d.md"),
                               ("[r]: e.md", "e.md"), ("[![i](docs/specs)](f.md)", "f.md"),
                               ("[g](/docs/g.md)", "/docs/g.md"), ("[h](h%2Emd)", "h%2Emd")):
            ecrire(self.r, "docs/a.md", texte + "\n")
            code, sortie = self.lancer(origines.verifier)
            self.assertEqual(code, 1, texte)
            self.assertIn("Lien cassé dans docs/a.md : " + attendu, sortie, texte)

    def test_formes_valides_acceptees(self):
        for nom in ("b.md", "c d.md", "e.md", "foo(1).md", "h.md"):
            ecrire(self.r, "docs/" + nom, "# B\n")
        ecrire(self.r, "docs/a.md", '[t](b.md "titre") [x](<c d.md>) [p](foo(1).md) [h](h%2Emd) [g](/docs/b.md)\n\n[r]: e.md\n\n'
               "~~~\n[faux](absent.md)\n~~~\n\n    [faux](indente.md)\n\n- liste\n    - [imbriquee](b.md)\n")
        code, sortie = self.lancer(origines.verifier)
        self.assertEqual(code, 0, sortie)

    def test_ancres_controlees(self):
        ecrire(self.r, "docs/b.md", "# Titre\n\n## Pièges connus\n\n## Rôle de `Engines.kt` (lien [x](a.md))\n\n## Notes\n\n## Notes\n\n<a id=\"ici\"></a>\n")
        ecrire(self.r, "docs/a.md", "[a](b.md#pièges-connus) [b](b.md#rôle-de-engineskt-lien-x) [c](b.md#notes-1) [d](b.md#ici) [e](#local)\n\n## Local\n")
        code, sortie = self.lancer(origines.verifier)
        self.assertEqual(code, 0, sortie)
        ecrire(self.r, "docs/a.md", "[a](b.md#known-pitfalls)\n")
        code, sortie = self.lancer(origines.verifier)
        self.assertEqual(code, 1)
        self.assertIn("Ancre absente dans docs/a.md : b.md#known-pitfalls", sortie)

    def test_liens_valides_ancres_et_code_ignores(self):
        ecrire(self.r, "native/README.md", "# natif\n")
        ecrire(self.r, "docs/specs/PP-01.md", "# PP\n\n## Exemple\n")
        ecrire(self.r, "docs/a.md", "[n](../native/README.md) [d](specs/) [p](specs/PP-01.md#exemple) [s](#section) "
               "[w](https://exemple.invalid/x) [m](mailto:x@exemple.invalid) `[faux](absent.md)`\n"
               "```\n[faux](absent2.md)\n```\n\n## Section\n")
        ecrire(self.r, "docs/specs/b.md", "[retour](../a.md) [racine](../../native/README.md)\n")
        code, sortie = self.lancer(origines.verifier)
        self.assertEqual(code, 0, sortie)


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

    def test_annotation_github(self):
        ecrire(self.r, "docs/a.md", "ligne 1\nVoir siteprive-exemple.invalid\n")
        os.environ["GITHUB_ACTIONS"] = "true"
        try:
            code, sortie = self.lancer(confid.verifier)
        finally:
            del os.environ["GITHUB_ACTIONS"]
        self.assertEqual(code, 1)
        self.assertIn("::error file=docs/a.md,line=2::domaine de tracker privé", sortie)
        self.assertNotIn("siteprive", sortie)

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
                      "https://x.invalid/0123456789abcdef0123456789abcdef01234567/announce",
                      "https://x.invalid/announce/0123456789abcdef0123456789abcdef",
                      "passkey: 0123456789abcdef0123",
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

    def test_nom_en_plusieurs_mots_bloque(self):
        for texte in ("Compatible avec Site Prive Exemple.", "voir siteprive exemple", "un Nom-Compose"):
            ecrire(self.r, "docs/a.md", texte + "\n")
            code, _ = self.lancer(confid.verifier)
            self.assertEqual(code, 1, texte)

    def test_accents_ne_collent_pas_les_mots(self):
        # « de débit » ne doit pas devenir « de » + « bit » ; ni « dé » + « bit ».
        ecrire(self.r, "core/src/main/resources/fr/lillite/partage/core/trackers-prives.txt", "dedbit.invalid\ndebit2.invalid\n")
        ecrire(self.r, "docs/a.md", "Limite de débit et réglage débit2 absent.\n")
        code, sortie = self.lancer(confid.verifier)
        self.assertEqual(code, 0, sortie)

    def test_domaine_a_double_suffixe(self):
        ecrire(self.r, "docs/a.md", "Le site Nomcompose est privé.\n")
        code, _ = self.lancer(confid.verifier)
        self.assertEqual(code, 1)

    def test_mot_courant_signale_seulement_comme_nom_propre(self):
        ecrire(self.r, "docs/a.md", "Venom est un mot. Un venom discret. Le venin (venom) aussi.\n")
        code, sortie = self.lancer(confid.verifier)
        self.assertEqual(code, 0, sortie)
        ecrire(self.r, "docs/a.md", "Compatible avec Venom et d'autres.\n")
        code, _ = self.lancer(confid.verifier)
        self.assertEqual(code, 1)

    def test_nom_court_bloque(self):
        ecrire(self.r, "docs/a.md", "Fonctionne sur qzt aussi.\n")
        code, _ = self.lancer(confid.verifier)
        self.assertEqual(code, 1)

    def test_sigle_par_empreinte(self):
        sigles = set(confid.SIGLES)
        confid.SIGLES.add(confid.empreinte("QZX"))
        try:
            ecrire(self.r, "docs/a.md", "Compatible QZX.\n")
            code, _ = self.lancer(confid.verifier)
            self.assertEqual(code, 1)
            ecrire(self.r, "docs/a.md", "Compatible qzx en minuscules (pas un sigle).\n")
            code, sortie = self.lancer(confid.verifier)
            self.assertEqual(code, 0, sortie)
        finally:
            confid.SIGLES.clear()
            confid.SIGLES.update(sigles)
        with open(os.path.join(ICI, "verifier-confidentialite.py"), encoding="utf-8") as fh:
            self.assertNotIn("qzx", fh.read().lower())

    def test_ip_version_resolveur_et_ipv6(self):
        ecrire(self.r, "native/versions.properties", "libtorrent=2.1.3\ni2pd=5.6.7.8\n")
        ecrire(self.r, "docs/a.md", "i2pd 5.6.7.8, DNS 1.1.1.1 et 9.9.9.9, doc 2001:db8::1, lien fe80::1, heure 12:30:00, plage 200::/7\n")
        code, sortie = self.lancer(confid.verifier)
        self.assertEqual(code, 0, sortie)
        for texte in ("pair 8.8.4.5", "pair 5.9.1.2", "pair 2a00:1450:4007:80b::200e",
                      "http://5.9.1.2/announce", "hôte 8.8.4.5/32", "hôte 2a00:1450:4007:80b::200e/128"):
            ecrire(self.r, "docs/a.md", texte + "\n")
            code, _ = self.lancer(confid.verifier)
            self.assertEqual(code, 1, texte)

    def test_prenom_de_personne_bloque(self):
        personnes = set(confid.PERSONNES)
        confid.PERSONNES.add("zorglub")  # nom inventé
        try:
            ecrire(self.r, "docs/a.md", "Décision de Zorglub.\n")
            code, sortie = self.lancer(confid.verifier)
            self.assertEqual(code, 1)
            self.assertNotIn("Zorglub", sortie)
            ecrire(self.r, "docs/a.md", "Décision du mainteneur.\n")
            code, sortie = self.lancer(confid.verifier)
            self.assertEqual(code, 0, sortie)
        finally:
            confid.PERSONNES.clear()
            confid.PERSONNES.update(personnes)

    def test_modeles_de_tickets_et_notes_controles(self):
        ecrire(self.r, ".github/ISSUE_TEMPLATE/x.yml", "placeholder: siteprive-exemple.invalid\n")
        code, _ = self.lancer(confid.verifier)
        self.assertEqual(code, 1)
        os.remove(os.path.join(self.r, ".github/ISSUE_TEMPLATE/x.yml"))
        ecrire(self.r, "app/src/main/assets/nouveautes.txt", "# Nouveau\nSiteprive-exemple pris en charge\n")
        code, _ = self.lancer(confid.verifier)
        self.assertEqual(code, 1)


class TestResumeOrigines(unittest.TestCase):
    DOC = ("# O\n\n## Résumé\n\n| Famille | Source |\n|---|---|\n| [CF](#cf) | Cahier CF |\n| [BU](#bu) | Inventaire BU |\n\n"
           "## CF\n\n| ID | Fonction | Statut |\n|---|---|---|\n| CF-1 | a | Fait, PR 3 |\n| CF-2 | b | Partiel (x) |\n"
           "| CF-3 | c | Prévu, lot 2 |\n| CF-4 | d | Écarté |\n\n## BU\n\n| ID | Fonction | Statut |\n|---|---|---|\n"
           "| BU-1 | e | À faire (BU-2) |\n| BU-2 | f | Mesuré, PR 20 |\n\n## Fonctions écartées\n\nrien\n")

    def test_comptes_calcules_depuis_le_statut(self):
        lignes, total = origines.comptes(self.DOC)
        self.assertEqual(lignes, [("CF", 4, 1, 1, 1, 1), ("BU", 2, 1, 0, 1, 0)])
        self.assertEqual(total, (6, 2, 1, 2, 1))
        self.assertIn("| **Total** | **6** | **2** | **1** | **2** | **1** |", origines.resume_markdown(self.DOC))
        self.assertEqual(origines.resume_incoherent(self.DOC), [])

    def test_nombre_ecrit_a_la_main_bloque(self):
        doc = self.DOC.replace("| [CF](#cf) | Cahier CF |", "| [CF](#cf) | Cahier CF | 4 |")
        self.assertTrue(any("deux colonnes" in e for e in origines.resume_incoherent(doc)))

    def test_famille_absente_du_resume_ou_sans_section_bloque(self):
        sans = self.DOC.replace("| [BU](#bu) | Inventaire BU |\n", "")
        self.assertTrue(any("BU" in e and "manque" in e for e in origines.resume_incoherent(sans)))
        orpheline = self.DOC.replace("| [BU](#bu) | Inventaire BU |", "| [BU](#bu) | Inventaire BU |\n| [ZZ](#zz) | Rien |")
        self.assertTrue(any("ZZ" in e for e in origines.resume_incoherent(orpheline)))

    def test_statut_inconnu_bloque(self):
        doc = self.DOC.replace("| CF-1 | a | Fait, PR 3 |", "| CF-1 | a | Fiat, PR 3 |")
        self.assertTrue(any("Fiat" in e and "inconnu" in e for e in origines.resume_incoherent(doc)))

    def test_ecartees_comptees_et_jamais_ecrites(self):
        doc = self.DOC.replace("## Fonctions écartées\n\nrien\n", "## Fonctions écartées\n\n| Fonction | Raison |\n|---|---|\n| x | y |\n| z | w |\n")
        self.assertIn("Plus 2 fonctions écartées", origines.resume_markdown(doc))
        ecrit = doc.replace("## CF\n", "Plus 2 fonctions écartées volontairement.\n\n## CF\n")
        self.assertTrue(any("écartées" in e for e in origines.resume_incoherent(ecrit)))

    def test_vrai_document_coherent(self):
        self.assertEqual(origines.resume_incoherent(familles_mod.assembler(os.path.join(ICI, "..", ".."))), [])


reglages = charger("reglages", "reglages.py")


class TestReglages(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.ancienne = reglages.RACINE
        reglages.RACINE = self.tmp.name
        self.personnes = set(reglages.PERSONNES)
        reglages.PERSONNES.add("zorglub")  # nom inventé
        ecrire(self.tmp.name, "A.kt", """
@Serializable
data class Exemple(
    // ---- Réseau (step 4) ----
    /** Port TCP ; 0 = au hasard. Zorglub's rule. */
    val port: Int = 0, // note en fin de ligne, pas une section
    val liste: List<String> = listOf("a, b", "c"),
    val table: Map<String, Int> = mapOf("x" to 1, "y" to 2),
    val fonction: (Int) -> Int = { it + 1 },
    val compare: Boolean = 2 > 1,
    val car: Char = ',',
    val guillemet: Char = '"',
    /**
     * Sur plusieurs lignes,
     * avec Zorglub.
     */
    val nom: String = "x",
    val obligatoire: Boolean,
) {
    fun f() = 1
}
""")

    def tearDown(self):
        reglages.RACINE = self.ancienne
        reglages.PERSONNES.clear()
        reglages.PERSONNES.update(self.personnes)
        self.tmp.cleanup()

    def test_champs_defauts_commentaires_et_sections(self):
        c = reglages.champs("Exemple", "A.kt")
        self.assertEqual([x["nom"] for x in c], ["port", "liste", "table", "fonction", "compare", "car", "guillemet", "nom", "obligatoire"])
        self.assertEqual(c[1]["defaut"], 'listOf("a, b", "c")')  # virgule dans une chaîne : un seul champ
        self.assertEqual(c[2]["type"], "Map<String, Int>")
        self.assertEqual(c[3]["defaut"], "{ it + 1 }")
        self.assertEqual(c[4]["defaut"], "2 > 1")
        self.assertEqual(c[5]["defaut"], "','")
        self.assertEqual(c[8]["defaut"], "(obligatoire)")
        self.assertEqual(c[0]["section"], "Réseau")  # « (step 4) » retiré
        self.assertEqual(c[1]["section"], "Réseau")  # le commentaire de fin de ligne n'est pas une section
        self.assertIn("Sur plusieurs lignes, avec the maintainer.", c[7]["doc"])
        self.assertIn("the maintainer's rule", c[0]["doc"])
        self.assertNotIn("Zorglub", c[0]["doc"] + c[7]["doc"])

    def test_parametre_non_reconnu_arrete(self):
        ecrire(self.tmp.name, "B.kt", "data class B(\n    var x: Int = 1,\n)\n")
        with self.assertRaises(SystemExit):
            reglages.champs("B", "B.kt")

    def test_aucun_compte_ecrit_dans_le_document(self):
        # Les nombres de réglages (titres et total) se heurtaient entre PR : ils restent hors du fichier.
        reglages.RACINE = self.ancienne
        del reglages.COMPTES[:]
        texte = reglages.generer()
        self.assertNotRegex(texte, r"(?m)^## .*\d+ réglages\)")
        self.assertNotIn("Total :", texte)
        self.assertEqual(reglages.COMPTES[-1][0], "Total")
        self.assertEqual(reglages.COMPTES[-1][2], sum(n for _, nom, n in reglages.COMPTES if nom is not None))

    def test_titres_de_section(self):
        self.assertEqual(reglages.titre_de_section("Lot S (socle)"), "Socle")
        self.assertEqual(reglages.titre_de_section("lot 3: upload mods"), "Upload mods")
        self.assertEqual(reglages.titre_de_section("Instant messaging (lot M)"), "Instant messaging")


class TestFormulaires(unittest.TestCase):
    def test_options_en_liste_a_tirets(self):
        # « options: [eMule (eD2k, Kad), …] » coupe l'option à la virgule : listes à tirets seulement.
        dossier = os.path.join(ICI, "..", "ISSUE_TEMPLATE")
        for f in sorted(os.listdir(dossier)):
            if f.endswith(".yml") and f != "config.yml":
                with open(os.path.join(dossier, f), encoding="utf-8") as fh:
                    self.assertNotRegex(fh.read(), r"options:\s*\[", f)


class TestVraiDepot(unittest.TestCase):
    """Le dépôt lui-même doit passer les deux contrôles."""

    racine = os.path.abspath(os.path.join(ICI, "..", ".."))

    def test_origines(self):
        sortie = io.StringIO()
        self.assertEqual(origines.verifier(self.racine, sortie=sortie), 0, sortie.getvalue())

    def test_confidentialite(self):
        sortie = io.StringIO()
        self.assertEqual(confid.verifier(self.racine, sortie=sortie), 0, sortie.getvalue())

    def test_reglages_regeneres_joints_en_cas_d_ecart(self):
        with open(os.path.join(self.racine, ".github", "workflows", "origines.yml"), encoding="utf-8") as f:
            robot = f.read()
        self.assertIn("reglages.py --ecrire", robot)
        self.assertIn("name: REGLAGES-regenere", robot)
        with open(os.path.join(self.racine, ".gitattributes"), encoding="utf-8") as f:
            self.assertIn("docs/REGLAGES.md linguist-generated=true", f.read())


if __name__ == "__main__":
    unittest.main()
