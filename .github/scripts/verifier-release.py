#!/usr/bin/env python3
"""Vérifie la version optimisée (R8) de l'appli contre la version de débogage du même passage.

Cahier performances et fluidité, PF-A1, A5, A8, A9, A13, A14 et B10. Pour chaque famille de
processeurs (et l'APK universel) :
- l'APK optimisé existe ;
- même paquet, même versionCode, même versionName, même certificat de signature que le débogage ;
- il n'est pas débogable, mais reste mesurable par adb (profileable shell) ;
- code (dex) et bibliothèques natives rangés sans compression (lus en place par Android) ;
- bibliothèques natives dépouillées (aucune section .debug_*), symboles gardés à part ;
- profil de démarrage intégré (assets/dexopt) quand le dépôt en contient un ;
- rien retiré du manifeste (écrans, services, récepteurs, autorisations, liens ouverts : PF-A5).
Usage : verifier-release.py <dossier APK debug> <dossier APK release> [<dossier sorties Gradle de app>]
Code de sortie 1 si un contrôle échoue (bloquant : la version optimisée ne doit rien changer).
"""
import glob
import os
import re
import struct
import subprocess
import sys
import zipfile

ABIS = ["arm64-v8a", "armeabi-v7a", "x86_64", "universal"]


def sections_debug_elf(data: bytes) -> list:
    """Noms des sections .debug_* d'une bibliothèque ELF (32 ou 64 bits), vide si dépouillée."""
    if data[:4] != b"\x7fELF":
        return []
    bits64 = data[4] == 2
    fin = "<" if data[5] == 1 else ">"
    if bits64:
        e_shoff = struct.unpack_from(fin + "Q", data, 0x28)[0]
        e_shentsize, e_shnum, e_shstrndx = struct.unpack_from(fin + "HHH", data, 0x3A)
    else:
        e_shoff = struct.unpack_from(fin + "I", data, 0x20)[0]
        e_shentsize, e_shnum, e_shstrndx = struct.unpack_from(fin + "HHH", data, 0x2E)
    if e_shoff == 0 or e_shnum == 0 or e_shstrndx >= e_shnum:
        return []

    def entete(i):
        off = e_shoff + i * e_shentsize
        if bits64:
            name, _, _, _, offset, size = struct.unpack_from(fin + "IIQQQQ", data, off)
        else:
            name, _, _, _, offset, size = struct.unpack_from(fin + "IIIIII", data, off)
        return name, offset, size

    _, str_off, str_size = entete(e_shstrndx)
    table = data[str_off:str_off + str_size]
    noms = []
    for i in range(e_shnum):
        n, _, _ = entete(i)
        fin_nom = table.find(b"\0", n)
        nom = table[n:fin_nom if fin_nom >= 0 else None].decode("ascii", "replace")
        if nom.startswith(".debug_"):
            noms.append(nom)
    return noms


def controle_zip(apk: str) -> list:
    """Problèmes de rangement : dex ou .so compressés, .so non dépouillées."""
    problemes = []
    with zipfile.ZipFile(apk) as z:
        for i in z.infolist():
            if i.filename.endswith(".dex") or (i.filename.startswith("lib/") and i.filename.endswith(".so")):
                if i.compress_type != zipfile.ZIP_STORED:
                    problemes.append(f"{i.filename} est compressé (doit être rangé tel quel)")
            if i.filename.startswith("lib/") and i.filename.endswith(".so"):
                debug = sections_debug_elf(z.read(i.filename))
                if debug:
                    problemes.append(f"{i.filename} contient des symboles de débogage ({', '.join(debug[:3])})")
    return problemes


def a_profil(apk: str) -> bool:
    with zipfile.ZipFile(apk) as z:
        return "assets/dexopt/baseline.prof" in z.namelist()


def profil_fusionne(intermediaires: str) -> str | None:
    """Profil de démarrage fusionné par AGP pour release (texte), ou None s'il est introuvable."""
    for f in glob.glob(os.path.join(intermediaires, "merged_art_profile", "release", "**", "baseline-prof.txt"), recursive=True):
        with open(f, encoding="utf-8", errors="replace") as texte:
            return texte.read()
    return None


def profil_de_l_appli(texte: str) -> bool:
    """Vrai si le profil fusionné contient des règles du code de l'appli (pas seulement d'AndroidX)."""
    return "Lfr/lillite/partage/" in texte


def badging(texte: str) -> dict:
    """Paquet, versionCode, versionName et débogable, d'après « aapt2 dump badging »."""
    m = re.search(r"package: name='([^']*)' versionCode='([^']*)' versionName='([^']*)'", texte)
    return {
        "paquet": m.group(1) if m else None,
        "versionCode": m.group(2) if m else None,
        "versionName": m.group(3) if m else None,
        "debogable": "application-debuggable" in texte,
    }


def profileable_shell(xmltree: str) -> bool:
    """Vrai si le manifeste (aapt2 dump xmltree) déclare <profileable android:shell="true">."""
    bloc = xmltree.split("E: profileable", 1)
    return len(bloc) == 2 and re.search(r"A: [^\n]*shell[^\n]*=(true|0xffffffff|\(type 0x12\)0xffffffff)", bloc[1].split("E: ", 1)[0]) is not None


