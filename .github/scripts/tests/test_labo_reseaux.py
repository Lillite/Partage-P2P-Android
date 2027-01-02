"""Pièces du laboratoire « réseaux difficiles » testables sans espace de noms."""
import os
import shutil
import socket
import ssl
import struct
import subprocess
import sys
import tempfile
import threading
import unittest
import urllib.error
import urllib.request

sys.path.insert(0, os.path.join(os.path.dirname(__file__), "..", "reseaux-difficiles"))
import dns_menteur as d  # noqa: E402
import portail as p  # noqa: E402


def question(nom, qtype=1, ident=0x1234):
    q = b"".join(bytes([len(x)]) + x.encode() for x in nom.split(".")) + b"\0"
    return struct.pack("!HHHHHH", ident, 0x0100, 1, 0, 0, 0) + q + struct.pack("!HH", qtype, 1)


def adresse(rep):
    i = rep.rindex(b"\xc0\x0c")
    rtype, _, _, rdlen = struct.unpack("!HHIH", rep[i + 2:i + 12])
    return socket.inet_ntop(socket.AF_INET if rtype == 1 else socket.AF_INET6, rep[i + 12:i + 12 + rdlen])


class DnsMenteur(unittest.TestCase):
    def test_chaque_mode_donne_sa_reponse(self):
        for mode, (v4, v6) in d.ADRESSES.items():
            self.assertEqual(adresse(d.reponse(question("site.exemple"), mode)), v4, mode)
            self.assertEqual(adresse(d.reponse(question("site.exemple", 28), mode)), v6, mode)

    def test_nxdomain_muet_tronque(self):
        self.assertEqual(struct.unpack("!H", d.reponse(question("a.b"), "nxdomain")[2:4])[0] & 0xF, 3)
        self.assertIsNone(d.reponse(question("a.b"), "muet"))
        self.assertTrue(struct.unpack("!H", d.reponse(question("a.b"), "tronque")[2:4])[0] & 0x0200)

    def test_meme_identifiant_et_paquet_illisible_ignore(self):
        self.assertEqual(d.reponse(question("a.b", ident=0xBEEF), "normal")[:2], b"\xbe\xef")
        self.assertIsNone(d.reponse(b"\x00\x01", "normal"))

    def test_vrai_resolveur_sur_le_reseau(self):
        s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        s.bind(("127.0.0.1", 0))
        port = s.getsockname()[1]
        s.close()
        threading.Thread(target=d.servir, args=("127.0.0.1", port, "boucle", None), daemon=True).start()
        c = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        c.settimeout(3)
        for _ in range(20):
            c.sendto(question("tracker.exemple"), ("127.0.0.1", port))
            try:
                rep, _ = c.recvfrom(512)
                break
            except socket.timeout:
                continue
        c.close()
        self.assertEqual(adresse(rep), "127.0.0.1")


class Portail(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.s = p.demarrer("127.0.0.1", 0)
        cls.base = f"http://127.0.0.1:{cls.s.server_address[1]}"

    @classmethod
    def tearDownClass(cls):
        cls.s.shutdown()

    def lire(self, chemin):
        return urllib.request.urlopen(self.base + chemin, timeout=5)

    def test_ferme_puis_ouvert(self):
        p.Etat.ouvert = False
        # Fermé : le flux RSS demandé renvoie la page de connexion, jamais le flux.
        req = urllib.request.Request(self.base + "/flux.rss")
        opener = urllib.request.build_opener(type("NoRedir", (urllib.request.HTTPRedirectHandler,),
                                                  {"redirect_request": lambda *a, **k: None}))
        with self.assertRaises(urllib.error.HTTPError) as e:
            opener.open(req, timeout=5)
        self.assertEqual(e.exception.code, 302)
        self.assertIn(b"Connexion", self.lire("/connexion").read())
        self.lire("/ouvrir")
        self.assertEqual(self.lire("/generate_204").status, 204)
        self.lire("/fermer")
        with self.assertRaises(urllib.error.HTTPError):
            opener.open(urllib.request.Request(self.base + "/generate_204"), timeout=5)

    def test_le_flux_est_servi_une_fois_ouvert(self):
        self.lire("/ouvrir")
        try:
            self.assertIn(b"Element RD", self.lire("/flux.rss").read())
        finally:
            self.lire("/fermer")


class PortailTls(unittest.TestCase):
    """Fermé, le portail présente son propre certificat ; ouvert, celui des sites (RD-5, RD-6)."""

    @classmethod
    def setUpClass(cls):
        if not shutil.which("openssl"):
            # Dans un robot, jamais ignoré : un test sauté y passerait pour réussi.
            if os.environ.get("CI"):
                raise AssertionError("openssl absent de la machine du robot")
            raise unittest.SkipTest("openssl absent")
        cls.dossier = tempfile.mkdtemp(prefix="rd-certs-")
        ici = os.path.join(os.path.dirname(__file__), "..", "reseaux-difficiles")
        subprocess.run(["bash", os.path.join(ici, "certificats.sh"), cls.dossier], check=True)
        cls.s = p.ServeurTls(("127.0.0.1", 0), p.fabrique(None))
        cls.s.contexte = p.contextes(os.path.join(cls.dossier, "site.pem"), os.path.join(cls.dossier, "portail.pem"))
        threading.Thread(target=cls.s.serve_forever, daemon=True).start()
        cls.port = cls.s.server_address[1]

    @classmethod
    def tearDownClass(cls):
        cls.s.shutdown()
        for nom in os.listdir(cls.dossier):  # seulement les fichiers que certificats.sh a créés
            os.remove(os.path.join(cls.dossier, nom))
        os.rmdir(cls.dossier)

    def poignee(self, nom):
        ctx = ssl.create_default_context(cafile=os.path.join(self.dossier, "ca.pem"))
        with socket.create_connection(("127.0.0.1", self.port), timeout=5) as brut:
            with ctx.wrap_socket(brut, server_hostname=nom) as tls:
                return tls.getpeercert()

    def test_un_client_muet_ne_bloque_pas_les_suivants(self):
        """Relecture : la poignée de main se fait par connexion, jamais dans accept()."""
        with socket.create_connection(("127.0.0.1", self.port), timeout=5):  # se tait
            p.Etat.ouvert = False
            with self.assertRaises(ssl.SSLCertVerificationError):
                self.poignee("flux.exemple")  # servi quand même, sans attendre le muet

    def test_ferme_le_nom_est_faux_ouvert_il_est_juste(self):
        p.Etat.ouvert = False
        with self.assertRaises(ssl.SSLCertVerificationError) as e:
            self.poignee("flux.exemple")
        self.assertIn("Hostname mismatch", str(e.exception))  # refusé pour son nom, pas pour autre chose
        p.Etat.ouvert = True
        try:
            sans = [v for k, v in self.poignee("flux.exemple")["subjectAltName"]]
            self.assertIn("flux.exemple", sans)
        finally:
            p.Etat.ouvert = False


if __name__ == "__main__":
    unittest.main()
