#!/usr/bin/env python3
"""Résume un vidage du tas Java (HPROF d'Android) : ce qui le remplit (ticket #192).

Écrit dans le journal de la CI, lisible sans télécharger l'artefact :
- les classes qui occupent le plus de place dans le tas de l'appli (taille propre des objets) ;
- les classes de l'appli (fr.lillite) les plus nombreuses ;
- pour les plus gros objets, la chaîne de ceux qui les gardent en vie (champ par champ),
  jusqu'à un champ statique ou une racine du ramasse-miettes.

Les tas « image » et « zygote » (partagés par toutes les applis Android) sont ignorés.
Usage : resume-tas-gardiens.py <fichier.hprof> [nombre de lignes]
        resume-tas-gardiens.py --chemins <classe> <fichier.hprof>  (qui garde un objet : fuite, PF-E4)
"""
import mmap
import struct
import sys

# Taille d'une valeur par type HPROF ; 2 = référence (taille des identifiants).
TAILLES = {4: 1, 5: 2, 6: 4, 7: 8, 8: 1, 9: 2, 10: 4, 11: 8}
NOMS_PRIMITIFS = {4: "boolean[]", 5: "char[]", 6: "float[]", 7: "double[]", 8: "byte[]", 9: "short[]", 10: "int[]", 11: "long[]"}
# Sous-enregistrements de racines : nombre d'octets après l'identifiant de l'objet.
RACINES = {0xFF: 0, 0x01: None, 0x02: 8, 0x03: 8, 0x04: 4, 0x05: 0, 0x06: 4, 0x07: 0, 0x08: 8,
           0x89: 0, 0x8A: 0, 0x8B: 0, 0x8C: 0, 0x8D: 0, 0x8E: 8, 0x90: 0}
TAS_IGNORES = {"image", "zygote"}
NIVEAUX = 10