# PF-A5 : ce que l'appli offre au système, d'après son manifeste : écrans, services, récepteurs,
# fournisseurs, autorisations, matériel, actions et liens ouverts (magnet:, ed2k:…). La version
# optimisée doit tout garder : R8 ne doit rien retirer de ce que voit l'utilisateur ou Android.
INVENTORIES = {"activity", "activity-alias", "service", "receiver", "provider", "uses-permission",
               "permission", "uses-feature", "action", "category"}
_ATTR = re.compile(r'A: \S*?:(name|scheme|host|mimeType)\(0x[0-9a-f]+\)="([^"]*)"')


def inventaire(xmltree: str) -> set:
    """(genre, nom) de chaque élément du manifeste (aapt2 dump xmltree) qui compte pour l'utilisateur."""
    vus, element = set(), None
    for ligne in xmltree.splitlines():
        t = ligne.strip()
        if t.startswith("E: "):
            element = t[3:].split(" ", 1)[0]
            continue
        m = _ATTR.search(t)
        if not m or element is None:
            continue
        attr, valeur = m.groups()
        if attr == "name" and element in INVENTORIES:
            vus.add((element, valeur))
        elif element == "data" and attr != "name":
            vus.add((attr, valeur))
    return vus


def certificat(texte: str) -> str | None:
    # « Signer #1 certificate… » ou, selon le schéma de signature, « Signer (minSdkVersion=…) certificate… ».
    m = re.search(r"^Signer[^\n]*? certificate SHA-256 digest: ([0-9a-f]+)", texte, re.M)
    return m.group(1) if m else None


def certificat_v2(apk: str) -> str | None:
    """Empreinte SHA-256 du premier certificat du bloc de signature APK v2/v3, lue directement.

    Secours quand apksigner ne répond pas : fin du répertoire central (EOCD) → bloc de signature
    juste avant lui (« APK Sig Block 42 ») → paire v2 (0x7109871a) ou v3 (0xf05368c0) → premier
    signataire → données signées → premier certificat (DER).
    """
    try:
        return _certificat_v2(apk)
    except (struct.error, IndexError, ValueError, OSError):
        return None  # APK abîmé ou format inattendu : « absent », jamais une trace Python.


def _certificat_v2(apk: str) -> str | None:
    import hashlib
    with open(apk, "rb") as f:
        data = f.read()
    eocd = data.rfind(b"PK\x05\x06")
    if eocd < 0:
        return None
    cd_off = struct.unpack_from("<I", data, eocd + 16)[0]
    if data[cd_off - 16:cd_off] != b"APK Sig Block 42":
        return None
    taille = struct.unpack_from("<Q", data, cd_off - 24)[0]
    debut = cd_off - taille - 8
    if debut < 0 or taille < 32:
        return None
    pos, fin = debut + 8, cd_off - 24
    paires = {}
    while pos + 12 <= fin:
        longueur, ident = struct.unpack_from("<QI", data, pos)
        paires[ident] = data[pos + 12:pos + 8 + longueur]
        pos += 8 + longueur

    def bloc(b, o):  # bloc préfixé par sa longueur (uint32)
        n = struct.unpack_from("<I", b, o)[0]
        return b[o + 4:o + 4 + n], o + 4 + n

    for ident in (0x7109871A, 0xF05368C0):
        if ident not in paires:
            continue
        signataires, _ = bloc(paires[ident], 0)
        signataire, _ = bloc(signataires, 0)
        signees, _ = bloc(signataire, 0)
        _, o = bloc(signees, 0)  # empreintes
        certificats, _ = bloc(signees, o)
        cert, _ = bloc(certificats, 0)
        return hashlib.sha256(cert).hexdigest()
    return None


def outil(nom: str) -> str:
    racine = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT") or ""
    # Tri par numéro de version (« 9.0.0 » avant « 36.0.0 »), pas par ordre alphabétique.
    trouves = sorted(glob.glob(os.path.join(racine, "build-tools", "*", nom)),
                     key=lambda f: tuple(int(x) for x in re.findall(r"\d+", os.path.basename(os.path.dirname(f)))))
    if not trouves:
        raise SystemExit(f"::error::Outil {nom} introuvable dans {racine}/build-tools")
    return trouves[-1]


def lancer_code(*args) -> tuple[str, int]:
    """Sortie et code de retour de l'outil ; ses erreurs sont montrées dans le journal."""
    r = subprocess.run(list(args), capture_output=True, text=True, check=False)
    if r.returncode != 0:
        print(f"{os.path.basename(args[0])} {' '.join(args[1:3])} : code {r.returncode}\n{r.stderr.strip()[:2000]}", file=sys.stderr)
    return r.stdout, r.returncode


def lancer(*args) -> str:
    return lancer_code(*args)[0]


def apk_de(dossier: str, abi: str) -> str | None:
    trouves = [f for f in glob.glob(os.path.join(dossier, "*.apk")) if f"-{abi}-" in os.path.basename(f)]
    return trouves[0] if trouves else None


