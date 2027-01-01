#!/usr/bin/env python3
"""Génère et vérifie docs/REGLAGES.md depuis le code.

Les réglages de l'appli sont des classes Kotlin @Serializable (UserSettings et tout ce
qu'elle contient). Ce script les lit, avec la valeur par défaut écrite dans le code, le
commentaire du code, le libellé et l'aide affichés dans l'appli quand le catalogue des
réglages BitTorrent ou eMule les donne, et les valeurs des profils BitTorrent.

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
CATALOGUE_EMULE = "app/src/main/kotlin/fr/lillite/partage/EmuleSettingsCatalog.kt"

# Classes documentées, dans l'ordre, avec leur titre et où on les règle dans l'appli.
CLASSES = [
    ("UserSettings", PREFS, "Réglages généraux", "Réglages (écran principal) et ses sous-pages"),
    ("EmuleSettings", PREFS, "eMule (eD2k et Kad)", "Réglages › eMule ; champ `emule` de UserSettings"),
    ("BtSettings", BT, "BitTorrent (moteur libtorrent)", "Réglages › BitTorrent ; champ `bt` de UserSettings"),
    ("FilesSettings", PREFS, "Fichiers terminés", "Réglages › Fichiers ; champ `files` de UserSettings"),
    ("BtTabSettings", PREFS, "Onglet BitTorrent (affichage, notifications, graphiques)", "Onglet Torrents › Outils › Affichage de la liste ; champ `btTab` de UserSettings"),
    ("DisplaySettings", "app/src/main/kotlin/fr/lillite/partage/Display.kt", "Apparence et affichage", "Réglages › Apparence et affichage ; champ `display` de UserSettings"),
    ("WebPageSettings", "app/src/main/kotlin/fr/lillite/partage/WebPages.kt", "Pages web ouvertes dans l'appli", "Réglages › Apparence et affichage › Pages web ; champ `webPages` de UserSettings"),
    ("BtOrganizeSettings", "net-bittorrent/src/main/kotlin/fr/lillite/partage/bittorrent/BtOrganizeSettings.kt", "Organisation des torrents (dossiers, règles, actions de fin)", "Réglages › BitTorrent › Organisation ; champ `organize` de BtSettings"),
    ("BtAddPreset", "net-bittorrent/src/main/kotlin/fr/lillite/partage/bittorrent/BtOrganizeSettings.kt", "Préréglages d'ajout de torrents", "Réglages › BitTorrent › Organisation › Préréglages"),
    ("BtRule", "net-bittorrent/src/main/kotlin/fr/lillite/partage/bittorrent/BtOrganize.kt", "Règles d'ajout de torrents", "Réglages › BitTorrent › Organisation › Règles"),
    ("BtAutomationSettings", "net-bittorrent/src/main/kotlin/fr/lillite/partage/bittorrent/BtAutomationSettings.kt", "Automatisation, débits avancés et sécurité BitTorrent", "Réglages › BitTorrent › Automatisation, Débits avancés, Sécurité ; champ `automation` de BtSettings"),
    ("AddPreset", PREFS, "Préréglages d'ajout de liens ed2k", "Réglages › eMule › Préréglages d'ajout"),
    ("NameRule", PREFS, "Règles de nettoyage des noms", "Réglages › Fichiers › Noms"),
    ("Indexer", PREFS, "Indexeurs Torznab ou flux de recherche ajoutés", "Réglages › Recherche › Indexeurs"),
]

# La documentation publique ne nomme personne. Les noms à remplacer par « the maintainer » viennent
# de la variable d'environnement PARTAGE_NOMS_PRIVES (noms séparés par des virgules, fournie en CI par
# un secret du dépôt) : aucun nom, même sous forme d'empreinte, n'est écrit dans le dépôt.
PERSONNES = {n.strip().lower() for n in os.environ.get("PARTAGE_NOMS_PRIVES", "").split(",") if n.strip()}


def lire(chemin):
    with open(os.path.join(RACINE, chemin), encoding="utf-8") as fh:
        return fh.read()


def neutre(texte):
    def remplacer(m):
        if m.group(1).lower() not in PERSONNES:
            return m.group(0)
        return "the maintainer's" if m.group(2) else "the maintainer"
    return re.sub(r"\b([A-Z][a-z]+)('s)?\b", remplacer, texte)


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
        if c == "'":
            j = i + 1
            while texte[j] != "'":
                j += 2 if texte[j] == "\\" else 1
            i = j + 1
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
    """Découpe une liste de paramètres Kotlin au niveau 0, en gardant les commentaires qui précèdent chacun.

    Les chevrons ne comptent que dans le type (avant « = ») : « 1 > 0 » ou « (Int) -> Int » dans
    une valeur ne changent pas l'imbrication. Chaînes et caractères (« ',' ») sont sautés.
    """
    parts, cur, prof, chevrons, i = [], "", 0, 0, 0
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
            if corps.startswith('"""', i):
                j = corps.index('"""', i + 3) + 3
                cur += corps[i:j]
                i = j
                continue
            j = i + 1
            while corps[j] != '"':
                j += 2 if corps[j] == "\\" else 1
            cur += corps[i:j + 1]
            i = j + 1
            continue
        if c == "'":
            j = i + 1
            while corps[j] != "'":
                j += 2 if corps[j] == "\\" else 1
            cur += corps[i:j + 1]
            i = j + 1
            continue
        dans_type = prof == 0 and "=" not in re.sub(r"/\*.*?\*/|//[^\n]*", "", cur, flags=re.S)
        if c in "([{":
            prof += 1
        elif c in ")]}":
            prof -= 1
        elif c == "<" and dans_type:
            chevrons += 1
        elif c == ">" and dans_type and not cur.endswith("-"):
            chevrons -= 1
        if c == "," and prof == 0 and chevrons == 0:
            parts.append(cur)
            cur = ""
        else:
            cur += c
        i += 1
    if cur.strip():
        parts.append(cur)
    return parts


