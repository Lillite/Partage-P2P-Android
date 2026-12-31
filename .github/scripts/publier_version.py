#!/usr/bin/env python3
"""Publication de la version finale (RL-33), lancée par .github/workflows/publier-version.yml.

La version finale n'est jamais recompilée : c'est une pré-version déjà publiée et déjà essayée, qui
devient « Latest » avec exactement les mêmes fichiers. Son étiquette garde donc son numéro de build
(v1.0.0-build.02400), que la mise à jour intégrée de tous les téléphones déjà équipés sait lire.

    publier_version.py choisir [--etiquette E] --sortie release.json   candidate : celle demandée, sinon la plus récente
    publier_version.py verifier --release release.json --fichiers DOSSIER   contrôles, sans rien publier
    publier_version.py publier --release release.json   mise en « Latest » (après les contrôles)

« gh » parle à GitHub (GH_TOKEN, GITHUB_REPOSITORY). Sortie 1 avec toutes les raisons au premier refus.
"""
import argparse
import hashlib
import json
import os
import re
import subprocess
import sys

ICI = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, ICI)
import releases  # noqa: E402
import verdict  # noqa: E402

# Une candidate : X.Y.Z sans « -alpha » (gradle.properties), et le numéro de build sur 5 chiffres.
CANDIDATE = re.compile(r"v(\d+\.\d+\.\d+)-build\.(\d{5})")
ABIS = ("arm64-v8a", "armeabi-v7a", "x86_64", "universal")
# Robots qui doivent avoir tourné sur ce commit de main (les autres, s'ils ont tourné, doivent être verts aussi).
OBLIGATOIRES = ("Compilation et tests", "Tests sur Android", "Parité de la version optimisée",
                "Qualité du code", "Performances", "Android Lint", "CodeQL")


def lire_etiquette(tag: str):
    """(version, numéro de build) d'une candidate, None pour toute autre étiquette."""
    m = CANDIDATE.fullmatch(tag or "")
    return (m.group(1), int(m.group(2))) if m else None


def choisir(releases: list, etiquette: str = "") -> dict:
    """La release demandée, sinon la candidate au plus grand numéro de build."""
    if etiquette:
        trouvees = [r for r in releases if r.get("tag_name") == etiquette]
        if not trouvees:
            raise ValueError(f"aucune release « {etiquette} »")
        return trouvees[0]
    candidates = [r for r in releases if lire_etiquette(r.get("tag_name")) and not r.get("draft")]
    if not candidates:
        raise ValueError("aucune candidate : dans gradle.properties, partage.version doit d'abord passer à "
                         "X.Y.Z (sans « -alpha »), puis main doit publier une pré-version")
    return max(candidates, key=lambda r: lire_etiquette(r["tag_name"])[1])


def attendus(tag: str) -> list:
    """Les fichiers d'une release complète, avec la version optimisée sous les noms habituels."""
    return ([f"PartageP2P-{tag}-{abi}{genre}.apk" for abi in ABIS for genre in ("", "-debug")]
            + [f"ExtensionRAR-{tag}.apk", f"ExtensionPython-{tag}.apk",
               f"PartageP2P-{tag}-sbom.cdx.json", f"PartageP2P-{tag}-reproduction.zip"])


def defauts_release(r: dict) -> list:
    tag = r.get("tag_name") or ""
    if not lire_etiquette(tag):
        return [f"« {tag} » n'est pas une candidate (attendu : vX.Y.Z-build.NNNNN, sans « -alpha »)"]
    out = []
    if r.get("draft"):
        out.append("la release est un brouillon")
    if not r.get("prerelease"):
        out.append("la release est déjà publiée comme version finale")
    presents = {a["name"] for a in r.get("assets") or []}
    for nom in attendus(tag):
        if nom not in presents:
            out.append(f"fichier absent : {nom}" + (" (version optimisée en échec sur ce passage ?)" if nom.endswith("-debug.apk") else ""))
    return out


def defauts_robots(runs: list) -> list:
    """Chaque robot du commit : sa dernière exécution doit être finie et verte."""
    derniers = {}
    for x in runs:
        if x["name"] in verdict.IGNORES:
            continue
        vu = derniers.get(x["name"])
        if vu is None or x["id"] > vu["id"]:
            derniers[x["name"]] = x
    out = [f"robot jamais lancé sur ce commit : {n}" for n in OBLIGATOIRES if n not in derniers]
    for nom, x in sorted(derniers.items()):
        # Un robot obligatoire sauté n'a rien vérifié : pas vert ici, contrairement au verdict d'une PR.
        verts = {"success"} if nom in OBLIGATOIRES else verdict.VERTS
        if x["status"] != "completed":
            out.append(f"robot pas encore fini : {nom} (attendre, sans rien fusionner sur main)")
        elif x["conclusion"] not in verts:
            relance = " ; une fusion l'a coupé : « Re-run » sur cette exécution, main au repos" if x["conclusion"] == "cancelled" else ""
            out.append(f"robot pas vert ({x['conclusion']}) : {nom}{relance}")
    return out