class Tas:
    def __init__(self, data, tous=False):
        self.d = data
        # tous : garde aussi les objets des tas « image » et « zygote » (chemins de fuite, PF-E4)
        self.tous = tous
        fin = data.find(b"\0")
        self.id = struct.unpack_from(">I", data, fin + 1)[0]
        self.debut = fin + 1 + 4 + 8
        self.chaines = {}
        self.noms_classes = {}  # objet classe → nom
        self.classes = {}  # objet classe → (super, champs [(nom, type)], références statiques)
        self.objets = {}  # objet → (genre, classe ou type, décalage, longueur, taille propre)
        self.racines = set()
        self._dispositions = {}
        self.lire()

    def ident(self, pos):
        return struct.unpack_from(">I" if self.id == 4 else ">Q", self.d, pos)[0]

    def lire(self):
        d, pos, n = self.d, self.debut, len(self.d)
        while pos + 9 <= n:
            tag, _, longueur = struct.unpack_from(">BII", d, pos)
            pos += 9
            fin = pos + longueur
            if tag == 0x01:
                self.chaines[self.ident(pos)] = d[pos + self.id:fin].decode("utf-8", "replace")
            elif tag == 0x02:
                self.noms_classes[self.ident(pos + 4)] = self.ident(pos + 8 + self.id)
            elif tag in (0x0C, 0x1C):
                self.segment(pos, fin)
            pos = fin
        self.noms_classes = {c: self.chaines.get(s, "?").replace("/", ".") for c, s in self.noms_classes.items()}

    def segment(self, pos, fin):
        d, i = self.d, self.id
        tas = "default"
        while pos < fin:
            st = d[pos]
            pos += 1
            if st in RACINES:
                self.racines.add(self.ident(pos))
                pos += i + (i if RACINES[st] is None else RACINES[st])
            elif st == 0xFE:  # HEAP_DUMP_INFO (Android) : tas des objets qui suivent
                tas = self.chaines.get(self.ident(pos + 4), "?")
                pos += 4 + i
            elif st == 0x20:  # CLASS_DUMP
                classe = self.ident(pos)
                parent = self.ident(pos + i + 4)
                pos += i + 4 + 6 * i + 4
                (nb,) = struct.unpack_from(">H", d, pos)
                pos += 2
                for _ in range(nb):
                    t = d[pos + 2]
                    pos += 3 + (i if t == 2 else TAILLES[t])
                (nb,) = struct.unpack_from(">H", d, pos)
                pos += 2
                statiques = []
                for _ in range(nb):
                    nom, t = self.ident(pos), d[pos + i]
                    pos += i + 1
                    if t == 2:
                        statiques.append((self.chaines.get(nom, "?"), self.ident(pos)))
                    pos += i if t == 2 else TAILLES[t]
                (nb,) = struct.unpack_from(">H", d, pos)
                pos += 2
                champs = []
                for _ in range(nb):
                    champs.append((self.ident(pos), d[pos + i]))
                    pos += i + 1
                self.classes[classe] = (parent, champs, statiques)
            elif st == 0x21:  # INSTANCE_DUMP
                obj, classe = self.ident(pos), self.ident(pos + i + 4)
                (longueur,) = struct.unpack_from(">I", d, pos + 2 * i + 4)
                debut = pos + 2 * i + 8
                if self.tous or tas not in TAS_IGNORES:
                    self.objets[obj] = ("o", classe, debut, longueur, longueur)
                pos = debut + longueur
            elif st == 0x22:  # OBJECT_ARRAY_DUMP
                obj = self.ident(pos)
                (nb,) = struct.unpack_from(">I", d, pos + i + 4)
                classe = self.ident(pos + i + 8)
                debut = pos + 2 * i + 8
                if self.tous or tas not in TAS_IGNORES:
                    self.objets[obj] = ("a", classe, debut, nb, nb * i)
                pos = debut + nb * i
            elif st == 0x23:  # PRIMITIVE_ARRAY_DUMP
                obj = self.ident(pos)
                nb, t = struct.unpack_from(">IB", d, pos + i + 4)
                if self.tous or tas not in TAS_IGNORES:
                    self.objets[obj] = ("p", t, 0, nb, nb * TAILLES[t])
                pos += i + 9 + nb * TAILLES[t]
            elif st == 0xC3:  # PRIMITIVE_ARRAY_NODATA (Android)
                pos += i + 9
            else:
                raise ValueError(f"sous-enregistrement inconnu 0x{st:02x}")

    def nom(self, obj):
        genre, c, _, _, _ = self.objets[obj]
        if genre == "p":
            return NOMS_PRIMITIFS[c]
        return self.noms_classes.get(c, f"classe@{c:x}")

    def champs(self, classe):
        """Champs d'une instance, dans l'ordre du vidage : la classe, puis ses parents."""
        out = []
        while classe in self.classes:
            parent, champs, _ = self.classes[classe]
            out += champs
            classe = parent
        return out

    def disposition(self, classe):
        """(décalage, nom) de chaque champ référence d'une instance de la classe, gardé en cache."""
        if classe not in self._dispositions:
            pos, refs = 0, []
            for nom, t in self.champs(classe):
                if t == 2:
                    refs.append((pos, self.chaines.get(nom, "?")))
                pos += self.id if t == 2 else TAILLES[t]
            self._dispositions[classe] = refs
        return self._dispositions[classe]

    def references(self, obj):
        """(nom du champ, objet référencé) de chaque référence portée par l'objet."""
        genre, c, debut, longueur, _ = self.objets[obj]
        if genre == "a":
            for k in range(longueur):
                yield f"[{k}]", self.ident(debut + k * self.id)
        elif genre == "o":
            for decalage, nom in self.disposition(c):
                yield nom, self.ident(debut + decalage)

    def gardiens(self, cibles):
        """Pour chaque cible, un objet (ou champ statique) qui la référence."""
        trouves = {}
        for classe, (_, _, statiques) in self.classes.items():
            for nom, ref in statiques:
                if ref in cibles and ref not in trouves:
                    trouves[ref] = ("statique", f"{self.noms_classes.get(classe, '?')}.{nom}")
        for obj in self.objets:
            if len(trouves) == len(cibles):
                break
            for champ, ref in self.references(obj):
                if ref in cibles and ref not in trouves:
                    trouves[ref] = ("objet", obj, champ)
        return trouves