SECTION_RE = re.compile(r"^//\s*-{2,}\s*(.*?)\s*-*\s*$")


def titre_de_section(brut):
    """« Search (eMule step 7) » -> « Search » ; « Lot S (socle) » -> « Socle » : sans jargon interne."""
    t = re.sub(r"\s*\((?:[^)]*\b(?:step|étape|lot)\b[^)]*)\)", "", brut, flags=re.I)
    m = re.match(r"(?i)^lot \w+ \((.*)\)$", t)
    if m:
        t = m.group(1)
    t = re.sub(r"(?i)^lot \w+\s*:\s*", "", t).strip()
    return t[:1].upper() + t[1:] if t else t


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
            m = SECTION_RE.match(c)
            if m and m.group(1):
                section = titre_de_section(m.group(1))
        mv = re.match(r"(?:override\s+)?val\s+(\w+)\s*:\s*(.+?)(?:\s*=\s*(.*))?$", code, re.S)
        if not mv:
            if code:
                raise SystemExit("%s.%s : paramètre non reconnu (seuls les « val » publics sont des réglages) : %s" % (nom_classe, chemin, code[:80]))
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
    # l'aide peut être coupée en plusieurs chaînes « "…" + "…" » pour les lignes longues
    chaine = r'"(?:[^"\\]|\\.)*"'
    rx = re.compile(r'(?:bool|num|choice|text)\("(\w+)",\s*S\.(\w+),\s*"((?:[^"\\]|\\.)*)",\s*((?:' + chaine + r'\s*\+\s*)*' + chaine + ')(.*)')
    for m in rx.finditer(texte):
        # le champ est celui que lit l'accesseur « { it.champ } » (la clé peut différer du nom du champ)
        g = re.search(r"\{\s*\(?\s*it\.(\w+)", m.group(5))
        champ = g.group(1) if g else m.group(1)
        aide = "".join(p[1:-1] for p in re.findall(chaine, m.group(4)))
        res[champ] = (m.group(3), aide.replace('\\"', '"'), m.group(2))
    sections = dict(re.findall(r'^\s*(\w+)\("([^"]+)",\s*"[^"]*"\)', texte, re.M))
    return res, sections


def catalogue_emule():
    """Libellé, aide et genre (technique, personnel, interne) de chaque réglage eMule (EM-36)."""
    genres = {"T": "technique", "P": "personnel", "I": "interne"}
    # l'aide peut être coupée en plusieurs chaînes « "…" + "…" » pour les lignes longues
    chaine = r'"(?:[^"\\]|\\.)*"'
    rx = re.compile(r'\bs\(\s*"(\w+)",\s*([TPI]),\s*"((?:[^"\\]|\\.)*)",\s*((?:' + chaine + r'\s*\+\s*)*' + chaine + ')')

    def aide(m):
        return "".join(p[1:-1] for p in re.findall(chaine, m.group(4))).replace('\\"', '"')

    return {m.group(1): (m.group(3), aide(m), genres[m.group(2)]) for m in rx.finditer(lire(CATALOGUE_EMULE))}


