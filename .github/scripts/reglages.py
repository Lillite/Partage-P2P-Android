#!/usr/bin/env python3
"""Génère et vérifie docs/REGLAGES.md depuis le code.

Les réglages de l'appli sont des classes Kotlin @Serializable (UserSettings et tout ce
qu'elle contient). Ce script les lit, avec la valeur par défaut écrite dans le code, le
commentaire du code, le libellé et l'aide affichés dans l'appli quand le catalogue des
réglages BitTorrent les donne, et les valeurs des profils BitTorrent.

    python3 .github/scripts/reglages.py            # vérifie que docs/REGLAGES.md est à jour
    python3 .github/scripts/reglages.py --ecrire   # le régénère

Sortie : 0 si le document correspond au code, 1 sinon (avec la marche à suivre).
"""
import difflib
import os
import re
import sys

RACINE = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
DOC = os.path.join("docs", "REGLAGES.md")
PREFS = "app/src/main/kotlin/fr/lillite/partage/Prefs.kt"
BT = "net-bittorrent/src/main/kotlin/fr/lillite/partage/bittorrent/BtSettings.kt"
CATALOGUE = "net-bittorrent/src/main/kotlin/fr/lillite/partage/bittorrent/BtSettingsCatalog.kt"

# Classes documentées, dans l'ordre, avec leur titre et où on les règle dans l'appli.
CLASSES = [
    ("UserSettings", PREFS, "Réglages généraux", "Réglages (écran principal) et ses sous-pages"),
    ("EmuleSettings", PREFS, "eMule (eD2k et Kad)", "Réglages › eMule ; champ `emule` de UserSettings"),
    ("BtSettings", BT, "BitTorrent (moteur libtorrent)", "Réglages › BitTorrent ; champ `bt` de UserSettings"),
    ("FilesSettings", PREFS, "Fichiers terminés", "Réglages › Fichiers ; champ `files` de UserSettings"),
    ("AddPreset", PREFS, "Préréglages d'ajout de liens ed2k", "Réglages › eMule › Préréglages d'ajout"),
    ("NameRule", PREFS, "Règles de nettoyage des noms", "Réglages › Fichiers › Noms"),
    ("Indexer", PREFS, "Indexeurs Torznab ou flux de recherche ajoutés", "Réglages › Recherche › Indexeurs"),
]

# Les commentaires du code nomment parfois le mainteneur : la documentation publique ne nomme personne.
NEUTRE = [(re.compile(r"\bIdriss's\b"), "the maintainer's"), (re.compile(r"\bIdriss\b"), "the maintainer")]


def lire(chemin):
    with open(os.path.join(RACINE, chemin), encoding="utf-8") as fh:
        return fh.read()


def neutre(texte):
    for rx, rep in NEUTRE:
        texte = rx.sub(rep, texte)
    return texte


def corps_entre_parentheses(texte, debut):
    """Texte entre la parenthèse ouvrante à `debut` et sa fermante (chaînes et commentaires sautés)."""
    profondeur, i, n = 0, debut, len(texte)
    while i < n:
        c = texte[i]
        if texte.startswith("//", i):
            i = texte.index("\n", i)
            continue
        if texte.startswith("/*", i):
            i = texte.index("*/", i) + 2
            continue
        if c == '"':
            if texte.startswith('"""', i):
                i = texte.index('"""', i + 3) + 3
                continue
            i += 1
            while texte[i] != '"':
                i += 2 if texte[i] == "\\" else 1
            i += 1
            continue
        if c in "([{":
            profondeur += 1
        elif c in ")]}":
            profondeur -= 1
            if profondeur == 0:
                return texte[debut + 1:i], i
        i += 1
    raise ValueError("parenthèse non fermée")


def decouper_arguments(corps):
    """Découpe une liste de paramètres Kotlin au niveau 0, en gardant les commentaires qui précèdent chacun."""
    parts, cur, prof, i = [], "", 0, 0
    while i < len(corps):
        c = corps[i]
        if corps.startswith("//", i):
            j = corps.find("\n", i)
            j = len(corps) if j < 0 else j
            cur += corps[i:j]
            i = j
            continue
        if corps.startswith("/*", i):
            j = corps.index("*/", i) + 2
            cur += corps[i:j]
            i = j
            continue
        if c == '"':
            j = i + 1
            while corps[j] != '"':
                j += 2 if corps[j] == "\\" else 1
            cur += corps[i:j + 1]
            i = j + 1
            continue
        if c in "([{<":
            prof += 1
        elif c in ")]}>":
            prof -= 1
        if c == "," and prof == 0:
            parts.append(cur)
            cur = ""
        else:
            cur += c
        i += 1
    if cur.strip():
        parts.append(cur)
    return parts