def resume(chemin, lignes=25):
    with open(chemin, "rb") as f:
        data = mmap.mmap(f.fileno(), 0, access=mmap.ACCESS_READ)
        tas = Tas(data)
        par_classe = {}
        for obj, (_, _, _, _, taille) in tas.objets.items():
            n = tas.nom(obj)
            nb, octets = par_classe.get(n, (0, 0))
            par_classe[n] = (nb + 1, octets + taille)
        total = sum(o for _, o in par_classe.values())
        out = [f"Tas de l'appli : {total / 1048576:.1f} Mo dans {len(tas.objets)} objets (tas image et zygote ignorés)", "",
               "Classes qui prennent le plus de place (taille propre) :"]
        for n, (nb, octets) in sorted(par_classe.items(), key=lambda x: -x[1][1])[:lignes]:
            out.append(f"  {octets / 1048576:8.1f} Mo  {nb:9d}  {n}")
        out += ["", "Classes de l'appli les plus nombreuses :"]
        appli = [(n, v) for n, v in par_classe.items() if n.startswith("fr.lillite.")]
        for n, (nb, octets) in sorted(appli, key=lambda x: -x[1][0])[:lignes]:
            out.append(f"  {nb:9d}  {octets / 1048576:8.1f} Mo  {n}")
        # Les 3 plus gros objets, puis un exemplaire de chacune des 3 classes qui pèsent le plus :
        # un tas rempli de petits objets est ainsi expliqué aussi.
        gros = sorted(tas.objets, key=lambda o: -tas.objets[o][4])[:3]
        lourdes = [n for n, _ in sorted(par_classe.items(), key=lambda x: -x[1][1])[:3]]
        for n in lourdes:
            exemple = next((o for o in tas.objets if o not in gros and tas.nom(o) == n), None)
            if exemple is not None:
                gros.append(exemple)
        out += ["", "Qui garde les plus gros objets et un exemplaire des classes les plus lourdes (jusqu'à la racine) :"]
        chaines = {o: [f"{tas.nom(o)} ({tas.objets[o][4] / 1048576:.1f} Mo)"] for o in gros}
        bout = {o: o for o in gros}
        for _ in range(NIVEAUX):
            cibles = {b for o, b in bout.items() if b is not None and b not in tas.racines}
            if not cibles:
                break
            trouves = tas.gardiens(cibles)
            for o, b in list(bout.items()):
                if b is None or b in tas.racines:
                    continue
                g = trouves.get(b)
                if g is None:
                    chaines[o].append("(gardien introuvable)")
                    bout[o] = None
                elif g[0] == "statique":
                    chaines[o].append(f"champ statique {g[1]}")
                    bout[o] = None
                else:
                    chaines[o].append(f"{tas.nom(g[1])}.{g[2]}")
                    bout[o] = g[1]
        for o in gros:
            if bout[o] is not None and bout[o] in tas.racines:
                chaines[o].append("(racine)")
            out.append("  " + " ← ".join(chaines[o]))
        return "\n".join(out)


def chemins(chemin, classe, maximum=3):
    """
    PF-E4 : pour chaque objet de [classe] encore en vie, le plus court chemin depuis une racine du
    ramasse-miettes ou un champ statique, champ par champ. Les références faibles (referent) ne
    comptent pas : elles ne retiennent rien. Sert à nommer ce qui garde un écran fermé (fuite).
    """
    from collections import deque
    with open(chemin, "rb") as f:
        data = mmap.mmap(f.fileno(), 0, access=mmap.ACCESS_READ)
        tas = Tas(data, tous=True)
        cibles = {o for o, v in tas.objets.items() if v[0] == "o" and tas.nom(o) == classe}
        parent = {}
        file = deque()
        # racines, puis les classes (leurs champs statiques vivent tant que leur chargeur vit)
        for r in list(tas.racines) + list(tas.classes):
            if r not in parent:
                parent[r] = None
                file.append(r)
        trouvees = []
        while file and len(trouvees) < len(cibles):
            n = file.popleft()
            if n in cibles:
                trouvees.append(n)
            if n in tas.classes and n not in tas.objets:
                aretes = [(f"statique {nom}", ref) for nom, ref in tas.classes[n][2]]
            elif n in tas.objets:
                aretes = [(c, r) for c, r in tas.references(n) if c != "referent"]
            else:
                aretes = []
            for champ, ref in aretes:
                if ref and ref not in parent:
                    parent[ref] = (n, champ)
                    file.append(ref)

        def nom(n):
            if n in tas.objets:
                return tas.nom(n)
            return "classe " + tas.noms_classes.get(n, f"@{n:x}")

        out = [f"{len(cibles)} objet(s) {classe} dans le tas, {len(trouvees)} retenu(s) par un chemin fort :"]
        for c in trouvees[:maximum]:
            pas = []
            n = c
            while parent.get(n) is not None:
                p, champ = parent[n]
                pas.append(f"{nom(p)}.{champ}")
                n = p
            depart = "racine" if n in tas.racines else "champ statique"
            out.append(f"  {classe} ← " + " ← ".join(pas) + f" ({depart})")
        return "\n".join(out)


if __name__ == "__main__":
    if sys.argv[1] == "--chemins":
        print(chemins(sys.argv[3], sys.argv[2]))
    else:
        print(resume(sys.argv[1], int(sys.argv[2]) if len(sys.argv) > 2 else 25))