def profils_bt():
    """{profil: {champ: valeur}} lus dans BtSettings.preset()."""
    texte = lire(BT)
    # RS-92 : preset() relève les torrents actifs selon le téléphone ; les valeurs écrites sont dans presetBeforeRs92()
    m = re.search(r"fun (?:preset|presetBeforeRs92)\(p: BtProfile\): BtSettings = when \(p\) \{", texte)
    corps, _ = corps_entre_parentheses(texte, m.end() - 1)
    profils = {}
    for mp in re.finditer(r"BtProfile\.(\w+) -> (BtSettings|(?:preset|presetBeforeRs92)\(BtProfile\.(\w+)\)\.copy)\(", corps):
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


def constantes_bt():
    return dict(re.findall(r"const val (\w+)\s*=\s*([^\n]+)", lire(BT)))


def classes_imbriquees(deja):
    """Classes @Serializable citées dans le type d'un réglage et absentes de CLASSES (ex. RateSchedule)."""
    index = {}
    for module in os.listdir(RACINE):
        src = os.path.join(RACINE, module, "src", "main")
        if not os.path.isdir(src):
            continue
        for dossier, _, fichiers in os.walk(src):
            for f in fichiers:
                if f.endswith(".kt"):
                    chemin = os.path.relpath(os.path.join(dossier, f), RACINE)
                    for m in re.finditer(r"@Serializable\s+data class (\w+)\(", lire(chemin)):
                        index.setdefault(m.group(1), chemin)
    trouvees, a_voir = [], [(n, c) for n, c, _, _ in CLASSES]
    vues = set(deja)
    while a_voir:
        nom, chemin = a_voir.pop(0)
        for c in champs(nom, chemin):
            for ident in re.findall(r"\b([A-Z]\w+)\b", c["type"]):
                if ident in index and ident not in vues:
                    vues.add(ident)
                    trouvees.append((ident, index[ident]))
                    a_voir.append((ident, index[ident]))
    return trouvees


def cellule(t):
    return t.replace("|", "\\|").replace("\n", " ") or "—"