def defauts_mise_a_jour(executions: list, sha: str, tag: str, jobs) -> list:
    """OUT-8 : la candidate posée par-dessus d'anciennes versions, essai réussi. Ce robot suit la compilation
    (workflow_run) : il n'est pas rangé sous le commit, son titre porte le commit ou l'étiquette. [jobs] donne les jobs d'une exécution : un robot vert dont les
    essais ont été sautés (aucune version trouvée) ne prouve rien."""
    siennes = [x for x in executions if {sha, tag} & set((x.get("display_title") or "").split())
               and x["event"] in ("workflow_run", "workflow_dispatch") and x.get("head_branch") == "main" and x.get("conclusion") != "skipped"]
    if not siennes:
        return [f"mise à jour par-dessus jamais essayée : lancer « Mise à jour par-dessus » avec l'étiquette {tag}"]
    derniere = max(siennes, key=lambda x: x["id"])
    if derniere["status"] != "completed":
        return ["mise à jour par-dessus encore en cours"]
    if derniere["conclusion"] != "success":
        return [f"mise à jour par-dessus en échec ({derniere['conclusion']}) : {derniere.get('html_url', '')}"]
    faits = [j["name"] for j in jobs(derniere["id"]) if j["conclusion"] == "success"]
    return [f"mise à jour par-dessus non essayée sur {a} : relancer le robot avec l'étiquette {tag}"
            for a in ("Android 9", "Android 17") if not any(n.startswith(a + " ") for n in faits)]


def defauts_apk(nom: str, texte: str, tag: str) -> list:
    """« aapt2 dump badging » d'un APK de l'appli : numéro, nom de version, non débogable."""
    version, build = lire_etiquette(tag)
    m = re.search(r"package: name='([^']*)' versionCode='([^']*)' versionName='([^']*)'", texte)
    if not m:
        return [f"{nom} : illisible par aapt2"]
    out = []
    if m.group(2) != str(1000 + build):
        out.append(f"{nom} : versionCode {m.group(2)}, attendu {1000 + build}")
    if m.group(3).split("+")[0] != version:
        out.append(f"{nom} : version affichée « {m.group(3)} », attendue « {version} »")
    if nom.startswith("PartageP2P-") and "application-debuggable" in texte:
        out.append(f"{nom} : APK de débogage sous un nom de version")
    return out


def defaut_ordre(tag: str, toutes: list):
    """Jamais en arrière : la mise à jour intégrée ne redescend pas, et « Latest » ne doit pas non plus."""
    finales = [lire_etiquette(r.get("tag_name")) for r in toutes if not r.get("prerelease") and not r.get("draft")]
    version, build = lire_etiquette(tag)
    for v, b in filter(None, finales):
        if b >= build or [int(x) for x in v.split(".")] >= [int(x) for x in version.split(".")]:
            return f"la version finale {v} (build {b}) est déjà publiée : celle-ci n'est pas plus récente"
    return None


def cle_attendue() -> str:
    """Le certificat de l'appli, celui que tous les téléphones ont déjà (docs/REPRODUCTIBLE.md)."""
    with open(os.path.join(ICI, "..", "..", "docs", "REPRODUCTIBLE.md"), encoding="utf-8") as f:
        return re.search(r"AllowedAPKSigningKeys: ([0-9a-f]{64})", f.read()).group(1)


def defaut_empreinte(asset: dict, sha256: str):
    attendu = asset.get("digest") or ""
    return None if attendu == f"sha256:{sha256}" else f"{asset['name']} : empreinte différente de celle publiée par GitHub"


def gh(chemin: str, *args) -> str:
    # Les erreurs de gh restent visibles dans le journal (stderr non capturé).
    return subprocess.run(["gh", "api", chemin, *args], stdout=subprocess.PIPE, text=True, check=True).stdout


def pages(chemin: str, cle: str | None = None) -> list:
    """Toutes les pages d'une liste, demandées une par une."""
    out, n = [], 1
    while True:
        d = json.loads(gh(f"{chemin}{'&' if '?' in chemin else '?'}per_page=100&page={n}"))
        lot = d[cle] if cle else d
        out += lot
        if len(lot) < 100:
            return out
        n += 1


