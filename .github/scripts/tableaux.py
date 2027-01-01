#!/usr/bin/env python3
"""Tableaux publics de Partage P2P : interopérabilité, performances, compilations reproductibles.

Python standard seulement (aucune dépendance). Les données vivent dans la branche `tableaux`
(un dossier par tableau) ; ce script y ajoute une exécution, recalcule les badges et produit
les pages HTML (statiques, sans script ni ressource externe, SVG dessinés ici).

Sous-commandes :
  interop       --resultats DIR --donnees DIR [--versions F] [--execution URL] [--commit SHA] [--date ISO]
  performances  --donnees DIR [--mesures DIR] [--debits F] [--releases F] [--taille-r8 F]
                [--build N] [--commit SHA] [--execution URL] [--date ISO]
  reproductible --resultat F --donnees DIR [--execution URL] [--date ISO]
  site          --donnees DIR --sortie DIR [--depot owner/name]

Chaque sous-commande de mise à jour écrit un résumé Markdown sur la sortie standard et, s'il y a
une régression, son texte dans DONNEES/<tableau>/regression.txt (lu par signaler.sh) ; sinon ce
fichier est effacé. Le fichier regression.txt n'est jamais publié.
"""
from __future__ import annotations

import argparse
import csv
import datetime as dt
import html
import io
import json
import os
import pathlib
import re
import sys
import xml.etree.ElementTree as ET

# ---------------------------------------------------------------------------- commun

STATUTS = {
    # statut : (libellé FR, libellé EN, classe CSS, compte comme réussi)
    "reussi": ("Réussi", "Passed", "ok", True),
    "reussi_relance": ("Réussi après nouvel essai", "Passed on retry", "relance", True),
    "echec": ("Échec", "Failed", "echec", False),
    "ignore": ("Non testé", "Not run", "ignore", False),
    "na": ("Non applicable", "Not applicable", "na", False),
}
HISTO_MAX = 60  # nuits affichées dans la frise d'une case


def maintenant() -> str:
    return dt.datetime.now(dt.timezone.utc).replace(microsecond=0).isoformat()


def lire_jsonl(f: pathlib.Path) -> list[dict]:
    if not f.is_file():
        return []
    out = []
    for ligne in f.read_text(encoding="utf-8").splitlines():
        ligne = ligne.strip()
        if ligne:
            try:
                out.append(json.loads(ligne))
            except ValueError:
                continue  # une ligne abîmée ne fait pas perdre tout l'historique
    return out


def ajouter_jsonl(f: pathlib.Path, entree: dict) -> None:
    f.parent.mkdir(parents=True, exist_ok=True)
    with f.open("a", encoding="utf-8") as o:
        o.write(json.dumps(entree, ensure_ascii=False, sort_keys=True) + "\n")


def ecrire_json(f: pathlib.Path, data) -> None:
    f.parent.mkdir(parents=True, exist_ok=True)
    f.write_text(json.dumps(data, ensure_ascii=False, indent=2, sort_keys=True) + "\n", encoding="utf-8")


def badge(f: pathlib.Path, libelle: str, message: str, couleur: str) -> None:
    """Badge shields.io « endpoint » (https://shields.io/badges/endpoint-badge)."""
    ecrire_json(f, {"schemaVersion": 1, "label": libelle, "message": message, "color": couleur,
                    "cacheSeconds": 3600})


def regression(dossier: pathlib.Path, texte: str | None) -> None:
    f = dossier / "regression.txt"
    if texte:
        f.parent.mkdir(parents=True, exist_ok=True)
        f.write_text(texte.rstrip("\n") + "\n", encoding="utf-8")
    elif f.exists():
        f.unlink()


# ---------------------------------------------------------------------------- interopérabilité

# Clients des tests JUnit existants (eD2k, I2P) : classe de test -> (réseau, client)
CLASSES_CLIENTS = {
    "AmuleInteropTest": ("eD2k", "aMule"),
    "AmuleKadTest": ("eD2k", "aMule"),
    "AmuleQueueTest": ("eD2k", "aMule"),
    "AmuleSxTest": ("eD2k", "aMule"),
    "EmuleAiInteropTest": ("eD2k", "eMuleAI"),
    # même test, version de référence (interop.yml renomme la classe dans le rapport)
    "EmuleAiInteropTestReference": ("eD2k", "eMuleAI (référence)"),
    "I2psnarkInteropTest": ("I2P", "i2psnark"),
    "VuzeBiglyBtInteropTest": ("DHT Vuze", "BiglyBT"),
    "ChatBiglyBtInteropTest": ("Chat BiglyBT", "azmsgsync"),
    "ChatBiglyBtI2pInteropTest": ("Chat BiglyBT anonyme (I2P)", "azneti2phelper + azmsgsync"),
    "QbtApiInteropTest": ("API qBittorrent", "qbittorrent-api"),
    "TriblerInteropTest": ("Tribler", "Tribler"),
    "TunnelInteropTest": ("Tunnels Tribler", "py-ipv8"),
    "AnonymousDownloadTest": ("Tunnels Tribler", "py-ipv8"),
    "TunnelSearchTest": ("Tunnels Tribler", "Tribler"),
    "RemoteQbtInteropTest": ("Clients distants", "qBittorrent"),
    "RemoteTransmission40InteropTest": ("Clients distants", "Transmission 4.0"),
    "RemoteTransmissionInteropTest": ("Clients distants", "Transmission"),
}
# Méthode de test -> libellé lisible (une méthode inconnue garde son nom)
LIBELLES = {
    "hashesMatchAmule": "Empreintes MD4 et AICH identiques",
    "downloadsAMultiPartFileFromAmule": "Ils envoient, nous recevons (plusieurs parties)",
    "respectsDownloadLimit": "Limite de débit respectée",
    "downloadsFromAmuleObfuscated": "Nous recevons, connexion chiffrée",
    "repairsCorruptPartsWithAmuleAich": "Parties abîmées réparées par AICH",
    "amuleDownloadsFromUs": "Nous envoyons, ils reçoivent",
    "amuleDownloadsFromUsObfuscated": "Nous envoyons, chiffrement exigé",
    "directoryProfileThroughAmule": "Annuaire Partage P2P via Kad",
    "publishesFindsAndDownloadsThroughKad": "Publication, recherche et téléchargement Kad",
    "firewalledSourceThroughBuddy": "Source derrière pare-feu via buddy Kad",
    "waitsInAmuleQueueThenGetsTheFile": "File d'attente puis téléchargement",
    "exchangesSourcesWithAmule": "Échange de sources",
    "callsBackLowIdInQueue": "Rappel d'un ID bas en file d'attente",
    "importsAnAmulePartFile": "Reprise d'un .part d'aMule",
    "downloadsFromALowIdEmuleAiThroughRendezvousAndUtp": "ID bas : rendez-vous, uTP et téléchargement",
    "ourDhtAndI2psnarkTalk": "DHT I2P : échanges KRPC signés",
    "bothWays": "DHT Vuze : ping, table, écriture et lecture de pairs dans les deux sens",
    "aMessageGoesBothWaysWithBiglyBt": "Chat : un message signé dans chaque sens, même salon",
    "drivesTheRealClient": "Pilotage à distance : état, ajout, fichiers, démarrer et arrêter, limites, tortue, suppression",
    "qbittorrentApiDrivesOurApi": "API qBittorrent : connexion, ajout, lectures, actions, synchronisation, clé d'API",
    "searchBothWaysWithRealTribler": "Tribler : découverte, recherche dans les deux sens, signatures et santé",
    "circuitThroughRealTunnelNodes": "Tunnels : circuit construit par de vrais nœuds py-ipv8, données à travers la sortie",
    "searchesTriblerThroughACircuit": "Tunnels : recherche Content Discovery par un circuit, clé jetable, adresse de la sortie",
    "downloadsThroughRealTunnels": "Tunnels : téléchargement BitTorrent anonyme réel (1 relais), attente, reprise, retrait",
}