def generer():
    o = []
    o.append("# Réglages de Partage P2P")
    o.append("")
    o.append("*English: [reader's guide](REGLAGES.en.md).*")
    o.append("")
    o.append("Document **généré depuis le code** par `.github/scripts/reglages.py` : chaque réglage, son type, sa valeur")
    o.append("par défaut telle qu'écrite dans le code, et ce qu'il fait. Le contrôle `reglages.py` échoue à chaque pull")
    o.append("request si ce document ne correspond plus au code ; pour le mettre à jour :")
    o.append("`python3 .github/scripts/reglages.py --ecrire`.")
    o.append("")
    o.append("## Comment les réglages sont gardés")
    o.append("")
    o.append("- Les réglages des écrans Réglages forment un seul objet `UserSettings` (Kotlin, `@Serializable`), enregistré")
    o.append("  en JSON dans les préférences privées de l'appli (`Prefs.kt`, clé `v1`). Une clé inconnue d'une version plus")
    o.append("  récente est conservée telle quelle (`keepUnknownKeys`) : revenir à une version antérieure ne perd rien.")
    o.append("- Quelques états propres à une fonction sont gardés à part, dans d'autres préférences privées, et ne sont")
    o.append("  pas des réglages au sens de ce document : démarrages programmés, état de la messagerie, quota de données")
    o.append("  mobiles. Les clés d'API, passkeys et identifiants des sites, bases de médias, flux RSS, seedbox et")
    o.append("  VirusTotal sont scellés par le coffre Android ; le mot de passe du proxy et la clé d'un indexeur Torznab")
    o.append("  ajouté à la main sont dans `UserSettings`, scellés eux aussi dans le JSON enregistré (`SealedFields`).")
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
    o.append("- Le nombre de réglages de chaque classe et le total sont affichés par le contrôle (journal et résumé du")
    o.append("  robot « Origines et confidentialité de la doc »), jamais écrits ici : deux pull requests qui ajoutaient")
    o.append("  chacune un réglage se heurtaient sur ces nombres.")
    o.append("")
    cat, sections = catalogue_bt()
    cat_emule = catalogue_emule()
    total = 0
    autres = [(n, c, "Réglages imbriqués : `%s`" % n, "champ de type `%s` d'un réglage ci-dessus" % n)
              for n, c in classes_imbriquees([n for n, _, _, _ in CLASSES])]
    for nom, chemin, titre, ou in CLASSES + autres:
        liste = champs(nom, chemin)
        total += len(liste)
        # Pas de nombre dans le titre ni de total en bas : deux PR qui ajoutent chacune un réglage
        # se heurtaient sur ces lignes. Les comptes sont affichés par le contrôle (journal et résumé).
        COMPTES.append((titre, nom, len(liste)))
        o.append("## %s (`%s`)" % (titre, nom))
        o.append("")
        o.append("Où : %s. Code : `%s`." % (ou, chemin))
        o.append("")
        if nom == "BtSettings":
            o.append("| Réglage | Type | Défaut | Libellé dans l'appli | Aide affichée ou commentaire du code |")
            o.append("|---|---|---|---|---|")
        elif nom == "EmuleSettings":
            o.append("« Genre » : un réglage technique revient à sa valeur conseillée avec le bouton « Réglages recommandés »")
            o.append("(Réglages › eMule) ; un réglage personnel n'est jamais changé par ce bouton ; un réglage interne est tenu")
            o.append("par l'appli. Valeur conseillée : celle du profil automatique du téléphone (défaut ci-dessous sur un")
            o.append("téléphone récent ; profil Équilibré sous 3 Go de mémoire ou 4 cœurs). Catalogue : `%s`." % CATALOGUE_EMULE)
            o.append("")
            o.append("| Réglage | Type | Défaut | Genre | Libellé dans l'appli | Aide affichée ou commentaire du code |")
            o.append("|---|---|---|---|---|---|")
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
            elif nom == "EmuleSettings":
                libelle, aide, genre = cat_emule.get(c["nom"], ("", "", ""))
                if c["section"] and c["section"] != section:
                    section = c["section"]
                    o.append("| **%s** | | | | | |" % cellule(section))
                o.append("| `%s` | `%s` | `%s` | %s | %s | %s |" % (c["nom"], cellule(c["type"]), cellule(c["defaut"]), cellule(genre), cellule(libelle), cellule(aide or c["doc"])))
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
    o.append("RS-92 : sur le téléphone, « Vitesse maximale », « Données mobiles » et « Équilibré » relèvent")
    o.append("`activeDownloads`, `activeSeeds` et `activeLimit` à la valeur sûre mesurée pour sa mémoire")
    o.append("(`ActiveLimits.default`, jamais en dessous des valeurs ci-dessous). Le tableau donne les valeurs écrites.")
    o.append("")
    o.append("Valeurs que chaque profil change par rapport aux défauts ci-dessus (« — » : valeur par défaut).")
    o.append("Le profil « Données mobiles » reprend « Vitesse maximale » sauf le nombre de connexions : derrière")
    o.append("l'adresse partagée d'un opérateur (CGNAT), chaque pair occupe un des quelques centaines de ports que")
    o.append("l'opérateur attribue au téléphone, partagés avec eMule et les autres applis.")
    o.append("")
    o.append("| Réglage | " + " | ".join("`%s`" % n for n in noms) + " |")
    o.append("|---|" + "---|" * len(noms))
    for k in champs_profils:
        consts = constantes_bt()

        def valeur(v):
            return "`%s` (= %s)" % (v, consts[v]) if v in consts else "`%s`" % v
        o.append("| `%s` | " % k + " | ".join(cellule(valeur(profils[n][k])) if k in profils[n] else "—" for n in noms) + " |")
    o.append("")
    COMPTES.append(("Total", None, total))
    return "\n".join(o)


COMPTES = []


def afficher_comptes():
    lignes = ["| Classe | Réglages |", "|---|---|"]
    lignes += ["| %s | %d |" % ("**Total**" if nom is None else "%s (`%s`)" % (titre, nom), n) for titre, nom, n in COMPTES]
    texte = "\n".join(lignes) + "\n"
    print("Réglages documentés (calculés depuis le code) :\n" + texte)
    if os.environ.get("GITHUB_STEP_SUMMARY"):
        with open(os.environ["GITHUB_STEP_SUMMARY"], "a", encoding="utf-8") as fh:
            fh.write("## Réglages documentés\n\n" + texte)


def main():
    del COMPTES[:]
    attendu = generer()
    afficher_comptes()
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
    msg = "docs/REGLAGES.md ne correspond plus au code : lancer « python3 .github/scripts/reglages.py --ecrire » et joindre le fichier à la PR (en CI, le fichier régénéré est aussi joint au robot : artefact REGLAGES-regenere)."
    print("::error::" + msg if os.environ.get("GITHUB_ACTIONS") else msg)
    return 1


if __name__ == "__main__":
    sys.exit(main())
