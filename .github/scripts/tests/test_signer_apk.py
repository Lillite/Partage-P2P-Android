"""signer-apk.sh : la clé de l'appli n'est utilisée que là, et rien ne change dans l'APK à part sa signature.

apksigner est remplacé par un faux, piloté par une variable : le vrai est essayé par build.yml sur main.
"""
import base64
import os
import pathlib
import subprocess
import tempfile
import unittest
import zipfile

ICI = pathlib.Path(__file__).resolve().parents[1]
FAUX = r"""#!/usr/bin/env python3
import os, shutil, sys, zipfile
a = sys.argv[1:]
mode = os.environ.get("FAUX", "")
if a[0] == "sign":
    cle = a[a.index("--ks") + 1]
    assert open(cle, "rb").read() == b"la cle"
    assert os.environ["KEYSTORE_PASSWORD"] == "passe" and "KEYSTORE_B64" not in os.environ
    assert not any("passe" == x for x in a)
    open(os.environ["TRACE"], "a").write(cle + "\n")
    if mode == "echec":
        sys.exit(1)
    shutil.copy(a[-1], a[a.index("--out") + 1])
    if mode == "contenu":
        with zipfile.ZipFile(a[a.index("--out") + 1], "a") as z:
            z.writestr("ajoute.txt", "x")
else:
    n = "b" * 64 if mode == "certificat" and "b.apk" in a[-1] else "a" * 64
    if mode != "illisible":
        print("V2 Signer: certificate DN: CN=x\nV2 Signer: certificate SHA-256 digest: " + n)
"""


class SignerApk(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.d = pathlib.Path(tmp.name)
        for nom in ("apk/a.apk", "extension/b.apk"):
            f = self.d / "in" / nom
            f.parent.mkdir(parents=True)
            with zipfile.ZipFile(f, "w") as z:
                z.writestr("classes.dex", nom)
        self.faux = self.d / "apksigner"
        self.faux.write_text(FAUX, encoding="utf-8")
        self.faux.chmod(0o755)
        self.trace = self.d / "trace"

    def lancer(self, mode="", cle=True):
        env = {k: v for k, v in os.environ.items() if not k.startswith("KEYSTORE")}
        env |= {"APKSIGNER": str(self.faux), "FAUX": mode, "TRACE": str(self.trace), "TMPDIR": str(self.d)}
        if cle:
            env |= {"KEYSTORE_B64": base64.b64encode(b"la cle").decode(), "KEYSTORE_PASSWORD": "passe"}
        r = subprocess.run([ICI / "signer-apk.sh", self.d / "in", self.d / "out"], env=env, capture_output=True, text=True)
        if self.trace.exists():
            for chemin in self.trace.read_text().split():
                self.assertFalse(os.path.exists(chemin), "la clé reste sur le disque")
        return r

    def test_signe_tout_dans_la_meme_arborescence(self):
        r = self.lancer()
        self.assertEqual(0, r.returncode, r.stdout + r.stderr)
        self.assertTrue((self.d / "out/apk/a.apk").is_file() and (self.d / "out/extension/b.apk").is_file())
        self.assertIn("2 APK signés, certificat SHA-256 " + "a" * 64, r.stdout)

    def test_refuse_tout_ecart(self):
        for mode in ("echec", "contenu", "certificat", "illisible"):
            with self.subTest(mode):
                self.assertNotEqual(0, self.lancer(mode).returncode)

    def test_sans_secret_les_apk_passent_avec_un_avertissement(self):
        r = self.lancer(cle=False)
        self.assertEqual(0, r.returncode)
        self.assertIn("::warning::", r.stdout)
        self.assertFalse(self.trace.exists())
        self.assertTrue((self.d / "out/apk/a.apk").is_file())

    def test_rien_a_signer_est_une_erreur(self):
        for f in (self.d / "in").rglob("*.apk"):
            f.unlink()
        self.assertNotEqual(0, self.lancer().returncode)

    def test_la_cle_n_est_lisible_que_dans_le_job_de_signature(self):
        texte = (ICI.parent / "workflows/build.yml").read_text(encoding="utf-8")
        debut = texte.index("\n  signature:\n")
        job = texte[debut:texte.index("\n  sbom:\n")]
        self.assertEqual(texte.count("secrets.PARTAGE_KEYSTORE"), job.count("secrets.PARTAGE_KEYSTORE"))
        self.assertNotIn("gradle", "\n".join(l for l in job.lower().splitlines() if not l.strip().startswith("#")))


if __name__ == "__main__":
    unittest.main()