def lire_junit(dossier: pathlib.Path) -> list[dict]:
    """Cases tirées des rapports JUnit (TEST-*.xml) des classes connues.

    Le greffon test-retry écrit une entrée par essai : échec puis réussite = « réussi après nouvel
    essai » ; tous en échec = « échec »."""
    essais: dict[tuple[str, str], list[str]] = {}
    messages: dict[tuple[str, str], str] = {}
    durees: dict[tuple[str, str], float] = {}
    for f in sorted(dossier.rglob("*.xml")):
        try:
            racine = ET.parse(f).getroot()
        except (ET.ParseError, OSError):
            continue
        for tc in racine.iter("testcase"):
            classe = (tc.get("classname") or "").rsplit(".", 1)[-1]
            if classe not in CLASSES_CLIENTS:
                continue
            cle = (classe, tc.get("name") or "?")
            if tc.find("failure") is not None or tc.find("error") is not None:
                el = tc.find("failure") if tc.find("failure") is not None else tc.find("error")
                etat = "echec"
                messages[cle] = (el.get("message") or el.text or "").strip()[:500]
            elif tc.find("skipped") is not None:
                etat = "ignore"
                messages.setdefault(cle, (tc.find("skipped").get("message") or "").strip()[:500])
            else:
                etat = "reussi"
            essais.setdefault(cle, []).append(etat)
            try:
                durees[cle] = durees.get(cle, 0.0) + float(tc.get("time") or 0)
            except ValueError:
                pass
    cases = []
    for (classe, methode), etats in sorted(essais.items()):
        if "reussi" in etats:
            statut = "reussi" if all(e == "reussi" for e in etats) else "reussi_relance"
        elif "echec" in etats:
            statut = "echec"
        else:
            statut = "ignore"
        reseau, client = CLASSES_CLIENTS[classe]
        cases.append({
            "reseau": reseau, "client": client, "scenario": methode,
            "libelle": LIBELLES.get(methode, methode), "statut": statut,
            "message": "" if statut == "reussi" else nettoyer(messages.get((classe, methode), "")),
            "duree_s": round(durees.get((classe, methode), 0.0), 1), "essais": len(etats),
        })
    return cases


_IPV4 = re.compile(r"(?<![\d.])(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})(?![\d.])")
_IPV6 = re.compile(r"(?<![0-9A-Za-z:])[0-9A-Fa-f]{0,4}(?::[0-9A-Fa-f]{0,4}){2,7}(?![0-9A-Za-z:])")
_CLE32 = re.compile(r"(?<![0-9A-Za-z])[0-9a-fA-F]{32}(?![0-9A-Za-z])")


def nettoyer(texte: str) -> str:
    """Rien de réel dans un message publié (règle de confidentialité de docs/) : adresses IP
    autres que locales remplacées, suites de 32 chiffres hexadécimaux (passkeys) masquées."""
    def ip4(m):
        a = m.group(0)
        if a.startswith("127.") or a == "0.0.0.0":
            return a
        return "x.x.x.x" if all(int(g) <= 255 for g in m.groups()) else a
    texte = _IPV4.sub(ip4, texte or "")
    def ip6(m):
        a = m.group(0)
        # Une adresse IPv6 a « :: » ou au moins 5 groupes (une heure 08:42:39 n'en a que 3).
        if a in ("::", "::1") or ("::" not in a and a.count(":") < 4):
            return a
        return "x:x::x"
    texte = _IPV6.sub(ip6, texte)
    return _CLE32.sub("[masqué]", texte)


def lire_cases_json(dossier: pathlib.Path) -> list[dict]:
    """Cases écrites par ClientsExternesInteropTest (une par fichier *.case.json)."""
    cases = []
    for f in sorted(dossier.rglob("*.case.json")):
        try:
            c = json.loads(f.read_text(encoding="utf-8"))
        except (OSError, ValueError):
            continue
        if not isinstance(c, dict) or c.get("statut") not in STATUTS:
            continue
        c.setdefault("reseau", "BitTorrent")
        c.setdefault("libelle", c.get("scenario", "?"))
        c["message"] = nettoyer(str(c.get("message") or ""))
        cases.append(c)
    return cases


def cle_case(c: dict) -> str:
    return f"{c['reseau']}|{c['client']}|{c['scenario']}"


def interop(args) -> int:
    donnees = pathlib.Path(args.donnees) / "interop"
    resultats = pathlib.Path(args.resultats)
    cases = lire_junit(resultats) + lire_cases_json(resultats)
    versions = {}
    if args.versions:
        for f in args.versions:
            p = pathlib.Path(f)
            if p.is_file():
                try:
                    versions.update(json.loads(p.read_text(encoding="utf-8")))
                except ValueError:
                    pass
    # Une case de client BT apporte sa version ; les autres viennent du fichier de versions.
    for c in cases:
        if c.get("version"):
            versions.setdefault(c["client"], c["version"])
    historique = lire_jsonl(donnees / "historique.jsonl")
    precedent = {cle_case(c): c["statut"] for c in (historique[-1]["cases"] if historique else [])}
    # Régression : case réussie la veille en échec ce soir, ou job entier tombé sans résultat
    # (case « execution » écrite par interop.yml : ses vraies cases ont disparu).
    regressions = [c for c in cases if c["statut"] == "echec"
                   and (precedent.get(cle_case(c)) in ("reussi", "reussi_relance") or c.get("scenario") in ("execution", "preparation"))]
    entree = {
        "date": args.date or maintenant(), "commit": args.commit or "", "execution": args.execution or "",
        "versions": versions, "cases": cases,
    }
    testees = [c for c in cases if c["statut"] in ("reussi", "reussi_relance", "echec")]
    ok = [c for c in testees if STATUTS[c["statut"]][3]]
    print("## Interopérabilité\n")
    print(f"{len(ok)} cases réussies sur {len(testees)} testées ({len(cases)} au total).\n")
    print("| Réseau | Client | Version | Scénario | Résultat | Détail |")
    print("|---|---|---|---|---|---|")
    for c in cases:
        detail = (c.get("message") or "").replace("|", "/").replace("\n", " ")[:160]
        if c.get("debit_mo_s"):
            detail = f"{c['debit_mo_s']:.1f} Mo/s " + detail
        print(f"| {c['reseau']} | {c['client']} | {versions.get(c['client'], '')} | {c['libelle']} | {STATUTS[c['statut']][0]} | {detail} |")
    if regressions:
        print("\n**Régressions depuis la dernière exécution :** " + ", ".join(f"{c['client']} / {c['libelle']}" for c in regressions))
    if not cases:
        print("\nAucune case : aucun résultat trouvé (rien n'est ajouté à l'historique).")
        return 0
    if args.ecrire:
        ajouter_jsonl(donnees / "historique.jsonl", entree)
        ecrire_json(donnees / "derniers.json", entree)
        couleur = "brightgreen" if testees and len(ok) == len(testees) else ("yellow" if len(ok) >= 0.8 * max(1, len(testees)) else "red")
        # Une case sautée (Docker ou image absente) n'est pas une réussite : le badge ne reste pas vert.
        ignorees = [c for c in cases if c["statut"] == "ignore"]
        if ignorees and couleur == "brightgreen":
            couleur = "yellow"
        message = f"{len(ok)}/{len(testees)}" + (f" ({len(ignorees)} non testée{'s' if len(ignorees) > 1 else ''})" if ignorees else "")
        badge(donnees / "badge.json", "interopérabilité", message, couleur)
        regression(donnees, "\n".join(
            f"- {c['reseau']} / {c['client']} {versions.get(c['client'], '')} : {c['libelle']} — {c.get('message', '')[:300]}"
            for c in regressions) if regressions else None)
    return 0


# ---------------------------------------------------------------------------- performances

