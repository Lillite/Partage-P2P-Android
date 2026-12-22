#!/usr/bin/env python3
"""Tests du relevé du tas (releve-tas.py) sur des vidages HPROF fabriqués à la main (#192)."""

import importlib.util
import io
import pathlib
import struct
import sys
import tempfile
import unittest
from contextlib import redirect_stdout

ICI = pathlib.Path(__file__).resolve().parent.parent
spec = importlib.util.spec_from_file_location("releve_tas", ICI / "releve-tas.py")
rt = importlib.util.module_from_spec(spec)
spec.loader.exec_module(rt)


def i4(v):
    return struct.pack(">I", v)


class Hprof:
    """Fabrique un vidage au format d'ART (ids de 4 octets)."""

    def __init__(self):
        self.enr = []
        self.tas = []
        self.prochain = 0x100

    def chaine(self, texte):
        sid = self.prochain
        self.prochain += 1
        self.enr.append((0x01, i4(sid) + texte.encode()))
        return sid

    def classe(self, nom, taille_instance=16):
        cid = self.prochain
        self.prochain += 1
        self.enr.append((0x02, i4(1) + i4(cid) + i4(0) + i4(self.chaine(nom))))
        # description : id, pile, super, chargeur, signataires, domaine, 2 réservés, taille,
        # 1 constante int, 1 statique objet, 2 champs d'instance
        self.tas.append(b"\x20" + i4(cid) + i4(0) + i4(0) * 6 + i4(taille_instance)
                        + struct.pack(">H", 1) + struct.pack(">H", 0) + b"\x0a" + i4(7)
                        + struct.pack(">H", 1) + i4(self.chaine("s")) + b"\x02" + i4(0)
                        + struct.pack(">H", 2) + i4(self.chaine("a")) + b"\x0a" + i4(self.chaine("b")) + b"\x02")
        return cid

    def nom_tas(self, nom):
        self.tas.append(b"\xfe" + i4(1) + i4(self.chaine(nom)))

    def objet(self, cid, octets):
        oid = self.prochain
        self.prochain += 1
        self.tas.append(b"\x21" + i4(oid) + i4(0) + i4(cid) + i4(octets) + b"\0" * octets)

    def tableau_objets(self, cid, n):
        oid = self.prochain
        self.prochain += 1
        self.tas.append(b"\x22" + i4(oid) + i4(0) + i4(n) + i4(cid) + i4(0) * n)

    def tableau_octets(self, n, type_=8):
        oid = self.prochain
        self.prochain += 1
        largeur = rt.TAILLE_TYPE[type_]
        self.tas.append(b"\x23" + i4(oid) + i4(0) + i4(n) + bytes([type_]) + b"\0" * (n * largeur))

    def racines(self):
        self.tas += [b"\xff" + i4(1), b"\x01" + i4(1) + i4(2), b"\x03" + i4(1) + i4(0) + i4(0),
                     b"\x08" + i4(1) + i4(0) + i4(0), b"\x89" + i4(1), b"\x8e" + i4(1) + i4(0) + i4(0),
                     b"\xc3" + i4(9) + i4(0) + i4(5) + b"\x08"]

    def octets(self, segment=0x1C):
        corps = b"JAVA PROFILE 1.0.3\0" + i4(4) + b"\0" * 8
        for etiquette, donnees in self.enr:
            corps += bytes([etiquette]) + i4(0) + i4(len(donnees)) + donnees
        tas = b"".join(self.tas)
        return corps + bytes([segment]) + i4(0) + i4(len(tas)) + tas + b"\x2c" + i4(0) + i4(0)


class TestReleveTas(unittest.TestCase):
    def test_meme_lecture_que_le_vidage_fabrique_par_un_autre_outil(self):
        # Vidage fabriqué indépendamment pour resume-tas-gardiens.py : les deux lectures doivent concorder.
        spec2 = importlib.util.spec_from_file_location("test_gardiens", pathlib.Path(__file__).with_name("test_resume_tas_gardiens.py"))
        autre = importlib.util.module_from_spec(spec2)
        spec2.loader.exec_module(autre)
        par_classe, _ = rt.lire(autre.hprof())
        self.assertEqual(par_classe["byte[]"], [3000 * 1024, 3000])
        self.assertEqual(par_classe["java.lang.Object[]"], [12000, 1])
        self.assertEqual(par_classe["java.util.ArrayList"], [8, 1])


    def fabrique(self):
        h = Hprof()
        liste = h.classe("java/util/ArrayList")
        paquet = h.classe("fr/lillite/partage/ed2k/Paquet")
        paquets = h.classe("fr/lillite/partage/ed2k/Paquet[]", taille_instance=0)
        h.racines()
        h.nom_tas("zygote")
        for _ in range(50):
            h.objet(liste, 24)  # partagé par le système : ne compte pas
        h.tableau_octets(100000)
        h.nom_tas("app")
        for _ in range(300):
            h.objet(paquet, 40)
        h.objet(liste, 24)
        h.tableau_octets(2_000_000)
        h.tableau_octets(10, type_=10)
        h.tableau_objets(paquets, 1000)
        return h

    def test_compte_seulement_le_tas_de_l_appli(self):
        par_classe, objets = rt.lire(self.fabrique().octets())
        self.assertEqual(par_classe["byte[]"], [2_000_000, 1])
        self.assertEqual(par_classe["java.util.ArrayList"], [24, 1])
        self.assertEqual(par_classe["fr.lillite.partage.ed2k.Paquet"], [12000, 300])
        self.assertEqual(par_classe["fr.lillite.partage.ed2k.Paquet[]"], [4000, 1])
        self.assertEqual(par_classe["int[]"], [40, 1])

    def test_le_releve_met_le_plus_gros_en_tete(self):
        texte = rt.releve(*rt.lire(self.fabrique().octets()), n=3)
        classes = texte.split("Classes qui")[1].split("Plus gros")[0].strip().splitlines()[2:]
        self.assertIn("byte[]", classes[0])
        self.assertIn("ed2k.Paquet", classes[1])
        self.assertEqual(len(classes), 3)
        self.assertIn("1953 Ko  byte[]", texte)
        self.assertIn("Tas de l'appli : 1.9 Mo dans 304 objets.", texte)

    def test_format_standard_sans_nom_de_tas(self):
        h = Hprof()
        c = h.classe("A")
        h.objet(c, 8)
        par_classe, _ = rt.lire(h.octets(segment=0x0C))
        self.assertEqual(par_classe["A"], [8, 1])

    def test_vidage_tronque_signale_sans_planter(self):
        with tempfile.NamedTemporaryFile(suffix=".hprof") as f:
            f.write(self.fabrique().octets()[:-500])
            f.flush()
            sortie = io.StringIO()
            with redirect_stdout(sortie):
                code = rt.principal([f.name])
        self.assertEqual(code, 1)
        self.assertIn("::warning::Vidage du tas illisible", sortie.getvalue())

    def test_sous_enregistrement_inconnu_refuse(self):
        h = Hprof()
        h.tas.append(b"\x77")
        with self.assertRaises(ValueError):
            rt.lire(h.octets())


if __name__ == "__main__":
    unittest.main()
