#!/usr/bin/env python3
"""Tests de lire-journal.py (DG-76). Tous les journaux sont inventés ici : aucun extrait d'un vrai diagnostic."""
import contextlib
import gzip
import importlib.util
import io
import json
import os
import pathlib
import sys
import tempfile
import unittest

SCRIPT = pathlib.Path(__file__).resolve().parent.parent / "lire-journal.py"
spec = importlib.util.spec_from_file_location("lire_journal", SCRIPT)
lj = importlib.util.module_from_spec(spec)
sys.modules[spec.name] = lj      # pour les deux lectures en parallèle
spec.loader.exec_module(lj)


def ev(quand, niveau, etiquette, message, fil="main"):
    return f"{quand} {niveau} [{fil}] {etiquette}: {message}"


def lancement(quand, build):
    return ev(quand, "I", "Appli", f"Lancement · Partage P2P 1.0.0+build.{build} · Téléphone d'essai · Android 17 (API 37)")


def journal(lignes, cree="2031-03-05 20:00:00", build=100, rapports="", sections="", complet=True):
    """Un diagnostic inventé, à la forme de ceux de l'appli."""
    def titre(t):
        return f"\n\n{'=' * 20} {t} {'=' * 20}\n"
    return (f"Diagnostic Partage P2P · {cree}\nNettoyé des données personnelles : non\n"
            + titre("Appli et téléphone") + f"Partage P2P 1.0.0+build.{build} · Téléphone d'essai · Android 17 (API 37)\n" + sections
            + titre("Rapports de plantage") + rapports
            + titre("Journal complet de l'appli" if complet else "Dernières lignes du journal") + "--- journal.log\n" + "\n".join(lignes) + "\n")


class Base(unittest.TestCase):
    def setUp(self):
        d = tempfile.TemporaryDirectory()
        self.addCleanup(d.cleanup)
        self.dossier = pathlib.Path(d.name)

    def ecrire(self, texte, nom="j.txt"):
        f = self.dossier / nom
        f.write_bytes(gzip.compress(texte.encode()) if nom.endswith(".gz") else texte.encode())
        return str(f)

    def resume(self, lignes, noms=False, fenetre=None, **options):
        return lj.resumer(self.ecrire(journal(lignes, **options)), noms, **(fenetre or {}))

    def constats(self, r, debut):
        return [c for c in r["constats"] if c["id"].startswith(debut)]

    def lancer(self, *arguments):
        sortie = io.StringIO()
        with contextlib.redirect_stdout(sortie):
            lj.main([str(a) for a in arguments])
        return sortie.getvalue()