# Mesures Macrobenchmark suivies (plus petit = mieux) ; mêmes clés que comparer-mesures.py.
MESURES = {
    "timeToInitialDisplayMs": ("Démarrage : premier affichage", "Startup: first frame", "ms"),
    "timeToFullDisplayMs": ("Démarrage : affichage complet", "Startup: fully drawn", "ms"),
    "frameDurationCpuMs": ("Durée d'une image (P50)", "Frame duration (P50)", "ms"),
    "frameOverrunMs": ("Retard des images (P50)", "Frame overrun (P50)", "ms"),
    "memoryHeapSizeMaxKb": ("Mémoire Java max", "Java heap max", "Ko"),
    "memoryHeapSizeLastKb": ("Mémoire Java finale", "Java heap last", "Ko"),
    "memoryRssAnonMaxKb": ("Mémoire totale max", "Total memory max", "Ko"),
    "memoryRssAnonLastKb": ("Mémoire totale finale", "Total memory last", "Ko"),
    # Changement d'onglet, du toucher à la page affichée (cahier PF-C12)
    "Partage.ongletMaxMs": ("Changement d'onglet, le plus lent", "Tab switch, slowest", "ms"),
    "Partage.ongletAverageMs": ("Changement d'onglet, moyenne", "Tab switch, average", "ms"),
}
# Débits écrits par PerformanceTest (plus grand = mieux)
DEBITS = {
    "tcp_pread_mbit_s": ("Débit BitTorrent TCP (pread)", "BitTorrent TCP throughput (pread)", "Mbit/s"),
    "tcp_posix_mbit_s": ("Débit BitTorrent TCP (mono-fil)", "BitTorrent TCP throughput (single thread)", "Mbit/s"),
    "utp_mbit_s": ("Débit BitTorrent uTP (médiane)", "BitTorrent uTP throughput (median)", "Mbit/s"),
    "verification_pread_mo_s": ("Vérification des pièces (pread)", "Piece check (pread)", "Mo/s"),
    "verification_1fil_mo_s": ("Vérification, 1 fil", "Piece check, 1 thread", "Mo/s"),
    "verification_auto_mo_s": ("Vérification, fils automatiques", "Piece check, automatic threads", "Mo/s"),
}
# Cahier CX, ligne CX-26 : connexion et démarrage des réseaux, mesurés par les tests du cahier
# (core, search, net-ed2k, net-bittorrent) dans le même fichier que les débits. Plus petit = meilleur.
CONNEXION = {
    "cx_ports_memoire_ms": ("Port ouvert sur une box UPnP connue (CX-9)", "Port opened on a known UPnP box (CX-9)", "ms"),
    "cx_ports_ensemble_ms": ("3 ports ouverts ensemble (CX-10)", "3 ports opened together (CX-10)", "ms"),
    "cx_id_haute_ms": ("ID haute eMule dès la 1re connexion (CX-7)", "eMule high ID from the first login (CX-7)", "ms"),
    "cx_box_redemarree_ms": ("Ports rouverts après un redémarrage de la box (CX-32)", "Ports reopened after a router restart (CX-32)", "ms"),
    "cx_happy_eyeballs_ms": ("Réponse malgré une adresse muette (CX-18)", "Answer despite a silent address (CX-18)", "ms"),
    "cx_filtre_ip_ms": ("Filtre IP eMule chargé (CX-29)", "eMule IP filter loaded (CX-29)", "ms"),
    "cx_kad_contacts_morts_ms": ("Kad rejoint avec des contacts morts (CX-13)", "Kad joined with dead contacts (CX-13)", "ms"),
    "cx_serveur_premier_ms": ("1re connexion serveur eMule (CX-14)", "First eMule server login (CX-14)", "ms"),
    "cx_rang_source_rapide": ("Place de la source rapide dans les demandes (CX-24)", "Place of the fast source among requests (CX-24)", "e"),
    "cx_premier_octet_bt_ms": ("1res données BitTorrent malgré des pairs morts (CX-30)", "First BitTorrent data despite dead peers (CX-30)", "ms"),
    "cx_pairs_retenus_ms": ("1res données par un pair retenu (CX-23)", "First data from a remembered peer (CX-23)", "ms"),
}
# Cahier de vitesse, lignes VT-M1 à VT-M4 : bancs avec de faux essaims (BancVitesseTest), comparés aussi
# à config/vitesse.txt par le test lui-même, qui refuse une baisse. Mio/s : plus grand = mieux ;
# secondes et pourcentage : plus petit = mieux.
VITESSE = {
    "vt_bt_lointaine_mio_s": ("BitTorrent, une source rapide mais lointaine", "BitTorrent, one fast but far seeder", "Mio/s"),
    "vt_bt_lointaine_moyenne_mio_s": ("BitTorrent, une source lointaine, fichier entier", "BitTorrent, one far seeder, whole file", "Mio/s"),
    "vt_bt_essaim_mio_s": ("BitTorrent, 400 sources", "BitTorrent, 400 seeders", "Mio/s"),
    "vt_bt_essaim_moyenne_mio_s": ("BitTorrent, 400 sources, fichier entier", "BitTorrent, 400 seeders, whole file", "Mio/s"),
    "vt_bt_essaim_montee_s": ("BitTorrent, 400 sources, temps pour atteindre 90 % du débit", "BitTorrent, 400 seeders, time to 90% of the speed", "s"),
    "vt_bt_muets_mio_s": ("BitTorrent, 400 sources et 1 000 pairs muets", "BitTorrent, 400 seeders and 1,000 silent peers", "Mio/s"),
    "vt_bt_muets_moyenne_mio_s": ("BitTorrent, pairs muets, fichier entier", "BitTorrent, silent peers, whole file", "Mio/s"),
    "vt_bt_muets_montee_s": ("BitTorrent, pairs muets, temps pour atteindre 90 % du débit", "BitTorrent, silent peers, time to 90% of the speed", "s"),
    "vt_bt_melange_mio_s": ("BitTorrent, sources lentes et rapides mêlées", "BitTorrent, slow and fast seeders together", "Mio/s"),
    "vt_bt_melange_moyenne_mio_s": ("BitTorrent, sources mêlées, fichier entier", "BitTorrent, mixed seeders, whole file", "Mio/s"),
    "vt_bt_melange_en_trop_pct": ("BitTorrent, sources mêlées, données reçues en trop", "BitTorrent, mixed seeders, data received twice", "%"),
    "vt_bt_perte_mio_s": ("BitTorrent, liaisons qui perdent des paquets", "BitTorrent, links losing packets", "Mio/s"),
    "vt_bt_perte_moyenne_mio_s": ("BitTorrent, pertes, fichier entier", "BitTorrent, losses, whole file", "Mio/s"),
    "vt_bt_mobiles_mio_s": ("BitTorrent, sources sur téléphone, coupées souvent", "BitTorrent, seeders on phones, often cut", "Mio/s"),
    "vt_bt_mobiles_moyenne_mio_s": ("BitTorrent, sources sur téléphone, fichier entier", "BitTorrent, seeders on phones, whole file", "Mio/s"),
    "vt_bt_utp_perte_moyenne_mio_s": ("BitTorrent en uTP avec pertes, fichier entier", "BitTorrent over uTP with losses, whole file", "Mio/s"),
    "vt_bt_chiffre_part_du_clair": ("BitTorrent chiffré, part du débit en clair", "BitTorrent encrypted, part of the plain speed", "% du clair"),
    "vt_ed2k_lointaine_moyenne_mio_s": ("eMule, une source rapide mais lointaine", "eMule, one fast but far source", "Mio/s"),
    "vt_ed2k_rapides_moyenne_mio_s": ("eMule, 20 sources sans limite", "eMule, 20 unlimited sources", "Mio/s"),
    "vt_ed2k_petits_tampons_moyenne_mio_s": ("eMule, tampons de 4 Mio", "eMule, 4 MiB buffers", "Mio/s"),
    "vt_ed2k_egales_moyenne_mio_s": ("eMule, 40 sources égales", "eMule, 40 equal sources", "Mio/s"),
    "vt_ed2k_egales_en_double_pct": ("eMule, sources égales, blocs reçus en double", "eMule, equal sources, blocks received twice", "%"),
    "vt_ed2k_melange_moyenne_mio_s": ("eMule, 50 sources lentes et rapides mêlées", "eMule, 50 slow and fast sources together", "Mio/s"),
    "vt_ed2k_melange_en_double_pct": ("eMule, sources mêlées, blocs reçus en double", "eMule, mixed sources, blocks received twice", "%"),
    "vt_ed2k_compresse_moyenne_mio_s": ("eMule, blocs compressés", "eMule, compressed blocks", "Mio/s"),
}
SEUIL = 0.25


