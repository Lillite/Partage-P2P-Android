#!/usr/bin/env python3
"""After SWIG: an object read inside another one keeps that other one reachable.

SWIG's Java classes free their C++ object when Java collects them. But an object that points into
another one (the "info" part of a decoded .torrent, the file list of a torrent_info, one line of a
vector) does not know it: Java may free the outer object while C++ still reads the inner one, and the
app stops (SIGSEGV). Each such object now holds a reference to the one it was read from.

Usage: garder-parent.py <folder of the generated classes>   (called by run-swig.sh; run twice = no change)
The alerts are left out: their memory belongs to the session, not to Java.
"""
import pathlib
import re
import sys

CHAMP = "  private transient long swigCPtr;\n"
GARDE = CHAMP + """  private transient Object swigParent; // garder-parent.py

  {c} swigKeep(Object parent) {{
    swigParent = parent;
    return this;
  }}
"""
ALERTE = re.compile(r"_alert$|^alert")
# A method of an object, never a static field or a static method.
METHODE = re.compile(r"^  (?:public|protected|private) (?!static|final static)[\w.]+ \w+\(.*\) \{\n(?:    .*\n)*?  \}\n", re.M)
NON_POSSEDE = re.compile(r"(new (\w+)\((?:cPtr|libtorrent_jni\..*), false\));")
# A decoded node owns its C++ object, but reads the tokens of the node it comes from.
NOEUD = re.compile(r"(new (bdecode_node|bdecode_node_bdecode_node_pair)\(libtorrent_jni\.bdecode_node_(?:list_at|dict_at_node|dict_find_\w+)\(.*\), true\));")
# The tokens themselves point into the bytes that were decoded.
OCTETS = "  public static int bdecode(byte_vector buffer, bdecode_node ret, error_code ec) {\n"


def main(dossier: pathlib.Path) -> int:
    textes = {f: f.read_text(encoding="utf-8") for f in sorted(dossier.glob("*.java")) if not ALERTE.search(f.stem)}
    enfants = {"bdecode_node"}

    def garder(m: re.Match) -> str:
        enfants.add(m[2])
        return m[1] + ".swigKeep(this);"

    for f, t in textes.items():
        t = METHODE.sub(lambda m: NOEUD.sub(garder, NON_POSSEDE.sub(garder, m[0])), t)
        if f.stem == "bdecode_node":
            if OCTETS not in t:
                sys.exit("garder-parent.py : bdecode_node.bdecode(byte_vector) introuvable")
            if OCTETS + "    ret.swigKeep" not in t:
                t = t.replace(OCTETS, OCTETS + "    ret.swigKeep(buffer);\n")
        textes[f] = t
    for c in sorted(enfants):
        f = dossier / f"{c}.java"
        t = textes.get(f)
        if t is None or CHAMP not in t:
            sys.exit(f"garder-parent.py : {c}.java sans champ swigCPtr")
        if "garder-parent.py" not in t:
            textes[f] = t.replace(CHAMP, GARDE.format(c=c), 1)
    for f, t in textes.items():
        if t != f.read_text(encoding="utf-8"):
            f.write_text(t, encoding="utf-8")
    print(f"garder-parent.py : {len(enfants)} classes gardent l'objet dont elles viennent")
    return 0


if __name__ == "__main__":
    sys.exit(main(pathlib.Path(sys.argv[1])))