def main() -> int:
    debug_dir, release_dir = sys.argv[1], sys.argv[2]
    sorties = sys.argv[3] if len(sys.argv) > 3 else None
    aapt2, apksigner = outil("aapt2"), outil("apksigner")
    profil_attendu = os.path.isfile("app/src/release/generated/baselineProfiles/baseline-prof.txt")
    erreurs = []
    print("## Version optimisée (R8) comparée au débogage\n")
    print("| APK | Taille débogage | Taille optimisée | Écart | Contrôles |")
    print("|---|---:|---:|---:|---|")
    for abi in ABIS:
        d, r = apk_de(debug_dir, abi), apk_de(release_dir, abi)
        if not r:
            erreurs.append(f"APK optimisé {abi} absent")
            continue
        if not d:
            erreurs.append(f"APK de débogage {abi} absent")
            continue
        bd, br = badging(lancer(aapt2, "dump", "badging", d)), badging(lancer(aapt2, "dump", "badging", r))
        ici = []
        for cle in ("paquet", "versionCode", "versionName"):
            if bd[cle] != br[cle] or br[cle] is None:
                ici.append(f"{cle} différent ({bd[cle]} / {br[cle]})")
        if br["debogable"]:
            ici.append("l'APK optimisé est débogable")
        if not profileable_shell(lancer(aapt2, "dump", "xmltree", "--file", "AndroidManifest.xml", r)):
            ici.append("profileable shell absent")
        sd, code_d = lancer_code(apksigner, "verify", "--print-certs", "-v", d)
        sr, code_r = lancer_code(apksigner, "verify", "--print-certs", "-v", r)
        # Le secours ne lit que le certificat, sans rien vérifier : si apksigner refuse un APK
        # (signature fausse, APK modifié) ou échoue, c'est une erreur, même si le certificat se lit.
        for nom, code in (("débogage", code_d), ("optimisé", code_r)):
            if code != 0:
                ici.append(f"apksigner refuse l'APK {nom} (code {code})")
        cd, cr = certificat(sd) or certificat_v2(d), certificat(sr) or certificat_v2(r)
        if cd is None or cr is None:
            print(f"Sortie d'apksigner ({apksigner}) :\n{(sd if cd is None else sr)[:1500]}", file=sys.stderr)
        if cd is None or cd != cr:
            ici.append(f"certificat différent ou absent ({cd} / {cr})")
        ici += controle_zip(r)
        # PF-A5 : rien retiré du manifeste (écrans, services, autorisations, liens ouverts…)
        manque = inventaire(lancer(aapt2, "dump", "xmltree", "--file", "AndroidManifest.xml", d)) - inventaire(
            lancer(aapt2, "dump", "xmltree", "--file", "AndroidManifest.xml", r))
        if manque:
            ici.append("retiré du manifeste : " + ", ".join(f"{g} {n}" for g, n in sorted(manque)[:20]))
        # assets/dexopt/baseline.prof existe toujours (profils d'AndroidX) : présence seulement.
        if not a_profil(r):
            ici.append("aucun profil (assets/dexopt/baseline.prof) dans l'APK")
        td, tr = os.path.getsize(d), os.path.getsize(r)
        print(f"| {abi} | {td / 1048576:.1f} Mo | {tr / 1048576:.1f} Mo | {(tr - td) / td:+.0%} | {'ok' if not ici else '; '.join(ici)} |")
        erreurs += [f"{abi} : {e}" for e in ici]
    if sorties:
        mapping = os.path.join(sorties, "mapping", "release", "mapping.txt")
        if not os.path.isfile(mapping) or os.path.getsize(mapping) == 0:
            erreurs.append("fichier de correspondance R8 (mapping.txt) absent")
        symboles = glob.glob(os.path.join(sorties, "native-debug-symbols", "release", "*.zip"))
        print(f"\nCorrespondance R8 : {'présente' if os.path.isfile(mapping) else 'absente'} ; "
              f"symboles natifs à part : {'présents' if symboles else 'aucun'}.")
        if not symboles:
            print("::warning::Pas d'archive de symboles natifs : les bibliothèques fournies étaient déjà "
                  "dépouillées, un plantage natif de la version optimisée sera moins lisible.", file=sys.stderr)
        # Profil de l'appli réellement fusionné (cahier PF-B10), lu dans les fichiers intermédiaires d'AGP.
        if profil_attendu:
            fusion = profil_fusionne(os.path.join(os.path.dirname(sorties), "intermediates"))
            if fusion is None:
                print("::warning::Profil fusionné d'AGP introuvable : intégration du profil non vérifiée.", file=sys.stderr)
            elif not profil_de_l_appli(fusion):
                erreurs.append("le profil de démarrage de l'appli n'a pas été fusionné dans la version optimisée")
            else:
                print("Profil de démarrage de l'appli fusionné dans la version optimisée.")
    print(f"\nProfil de démarrage dans le dépôt : {'oui' if profil_attendu else 'pas encore (produit par performances.yml)'}.")
    for e in erreurs:
        print(f"::error::Version optimisée : {e}", file=sys.stderr)
    return 1 if erreurs else 0


if __name__ == "__main__":
    sys.exit(main())