def sens(cle: str) -> int:
    """+1 si une valeur plus grande est meilleure, -1 sinon."""
    return 1 if cle in DEBITS or VITESSE.get(cle, ("", "", ""))[2] in ("Mio/s", "% du clair") else -1


def seuil(cle: str) -> float:
    """Écart signalé d'une version à l'autre : 25 %, ou la marge de config/vitesse.txt si elle est plus large."""
    for ligne in (pathlib.Path(__file__).resolve().parents[2] / "config/vitesse.txt").read_text(encoding="utf-8").splitlines() if cle in VITESSE else []:
        champs = [c.strip() for c in ligne.split("|")]
        if champs[0] == cle:
            return max(SEUIL, float(champs[3]) / 100)
    return SEUIL


def lire_macrobenchmark(dossier: pathlib.Path) -> dict[str, float]:
    valeurs: dict[str, float] = {}
    for f in sorted(dossier.glob("*.json")):
        try:
            data = json.loads(f.read_text(encoding="utf-8"))
        except (OSError, ValueError):
            continue
        for b in data.get("benchmarks", []):
            nom = b.get("name", "?")
            for m, v in (b.get("metrics") or {}).items():
                if m in MESURES and "median" in v:
                    valeurs[f"{nom}.{m}"] = float(v["median"])
            for m, v in (b.get("sampledMetrics") or {}).items():
                if m in MESURES and "P50" in v:
                    valeurs[f"{nom}.{m}"] = float(v["P50"])
    return valeurs


ABI_RE = re.compile(r"-(arm64-v8a|armeabi-v7a|x86_64|universal)\.apk$")
# PF-A15 : depuis la bascule, les noms habituels sont la version optimisée publiée, et l'APK de
# débogage est publié à côté en « -debug.apk » : sa taille reste suivie, à part.
ABI_DEBUG_RE = re.compile(r"-(arm64-v8a|armeabi-v7a|x86_64|universal)-debug\.apk$")
BUILD_RE = re.compile(r"build\.0*(\d+)")


def tailles_releases(releases: list[dict]) -> dict[int, dict]:
    """Taille de chaque APK publié, par numéro de build (toutes les releases déjà publiées)."""
    out: dict[int, dict] = {}
    for r in releases:
        m = BUILD_RE.search(r.get("tag_name") or "")
        if not m:
            continue
        build = int(m.group(1))
        tailles = {}
        for a in r.get("assets") or []:
            nom = a.get("name") or ""
            abi = ABI_RE.search(nom)
            abi_debug = ABI_DEBUG_RE.search(nom)
            if abi_debug and nom.startswith("PartageP2P-"):
                tailles[f"apk_debug_{abi_debug.group(1)}_octets"] = int(a.get("size") or 0)
            elif abi and nom.startswith("PartageP2P-"):
                tailles[f"apk_{abi.group(1)}_octets"] = int(a.get("size") or 0)
            elif nom.startswith("ExtensionRAR-") and nom.endswith(".apk"):
                tailles["apk_extension_rar_octets"] = int(a.get("size") or 0)
            elif nom.startswith("ExtensionPython-") and nom.endswith(".apk"):
                tailles["apk_extension_python_octets"] = int(a.get("size") or 0)
        if tailles:
            out[build] = {"build": build, "date": r.get("published_at") or "", "tag": r.get("tag_name"),
                          "commit": r.get("target_commitish") or "", "valeurs": tailles}
    return out


def libelle_mesure(cle: str) -> tuple[str, str, str]:
    if cle in DEBITS:
        return DEBITS[cle]
    if cle in CONNEXION:
        return CONNEXION[cle]
    if cle in VITESSE:
        return VITESSE[cle]
    if cle.startswith("apk_"):
        quoi = cle[4:].replace("_octets", "")
        noms = {"arm64-v8a": "arm64-v8a (téléphones récents)", "armeabi-v7a": "armeabi-v7a", "x86_64": "x86_64",
                "universal": "universel", "extension_rar": "extension RAR", "extension_python": "extension Python", "r8_arm64-v8a": "optimisé R8, arm64-v8a"}
        n = noms.get(quoi.removeprefix("debug_"), quoi)
        if quoi.startswith("debug_"):
            return (f"Taille de l'APK de débogage {n}", f"Debug APK size {n.replace('universel', 'universal')}", "Mo")
        return (f"Taille de l'APK {n}", f"APK size {n.replace('universel', 'universal').replace('optimisé', 'optimized')}", "Mo")
    nom, _, m = cle.partition(".")
    fr, en, unite = MESURES.get(m, (m, m, ""))
    # etalonMachine (PF-H7) : vitesse de la machine de mesure, pas une mesure de l'appli.
    test = {"demarrageSansProfil": " sans profil", "demarrageAvecProfil": " avec profil",
            "etalonMachine": ", étalon de la machine (Réglages d'Android)"}.get(nom, f" ({nom})" if nom else "")
    test_en = {"demarrageSansProfil": " without profile", "demarrageAvecProfil": " with profile",
               "etalonMachine": ", machine reference (Android Settings)"}.get(nom, f" ({nom})" if nom else "")
    return fr + test, en + test_en, unite


def performances(args) -> int:
    donnees = pathlib.Path(args.donnees) / "performances"
    historique = lire_jsonl(donnees / "historique.jsonl")
    valeurs: dict[str, float] = {}
    if args.mesures and pathlib.Path(args.mesures).is_dir():
        valeurs.update(lire_macrobenchmark(pathlib.Path(args.mesures)))
    if args.debits and pathlib.Path(args.debits).is_file():
        try:
            for k, v in json.loads(pathlib.Path(args.debits).read_text(encoding="utf-8")).items():
                if (k in DEBITS or k in CONNEXION or k in VITESSE) and isinstance(v, (int, float)):
                    valeurs[k] = float(v)
        except ValueError:
            pass
    if args.taille_r8:  # nombre d'octets, ou chemin de l'APK optimisé
        if args.taille_r8.isdigit() and int(args.taille_r8) > 0:
            valeurs["apk_r8_arm64-v8a_octets"] = float(args.taille_r8)
        elif pathlib.Path(args.taille_r8).is_file():
            valeurs["apk_r8_arm64-v8a_octets"] = float(pathlib.Path(args.taille_r8).stat().st_size)
    # Tailles publiées : rattachées à leur build (et historique rempli pour les anciens builds).
    nouvelles = []
    if args.releases and pathlib.Path(args.releases).is_file():
        try:
            rel = json.loads(pathlib.Path(args.releases).read_text(encoding="utf-8"))
        except ValueError:
            rel = []
        connus = {(e.get("build"), k) for e in historique for k in e.get("valeurs", {})}
        for build, e in sorted(tailles_releases(rel if isinstance(rel, list) else []).items()):
            manque = {k: v for k, v in e["valeurs"].items() if (build, k) not in connus}
            if not manque:
                continue
            if args.build and build == int(args.build):
                valeurs.update(manque)  # même build : une seule ligne
            else:
                nouvelles.append({"build": build, "date": e["date"], "commit": e["commit"], "tag": e["tag"],
                                  "execution": "", "valeurs": manque, "source": "releases"})
    # Dernière valeur connue de chaque mesure, pour l'écart.
    derniere: dict[str, float] = {}
    for e in historique:
        derniere.update(e.get("valeurs", {}))
    print("## Performances\n")
    print("| Mesure | Cette version | Précédente | Écart |")
    print("|---|---:|---:|---:|")
    degradees = []
    for k, v in sorted(valeurs.items()):
        fr, _, unite = libelle_mesure(k)
        ref = derniere.get(k)
        ecart = ""
        if ref:
            r = (v - ref) / ref
            ecart = f"{r:+.0%}"
            if sens(k) * r < -seuil(k):
                ecart += " (dégradé)"
                degradees.append(f"- {fr} : {afficher(k, ref)} → {afficher(k, v)} ({r:+.0%})")
        print(f"| {fr} | {afficher(k, v)} | {afficher(k, ref) if ref is not None else '–'} | {ecart} |")
    if nouvelles:
        print(f"\n{len(nouvelles)} anciennes versions ajoutées à l'historique (tailles lues dans les Releases).")
    if args.ecrire:
        for e in nouvelles:
            ajouter_jsonl(donnees / "historique.jsonl", e)
        if valeurs:
            entree = {"build": int(args.build) if args.build else None, "date": args.date or maintenant(),
                      "commit": args.commit or "", "execution": args.execution or "", "valeurs": valeurs,
                      "source": "ci", "degrade": bool(degradees)}
            ajouter_jsonl(donnees / "historique.jsonl", entree)
        tout = lire_jsonl(donnees / "historique.jsonl")
        ecrire_json(donnees / "derniers.json", dernieres_valeurs(tout))
        badges_performances(donnees, tout)
        regression(donnees, "\n".join(degradees) if degradees else None)
    return 0


