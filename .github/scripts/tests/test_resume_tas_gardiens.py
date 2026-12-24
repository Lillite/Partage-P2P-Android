"""Tests du résumé du tas Java au manque de mémoire (ticket #192, resume-tas-gardiens.py).

python3 -m unittest discover -s .github/scripts/tests
"""
import importlib.util
import pathlib
import struct
import tempfile
import unittest

ICI = pathlib.Path(__file__).resolve().parent.parent
spec = importlib.util.spec_from_file_location("resume_tas", ICI / "resume-tas-gardiens.py")
tas = importlib.util.module_from_spec(spec)
spec.loader.exec_module(tas)


def hprof():
    """Un petit tas d'Android : un champ statique Cache.LISTE → ArrayList → Object[] → 3 000 byte[] de 1 Ko,
    plus un gros byte[] dans le tas « zygote », qui doit être ignoré."""
    i = lambda v: struct.pack(">I", v)
    rec = []

    def record(tag, corps):
        rec.append(struct.pack(">BII", tag, 0, len(corps)) + corps)

    chaines = {1: "fr/lillite/partage/Cache", 2: "java/util/ArrayList", 3: "java/lang/Object[]", 4: "LISTE",
               5: "elementData", 6: "size", 7: "app", 8: "zygote", 9: "java/lang/Object"}
    for k, v in chaines.items():
        record(0x01, i(k) + v.encode())
    for serie, (classe, nom) in enumerate([(100, 1), (101, 2), (102, 3), (103, 9)], start=1):
        record(0x02, i(serie) + i(classe) + i(0) + i(nom))
    seg = b""
    seg += b"\xfe" + i(1) + i(8)  # tas zygote
    seg += b"\x23" + i(900) + i(0) + i(50_000_000 // 50) + b"\x08" + b"\0" * (50_000_000 // 50)
    seg += b"\xfe" + i(2) + i(7)  # tas de l'appli
    vide = i(0) * 6
    # Object, sans champ
    seg += b"\x20" + i(103) + i(0) + i(0) + vide[:20] + i(0) + struct.pack(">H", 0) + struct.pack(">H", 0) + struct.pack(">H", 0)
    # Cache : un champ statique LISTE → 200
    seg += b"\x20" + i(100) + i(0) + i(103) + vide[:20] + i(0) + struct.pack(">H", 0) + struct.pack(">H", 1) + i(4) + b"\x02" + i(200) + struct.pack(">H", 0)
    # ArrayList : elementData (référence), size (int)
    seg += b"\x20" + i(101) + i(0) + i(103) + vide[:20] + i(8) + struct.pack(">H", 0) + struct.pack(">H", 0) + struct.pack(">H", 2) + i(5) + b"\x02" + i(6) + b"\x0a"
    seg += b"\x21" + i(200) + i(0) + i(101) + i(8) + i(300) + i(3000)
    elements = b"".join(i(1000 + k) for k in range(3000))
    seg += b"\x22" + i(300) + i(0) + i(3000) + i(102) + elements
    for k in range(3000):
        seg += b"\x23" + i(1000 + k) + i(0) + i(1024) + b"\x08" + b"\x07" * 1024
    seg += b"\x05" + i(100)  # la classe Cache est une racine (classe système collante)
    record(0x1C, seg)
    return b"JAVA PROFILE 1.0.3\0" + i(4) + struct.pack(">Q", 0) + b"".join(rec)


class ResumeTas(unittest.TestCase):
    def test_nomme_ce_qui_remplit_le_tas(self):
        with tempfile.TemporaryDirectory() as d:
            f = pathlib.Path(d, "tas.hprof")
            f.write_bytes(hprof())
            texte = tas.resume(str(f))
        # byte[] arrive en tête (3 000 × 1 Ko), le gros tableau du tas zygote est ignoré
        premieres = texte.split("Classes qui prennent le plus de place")[1].splitlines()[1]
        self.assertIn("byte[]", premieres)
        self.assertIn("3000", premieres)
        self.assertIn("2.9 Mo", texte.splitlines()[0])
        # La chaîne remonte jusqu'au champ statique qui garde tout
        self.assertIn("java.lang.Object[].[", texte)
        self.assertIn("java.util.ArrayList.elementData", texte)
        self.assertIn("champ statique fr.lillite.partage.Cache.LISTE", texte)

    def test_classes_de_l_appli(self):
        with tempfile.TemporaryDirectory() as d:
            f = pathlib.Path(d, "tas.hprof")
            f.write_bytes(hprof())
            t = tas.Tas(f.read_bytes())
        self.assertEqual("fr.lillite.partage.Cache", t.noms_classes[100])
        self.assertEqual([("elementData", 300)], [(n, r) for n, r in t.references(200)])
        self.assertIn(100, t.racines)
        self.assertNotIn(900, t.objets)

    def test_chemin_d_une_fuite(self):
        """PF-E4 : le plus court chemin fort jusqu'à l'objet retenu."""
        with tempfile.TemporaryDirectory() as d:
            f = pathlib.Path(d, "tas.hprof")
            f.write_bytes(hprof())
            texte = tas.chemins(str(f), "java.util.ArrayList")
        self.assertIn("1 objet(s) java.util.ArrayList dans le tas, 1 retenu(s)", texte)
        self.assertIn("java.util.ArrayList ← classe fr.lillite.partage.Cache.statique LISTE (racine)", texte)


if __name__ == "__main__":
    unittest.main()
