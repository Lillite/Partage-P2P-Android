#!/usr/bin/env python3
"""Vérifie que les bibliothèques natives (.so) d'un APK marchent sur les téléphones à pages
mémoire de 16 Ko (de plus en plus courants depuis Android 15 ; Google les exige sur le Play Store).

Deux conditions par bibliothèque 64 bits (arm64-v8a, x86_64) :
- ELF : chaque segment chargeable (PT_LOAD) aligné sur 16 Ko au moins ;
- APK : une bibliothèque stockée sans compression commence à un multiple de 16 Ko dans l'APK.
Sinon l'appli ne peut pas charger la bibliothèque et plante au lancement sur ces téléphones.
Usage : pages-16ko.py <apk>…  (code de sortie 1 si une bibliothèque n'est pas compatible)
"""
import struct
import sys
import zipfile

SEIZE_KO = 16 * 1024
PT_LOAD = 1


def alignement_elf(data: bytes) -> int | None:
    """Plus petit alignement des segments PT_LOAD, ou None si ce n'est pas un ELF 64 bits."""
    if data[:4] != b"\x7fELF" or data[4] != 2:
        return None
    fin = "<" if data[5] == 1 else ">"
    e_phoff = struct.unpack_from(fin + "Q", data, 0x20)[0]
    e_phentsize, e_phnum = struct.unpack_from(fin + "HH", data, 0x36)
    aligns = []
    for i in range(e_phnum):
        off = e_phoff + i * e_phentsize
        p_type = struct.unpack_from(fin + "I", data, off)[0]
        if p_type == PT_LOAD:
            aligns.append(struct.unpack_from(fin + "Q", data, off + 0x30)[0])
    return min(aligns) if aligns else None


def verifier(apk: str) -> list[str]:
    erreurs = []
    with zipfile.ZipFile(apk) as z, open(apk, "rb") as brut:
        for info in z.infolist():
            if not info.filename.endswith(".so") or not info.filename.startswith(("lib/arm64-v8a/", "lib/x86_64/")):
                continue
            align = alignement_elf(z.read(info))
            if align is not None and align < SEIZE_KO:
                erreurs.append(f"{info.filename} : segments alignés sur {align} octets (16384 requis)")
            if info.compress_type == zipfile.ZIP_STORED:
                brut.seek(info.header_offset)
                entete = brut.read(30)
                n, m = struct.unpack_from("<HH", entete, 26)
                debut = info.header_offset + 30 + n + m
                if debut % SEIZE_KO:
                    erreurs.append(f"{info.filename} : stockée à l'octet {debut} de l'APK, pas sur une limite de 16 Ko")
            print(f"  {info.filename} : alignement ELF {align}")
    return erreurs


def main() -> int:
    code = 0
    for apk in sys.argv[1:]:
        print(f"{apk}")
        for e in verifier(apk):
            print(f"::error::Pages de 16 Ko : {e} ({apk.rsplit('/', 1)[-1]})")
            code = 1
    if code == 0:
        print("Toutes les bibliothèques natives 64 bits sont compatibles avec les pages de 16 Ko.")
    return code


if __name__ == "__main__":
    sys.exit(main())