def afficher(cle: str, v: float | None) -> str:
    if v is None:
        return "–"
    if cle.startswith("apk_"):
        return f"{v / 1e6:.1f} Mo"
    if cle.endswith("Kb"):
        return f"{v / 1024:.1f} Mo"
    unite = libelle_mesure(cle)[2]
    if unite == "e":  # une place : 1re, 2e, 13e
        return "1re" if round(v) == 1 else f"{v:.0f}e"
    return f"{v:.0f} {unite}" if v >= 100 else f"{v:.1f} {unite}"


def dernieres_valeurs(tout: list[dict]) -> dict:
    out: dict[str, dict] = {}
    for e in sorted(tout, key=lambda e: (e.get("build") or 0, e.get("date") or "")):
        for k, v in e.get("valeurs", {}).items():
            out[k] = {"valeur": v, "build": e.get("build"), "date": e.get("date"), "commit": e.get("commit")}
    return out


def badges_performances(donnees: pathlib.Path, tout: list[dict]) -> None:
    d = dernieres_valeurs(tout)
    dem = d.get("demarrageAvecProfil.timeToInitialDisplayMs") or d.get("demarrageSansProfil.timeToInitialDisplayMs")
    if dem:
        badge(donnees / "badge-demarrage.json", "démarrage (émulateur)", f"{dem['valeur']:.0f} ms", "blue")
    apk = d.get("apk_arm64-v8a_octets")
    if apk:
        badge(donnees / "badge-taille.json", "APK arm64", f"{apk['valeur'] / 1e6:.1f} Mo", "blue")


# ---------------------------------------------------------------------------- reproductible

def reproductible(args) -> int:
    donnees = pathlib.Path(args.donnees) / "reproductible"
    try:
        r = json.loads(pathlib.Path(args.resultat).read_text(encoding="utf-8"))
    except (OSError, ValueError) as e:
        print(f"Résultat illisible : {e}", file=sys.stderr)
        return 1
    fichiers = r.get("fichiers") or []
    identiques = [f for f in fichiers if f.get("identique")]
    ok = bool(fichiers) and len(identiques) == len(fichiers)
    entree = {"date": args.date or maintenant(), "tag": r.get("tag", ""), "build": r.get("build"),
              "commit": r.get("commit", ""), "execution": args.execution or "", "mode": r.get("mode", "release"),
              "reproductible": ok, "fichiers": fichiers}
    print("## Compilation reproductible\n")
    print(f"{r.get('tag') or r.get('mode')} : {'REPRODUCTIBLE' if ok else 'NON REPRODUCTIBLE'} "
          f"({len(identiques)}/{len(fichiers)} fichiers identiques)\n")
    print("| Fichier | Identique | Détail |")
    print("|---|---|---|")
    for f in fichiers:
        print(f"| {f.get('nom')} | {'oui' if f.get('identique') else 'non'} | {(f.get('detail') or '')[:200].replace('|', '/')} |")
    if args.ecrire:
        ajouter_jsonl(donnees / "historique.jsonl", entree)
        if entree["mode"] == "release":
            ecrire_json(donnees / "derniers.json", entree)
            badge(donnees / "badge.json", "reproductible", f"oui ({entree['tag']})" if ok else f"non ({entree['tag']})",
                  "brightgreen" if ok else "red")
        regression(donnees, None if ok else f"{entree['tag'] or entree['mode']} : "
                   + ", ".join(f.get("nom", "?") for f in fichiers if not f.get("identique")))
    return 0 if ok or not args.strict else 2


# ---------------------------------------------------------------------------- pages HTML

CSS = """
:root{color-scheme:light dark;--fond:#f9f9f9;--surface:#fff;--encre:#191919;--encre2:#666;--grille:#e7e7e7;
--axe:#c2c2c2;--s1:#257de0;--s2:#f47230;--ok:#0aac23;--relance:#fbb315;--echec:#dc3c3d;--neutre:#c2c2c2;--bord:rgba(11,11,11,.1)}
@media (prefers-color-scheme:dark){:root{--fond:#0b0b0b;--surface:#191919;--encre:#efefef;--encre2:#9c9c9c;
--grille:#303030;--axe:#474747;--s1:#338ced;--s2:#e76624;--neutre:#474747;--bord:rgba(255,255,255,.1)}}
*{box-sizing:border-box}body{margin:0;background:var(--fond);color:var(--encre);font:15px/1.5 system-ui,-apple-system,"Segoe UI",Roboto,sans-serif}
main{max-width:1100px;margin:0 auto;padding:16px}h1{font-size:1.5rem;margin:.5rem 0}h2{font-size:1.15rem;margin:1.5rem 0 .5rem}
.en{color:var(--encre2);font-weight:normal}p,li{color:var(--encre)}.note{color:var(--encre2);font-size:.9rem}
a{color:var(--s1)}.carte{background:var(--surface);border:1px solid var(--bord);border-radius:8px;padding:12px;margin:12px 0;overflow-x:auto}
table{border-collapse:collapse;width:100%;font-size:.9rem}th,td{text-align:left;padding:6px 8px;border-bottom:1px solid var(--grille);vertical-align:top}
th{color:var(--encre2);font-weight:600}.etat{display:inline-block;border-radius:4px;padding:1px 6px;font-weight:600;font-size:.8rem;white-space:nowrap}
.ok{background:var(--ok);color:#fff}.relance{background:var(--relance);color:#0b0b0b}.echec{background:var(--echec);color:#fff}
.ignore,.na{background:var(--neutre);color:var(--encre)}.frise{display:flex;gap:2px;flex-wrap:wrap;margin-top:4px}
.frise span{width:8px;height:14px;border-radius:2px}.grille{display:grid;grid-template-columns:repeat(auto-fill,minmax(320px,1fr));gap:12px}
svg text{fill:var(--encre2);font:11px system-ui,sans-serif}svg .valeur{fill:var(--encre);font-weight:600}
nav a{margin-right:12px}code{font-size:.85em}details summary{cursor:pointer;color:var(--encre2)}
"""


def page(titre: str, titre_en: str, corps: str, racine: str = "") -> str:
    return (f"<!DOCTYPE html>\n<html lang=\"fr\"><head><meta charset=\"utf-8\">"
            f"<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">"
            f"<title>{html.escape(titre)} · Partage P2P</title><style>{CSS}</style></head><body><main>"
            f"<nav><a href=\"{racine}index.html\">Accueil / Home</a><a href=\"{racine}interop/index.html\">Interopérabilité</a>"
            f"<a href=\"{racine}performances/index.html\">Performances</a><a href=\"{racine}reproductible/index.html\">Reproductible</a></nav>"
            f"<h1>{html.escape(titre)} <span class=\"en\">/ {html.escape(titre_en)}</span></h1>{corps}"
            f"<p class=\"note\">Page produite automatiquement par les robots du dépôt (<code>.github/scripts/tableaux.py</code>). "
            f"Generated automatically by the repository's CI.</p></main></body></html>\n")


def etat_html(statut: str) -> str:
    fr, en, cls, _ = STATUTS.get(statut, STATUTS["ignore"])
    return f"<span class=\"etat {cls}\" title=\"{html.escape(en)}\">{html.escape(fr)}</span>"


