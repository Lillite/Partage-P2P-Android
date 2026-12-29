#!/usr/bin/env python3
"""Chaque robot lancé sur les PR annule son exécution précédente d'une même PR (nouveau commit),
pour ne pas garder une machine de la file pour une tête périmée ; jamais hors PR."""
import os
import re
import unittest

WORKFLOWS = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "..", "workflows")


def declencheurs(texte: str) -> str:
    return texte[texte.index("\non:"):texte.index("\njobs:")]


class ConcurrencePr(unittest.TestCase):
    def test_chaque_robot_de_pr_annule_sa_tete_perimee(self):
        sans = []
        for nom in sorted(os.listdir(WORKFLOWS)):
            with open(os.path.join(WORKFLOWS, nom), encoding="utf-8") as fh:
                texte = fh.read()
            tete = declencheurs(texte)
            if not re.search(r"^  pull_request:", tete, re.M):
                continue
            annule = re.search(r"^  cancel-in-progress: (.+)$", tete, re.M)
            if annule is None or annule.group(1).strip() not in (
                "true", "${{ github.event_name == 'pull_request' }}"
            ):
                sans.append(nom)
        self.assertEqual(sans, [], "robots de PR sans annulation de l'exécution périmée")

    def test_l_annulation_ne_touche_jamais_une_execution_hors_pr(self):
        for nom in ("dependances.yml", "etiquettes.yml", "veille-dht-amorcage.yml", "releases.yml",
                    "mesures-sources.yml", "relais.yml"):
            with open(os.path.join(WORKFLOWS, nom), encoding="utf-8") as fh:
                tete = declencheurs(fh.read())
            self.assertIn("cancel-in-progress: ${{ github.event_name == 'pull_request' }}", tete, nom)

    def test_la_compilation_de_main_va_jusqu_a_sa_publication(self):
        # Choix du mainteneur (29 déc.) : une fusion sur main n'annule plus la compilation en cours,
        # qui publie la release ; seule une PR annule son exécution périmée.
        with open(os.path.join(WORKFLOWS, "build.yml"), encoding="utf-8") as fh:
            texte = fh.read()
        tete = declencheurs(texte)
        self.assertIn("cancel-in-progress: ${{ github.event_name == 'pull_request' }}", tete)
        # un seul groupe par branche : la plus récente des fusions en attente est gardée
        self.assertRegex(tete, r"group: build-\$\{\{ github\.ref \}\}")

    def test_une_execution_nocturne_n_est_jamais_annulee_par_un_envoi(self):
        # Les tests de chaque nuit sur main sont obligatoires : un envoi sur main ne doit pas les annuler.
        exposes = []
        for nom in sorted(os.listdir(WORKFLOWS)):
            with open(os.path.join(WORKFLOWS, nom), encoding="utf-8") as fh:
                tete = declencheurs(fh.read())
            if not (re.search(r"^  schedule:", tete, re.M) and re.search(r"^  push:", tete, re.M)):
                continue
            annule = re.search(r"^  cancel-in-progress: (.+)$", tete, re.M)
            groupe = re.search(r"^  group: (.+)$", tete, re.M)
            # « false » ou une annulation réservée aux PR ne touchent jamais une exécution nocturne
            sur = ("false", "${{ github.event_name == 'pull_request' }}")
            if annule and annule.group(1).strip() not in sur and groupe and not re.search(
                r"github\.event_name|github\.run_id", groupe.group(1)
            ):
                exposes.append(nom)
        self.assertEqual(exposes, [], "exécution nocturne annulable par un envoi sur main")


if __name__ == "__main__":
    unittest.main()
