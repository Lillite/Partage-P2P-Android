#!/usr/bin/env python3
"""Relevé lisible d'un vidage du tas Java d'Android (fichier HPROF de `am dumpheap`).

Les artefacts de la CI ne se téléchargent pas toujours : quand le singe fait planter l'appli par
manque de mémoire (OutOfMemoryError, ticket #192), ce relevé s'affiche directement dans le
journal du job. Il donne, pour le tas de l'appli seulement (ni « image » ni « zygote », partagés
par tout le système) :
- les classes qui occupent le plus de place (taille propre de leurs objets, et leur nombre) ;
- les plus gros objets un par un (souvent un tableau qui grossit sans fin).

Lit le format brut d'Android (sous-enregistrements propres à ART compris) comme le format
standard produit par `hprof-conv`, sans dépendance. Usage : releve-tas.py fichier.hprof [N]
"""

import struct
import sys

TAILLE_TYPE = {2: None, 4: 1, 5: 2, 6: 4, 7: 8, 8: 1, 9: 2, 10: 4, 11: 8}  # 2 = objet (taille d'un id)
NOM_TYPE = {4: "boolean", 5: "char", 6: "float", 7: "double", 8: "byte", 9: "short", 10: "int", 11: "long"}


class Lecteur:
    def __init__(self, donnees):
        self.d = donnees
        self.p = 0
        self.id = 4

    def u1(self):
        v = self.d[self.p]
        self.p += 1
        return v

    def u2(self):
        v = struct.unpack_from(">H", self.d, self.p)[0]
        self.p += 2
        return v

    def u4(self):
        v = struct.unpack_from(">I", self.d, self.p)[0]
        self.p += 4
        return v

    def ident(self):
        v = int.from_bytes(self.d[self.p:self.p + self.id], "big")
        self.p += self.id
        return v

    def saute(self, n):
        self.p += n


def taille(type_, id_):
    t = TAILLE_TYPE.get(type_)
    if type_ == 2:
        return id_
    if t is None:
        raise ValueError("type de valeur inconnu %d" % type_)
    return t


# Racines et marqueurs : nombre d'octets à sauter après l'étiquette, en fonction de la taille d'un id.
RACINES = {
    0xFF: lambda i: i,            # racine inconnue
    0x01: lambda i: 2 * i,        # référence JNI globale
    0x02: lambda i: i + 8,        # référence JNI locale
    0x03: lambda i: i + 8,        # variable locale Java
    0x04: lambda i: i + 4,        # pile native
    0x05: lambda i: i,            # classe système
    0x06: lambda i: i + 4,        # bloc de fil
    0x07: lambda i: i,            # moniteur utilisé
    0x08: lambda i: i + 8,        # objet fil
    0x89: lambda i: i,            # ART : chaîne internée
    0x8A: lambda i: i,            # ART : en finalisation
    0x8B: lambda i: i,            # ART : débogueur
    0x8C: lambda i: i,            # ART : nettoyage de références
    0x8D: lambda i: i,            # ART : interne à la VM
    0x8E: lambda i: i + 8,        # ART : moniteur JNI
    0x90: lambda i: i,            # ART : objet injoignable
}