def nettoyer_kdoc(bloc):
    lignes = []
    for l in bloc.splitlines():
        l = l.strip()
        l = re.sub(r"^/\*\*|\*/$|^\*", "", l).strip()
        if l:
            lignes.append(l)
    return " ".join(lignes)


def champs(nom_classe, chemin):
    texte = lire(chemin)
    m = re.search(r"data class " + nom_classe + r"\(", texte)
    if not m:
        raise SystemExit("Classe %s introuvable dans %s" % (nom_classe, chemin))
    corps, _ = corps_entre_parentheses(texte, m.end() - 1)
    resultat, section = [], None
    for part in decouper_arguments(corps):
        commentaires = re.findall(r"/\*\*.*?\*/|//[^\n]*", part, re.S)
        code = re.sub(r"/\*.*?\*/|//[^\n]*", "", part, flags=re.S).strip()
        for c in commentaires:
            if c.startswith("//"):
                titre = re.sub(r"^//\s*-*\s*|\s*-*\s*$", "", c).strip()
                if titre:
                    section = titre
        mv = re.match(r"(?:override\s+)?val\s+(\w+)\s*:\s*(.+?)(?:\s*=\s*(.*))?$", code, re.S)
        if not mv:
            continue
        doc = " ".join(nettoyer_kdoc(c) for c in commentaires if c.startswith("/**"))
        defaut = re.sub(r"\s+", " ", (mv.group(3) or "").strip())
        resultat.append({
            "nom": mv.group(1), "type": re.sub(r"\s+", " ", mv.group(2).strip()),
            "defaut": defaut or "(obligatoire)", "doc": neutre(doc), "section": section,
        })
    return resultat


def catalogue_bt():
    """Libellé et aide affichés dans l'appli pour chaque réglage BitTorrent."""
    texte = lire(CATALOGUE)
    res = {}
    rx = re.compile(r'(?:bool|num|choice|text)\("(\w+)",\s*S\.(\w+),\s*"((?:[^"\\]|\\.)*)",\s*"((?:[^"\\]|\\.)*)"')
    for m in rx.finditer(texte):
        res[m.group(1)] = (m.group(3), m.group(4).replace('\\"', '"'), m.group(2))
    sections = dict(re.findall(r'^\s*(\w+)\("([^"]+)",\s*"[^"]*"\)', texte, re.M))
    return res, sections


def profils_bt():
    """{profil: {champ: valeur}} lus dans BtSettings.preset()."""
    texte = lire(BT)
    m = re.search(r"fun preset\(p: BtProfile\): BtSettings = when \(p\) \{", texte)
    corps, _ = corps_entre_parentheses(texte, m.end() - 1)
    profils = {}
    for mp in re.finditer(r"BtProfile\.(\w+) -> (BtSettings|preset\(BtProfile\.(\w+)\)\.copy)\(", corps):
        args, _ = corps_entre_parentheses(corps, mp.end() - 1)
        valeurs = dict(profils.get(mp.group(3), {})) if mp.group(3) else {}
        for a in decouper_arguments(args):
            a = re.sub(r"/\*.*?\*/|//[^\n]*", "", a, flags=re.S).strip()
            if "=" in a:
                k, v = a.split("=", 1)
                if k.strip() != "profile":
                    valeurs[k.strip()] = re.sub(r"\s+", " ", v.strip())
        profils[mp.group(1)] = valeurs
    return profils


def cellule(t):
    return t.replace("|", "\\|").replace("\n", " ") or "—"