def outil(nom: str) -> str:
    base = os.path.join(os.environ["ANDROID_HOME"], "build-tools")
    cle = lambda v: [int(x) for x in re.findall(r"\d+", v)]  # noqa: E731
    return os.path.join(base, max((v for v in os.listdir(base) if os.path.exists(os.path.join(base, v, nom))), key=cle), nom)


def certificats(apk: str) -> tuple:
    r = subprocess.run([outil("apksigner"), "verify", "--print-certs", apk], capture_output=True, text=True, check=False)
    return r.returncode == 0, sorted(set(re.findall(r"certificate SHA-256 digest: ([0-9a-f]{64})", r.stdout))), "CN=Android Debug" in r.stdout


def verifier(r: dict, dossier: str, depot: str) -> list:
    out = defauts_release(r)
    if out:
        return out
    tag = r["tag_name"]
    sha = json.loads(gh(f"repos/{depot}/commits/{tag}"))["sha"]
    if json.loads(gh(f"repos/{depot}/compare/{sha}...main"))["status"] not in ("ahead", "identical"):
        out.append(f"le commit {sha[:7]} n'est pas dans main")
    arriere = defaut_ordre(tag, pages(f"repos/{depot}/releases"))
    if arriere:
        out.append(arriere)
    if releases.fichier_version(tag) is None:
        print(f"::warning::ni docs/versions/{tag}.md ni celui de sa version sans numéro de build n'existent : les notes de la version finale ne décriraient que sa dernière fusion.")
    out += defauts_robots(pages(f"repos/{depot}/actions/runs?head_sha={sha}&event=push", "workflow_runs"))
    out += defauts_mise_a_jour(pages(f"repos/{depot}/actions/workflows/mise-a-jour.yml/runs?created=%3E%3D{r['created_at'][:10]}", "workflow_runs"), sha, tag,
                               lambda i: pages(f"repos/{depot}/actions/runs/{i}/jobs?filter=latest", "jobs"))
    for a in r["assets"]:
        nom = a["name"]
        if not nom.endswith(".apk"):
            continue
        chemin = os.path.join(dossier, nom)
        with open(chemin, "rb") as f:
            ecart = defaut_empreinte(a, hashlib.file_digest(f, "sha256").hexdigest())
        if ecart:
            out.append(ecart)
        ok, certs, debogage = certificats(chemin)
        if not ok or debogage or certs != [cle_attendue()]:
            out.append(f"{nom} : pas signé avec la clé de l'appli")
        if not nom.endswith("-debug.apk"):
            texte = subprocess.run([outil("aapt2"), "dump", "badging", chemin], capture_output=True, text=True, check=False).stdout
            out += defauts_apk(nom, texte, tag)
        if subprocess.run(["gh", "attestation", "verify", chemin, "-R", depot], capture_output=True, check=False).returncode:
            out.append(f"{nom} : attestation d'origine absente ou fausse")
    return out


def champs(r: dict) -> dict:
    """Ce que la publication change : le titre et l'état. Ni l'étiquette, ni les fichiers, ni les notes."""
    return {"name": f"Partage P2P {lire_etiquette(r['tag_name'])[0]}", "prerelease": "false", "make_latest": "true"}


def main(argv=None) -> int:
    p = argparse.ArgumentParser()
    p.add_argument("quoi", choices=("choisir", "verifier", "publier"))
    p.add_argument("--etiquette", default="")
    p.add_argument("--sortie")
    p.add_argument("--release")
    p.add_argument("--fichiers")
    a = p.parse_args(argv)
    depot = os.environ["GITHUB_REPOSITORY"]
    if a.quoi == "choisir":
        try:
            r = choisir(pages(f"repos/{depot}/releases"), a.etiquette.strip())
        except ValueError as e:
            print(f"::error::{e}", file=sys.stderr)  # stdout est lu par le workflow (étiquette)
            return 1
        with open(a.sortie, "w", encoding="utf-8") as f:
            json.dump(r, f)
        print(r["tag_name"])
        return 0
    with open(a.release, encoding="utf-8") as f:
        r = json.load(f)
    if a.quoi == "verifier":
        defauts = verifier(r, a.fichiers, depot)
        for d in defauts:
            print(f"::error::{d}")
        print(f"{r['tag_name']} : " + (f"{len(defauts)} point(s) à régler, rien n'est publié." if defauts else "tous les contrôles sont réussis."))
        return 1 if defauts else 0
    options = [x for k, v in champs(r).items() for x in ("-F" if v == "false" else "-f", f"{k}={v}")]
    print(json.loads(gh(f"repos/{depot}/releases/{r['id']}", "-X", "PATCH", *options))["html_url"])
    return 0


if __name__ == "__main__":
    sys.exit(main())