def lire(donnees):
    """Renvoie (par_classe, objets) pour le tas de l'appli : {classe: [octets, nombre]} et [(octets, classe)]."""
    r = Lecteur(donnees)
    fin_entete = donnees.index(b"\0")
    r.p = fin_entete + 1
    r.id = r.u4()
    r.saute(8)  # date
    chaines, nom_classe = {}, {}
    par_classe = {}  # clé (nom affiché) -> [octets, nombre]
    objets = []  # (octets, nom)
    instances_en_attente = []  # (id de classe, octets) : la classe peut être décrite plus loin
    tas = "app"

    def compte(cle, octets):
        e = par_classe.setdefault(cle, [0, 0])
        e[0] += octets
        e[1] += 1

    while r.p < len(donnees):
        etiquette = r.u1()
        r.saute(4)
        longueur = r.u4()
        debut = r.p
        if debut + longueur > len(donnees):
            raise ValueError("vidage tronqué : enregistrement de %d octets à l'octet %d, fichier de %d" % (longueur, debut, len(donnees)))
        if etiquette == 0x01:  # chaîne
            sid = r.ident()
            chaines[sid] = donnees[r.p:debut + longueur].decode("utf-8", "replace")
        elif etiquette == 0x02:  # classe chargée
            r.saute(4)
            cid = r.ident()
            r.saute(4)
            nom_classe[cid] = r.ident()
        elif etiquette in (0x0C, 0x1C):  # vidage du tas (ou segment)
            fin = debut + longueur
            while r.p < fin:
                sous = r.u1()
                if sous in RACINES:
                    r.saute(RACINES[sous](r.id))
                elif sous == 0xFE:  # ART : nom du tas qui suit
                    r.saute(4)
                    tas = chaines.get(r.ident(), "?")
                elif sous == 0x20:  # description d'une classe
                    r.saute(r.id + 4 + 6 * r.id)
                    r.saute(4)  # taille d'un objet de la classe : chaque objet donne la sienne
                    for _ in range(r.u2()):  # constantes
                        r.saute(2)
                        r.saute(taille(r.u1(), r.id))
                    for _ in range(r.u2()):  # champs statiques
                        r.saute(r.id)
                        r.saute(taille(r.u1(), r.id))
                    r.saute(r.u2() * (r.id + 1))  # champs d'instance
                elif sous == 0x21:  # objet
                    r.saute(r.id + 4)
                    cid = r.ident()
                    n = r.u4()
                    r.saute(n)
                    if tas == "app":
                        instances_en_attente.append((cid, n))
                elif sous == 0x22:  # tableau d'objets
                    r.saute(r.id + 4)
                    n = r.u4()
                    cid = r.ident()
                    r.saute(n * r.id)
                    if tas == "app":
                        # L'id est celui de la classe du TABLEAU (nommée « java/lang/Object[] » par ART).
                        instances_en_attente.append((cid, n * r.id))
                elif sous == 0x23:  # tableau de valeurs
                    r.saute(r.id + 4)
                    n = r.u4()
                    t = r.u1()
                    r.saute(n * taille(t, r.id))
                    if tas == "app":
                        cle = NOM_TYPE.get(t, "?") + "[]"
                        compte(cle, n * taille(t, r.id))
                        objets.append((n * taille(t, r.id), cle))
                elif sous == 0xC3:  # ART : tableau de valeurs sans contenu
                    r.saute(r.id + 8 + 1)
                else:
                    raise ValueError("sous-enregistrement inconnu 0x%02X à l'octet %d" % (sous, r.p - 1))
            if r.p != fin:
                raise ValueError("segment du tas incohérent (fin à %d au lieu de %d)" % (r.p, fin))
        r.p = debut + longueur

    def nom(cid):
        return chaines.get(nom_classe.get(cid), "classe 0x%x" % cid).replace("/", ".")

    for cid, n in instances_en_attente:
        cle = nom(cid)
        compte(cle, n)
        objets.append((n, cle))
    return par_classe, objets


def releve(par_classe, objets, n=25):
    total = sum(v[0] for v in par_classe.values())
    lignes = ["Tas de l'appli : %.1f Mo dans %d objets." % (total / 1048576, sum(v[1] for v in par_classe.values())),
              "", "Classes qui occupent le plus de place (taille propre) :",
              "%10s %6s %10s  %s" % ("Ko", "%", "objets", "classe")]
    for cle, (octets, nombre) in sorted(par_classe.items(), key=lambda kv: -kv[1][0])[:n]:
        lignes.append("%10d %5.1f%% %10d  %s" % (octets // 1024, 100.0 * octets / max(total, 1), nombre, cle))
    lignes += ["", "Plus gros objets :"]
    for octets, cle in sorted(objets, key=lambda o: -o[0])[:10]:
        lignes.append("%10d Ko  %s" % (octets // 1024, cle))
    return "\n".join(lignes)


def principal(args):
    if not args:
        print("Usage : releve-tas.py fichier.hprof [N]", file=sys.stderr)
        return 2
    with open(args[0], "rb") as f:
        donnees = f.read()
    try:
        par_classe, objets = lire(donnees)
    except (ValueError, IndexError, struct.error) as e:
        print("::warning::Vidage du tas illisible (%s)." % e)
        return 1
    print(releve(par_classe, objets, int(args[1]) if len(args) > 1 else 25))
    return 0


if __name__ == "__main__":
    sys.exit(principal(sys.argv[1:]))