class TestLecture(Base):
    def test_compresse_ou_non_meme_resultat(self):
        t = journal([lancement("03-05 10:00:00.000", 100), ev("03-05 10:00:01.000", "W", "Essai", "Lecture impossible")])
        a, b = lj.resumer(self.ecrire(t)), lj.resumer(self.ecrire(t, "j.txt.gz"))
        self.assertEqual(a["constats"], b["constats"])
        self.assertEqual(1, len(self.constats(a, "erreurs:")))

    def test_fichier_compresse_coupe_est_dit(self):
        brut = gzip.compress(journal([ev(f"03-05 10:{i // 60:02d}:{i % 60:02d}.000", "W", "Essai", f"Panne {os.urandom(20).hex()}")
                                      for i in range(3000)]).encode())
        f = self.dossier / "coupe.txt.gz"
        f.write_bytes(brut[:len(brut) // 2])
        self.assertIn("fichier incomplet", self.lancer(f))

    def test_autre_fichier_refuse(self):
        with self.assertRaises(SystemExit):
            lj.resumer(self.ecrire("bonjour\n"))

    def test_extraits_non_recomptes(self):
        """Le rapport de plantage recopie la fin du journal : ces lignes ne comptent qu'une fois."""
        l = ev("03-05 10:00:01.000", "W", "Essai", "Lecture impossible")
        r = self.resume([l, l], rapports="--- 20310305-100002-java.txt\nFil : main\n--- Dernières lignes du journal\n" + l + "\n")
        self.assertEqual(1, self.constats(r, "erreurs:W Essai/")[0]["n"])

    def test_repetitions_resumees_par_l_appli_comptees(self):
        r = self.resume([ev("03-05 10:00:01.000", "W", "Essai", "Lecture impossible"),
                         ev("03-05 10:00:09.000", "W", "Essai", "(répété 7 fois en 8 s) Lecture impossible")])
        self.assertEqual(8, self.constats(r, "erreurs:W Essai/")[0]["n"])

    def test_sans_journal_complet_les_extraits_servent_et_c_est_dit(self):
        t = journal([ev("03-05 10:00:01.000", "W", "Essai", "Lecture impossible")], complet=False)
        sortie = self.lancer(self.ecrire(t))
        self.assertIn("n'a pas le « Journal complet »", sortie)
        self.assertIn("Essai : Lecture impossible", sortie)

    def test_passage_d_annee(self):
        r = self.resume([ev("12-31 23:59:00.000", "I", "Essai", "a"), ev("01-01 00:01:00.000", "I", "Essai", "b")], cree="2031-01-01 08:00:00")
        self.assertEqual("2030-12-31 23:59", lj.en_date(r["debut"], True))
        self.assertEqual("2031-01-01 00:01", lj.en_date(r["fin"], True))
        r = self.resume([ev("12-31 23:59:00.000", "I", "Essai", "a")], cree="2030-12-31 23:59:30")
        self.assertEqual("2030-12-31 23:59", lj.en_date(r["debut"], True))

    def test_build_de_chaque_ligne_meme_dans_le_desordre(self):
        r = self.resume([ev("03-05 12:00:01.000", "I", "Essai", "b"), lancement("03-05 11:59:00.000", 101),
                         lancement("03-05 10:00:00.000", 100), ev("03-05 10:30:00.000", "I", "Essai", "a")])
        self.assertEqual({"100", "101"}, set(r["builds"]))

    def test_couverture_et_ligne_non_reconnue(self):
        t = journal([ev("03-05 10:00:01.000", "I", "Essai", "a"), "\tsuite de pile"]).replace("--- journal.log\n", "--- journal.log\nligne perdue\n")
        r = lj.resumer(self.ecrire(t))
        self.assertEqual(1, r["couverture"]["non reconnues"])
        self.assertEqual(1, r["couverture"]["suites"])

    def test_ligne_hostile(self):
        """Ligne géante et codes de terminal : ni lenteur, ni commande au terminal."""
        r = self.ecrire(journal([ev("03-05 10:00:01.000", "W", "Essai", "échec \x1b[2J\x9b2J" + "a." * 200_000)]))
        sortie = self.lancer(r)
        self.assertNotIn("\x1b", sortie)
        self.assertNotIn("\x9b", sortie)


class TestMasquage(Base):
    PRIVE = [("eMule serveur", "Serveur Nuage Bleu 7 fermé : I/O exception {11}", "Nuage"),
             ("eMule serveur", "Connexion au serveur Nuage Bleu 7 (198.51.100.7:4661)", "Nuage"),
             ("eMule serveur", "Pas de réponse de Nuage Bleu en 20 s, serveur suivant", "Nuage"),
             ("eMule", "Pas assez de place pour Mon.Film Inventé : 12 Mo, 3 Mo libres", "Inventé"),
             ("Transferts", "BitTorrent « Film Inventé » : échec", "Inventé"), ("Transferts", "échec « Film Inventé coupé sans fin", "Inventé"),
             ("HTTP", "Échec GET prive.exemple.org : timeout {hote=prive.exemple.org ms=3}", "prive"),
             ("HTTP", "Échec de https://prive.exemple.org/rss?cle=abcdef", "prive"),
             ("BitTorrent trackers", "« 0a1b2c (udp://prive.exemple.org:80/annonce) timed out \"\" (1) » {alerte=x}", "prive"),
             ("Direct", "Site Inventé : réponse illisible, prochain essai dans 5 min", "Inventé"),
             ("CrossSeed", "Source Site Inventé sans réponse pour le cross-seed", "Inventé"),
             ("Terminés", "Copie impossible vers /storage/emulated/0/Mes secrets/a b.mkv", "secrets"),
             ("Réseaux", "échec 2001:db8:12:34::5 et 198.51.100.7", "db8"), ("Réseaux", "échec vers 198.51.100.7", "198"),
             ("Réglages", "compte=erreur-nom-inventé", "inventé"), ("Réglages", "nom inventé en échec", "inventé"),
             ("libtorrent", "ADD_TORRENT · added torrent: Film Inventé", "Inventé"), ("BitTorrent", "Film Inventé (v1) checked {alerte=x}", "Inventé"),
             ("Recherche", "Site Inventé : échec HTTP 500", "Inventé"), ("HTTP", "GET exemple.org/rss/JetonInventé → HTTP 500", "JetonInventé"),
             ("HTTP", "échec PRIVE.EXEMPLE.ORG", "PRIVE"), ("HTTP", "échec été-prive.exemple.fr", "prive"), ("HTTP", "échec {hote=nas-inventé ms=3}", "nas-inventé"),
             ("Terminés", "échec vers /mnt/media_rw/Carte inventée/x", "inventée"), ("Transferts", "échec « a « b » Inventé »", "Inventé"),
             ("HTTP", "échec passkey=JetonInventé", "JetonInventé"), ("Essai", "échec pour moi@exemple.org", "moi@")]

    def test_rien_de_prive_dans_le_rapport(self):
        lignes = [ev(f"03-05 10:00:{i:02d}.000", "W", e, m) for i, (e, m, _) in enumerate(self.PRIVE)]
        f = self.ecrire(journal(lignes))
        resume = self.dossier / "r.json"
        sortie = self.lancer(f, "--tout", "--resume", resume) + resume.read_text(encoding="utf-8")
        for _, message, prive in self.PRIVE:
            self.assertNotIn(prive, sortie, message)
        self.assertIn("prive.exemple.org", self.lancer(f, "--noms"))

    def test_resume_avec_noms_jamais_repris_sans(self):
        f = self.ecrire(journal([ev("03-04 10:00:00.000", "W", "Essai", "échec « Film Inventé »")]), "a.txt")
        g = self.ecrire(journal([ev("03-05 10:00:00.000", "W", "Essai", "autre échec")]), "b.txt")
        self.lancer(f, "--noms", "--resume", self.dossier / "a.json")
        with self.assertRaises(SystemExit):
            self.lancer(g, "--avant", self.dossier / "a.json")

    def test_nom_de_classe_java_garde(self):
        self.assertIn("java.net.SocketException", lj.masquer("HTTP", "échec java.net.SocketException"))

    def test_raison_gardee(self):
        self.assertIn("timed out", lj.masquer("BitTorrent trackers", self.PRIVE[8][1]))
        self.assertEqual("Serveur <nom> fermé : I/O exception {#}", lj.masquer("eMule serveur", self.PRIVE[0][1]))


class TestConstats(Base):
    def test_plantages_regroupes_par_signature(self):
        def rapport(h, build):
            return (f"--- 20310305-{h}0000-java.txt\nPartage P2P 1.0.0+build.{build} · rapport « java »\nDate : 2031-03-05 {h}:00:00\n"
                    "java.lang.OutOfMemoryError: plein\nSignature : abc123 · OutOfMemoryError · Essai.lire\n--- Contexte\nVersion : x\n")
        r = self.resume([lancement("03-05 09:00:00.000", 100)], rapports=rapport("10", 100) + rapport("11", 101))
        c, = self.constats(r, "plantages:abc123")
        self.assertEqual(("bloquant", 2), (c["gravite"], c["n"]))
        self.assertIn("build 100, 101", c["detail"])
        self.assertIn("manque de mémoire", c["titre"])

    def test_fins_de_l_appli(self):
        def fin(h, raison, quand):
            return ev(f"03-05 {h}:00:00.000", "I", "Appli", f"Fin précédente du processus · raison {raison} · 2031-03-05 {quand} · PSS 0 Kio")
        r = self.resume([fin("10", "13 (o-kill(70))", "09:59:00"), fin("11", "13 (o-kill(70))", "09:59:00"), fin("12", "6 (ANR)", "11:59:00"),
                         fin("13", "16 (mise à jour)", "12:59:00"), fin("14", "2 (exit_self_1_2)", "13:59:00")])
        vus = {c["id"]: (c["gravite"], c["n"]) for c in self.constats(r, "plantages:")}
        # la même fin redite au lancement suivant ne compte qu'une fois ; une mise à jour n'est pas un défaut
        self.assertEqual({"plantages:fin-13": ("important", 1), "plantages:fin-6": ("bloquant", 1), "plantages:fin-2-soi": ("information", 1)}, vus)

    def test_appli_figee_fermee_par_l_utilisateur(self):
        fin = "Fin précédente du processus · raison 10 (user request after error:Input dispatching timed out) · 2031-03-05 09:59:00 · PSS 0 Kio"
        r = self.resume([ev("03-05 09:00:00.000", "I", "Essai", "a"), ev("03-05 10:00:00.000", "I", "Appli", fin)])
        self.assertEqual(["plantages:fin-6"], [c["id"] for c in self.constats(r, "plantages:")])

    def test_rapport_et_fin_du_meme_plantage_comptes_une_fois(self):
        rapport = ("--- 20310305-100000-blocage.txt\nDate : 2031-03-05 10:00:00\nSurvenu : 2031-03-05 09:59:10\n" + "pile\n" * 130 + "Signature : f00d · ANR\n")
        fin = "Fin précédente du processus · raison 6 (x) · 2031-03-05 09:59:00 · PSS 0 Kio"
        r = self.resume([ev("03-05 10:00:00.000", "I", "Appli", fin)], rapports=rapport)
        self.assertEqual(["plantages:f00d"], [c["id"] for c in self.constats(r, "plantages:")])

    def test_gravite_selon_le_genre_de_rapport(self):
        r = self.resume([], rapports="".join(f"--- 20310305-1{i}0000-{g}.txt\nDate : 2031-03-05 1{i}:00:00\nSignature : s{i} · X\n" for i, g in
                                             enumerate(["java", "natif", "blocage", "demarrage-bloque", "signal", "memoire", "ressources"])) + "--- Contexte\n"
                        + ev("03-05 09:00:00.000", "I", "Essai", "a"), complet=False)
        self.assertEqual(["bloquant"] * 4 + ["important"] * 3, [c["gravite"] for c in sorted(self.constats(r, "plantages:"), key=lambda c: c["id"])])

    def test_ecran_fige_et_plantage_android_dans_le_verdict(self):
        l = [ev("03-05 10:00:00.000", "W", "Santé", "Anomalie « écran figé » : plus de 2 s")]
        self.assertNotIn("aucune appli figée", self.lancer(self.ecrire(journal(l))))
        android = "\n\n==================== Journal Android de l'appli ====================\n03-05 10:00:00.000  1  1 E AndroidRuntime: FATAL EXCEPTION: main\n"
        self.assertIn("bloquant(s)", self.lancer(self.ecrire(journal(l) + android)))

    def test_limite_atteinte_dite_et_arret_garde(self):
        fin = "Fin précédente du processus · raison 6 (x) · 2031-03-05 09:59:00 · PSS 0 Kio"
        avant, lj.MODELES_MAX = lj.MODELES_MAX, 3
        try:
            sortie = self.lancer(self.ecrire(journal([ev("03-05 09:00:00.000", "W", "Essai", "échec " + "x" * i) for i in range(1, 9)]
                                                     + [ev("03-05 10:00:00.000", "I", "Appli", fin)])))
        finally:
            lj.MODELES_MAX = avant
        self.assertIn("limite atteinte (modèles)", sortie)
        self.assertIn("appli figée (ANR) (1 fois", sortie)

    def memoires(self, valeurs):
        return [lancement("03-05 00:00:00.000", 100)] + [ev(f"03-05 {i // 6:02d}:{i % 6}0:01.000", "D", "Appli", f"Mémoire {{tas={t} natif={n} max=256}}")
                                                          for i, (t, n) in enumerate(valeurs)]

    def test_memoire_en_hausse_et_pleine(self):
        self.assertEqual([], self.constats(self.resume(self.memoires([(100 + i % 5, 40) for i in range(60)])), "mémoire:"))
        r = self.resume(self.memoires([(60 + 2 * i, 40) for i in range(60)]))
        self.assertEqual(["mémoire:hausse-Java-100"], [c["id"] for c in self.constats(r, "mémoire:")])
        r = self.resume(self.memoires([(100, 40)] * 30 + [(240, 40)] + [(100, 40)] * 30))
        self.assertEqual(["mémoire:pleine"], [c["id"] for c in self.constats(r, "mémoire:")])

    def test_lenteurs_et_premier_ecran_en_arriere_plan(self):
        r = self.resume([ev("03-05 10:00:00.000", "I", "Base", "Ouverture terminée en 9000 ms"),
                         ev("03-05 10:00:01.000", "I", "Base", "Autre terminée en 90 ms"),
                         ev("03-05 10:00:02.000", "I", "Essai", "Réponses : 16 de plus en 30 s"),
                         ev("03-05 10:00:03.000", "I", "Interface", "Premier écran affiché 128000 ms après le lancement {ms=128000 ecranMs=90 pourEcran=false}")])
        self.assertEqual(["lenteurs:I Base/Ouverture terminée en # ms"], [c["id"] for c in self.constats(r, "lenteurs:")])

    def test_acharnement_sans_reseau(self):
        essais = [ev(f"03-05 11:{i // 60:02d}:{i % 60:02d}.500", "I", "eMule serveur", f"Connexion au serveur S{i} (198.51.100.{i % 9}:1)") for i in range(120)]
        coupe = [ev("03-05 10:59:00.000", "W", "Connexion", "Plus de réseau")]
        retour = [ev("03-05 11:30:00.000", "I", "Connexion", "(répété 1 fois en 9 s) Réseau par défaut : WIFI (VPN false)")]
        r = self.resume(coupe + essais + retour)
        c, = self.constats(r, "coupures:acharnement")
        self.assertEqual(120, c["n"])
        self.assertIn("31 min en tout", self.constats(r, "coupures:reseau")[0]["detail"])
        # le même travail avec du réseau n'est pas un défaut
        self.assertEqual([], self.constats(self.resume(coupe + [retour[0].replace("11:30", "10:59")] + essais), "coupures:acharnement"))

    def test_lance_sans_reseau(self):
        essais = [ev(f"03-05 11:{i // 60:02d}:{i % 60:02d}.500", "W", "RSS", f"Flux « f{i} » introuvable") for i in range(120)]
        r = self.resume([lancement("03-05 10:59:00.000", 100)] + essais + [ev("03-05 11:30:00.000", "I", "Connexion", "Réseau par défaut : WIFI")])
        self.assertEqual(120, self.constats(r, "coupures:acharnement")[0]["n"])

    def test_silence_sans_relance(self):
        a, b = ev("03-05 10:00:00.000", "I", "Essai", "a"), ev("03-05 12:00:00.000", "I", "Essai", "b")
        self.assertEqual(1, len(self.constats(self.resume([a, b]), "coupures:trous")))
        self.assertEqual([], self.constats(self.resume([a, lancement("03-05 11:59:59.000", 100), b]), "coupures:trous"))

    def test_relais_perdu(self):
        r = self.resume([ev("03-05 10:00:00.000", "I", "eMule Kad", "Kad : buddy trouvé (198.51.100.1:2) en 9 s"),
                         ev("03-05 10:00:42.000", "I", "eMule Kad", "Kad : buddy perdu")])
        self.assertIn("gardé 42 s", self.constats(r, "coupures:Relais Kad")[0]["detail"])

    def test_operation_jamais_finie(self):
        debut, fin = "Fichier demandé : journal", "Fichier de 12 Kio prêt"
        r = self.resume([ev("03-05 10:00:00.000", "I", "Diagnostic", debut), ev("03-05 10:01:00.000", "I", "Diagnostic", fin),
                         ev("03-05 11:00:00.000", "I", "Diagnostic", debut), ev("03-05 19:58:00.000", "I", "Essai", "a"),
                         ev("03-05 19:59:00.000", "I", "Diagnostic", debut)])      # la dernière est encore en cours
        c, = self.constats(r, "inachevé:")
        self.assertEqual((1, "sur 3, dont 0 coupés par une relance de l'appli"), (c["n"], c["detail"]))

    def test_batterie_et_stockage(self):
        r = self.resume([ev("03-05 09:00:00.000", "I", "Batterie", "Stockage presque plein : 900 Mio libres {niveau=5 libreMio=900}")]
                        + [ev(f"03-05 1{i // 6}:{i % 6}0:00.000", "D", "Batterie", f"Relevé {{niveau=50 chargeMicroAh={4000000 - 50000 * i} branche=false ecran=true}}")
                           for i in range(13)])
        self.assertIn("300 mAh par heure sur 2 h", self.constats(r, "téléphone:batterie-allumé")[0]["detail"].replace("2,0 h", "2 h").replace("120 min", "2 h"))
        self.assertIn("900 Mio", self.constats(r, "téléphone:stockage")[0]["detail"])

    def test_etat_et_sante(self):
        r = self.resume([ev("03-05 10:00:00.000", "W", "Santé", "Anomalie « écran figé » : plus de 2 s {cle=x}")],
                        sections="\n==================== État de l'appli ====================\nBitTorrent : arrêté\neMule : en marche\n")
        self.assertEqual(["état:BitTorrent : arrêté"], [c["id"] for c in self.constats(r, "état:")])
        self.assertEqual("important", self.constats(r, "santé:écran figé")[0]["gravite"])

    def test_repetition_anormale(self):
        r = self.resume([ev(f"03-05 10:{i // 60:02d}:{i % 60:02d}.000", "W", "Essai", f"Écoute {i} refusée") for i in range(61)])
        self.assertEqual(61, self.constats(r, "répétitions:")[0]["n"])

    def test_erreur_rare_vue_quel_que_soit_le_niveau(self):
        r = self.resume([ev("03-05 10:00:00.000", "I", "Terminés", "Copie impossible"), ev("03-05 10:00:01.000", "I", "Terminés", "Tout va bien")])
        self.assertEqual(["erreurs:I Terminés/Copie impossible"], [c["id"] for c in self.constats(r, "erreurs:")])


class TestComparaison(Base):
    def heures(self, jour, messages):
        """Dix heures d'activité un jour donné, avec { message: nombre }."""
        l = [lancement(f"03-{jour} 05:59:59.000", int(jour) * 100)]
        l += [ev(f"03-{jour} {6 + m // 60:02d}:{m % 60:02d}:30.000", "I", "Essai", "vivant") for m in range(600)]
        for message, n in messages.items():
            l += [ev(f"03-{jour} {6 + i % 10:02d}:{i // 10 % 60:02d}:{i // 600:02d}.000", "W", "Essai", message) for i in range(n)]
        return l

    def setUp(self):
        super().setUp()
        avant = self.heures("04", {"Panne stable": 20, "Panne qui grossit": 10, "Panne corrigée": 30, "Panne rare": 1, "Panne qui baisse": 40})
        apres = self.heures("05", {"Panne stable": 22, "Panne qui grossit": 50, "Panne inconnue": 3, "Panne qui baisse": 5})
        self.ancien = self.ecrire(journal(avant, cree="2031-03-04 20:00:00", build=400), "a.txt")
        self.recent = self.ecrire(journal(avant + apres, build=500), "b.txt.gz")      # il reprend les jours d'avant

    def verifier(self, r, partis):
        s = {c["id"].split("/")[1]: c["statut"] for c in r["constats"] if c["id"].startswith("erreurs:")}
        self.assertEqual({"Panne stable": "toujours là", "Panne qui grossit": "en hausse", "Panne inconnue": "nouveau", "Panne qui baisse": "en baisse"}, s)
        self.assertEqual(["erreurs:W Essai/Panne corrigée"], [c["id"] for c in partis[0]])
        self.assertEqual(["erreurs:W Essai/Panne rare"], [c["id"] for c in partis[1]])      # une fois en dix heures : on ne conclut pas

    def test_statuts(self):
        a = lj.resumer(self.ancien)
        r = lj.resumer(self.recent, debut=a["fin"] + 59)
        self.verifier(r, lj.comparer(a, r))

    def test_resume_json_vaut_le_journal(self):
        j = self.dossier / "a.json"
        self.lancer(self.ancien, "--resume", j)
        self.assertEqual(self.lancer(self.recent, "--avant", self.ancien), self.lancer(self.recent, "--avant", j))
        j.write_text(json.dumps({"version": -1}), encoding="utf-8")
        with self.assertRaises(SystemExit):
            self.lancer(self.recent, "--avant", j)

    def test_dans_un_seul_fichier(self):
        for option in (["--depuis-build", "500"], ["--depuis", "03-05 00:00"]):
            sortie = self.lancer(self.recent, *option)
            self.assertIn("### Nouveau (1)", sortie)
            self.assertIn("Panne inconnue [nouveau]", sortie)
            self.assertIn("### Disparu (1)", sortie)

    def test_ordre_des_fichiers_inverse(self):
        with self.assertRaises(SystemExit):
            self.lancer(self.ancien, "--avant", self.recent)

    def test_connu_mais_sous_le_seuil_n_est_pas_nouveau(self):
        a = lj.resumer(self.ecrire(journal([ev("03-04 10:00:00.000", "I", "Base", "Ouverture terminée en 90 ms")]), "c.txt"))
        r = lj.resumer(self.ecrire(journal([ev("03-05 10:00:00.000", "I", "Base", "Ouverture terminée en 9000 ms")]), "d.txt"))
        lj.comparer(a, r)
        self.assertEqual("devenu fréquent ou lent", r["constats"][0]["statut"])

    def test_passe_sous_le_seuil_n_est_pas_disparu(self):
        l = [[ev(f"03-0{j} 10:{i // 60:02d}:{i % 60:02d}.000", "W", "Essai", f"Écoute {i} refusée") for i in range(n)] for j, n in ((4, 61), (5, 50))]
        a, r = (lj.resumer(self.ecrire(journal(x), f"{i}.txt")) for i, x in enumerate(l))
        surs, courts, _, restes = lj.comparer(a, r)
        self.assertEqual(([], [], ["répétitions:W Essai/Écoute # refusée"]), (surs, courts, [c["id"] for c in restes]))

    def test_meme_message_a_deux_niveaux(self):
        l = [[ev(f"03-0{j} 10:0{i}:00.000", n, "Essai", "Lecture impossible") for n in "WI" for i in range(9)] for j in (4, 5)]
        a, r = (lj.resumer(self.ecrire(journal(x), f"{i}.txt")) for i, x in enumerate(l))
        lj.comparer(a, r)
        self.assertEqual([9, 9], [c["avant"] for c in self.constats(r, "erreurs:")])

    def test_fin_de_l_ancien_build_pas_imputee_au_nouveau(self):
        fin = "Fin précédente du processus · raison 6 (x) · 2031-03-04 23:00:00 · PSS 0 Kio"
        f = self.ecrire(journal([lancement("03-04 10:00:00.000", 400), lancement("03-05 06:00:00.000", 500), ev("03-05 06:00:00.000", "I", "Appli", fin)]))
        r = lj.resumer(f, depuis_build=500)
        self.assertEqual(([], 1), (self.constats(r, "plantages:"), r["lancements"]))

    def test_dates_et_periodes_refusees(self):
        for option in (["--depuis", "02-30 00:00"], ["--depuis", "13-45 99:99"], ["--depuis", "03-05 23:00"], ["--depuis", "01-02 00:00"],
                       ["--resume", self.recent]):
            with self.assertRaises(SystemExit), contextlib.redirect_stderr(io.StringIO()):
                self.lancer(self.recent, *option)
        self.assertGreater(os.path.getsize(self.recent), 100)

    def test_verdict(self):
        sortie = self.lancer(self.recent)
        self.assertIn("Aucun plantage", sortie)
        self.assertIn("Privé : ne pas publier", sortie)


if __name__ == "__main__":
    unittest.main()