def generer():
    o = []
    o.append("# Réglages de Partage P2P")
    o.append("")
    o.append("Document **généré depuis le code** par `.github/scripts/reglages.py` : chaque réglage, son type, sa valeur")
    o.append("par défaut telle qu'écrite dans le code, et ce qu'il fait. Le contrôle `reglages.py` échoue à chaque pull")
    o.append("request si ce document ne correspond plus au code ; pour le mettre à jour :")
    o.append("`python3 .github/scripts/reglages.py --ecrire`.")
    o.append("")
    o.append("## Comment les réglages sont gardés")
    o.append("")
    o.append("- Tous les réglages forment un seul objet `UserSettings` (Kotlin, `@Serializable`), enregistré en JSON dans les")
    o.append("  préférences privées de l'appli (`Prefs.kt`, clé `v1`). Une clé inconnue d'une version plus récente est")
    o.append("  conservée telle quelle (`keepUnknownKeys`) : revenir à une version antérieure ne perd rien.")
    o.append("- **Valeurs par défaut au maximum utile** (règle du mainteneur, 9 déc. 2026) : sources, pairs, connexions,")
    o.append("  recherches et débits sont réglés au plus haut sans risque pour le téléphone ; seuls restent les garde-fous")
    o.append("  réels (mémoire, nombre de sockets, bannissement par les serveurs et les trackers).")
    o.append("- **Migrations** : `migrate()` applique une seule fois aux réglages enregistrés avant le 9 déc. 2026 les")
    o.append("  nouvelles valeurs (`EmuleSettings.unlimited()`, `withSources()`, `UserSettings.maxed()`), sans toucher")
    o.append("  une valeur que l'utilisateur avait changée.")
    o.append("- **BitTorrent** : `bt` vaut `null` jusqu'au premier lancement, qui choisit un profil selon la mémoire du")
    o.append("  téléphone (`BtProfile.recommended` : « Vitesse maximale » à partir de 7 Go, sinon « Équilibré »). Chaque")
    o.append("  profil part des valeurs par défaut ci-dessous et en change certaines (tableau des profils).")
    o.append("  L'éditeur expert de l'appli permet aussi de régler n'importe quel réglage de libtorrent par son nom")
    o.append("  (`rawOverrides`).")
    o.append("- La colonne « Description » reprend le commentaire du code (en anglais) quand l'appli n'affiche pas")
    o.append("  d'aide pour ce réglage ; « — » : pas de commentaire, le nom suffit.")
    o.append("")
    cat, sections = catalogue_bt()
    total = 0
    for nom, chemin, titre, ou in CLASSES:
        liste = champs(nom, chemin)
        total += len(liste)
        o.append("## %s (`%s`, %d réglages)" % (titre, nom, len(liste)))
        o.append("")
        o.append("Où : %s. Code : `%s`." % (ou, chemin))
        o.append("")
        if nom == "BtSettings":
            o.append("| Réglage | Type | Défaut | Libellé dans l'appli | Aide affichée ou commentaire du code |")
            o.append("|---|---|---|---|---|")
        else:
            o.append("| Réglage | Type | Défaut | Description (commentaire du code) |")
            o.append("|---|---|---|---|")
        section = None
        for c in liste:
            if nom == "BtSettings":
                libelle, aide, sec = cat.get(c["nom"], ("", "", None))
                sec_titre = sections.get(sec) if sec else c["section"]
                if sec_titre and sec_titre != section:
                    section = sec_titre
                    o.append("| **%s** | | | | |" % cellule(section))
                o.append("| `%s` | `%s` | `%s` | %s | %s |" % (c["nom"], cellule(c["type"]), cellule(c["defaut"]), cellule(libelle), cellule(aide or c["doc"])))
            else:
                if c["section"] and c["section"] != section:
                    section = c["section"]
                    o.append("| **%s** | | | |" % cellule(section))
                o.append("| `%s` | `%s` | `%s` | %s |" % (c["nom"], cellule(c["type"]), cellule(c["defaut"]), cellule(c["doc"])))
        o.append("")
    profils = profils_bt()
    noms = list(profils)
    champs_profils = sorted({k for v in profils.values() for k in v})
    o.append("## Profils BitTorrent (`BtSettings.preset`)")
    o.append("")
    o.append("Valeurs que chaque profil change par rapport aux défauts ci-dessus (« — » : valeur par défaut).")
    o.append("Le profil « Données mobiles » reprend « Vitesse maximale » sauf le nombre de connexions : derrière")
    o.append("l'adresse partagée d'un opérateur (CGNAT), chaque pair occupe un des quelques centaines de ports que")
    o.append("l'opérateur attribue au téléphone, partagés avec eMule et les autres applis.")
    o.append("")
    o.append("| Réglage | " + " | ".join("`%s`" % n for n in noms) + " |")
    o.append("|---|" + "---|" * len(noms))
    for k in champs_profils:
        o.append("| `%s` | " % k + " | ".join(cellule("`%s`" % profils[n][k]) if k in profils[n] else "—" for n in noms) + " |")
    o.append("")
    o.append("Total : %d réglages documentés." % total)
    o.append("")
    return "\n".join(o)


def main():
    attendu = generer()
    chemin = os.path.join(RACINE, DOC)
    if "--ecrire" in sys.argv:
        with open(chemin, "w", encoding="utf-8") as fh:
            fh.write(attendu)
        print("docs/REGLAGES.md régénéré.")
        return 0
    actuel = open(chemin, encoding="utf-8").read() if os.path.exists(chemin) else ""
    if actuel == attendu:
        print("docs/REGLAGES.md correspond au code.")
        return 0
    diff = list(difflib.unified_diff(actuel.splitlines(), attendu.splitlines(), "docs/REGLAGES.md (actuel)", "attendu d'après le code", lineterm="", n=0))
    print("\n".join(diff[:80]))
    msg = "docs/REGLAGES.md ne correspond plus au code : lancer « python3 .github/scripts/reglages.py --ecrire » et joindre le fichier à la PR."
    print("::error::" + msg if os.environ.get("GITHUB_ACTIONS") else msg)
    return 1


if __name__ == "__main__":
    sys.exit(main())