def site_interop(donnees: pathlib.Path, sortie: pathlib.Path) -> str:
    historique = lire_jsonl(donnees / "interop" / "historique.jsonl")
    if not historique:
        corps = "<p>Pas encore de résultat. <span class=\"en\">No result yet.</span></p>"
        (sortie / "interop").mkdir(parents=True, exist_ok=True)
        (sortie / "interop" / "index.html").write_text(page("Interopérabilité", "Interoperability", corps, "../"), encoding="utf-8")
        return "Pas encore de résultat."
    dernier = historique[-1]
    frises: dict[str, list[str]] = {}
    for e in historique[-HISTO_MAX:]:
        for c in e.get("cases", []):
            frises.setdefault(cle_case(c), []).append(c["statut"])
    testees = [c for c in dernier["cases"] if c["statut"] in ("reussi", "reussi_relance", "echec")]
    ok = [c for c in testees if STATUTS[c["statut"]][3]]
    lien = f" · <a href=\"{html.escape(dernier['execution'])}\">exécution / run</a>" if dernier.get("execution") else ""
    corps = [f"<p><strong>{len(ok)} / {len(testees)}</strong> cases réussies cette nuit "
             f"<span class=\"en\">cells passed tonight</span> — {html.escape(dernier.get('date', ''))}"
             f" · commit <code>{html.escape((dernier.get('commit') or '')[:10])}</code>{lien}</p>",
             "<p class=\"note\">Chaque nuit, Partage P2P échange de vrais fichiers avec les vrais clients ci-dessous, "
             "sur la machine de la CI (aucun réseau extérieur). Every night Partage P2P exchanges real files with the real "
             "clients below, on the CI machine (no outside network). Légende / legend : "
             + " ".join(etat_html(s) for s in STATUTS) + "</p>"]
    corps.append(svg_reussite(historique))  # cahier SI-30 : la réussite nuit par nuit
    md = [f"# Interopérabilité\n\n{len(ok)}/{len(testees)} cases réussies ({dernier.get('date', '')}).\n"]
    for reseau in sorted({c["reseau"] for c in dernier["cases"]}):
        corps.append(f"<h2>{html.escape(reseau)}</h2>")
        # Matrice : une ligne par client, une colonne par scénario.
        du_reseau = [c for c in dernier["cases"] if c["reseau"] == reseau]
        scenarios = list(dict.fromkeys(c["scenario"] for c in du_reseau))
        libelles = {c["scenario"]: c["libelle"] for c in du_reseau}
        tete = "".join(f"<th scope=\"col\">{html.escape(libelles[s])}</th>" for s in scenarios)
        rangs = []
        for client in sorted({c["client"] for c in du_reseau}):
            par = {c["scenario"]: c for c in du_reseau if c["client"] == client}
            cellules = "".join(
                f"<td title=\"{html.escape(par[s].get('message') or '')}\">{etat_html(par[s]['statut'])}</td>" if s in par else "<td>–</td>"
                for s in scenarios)
            version = html.escape(str(dernier.get("versions", {}).get(client, "")))
            rangs.append(f"<tr><th scope=\"row\">{html.escape(client)} <span class=\"en\">{version}</span></th>{cellules}</tr>")
        corps.append(f"<div class=\"carte\"><table class=\"matrice\"><caption class=\"note\">Matrice {html.escape(reseau)} : clients × scénarios "
                     f"/ clients × scenarios</caption><thead><tr><th scope=\"col\">Client</th>{tete}</tr></thead>"
                     f"<tbody>{''.join(rangs)}</tbody></table></div>")
        md.append(f"\n## {reseau}\n\n| Client | Version | Scénario | Résultat |\n|---|---|---|---|")
        for client in sorted({c["client"] for c in dernier["cases"] if c["reseau"] == reseau}):
            version = dernier.get("versions", {}).get(client, "")
            lignes = []
            for c in [c for c in dernier["cases"] if c["reseau"] == reseau and c["client"] == client]:
                frise = "".join(f"<span class=\"{STATUTS[s][2]}\" title=\"{html.escape(STATUTS[s][0])}\"></span>"
                                for s in frises.get(cle_case(c), []))
                detail = html.escape(c.get("message") or "")
                if c.get("debit_mo_s"):
                    detail = f"{c['debit_mo_s']:.1f} Mo/s " + detail
                lignes.append(f"<tr><td>{html.escape(c['libelle'])}</td><td>{etat_html(c['statut'])}</td>"
                              f"<td>{detail}</td><td><div class=\"frise\" role=\"img\" aria-label=\"historique\">{frise}</div></td></tr>")
                md.append(f"| {client} | {version} | {c['libelle']} | {STATUTS[c['statut']][0]} |")
            corps.append(f"<div class=\"carte\"><h3>{html.escape(client)} <span class=\"en\">{html.escape(str(version))}</span></h3>"
                         f"<table><thead><tr><th scope=\"col\">Scénario / scenario</th><th scope=\"col\">Cette nuit / tonight</th>"
                         f"<th scope=\"col\">Détail</th><th scope=\"col\">{HISTO_MAX} dernières nuits / last nights</th></tr></thead>"
                         f"<tbody>{''.join(lignes)}</tbody></table></div>")
    corps.append("<p><a href=\"historique.jsonl\">Historique complet (JSONL)</a> · <a href=\"derniers.json\">derniers résultats (JSON)</a></p>")
    (sortie / "interop").mkdir(parents=True, exist_ok=True)
    (sortie / "interop" / "index.html").write_text(page("Interopérabilité", "Interoperability", "".join(corps), "../"), encoding="utf-8")
    return "\n".join(md) + "\n"


def reussite_par_nuit(historique: list[dict]) -> list[tuple[str, float, int, int]]:
    """Cahier SI-30 : (date, % de cases réussies, réussies, testées) pour chaque nuit qui a testé."""
    out = []
    for e in historique:
        testees = [c for c in e.get("cases", []) if c.get("statut") in ("reussi", "reussi_relance", "echec")]
        if testees:
            ok = sum(1 for c in testees if STATUTS[c["statut"]][3])
            out.append(((e.get("date") or "")[:10], 100.0 * ok / len(testees), ok, len(testees)))
    return out


def svg_reussite(historique: list[dict], larg: int = 720, haut: int = 200) -> str:
    """Courbe du pourcentage de cases réussies, nuit par nuit (0 à 100 %), avec son tableau."""
    pts = reussite_par_nuit(historique)
    if not pts:
        return ""
    g, d, h, b = 44, 16, 12, 26
    n = len(pts)
    X = (lambda i: g + i / (n - 1) * (larg - g - d)) if n > 1 else (lambda i: (g + larg - d) / 2)
    Y = lambda y: h + (1 - y / 100) * (haut - h - b)
    out = [f"<div class=\"carte\"><h2>Réussite nuit par nuit <span class=\"en\">/ pass rate night by night</span></h2>"
           f"<svg viewBox=\"0 0 {larg} {haut}\" width=\"100%\" role=\"img\" aria-label=\"Pourcentage de cases réussies par nuit\">"]
    for v in (0, 50, 100):
        out.append(f"<line x1=\"{g}\" x2=\"{larg - d}\" y1=\"{Y(v):.1f}\" y2=\"{Y(v):.1f}\" stroke=\"var(--grille)\"/>"
                   f"<text x=\"{g - 4}\" y=\"{Y(v) + 4:.1f}\" text-anchor=\"end\">{v} %</text>")
    out.append(f"<text x=\"{g}\" y=\"{haut - 6}\">{html.escape(pts[0][0])}</text>"
               f"<text x=\"{larg - d}\" y=\"{haut - 6}\" text-anchor=\"end\">{html.escape(pts[-1][0])}</text>")
    if n > 1:
        chemin = " ".join(f"{'M' if i == 0 else 'L'}{X(i):.1f},{Y(p[1]):.1f}" for i, p in enumerate(pts))
        out.append(f"<path d=\"{chemin}\" fill=\"none\" stroke=\"var(--s1)\" stroke-width=\"2\" stroke-linejoin=\"round\"/>")
    for i, (date, pct, ok, tot) in enumerate(pts):
        out.append(f"<circle cx=\"{X(i):.1f}\" cy=\"{Y(pct):.1f}\" r=\"3.5\" fill=\"var(--s1)\" stroke=\"var(--surface)\" stroke-width=\"1.5\">"
                   f"<title>{html.escape(date)} : {ok}/{tot} ({pct:.0f} %)</title></circle>")
    out.append(f"<text x=\"{X(n - 1):.1f}\" y=\"{Y(pts[-1][1]) - 8:.1f}\" text-anchor=\"end\" class=\"valeur\">{pts[-1][1]:.0f} %</text></svg>")
    lignes = "".join(f"<tr><td>{html.escape(dte)}</td><td>{ok}/{tot}</td><td>{pct:.0f} %</td></tr>" for dte, pct, ok, tot in reversed(pts))
    out.append("<details><summary>Tableau / table</summary><table><thead><tr><th scope=\"col\">Nuit / night</th>"
               f"<th scope=\"col\">Cases réussies / passed</th><th scope=\"col\">%</th></tr></thead><tbody>{lignes}</tbody></table></details></div>")
    return "".join(out)


