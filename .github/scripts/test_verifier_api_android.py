#!/usr/bin/env python3
"""Tests de verifier-api-android.py (fonctions de Java trop récentes dans les moteurs)."""
import importlib.util
import os
import unittest

ICI = os.path.dirname(os.path.abspath(__file__))
spec = importlib.util.spec_from_file_location("vaa", os.path.join(ICI, "verifier-api-android.py"))
vaa = importlib.util.module_from_spec(spec)
spec.loader.exec_module(vaa)


class ApiAndroid(unittest.TestCase):
    def test_appels_trop_recents(self):
        for code in ("val n = it.readNBytes(head, 0, head.size)", "input.readAllBytes()", "a.transferTo(out)",
                     "java.net.URLEncoder.encode(s, Charsets.UTF_8)", "URLDecoder.decode(f(s), StandardCharsets.UTF_8)",
                     "URLEncoder.encode(s, UTF_8)", "URLEncoder.encode(\n    s,\n    charset,\n)", "a.transferTo(f(g(x)))",
                     "input.use(InputStream::readAllBytes)", "with(i) { readNBytes(3) }", "f.orTimeout(3, SECONDS)", "Files.readString(p)", "java.net.http.HttpClient.newHttpClient()"):
            with self.subTest(code):
                self.assertEqual(1, len(vaa.defauts(code)))

    def test_appels_permis(self):
        for code in ('URLEncoder.encode(s, "UTF-8")', "URLEncoder.encode(s, charset.name())", "a.transferTo(0, n, out)",
                     "URLEncoder.encode(s, StandardCharsets.UTF_8.name())", "s.toByteArray(Charsets.UTF_8)", "input.readBytes()",
                     'URLEncoder.encode(s, "UTF-8").toByteArray(Charsets.UTF_8)', 'URLEncoder.encode(String(b, Charsets.UTF_8), "UTF-8")'):
            with self.subTest(code):
                self.assertEqual([], vaa.defauts(code))

    def test_commentaires_ignores_et_ligne_exacte(self):
        code = '// x.readNBytes(1)\n/** a.orTimeout(1)\n * suite */\nval u = "http://a"; x.readNBytes(1)\n'
        self.assertEqual([4], [d[0] for d in vaa.defauts(code)])

    def test_le_depot_est_propre(self):
        self.assertEqual(0, vaa.main([]))


if __name__ == "__main__":
    unittest.main()