def svg_courbe(cle: str, points: list[tuple[int, float, str]], larg: int = 340, haut: int = 180) -> str:
    """Courbe d'une mesure, version par version : une seule série (aucune légende), points avec
    infobulle native (<title>), dernière valeur écrite au bout."""
    fr, en, _ = libelle_mesure(cle)
    if not points:
        return ""
    xs = [p[0] for p in points]
    ys = [p[1] for p in points]
    g, d, h, b = 44, 12, 12, 24
    x0, x1 = min(xs), max(xs)
    y0, y1 = min(ys), max(ys)
    if y0 == y1:
        y0, y1 = y0 * 0.9, y1 * 1.1 + 1e-9
    marge = (y1 - y0) * 0.1
    y0, y1 = max(0.0, y0 - marge), y1 + marge
    X = (lambda x: g + (x - x0) / (x1 - x0) * (larg - g - d)) if x1 != x0 else (lambda x: (g + larg - d) / 2)
    Y = lambda y: h + (1 - (y - y0) / (y1 - y0)) * (haut - h - b)
    out = [f"<svg viewBox=\"0 0 {larg} {haut}\" width=\"100%\" role=\"img\" aria-label=\"{html.escape(fr)}\">"]
    for i in range(4):
        v = y0 + (y1 - y0) * i / 3
        out.append(f"<line x1=\"{g}\" x2=\"{larg - d}\" y1=\"{Y(v):.1f}\" y2=\"{Y(v):.1f}\" stroke=\"var(--grille)\" stroke-width=\"1\"/>"
                   f"<text x=\"{g - 4}\" y=\"{Y(v) + 4:.1f}\" text-anchor=\"end\">{html.escape(court(cle, v))}</text>")
    out.append(f"<line x1=\"{g}\" x2=\"{larg - d}\" y1=\"{haut - b}\" y2=\"{haut - b}\" stroke=\"var(--axe)\"/>")
    out.append(f"<text x=\"{g}\" y=\"{haut - 6}\">build {x0}</text><text x=\"{larg - d}\" y=\"{haut - 6}\" text-anchor=\"end\">build {x1}</text>")
    if len(points) > 1:
        chemin = " ".join(f"{'M' if i == 0 else 'L'}{X(x):.1f},{Y(y):.1f}" for i, (x, y, _) in enumerate(points))
        out.append(f"<path d=\"{chemin}\" fill=\"none\" stroke=\"var(--s1)\" stroke-width=\"2\" stroke-linejoin=\"round\"/>")
    for x, y, info in points:
        out.append(f"<circle cx=\"{X(x):.1f}\" cy=\"{Y(y):.1f}\" r=\"4\" fill=\"var(--s1)\" stroke=\"var(--surface)\" stroke-width=\"2\">"
                   f"<title>build {x} : {html.escape(afficher(cle, y))} {html.escape(info)}</title></circle>")
    out.append("</svg>")
    return "".join(out)


def court(cle: str, v: float) -> str:
    if cle.startswith("apk_"):
        return f"{v / 1e6:.0f}"
    if cle.endswith("Kb"):
        return f"{v / 1024:.0f}"
    return f"{v:.0f}" if abs(v) >= 10 else f"{v:.1f}"


def unite_axe(cle: str) -> str:
    if cle.startswith("apk_") or cle.endswith("Kb"):
        return "Mo"
    return libelle_mesure(cle)[2]


def site_performances(donnees: pathlib.Path, sortie: pathlib.Path) -> str:
    tout = lire_jsonl(donnees / "performances" / "historique.jsonl")
    dossier = sortie / "performances"
    dossier.mkdir(parents=True, exist_ok=True)
    if not tout:
        (dossier / "index.html").write_text(page("Performances", "Performance", "<p>Pas encore de mesure.</p>", "../"), encoding="utf-8")
        return "Pas encore de mesure."
    series: dict[str, list[tuple[int, float, str]]] = {}
    for e in sorted(tout, key=lambda e: (e.get("build") or 0, e.get("date") or "")):
        if e.get("build") is None:
            continue
        for k, v in e.get("valeurs", {}).items():
            info = f"({(e.get('date') or '')[:10]}, {(e.get('commit') or '')[:7]}){' — dégradé' if e.get('degrade') else ''}"
            s = series.setdefault(k, [])
            s[:] = [p for p in s if p[0] != e["build"]]  # une valeur par build (la plus récente)
            s.append((int(e["build"]), float(v), info))
    groupes = [("Démarrage et fluidité", "Startup and smoothness", lambda k: "Ms" in k and not k.startswith("apk_")),
               ("Mémoire", "Memory", lambda k: k.endswith("Kb")),
               ("Débit BitTorrent", "BitTorrent throughput", lambda k: k in DEBITS),
               ("Vitesse contre de faux essaims", "Speed against fake swarms", lambda k: k in VITESSE),
               ("Connexion et démarrage des réseaux", "Network connection and startup", lambda k: k in CONNEXION),
               ("Taille de l'APK", "APK size", lambda k: k.startswith("apk_"))]
    corps = ["<p class=\"note\">Mesures de la CI : démarrage, fluidité et mémoire sur un émulateur Android (API 36), débits entre "
             "deux moteurs sur la machine de la CI. Ce ne sont pas les chiffres d'un vrai téléphone : seules les tendances "
             "comptent. CI measurements on an emulator and a shared machine: only trends matter.</p>"]
    md = ["# Performances\n", "| Mesure | Dernière valeur | Build | Meilleure | Pire |", "|---|---:|---:|---:|---:|"]
    for titre, titre_en, filtre in groupes:
        cles = sorted(k for k in series if filtre(k))
        if not cles:
            continue
        corps.append(f"<h2>{html.escape(titre)} <span class=\"en\">/ {html.escape(titre_en)}</span></h2><div class=\"grille\">")
        for k in cles:
            pts = sorted(series[k])
            fr, en, _ = libelle_mesure(k)
            vals = [p[1] for p in pts]
            meilleure = max(vals) if sens(k) > 0 else min(vals)
            pire = min(vals) if sens(k) > 0 else max(vals)
            actuel = pts[-1]
            ecart = ""
            if len(pts) > 1 and pts[-2][1]:
                ecart = f" ({(actuel[1] - pts[-2][1]) / pts[-2][1]:+.0%} / build {pts[-2][0]})"
            lignes = "".join(f"<tr><td>{x}</td><td>{html.escape(afficher(k, y))}</td><td>{html.escape(i)}</td></tr>" for x, y, i in reversed(pts))
            corps.append(f"<div class=\"carte\"><h3>{html.escape(fr)} <span class=\"en\">/ {html.escape(en)} ({html.escape(unite_axe(k))})</span></h3>"
                         f"<p><strong>{html.escape(afficher(k, actuel[1]))}</strong> au build {actuel[0]}{html.escape(ecart)} · "
                         f"meilleure {html.escape(afficher(k, meilleure))} · pire {html.escape(afficher(k, pire))}</p>"
                         f"{svg_courbe(k, pts)}<details><summary>Tableau / table</summary><table><thead><tr><th scope=\"col\">Build</th>"
                         f"<th scope=\"col\">Valeur</th><th scope=\"col\">Date, commit</th></tr></thead><tbody>{lignes}</tbody></table></details></div>")
            md.append(f"| {fr} | {afficher(k, actuel[1])} | {actuel[0]} | {afficher(k, meilleure)} | {afficher(k, pire)} |")
        corps.append("</div>")
    # Export CSV (une ligne par build et par mesure)
    tampon = io.StringIO()
    w = csv.writer(tampon)
    w.writerow(["build", "mesure", "valeur", "date", "commit"])
    for e in sorted(tout, key=lambda e: (e.get("build") or 0, e.get("date") or "")):
        for k, v in sorted(e.get("valeurs", {}).items()):
            w.writerow([e.get("build"), k, v, e.get("date"), e.get("commit")])
    (dossier / "historique.csv").write_text(tampon.getvalue(), encoding="utf-8")
    corps.append("<p><a href=\"historique.jsonl\">Historique (JSONL)</a> · <a href=\"historique.csv\">CSV</a></p>")
    (dossier / "index.html").write_text(page("Performances", "Performance", "".join(corps), "../"), encoding="utf-8")
    return "\n".join(md) + "\n"


def site_reproductible(donnees: pathlib.Path, sortie: pathlib.Path) -> str:
    tout = lire_jsonl(donnees / "reproductible" / "historique.jsonl")
    dossier = sortie / "reproductible"
    dossier.mkdir(parents=True, exist_ok=True)
    explication = ("<p>N'importe qui peut recompiler un APK publié et vérifier qu'il est identique au bit près, signature mise à "
                   "part : <code>scripts/verifier-reproductible.sh &lt;étiquette&gt;</code> (voir <code>docs/REPRODUCTIBLE.md</code>). "
                   "<span class=\"en\">Anyone can rebuild a published APK and check it is bit-for-bit identical, signature aside.</span></p>")
    if not tout:
        (dossier / "index.html").write_text(page("Compilations reproductibles", "Reproducible builds", explication + "<p>Pas encore de vérification.</p>", "../"), encoding="utf-8")
        return "Pas encore de vérification."
    lignes = []
    md = ["# Compilations reproductibles\n", "| Date | Version | Mode | Reproductible | Fichiers identiques |", "|---|---|---|---|---|"]
    for e in reversed(tout[-200:]):
        fichiers = e.get("fichiers") or []
        n = sum(1 for f in fichiers if f.get("identique"))
        etat = "reussi" if e.get("reproductible") else "echec"
        detail = "".join(f"<li>{html.escape(f.get('nom', ''))} : {'identique' if f.get('identique') else 'différent'}"
                         f"{(' — ' + html.escape(f.get('detail', ''))) if f.get('detail') and not f.get('identique') else ''}</li>" for f in fichiers)
        lien = f"<a href=\"{html.escape(e['execution'])}\">exécution</a>" if e.get("execution") else ""
        mode = {"release": "release publiée", "double": "double compilation"}.get(e.get("mode"), e.get("mode", ""))
        lignes.append(f"<tr><td>{html.escape((e.get('date') or '')[:16])}</td><td>{html.escape(e.get('tag') or '')}</td>"
                      f"<td>{html.escape(mode)}</td><td>{etat_html(etat)}</td><td>{n}/{len(fichiers)}<details><summary>détail</summary><ul>{detail}</ul></details></td><td>{lien}</td></tr>")
        md.append(f"| {(e.get('date') or '')[:16]} | {e.get('tag') or ''} | {mode} | {'oui' if e.get('reproductible') else 'non'} | {n}/{len(fichiers)} |")
    corps = explication + ("<div class=\"carte\"><table><thead><tr><th scope=\"col\">Date</th><th scope=\"col\">Version</th><th scope=\"col\">Mode</th>"
                           "<th scope=\"col\">Résultat</th><th scope=\"col\">Fichiers</th><th scope=\"col\">Journal</th></tr></thead><tbody>"
                           + "".join(lignes) + "</tbody></table></div><p><a href=\"historique.jsonl\">Historique (JSONL)</a></p>")
    (dossier / "index.html").write_text(page("Compilations reproductibles", "Reproducible builds", corps, "../"), encoding="utf-8")
    return "\n".join(md) + "\n"


def site(args) -> int:
    donnees = pathlib.Path(args.donnees)
    sortie = pathlib.Path(args.sortie)
    sortie.mkdir(parents=True, exist_ok=True)
    resumes = {"interop": site_interop(donnees, sortie), "performances": site_performances(donnees, sortie),
               "reproductible": site_reproductible(donnees, sortie)}
    # Données brutes et badges publiés avec les pages (jamais regression.txt).
    for nom in resumes:
        for f in (donnees / nom).glob("*") if (donnees / nom).is_dir() else []:
            if f.suffix in (".json", ".jsonl") and f.is_file():
                (sortie / nom / f.name).write_bytes(f.read_bytes())
        # README lisible directement dans la branche de données (GitHub l'affiche).
        if (donnees / nom).is_dir():
            (donnees / nom / "README.md").write_text(resumes[nom], encoding="utf-8")
    depot = args.depot or os.environ.get("GITHUB_REPOSITORY", "Lillite/Partage-P2P-Android")
    corps = ("<p>Les preuves publiques de Partage P2P, mises à jour automatiquement. "
             "<span class=\"en\">Public, automatically updated evidence.</span></p><div class=\"grille\">"
             "<div class=\"carte\"><h2><a href=\"interop/index.html\">Interopérabilité</a></h2><p>Chaque nuit, échanges réels avec "
             "qBittorrent, Transmission, rTorrent, aria2, WebTorrent, BiglyBT, aMule, eMuleAI et i2psnark.</p></div>"
             "<div class=\"carte\"><h2><a href=\"performances/index.html\">Performances</a></h2><p>Démarrage, fluidité, mémoire, débits "
             "et taille de l'APK, version par version.</p></div>"
             "<div class=\"carte\"><h2><a href=\"reproductible/index.html\">Compilations reproductibles</a></h2><p>Chaque APK publié "
             "est recompilé et comparé au bit près.</p></div></div>"
             f"<p><a href=\"https://github.com/{html.escape(depot)}\">Code source / source code</a></p>")
    (sortie / "index.html").write_text(page("Tableaux publics", "Public dashboards", corps), encoding="utf-8")
    (sortie / ".nojekyll").write_text("", encoding="utf-8")
    if (donnees).is_dir():
        (donnees / "README.md").write_text(
            "# Données des tableaux publics de Partage P2P\n\nBranche écrite par les robots du dépôt (ne pas modifier à la main) : "
            "[interopérabilité](interop/README.md), [performances](performances/README.md), "
            "[compilations reproductibles](reproductible/README.md).\n", encoding="utf-8")
    return 0


# ---------------------------------------------------------------------------- entrée

def main(argv: list[str] | None = None) -> int:
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    sp = p.add_subparsers(dest="cmd", required=True)
    a = sp.add_parser("interop")
    a.add_argument("--resultats", required=True)
    a.add_argument("--donnees", required=True)
    a.add_argument("--versions", action="append")
    a.add_argument("--execution")
    a.add_argument("--commit")
    a.add_argument("--date")
    a.add_argument("--ecrire", action="store_true")
    b = sp.add_parser("performances")
    b.add_argument("--donnees", required=True)
    b.add_argument("--mesures")
    b.add_argument("--debits")
    b.add_argument("--releases")
    b.add_argument("--taille-r8")
    b.add_argument("--build")
    b.add_argument("--commit")
    b.add_argument("--execution")
    b.add_argument("--date")
    b.add_argument("--ecrire", action="store_true")
    c = sp.add_parser("reproductible")
    c.add_argument("--resultat", required=True)
    c.add_argument("--donnees", required=True)
    c.add_argument("--execution")
    c.add_argument("--date")
    c.add_argument("--ecrire", action="store_true")
    c.add_argument("--strict", action="store_true", help="code 2 si non reproductible")
    d = sp.add_parser("site")
    d.add_argument("--donnees", required=True)
    d.add_argument("--sortie", required=True)
    d.add_argument("--depot")
    args = p.parse_args(argv)
    return {"interop": interop, "performances": performances, "reproductible": reproductible, "site": site}[args.cmd](args)


if __name__ == "__main__":
    sys.exit(main())
