#!/usr/bin/env python3
"""Contrôle « origines » (docs/ORIGINES.md et docs/PROJETS.md).

1. Tout identifiant de cahier cité dans le code, les tests ou les scripts
   (CF-12, BU-47, ED-15, JR-9, OPT-4, P-7, FX-3, BB-1, AF-2, SE-19, MOD-30, BT-01,
   RE-10, SB-2, OUT-5, CT-1, EM-12, LA-1, LB-1, RS-8, SV-3, RX-14, OE-3) doit avoir sa ligne dans docs/ORIGINES.md. Les familles
   T-n (trackers publics) et PR-n (fonctions sans cahier) ne sont pas cherchées
   dans le code : « T-4 » ou « PR-3 » y désignent trop souvent autre chose.
2. Toute dépendance déclarée (catalogue Gradle, versions forcées, composants
   natifs, actions GitHub, images Docker) doit être citée dans docs/PROJETS.md.
3. Les liens de PROJETS.md doivent être chiffrés (https) ou relatifs au dépôt.
4. Chaque correctif de native/patches/ a sa section « ### <nom> » dans docs/CORRECTIFS.md.
5. Chaque décision d'architecture de docs/adr/ (NNNN-*.md) a ses quatre rubriques :
   Contexte, Décision, Conséquences, Options écartées (en anglais dans NNNN-*.en.md :
   Context, Decision, Consequences, Rejected options).
6. Chaque extension maison du protocole a sa spécification dans docs/specs/.
7. Chaque document français de docs/ (et de docs/adr/, docs/specs/) a sa version anglaise
   « .en.md » à côté de lui et un lien vers elle ; chaque « .en.md » a son original
   français. Exceptions : DOCS_SANS_TRADUCTION.
8. Chaque lien relatif d'un document de docs/ mène à un fichier ou un dossier qui existe, et son
   ancre (« #titre ») à un titre de ce document tel que GitHub le transforme en ancre.
9. Le tableau « Résumé » de ORIGINES.md liste exactement les familles qui ont leur section
   « ## FAMILLE », sans aucun nombre écrit à la main : les comptes (fonctions, faites, en cours,
   prévues, autres, total) sont calculés ici depuis la colonne Statut, affichés dans le journal et
   le résumé du robot (option --resume pour les afficher seuls). Un total écrit à la main dans
   un fichier que tous les fils modifient créait un conflit à chaque fusion.
   Les catégories de statut sont celles de la page « Origines » de l'appli (StatusKind,
   core/…/origins/Origins.kt), qui recompte elle aussi depuis les lignes ; OriginsTest vérifie
   que les deux listes sont identiques.
Option --liens : vérifie en plus que chaque lien de PROJETS.md répond (robot
hebdomadaire ; jamais sur les pull requests, pour ne pas dépendre du réseau).

Sortie : 0 si tout va bien, 1 sinon, avec la liste exacte de ce qui manque.
"""
import os, re, sys, urllib.parse, urllib.request



def _charger_origines_familles():
    """origines_familles.py, voisin de ce script, chargé sans toucher à sys.path (les tests de
    .github/scripts/tests/ ont des noms communs avec ceux de .github/scripts/)."""
    import importlib.util
    spec = importlib.util.spec_from_file_location("origines_familles", os.path.join(os.path.dirname(os.path.abspath(__file__)), "origines_familles.py"))
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


origines_familles = _charger_origines_familles()  # docs/ORIGINES.md assemblé depuis docs/origines/<FAMILLE>.md

# P-n est trop court pour être cherché partout : seulement de P-1 à P-8, suivi
# d'une ponctuation ou d'une fin de ligne. Un identifiant peut finir une phrase
# (« voir CF-12. ») ; « BU-1.2 » est un numéro de version, pas un identifiant.
# Les familles cherchées viennent des titres « ## XX » de docs/ORIGINES.md (voir
# familles_cherchees) : une nouvelle famille n'a plus à être ajoutée ici à la main.
# Les familles déjà contrôlées avant restent cherchées même si leur section
# disparaissait, pour que le contrôle ne s'affaiblisse jamais en silence.
FAMILLES_HISTORIQUES = ("CF", "BU", "ED", "JR", "OPT", "FX", "BB", "SE", "MOD", "BT", "RE", "SB",
                        "OUT", "CT", "DG", "EM", "LA", "LB", "RS", "AF", "SV", "VF", "RX", "OE", "JD")


def id_re(familles):
    """Expression d'un identifiant FAMILLE-n pour ces familles (les plus longues d'abord)."""
    alternance = "|".join(sorted(set(familles), key=lambda f: (-len(f), f)))
    return re.compile(r"(?<![A-Za-z0-9_/.-])(%s)-(\d{1,3})(?!\d|\.\d)" % alternance)


ID_RE = id_re(FAMILLES_HISTORIQUES)
P_RE = re.compile(r"(?<![A-Za-z0-9_/.-])P-([1-8])(?!\d)(?=[ ,;:)\].]|$)")
EXTENSIONS = (".kt", ".kts", ".java", ".sh", ".py", ".yml", ".yaml", ".cpp", ".h", ".hpp", ".cmake", ".txt", ".toml", ".properties", ".mjs", ".js")
# Le contrôle et ses tests citent de faux identifiants exprès.
OUTILS_DU_CONTROLE = {"verifier-origines.py", "test_verifier_origines.py"}
EXCLUS = {".git", "build", ".gradle", "node_modules", ".idea"}


def normalise(fam, num):
    return "%s-%d" % (fam, int(num))


def ids_documentes(origines):
    ids = set()
    for ligne in origines.splitlines():
        m = re.match(r"\|\s*([A-Z]+)-(\d+)\s*\|", ligne)
        if m:
            ids.add(normalise(m.group(1), m.group(2)))
        m = re.match(r"\|\s*(BT|ED)-NF-(\d+)\s*\|", ligne)
        if m:
            ids.add("%s-NF-%d" % (m.group(1), int(m.group(2))))
    return ids


def familles_cherchees(origines):
    """Familles des titres « ## XX » d'ORIGINES.md, plus les historiques. P a sa propre
    expression (P_RE, plus stricte car « P-n » est trop court)."""
    titres = set(sections_familles(origines))  # même règle que les comptes du résumé
    return sorted((titres | set(FAMILLES_HISTORIQUES)) - {"P"})


def ids_cites(racine, origines=None):
    motif = id_re(familles_cherchees(origines)) if origines is not None else ID_RE
    cites = {}
    for dossier, sous, fichiers in os.walk(racine):
        sous[:] = [s for s in sous if s not in EXCLUS]
        rel = os.path.relpath(dossier, racine)
        if rel.startswith("docs"):
            continue
        for f in fichiers:
            if not f.endswith(EXTENSIONS) or f in OUTILS_DU_CONTROLE:
                continue
            chemin = os.path.join(dossier, f)
            try:
                with open(chemin, encoding="utf-8", errors="ignore") as fh:
                    texte = fh.read()
            except OSError:
                continue
            for m in motif.finditer(texte):
                cites.setdefault(normalise(m.group(1), m.group(2)), set()).add(os.path.relpath(chemin, racine))
            for m in P_RE.finditer(texte):
                cites.setdefault("P-%d" % int(m.group(1)), set()).add(os.path.relpath(chemin, racine))
    return cites


def dependances(racine):
    deps = []
    toml = os.path.join(racine, "gradle", "libs.versions.toml")
    if os.path.exists(toml):
        with open(toml, encoding="utf-8") as fh:
            contenu = fh.read()
        for m in re.finditer(r'module\s*=\s*"([^":]+):([^"]+)"', contenu):
            deps.append(("bibliothèque Gradle", "%s:%s" % (m.group(1), m.group(2)), [m.group(2), "%s:%s" % (m.group(1), m.group(2))]))
        for m in re.finditer(r'id\s*=\s*"([^"]+)"', contenu):
            deps.append(("greffon Gradle", m.group(1), [m.group(1)]))
    for dossier, sous, fichiers in os.walk(racine):
        sous[:] = [s for s in sous if s not in EXCLUS]
        for f in fichiers:
            if f.endswith(".gradle.kts"):
                with open(os.path.join(dossier, f), encoding="utf-8") as fh:
                    texte = fh.read()
                for m in re.finditer(r'"([a-zA-Z0-9_.-]+):([a-zA-Z0-9_.-]+):\d[^"]*"', texte):
                    deps.append(("version forcée", "%s:%s" % (m.group(1), m.group(2)), [m.group(2)]))
    props = os.path.join(racine, "native", "versions.properties")
    if os.path.exists(props):
        with open(props, encoding="utf-8") as fh:
            lignes = fh.readlines()
        for ligne in lignes:
            m = re.match(r"([a-z0-9]+)=", ligne)
            if m:
                deps.append(("composant natif", m.group(1), [m.group(1)]))
    wf = os.path.join(racine, ".github")
    for dossier, sous, fichiers in os.walk(wf):
        for f in fichiers:
            if f.endswith((".yml", ".yaml")):
                with open(os.path.join(dossier, f), encoding="utf-8") as fh:
                    texte = fh.read()
                for m in re.finditer(r"uses:\s*([A-Za-z0-9_-][A-Za-z0-9_.-]*/[A-Za-z0-9_.-]+)", texte):
                    deps.append(("action GitHub", m.group(1), [m.group(1)]))
                for m in re.finditer(r"(?:docker (?:pull|run)[^\n]*?|image:\s*)([a-z0-9_.-]+/[a-z0-9_.-]+)(?::[A-Za-z0-9_.-]+)?", texte):
                    deps.append(("image Docker", m.group(1), [m.group(1)]))
    vus, uniques = set(), []
    for d in deps:
        if (d[0], d[1]) not in vus:
            vus.add((d[0], d[1]))
            uniques.append(d)
    return uniques


def liens(projets):
    """Cibles des liens Markdown [texte](cible) et <https://…>, parenthèses internes comprises."""
    cibles = re.findall(r"\]\(([^()\s]*(?:\([^()\s]*\)[^()\s]*)*)\)", projets)
    cibles += re.findall(r"<(https?://[^>\s]+)>", projets)
    return cibles


def correctifs_manquants(racine):
    manquants = []
    dossier = os.path.join(racine, "native", "patches")
    doc = os.path.join(racine, "docs", "CORRECTIFS.md")
    texte = ""
    if os.path.exists(doc):
        with open(doc, encoding="utf-8") as fh:
            texte = fh.read()
    titres = set(re.findall(r"^### (\S+)\s*$", texte, re.M))
    if os.path.isdir(dossier):
        for moteur in sorted(os.listdir(dossier)):
            if not os.path.isdir(os.path.join(dossier, moteur)):
                continue
            for f in sorted(os.listdir(os.path.join(dossier, moteur))):
                if f.endswith(".patch") and f[:-len(".patch")] not in titres:
                    manquants.append("Correctif native/patches/%s/%s sans section « ### %s » dans docs/CORRECTIFS.md" % (moteur, f, f[:-len(".patch")]))
    return manquants


RUBRIQUES_ADR = ["Contexte", "Décision", "Conséquences", "Options écartées"]
RUBRIQUES_ADR_EN = ["Context", "Decision", "Consequences", "Rejected options"]


def adr_incompletes(racine):
    erreurs = []
    dossier = os.path.join(racine, "docs", "adr")
    if not os.path.isdir(dossier):
        return erreurs
    for f in sorted(os.listdir(dossier)):
        if not re.match(r"\d{4}-.+\.md$", f):
            continue
        with open(os.path.join(dossier, f), encoding="utf-8") as fh:
            texte = fh.read()
        titres = set(re.findall(r"^## (.+?)\s*$", texte, re.M))
        for r in (RUBRIQUES_ADR_EN if f.endswith(".en.md") else RUBRIQUES_ADR):
            if r not in titres:
                erreurs.append("Décision docs/adr/%s sans rubrique « ## %s »" % (f, r))
    return erreurs


# Extensions maison du protocole : chaque tag nommé « PP… » (constante TAG_…), le mot-clé Kad de
# l'annuaire, chaque opcode au-delà des opcodes courants d'eMule (0xA6) qui n'est pas un opcode
# connu d'un autre client, et chaque octet de tête UDP déclaré dans le code doit avoir sa
# spécification dans docs/specs/.
DOSSIERS_PROTOCOLE = ["net-ed2k/src/main", "core/src/main", "net-bittorrent/src/main", "app/src/main"]
TAG_MAISON = re.compile(r'const val TAG_\w+(?::\s*String)?\s*=\s*"(PP[A-Za-z0-9]{1,8})"')
SIGNATURE_MAISON = re.compile(r'"(PP[A-Z]{3,8})"\.toByteArray\(')
MOT_CLE_KAD = re.compile(r'class Directory\b[\s\S]*?const val KEYWORD = "([a-z0-9]+)"')
OPCODE_PRIVE = re.compile(r"const val (OP_\w+)(?::\s*Byte)?\s*=\s*0x([0-9A-Fa-f]{2})\b")
TETE_UDP = re.compile(r"const val MAGIC(?::\s*Byte)?\s*=\s*0x([0-9A-Fa-f]{2})\b")
# Opcodes d'autres clients au-delà de 0xA6 (eMuleAI, Kad d'eMule) : pas des extensions maison.
OPCODES_ETRANGERS = {"OP_NATT_ENDPOINT_HINT", "OP_FWCHECKUDPREQ", "OP_KAD_FWTCPCHECK_ACK"}


def extensions_du_code(racine):
    trouves = {}
    for base in DOSSIERS_PROTOCOLE:
        for dossier, _, fichiers in os.walk(os.path.join(racine, base)):
            for f in fichiers:
                if not f.endswith((".kt", ".java")):
                    continue
                chemin = os.path.join(dossier, f)
                with open(chemin, encoding="utf-8", errors="replace") as fh:
                    texte = fh.read()
                rel = os.path.relpath(chemin, racine)
                for rx in (TAG_MAISON, SIGNATURE_MAISON):
                    for m in rx.finditer(texte):
                        trouves.setdefault(m.group(1), rel)
                for m in MOT_CLE_KAD.finditer(texte):
                    trouves.setdefault(m.group(1), rel)
                for m in OPCODE_PRIVE.finditer(texte):
                    if int(m.group(2), 16) > 0xA6 and not m.group(1).endswith("PROT") and m.group(1) not in OPCODES_ETRANGERS:
                        trouves.setdefault("0x" + m.group(2).upper(), rel)
                for m in TETE_UDP.finditer(texte):
                    trouves.setdefault("0x" + m.group(1).upper(), rel)
    return trouves


def specs_manquantes(racine):
    dossier = os.path.join(racine, "docs", "specs")
    texte = ""
    if os.path.isdir(dossier):
        for f in sorted(os.listdir(dossier)):
            if f.endswith(".md"):
                with open(os.path.join(dossier, f), encoding="utf-8") as fh:
                    texte += fh.read() + "\n"
    return ["Extension de protocole %s (%s) sans spécification dans docs/specs/" % (nom, ou)
            for nom, ou in sorted(extensions_du_code(racine).items())
            if not re.search(r"(?<![A-Za-z0-9])" + re.escape(nom) + r"(?![A-Za-z0-9])", texte, re.I if nom.startswith("0x") else 0)]


# Documents sans version anglaise séparée : INTERDITS.md est déjà bilingue (français puis
# anglais dans le même fichier) ; serveurs-emule.md est un instantané de données (tableaux
# d'adresses) produit à part.
DOCS_SANS_TRADUCTION = {"INTERDITS.md", "serveurs-emule.md"}
DOSSIERS_DOCS = [os.path.join("docs"), os.path.join("docs", "adr"), os.path.join("docs", "specs")]


def documents(racine):
    for d in DOSSIERS_DOCS:
        dossier = os.path.join(racine, d)
        if os.path.isdir(dossier):
            for f in sorted(os.listdir(dossier)):
                if f.endswith(".md") and os.path.isfile(os.path.join(dossier, f)):
                    yield d, f


def sans_code(texte, en_ligne=True):
    """Retire le code (blocs ``` ou ~~~, blocs indentés, `…`), qui peut contenir des crochets qui ne
    sont pas des liens."""
    sortie, clotures = [], None
    precedente_vide = True
    for ligne in texte.split("\n"):
        m = re.match(r"\s{0,3}(`{3,}|~{3,})", ligne)
        if clotures is None and m:
            clotures = m.group(1)
            continue
        if clotures is not None:
            if re.match(r"\s{0,3}%s%s*\s*$" % (re.escape(clotures), re.escape(clotures[0])), ligne):
                clotures = None
            continue
        if precedente_vide and re.match(r"( {4}|\t)", ligne):
            continue  # bloc de code indenté (après une ligne vide) ; les listes imbriquées restent lues
        precedente_vide = not ligne.strip()
        sortie.append(ligne)
    texte = "\n".join(sortie)
    return re.sub(r"(`+)(?:(?!\1).)+?\1", "", texte) if en_ligne else texte


# Liens et images : « [texte](cible) », « [texte](cible "titre") », « [texte](<cible>) »,
# cible avec un niveau de parenthèses, et définitions de liens de référence « [nom]: cible ».
LIEN_MD = re.compile(r"\]\(\s*(?:<([^>\n]+)>|((?:[^()\s]|\([^()\s]*\))+))(?:\s+(?:\"[^\"]*\"|'[^']*'|\([^)]*\)))?\s*\)")
LIEN_REF = re.compile(r"^\s{0,3}\[[^\]]+\]:\s*<?([^\s>]+)>?", re.M)


def cibles(texte):
    texte = sans_code(texte)
    for a, b in LIEN_MD.findall(texte):
        yield a or b
    for c in LIEN_REF.findall(texte):
        yield c


def lien_vers(texte, nom):
    return any(urllib.parse.unquote(c.split("#", 1)[0]) == nom for c in cibles(texte))


def versions_anglaises_manquantes(racine):
    erreurs = []
    for d, f in documents(racine):
        chemin = os.path.join(d, f).replace(os.sep, "/")
        with open(os.path.join(racine, d, f), encoding="utf-8") as fh:
            texte = fh.read()
        if f.endswith(".en.md"):
            fr = f[:-len(".en.md")] + ".md"
            if not os.path.isfile(os.path.join(racine, d, fr)):
                erreurs.append("Version anglaise %s sans document français du même nom" % chemin)
            elif not lien_vers(texte, fr):
                erreurs.append("Version anglaise %s sans lien vers son original français %s" % (chemin, fr))
            continue
        if f in DOCS_SANS_TRADUCTION:
            continue
        en = f[:-len(".md")] + ".en.md"
        if not os.path.isfile(os.path.join(racine, d, en)):
            erreurs.append("Document %s sans version anglaise %s (règle 3 de docs/README.md)" % (chemin, en))
        elif not lien_vers(texte, en):
            erreurs.append("Document %s sans lien vers sa version anglaise %s" % (chemin, en))
    return erreurs


def ancres(chemin, cache):
    """Ancres qu'affiche GitHub pour un document Markdown : titres (minuscules, ponctuation
    retirée sauf « - » et « _ », espaces en « - », suffixe -1, -2… pour les doublons) et
    balises id/name explicites."""
    if chemin not in cache:
        with open(chemin, encoding="utf-8") as fh:
            texte = sans_code(fh.read(), en_ligne=False)
        vues, trouvees = {}, set()
        for titre in re.findall(r"^\s{0,3}#{1,6}\s+(.+?)\s*#*\s*$", texte, re.M):
            titre = re.sub(r"!?\[([^\]]*)\]\([^)]*\)", r"\1", titre)  # lien : son texte seul
            titre = re.sub(r"<[^>]+>", "", titre)
            base = re.sub(r"[^\w\- ]", "", titre.lower()).replace(" ", "-")
            n = vues.get(base, 0)
            vues[base] = n + 1
            trouvees.add(base if n == 0 else "%s-%d" % (base, n))
        trouvees.update(re.findall(r"<a\s+(?:id|name)=\"([^\"]+)\"", texte))
        cache[chemin] = trouvees
    return cache[chemin]


def liens_internes_casses(racine):
    erreurs, cache = [], {}
    for d, f in documents(racine):
        source = os.path.join(racine, d, f)
        with open(source, encoding="utf-8") as fh:
            texte = fh.read()
        nom = os.path.join(d, f).replace(os.sep, "/")
        for cible in cibles(texte):
            if re.match(r"[a-zA-Z][a-zA-Z0-9+.-]*:", cible) or cible.startswith("//"):
                continue
            fichier, _, ancre = cible.partition("#")
            fichier = urllib.parse.unquote(fichier)
            if not fichier:
                chemin = source
            elif fichier.startswith("/"):
                chemin = os.path.normpath(os.path.join(racine, fichier.lstrip("/")))
            else:
                chemin = os.path.normpath(os.path.join(racine, d, fichier))
            if not os.path.exists(chemin):
                erreurs.append("Lien cassé dans %s : %s" % (nom, cible))
            elif ancre and chemin.endswith(".md") and os.path.isfile(chemin) \
                    and urllib.parse.unquote(ancre).lower() not in ancres(chemin, cache):
                erreurs.append("Ancre absente dans %s : %s (titre renommé ou traduit ?)" % (nom, cible))
    return erreurs


# Statut (dernière colonne d'une ligne de fonction) -> catégorie du résumé, d'après ses premiers mots,
# sans accents ni majuscules. Mêmes mots, dans le même ordre, que StatusKind de la page « Origines »
# de l'appli (core/…/origins/Origins.kt) : OriginsTest compare les deux listes.
# Un statut qui ne commence par aucun d'eux est une erreur (faute de frappe ou mot nouveau à classer ici).
CATEGORIES = (
    ("faites", ("fait", "mesure", "couvert")),
    ("en_cours", ("en cours", "partiel", "dans le moteur", "compile", "cache", "a afficher")),
    ("prevues", ("prevu", "a faire", "valide", "propose")),
    ("autres", ("ecarte", "reporte", "non fait", "abandonne")),
)
LIGNE_FONCTION = re.compile(r"\|\s*[A-Z]+-(?:NF-)?[A-Z]?\d+\s*\|")  # PF-A1 : une lettre de section avant le numéro


def plier(texte):
    import unicodedata
    t = unicodedata.normalize("NFD", texte.lower())
    return re.sub(r"[*`]", "", "".join(c for c in t if not unicodedata.combining(c)))


def categorie(statut):
    bas = plier(statut.strip())
    for nom, debuts in CATEGORIES:
        if bas.startswith(debuts):
            return nom
    return None


def sections_familles(origines):
    """{famille: [statuts]} pour chaque section « ## FAMILLE » (titre en majuscules seules)."""
    familles = {}
    for bloc in re.split(r"^## ", origines, flags=re.M)[1:]:
        titre, _, corps = bloc.partition("\n")
        titre = titre.strip()
        if not re.fullmatch(r"[A-Z]+", titre):
            continue
        familles[titre] = [ligne.strip().strip("|").split("|")[-1].strip()
                           for ligne in corps.splitlines() if LIGNE_FONCTION.match(ligne)]
    return familles


def tableau_resume(origines):
    """Lignes (famille, source) du tableau « ## Résumé », ou None s'il n'y en a pas."""
    m = re.search(r"^## Résumé\n(.*?)(?=^## )", origines, flags=re.M | re.S)
    if not m:
        return None
    lignes = [l for l in m.group(1).splitlines() if l.startswith("|")]
    return [[c.strip() for c in l.strip().strip("|").split("|")] for l in lignes[2:]]


def comptes(origines):
    """[(famille, total, faites, en_cours, prevues, autres)] dans l'ordre du document, puis le total."""
    lignes = []
    for fam, statuts in sections_familles(origines).items():
        n = {"faites": 0, "en_cours": 0, "prevues": 0, "autres": 0}
        for st in statuts:
            n[categorie(st) or "autres"] += 1
        lignes.append((fam, len(statuts), n["faites"], n["en_cours"], n["prevues"], n["autres"]))
    total = tuple(sum(l[i] for l in lignes) for i in range(1, 6))
    return lignes, total


def resume_markdown(origines):
    lignes, total = comptes(origines)
    o = ["| Famille | Fonctions | Faites | En cours ou partielles | Prévues | Autres (écartées, reportées, non faites) |",
         "|---|---|---|---|---|---|"]
    o += ["| %s | %d | %d | %d | %d | %d |" % l for l in lignes]
    o.append("| **Total** | **%d** | **%d** | **%d** | **%d** | **%d** |" % total)
    m = re.search(r"^## Fonctions écartées\n(.*?)(?=^## |\Z)", origines, flags=re.M | re.S)
    if m:
        ecartees = [l for l in m.group(1).splitlines() if l.startswith("|")][2:]
        o.append("")
        o.append("Plus %d fonctions écartées volontairement (section « Fonctions écartées »)." % len(ecartees))
    return "\n".join(o) + "\n"


def resume_incoherent(origines):
    tableau = tableau_resume(origines)
    if tableau is None:
        return []
    erreurs = []
    for cellules in tableau:
        if len(cellules) != 2:
            erreurs.append("Résumé de ORIGINES.md : la ligne « %s » doit avoir deux colonnes (Famille, Source) ; "
                           "les comptes sont calculés par le robot, jamais écrits à la main" % " | ".join(cellules))
    dans_resume = [re.sub(r"\[([A-Z]+)\]\(#[a-z]+\)", r"\1", c[0]) for c in tableau if c]
    familles = sections_familles(origines)
    sections = list(familles)
    for fam, statuts in familles.items():
        for st in statuts:
            if categorie(st) is None:
                erreurs.append("ORIGINES.md, famille %s : statut « %s » inconnu (mots reconnus : %s)"
                               % (fam, st[:60], ", ".join(d for _, ds in CATEGORIES for d in ds)))
    m = re.search(r"^## Fonctions écartées\n(.*?)(?=^## |\Z)", origines, flags=re.M | re.S)
    if m and re.search(r"Plus \d+ fonctions écartées", origines):
        erreurs.append("Résumé de ORIGINES.md : le nombre de fonctions écartées n'est plus écrit à la main (calculé par le contrôle)")
    for fam in sections:
        if fam not in dans_resume:
            erreurs.append("Résumé de ORIGINES.md : la famille %s (section « ## %s ») manque au tableau" % (fam, fam))
    for fam in dans_resume:
        if fam not in sections:
            erreurs.append("Résumé de ORIGINES.md : la famille %s du tableau n'a pas de section « ## %s »" % (fam, fam))
    return erreurs


# Recompte indépendant de comptes() (autre lecture des lignes, venue de la page « Origines ») :
# resume_faux() refuse tout nombre écrit dans le résumé qui ne serait pas juste, et toute famille absente.
INDICES = {"faites": 0, "en_cours": 1, "prevues": 2, "autres": 3}


def comptes_reels(origines):
    comptes, famille = {}, None
    for ligne in origines.splitlines():
        m = re.match(r"## ([A-Z]{1,4})\s*$", ligne)
        if m:
            famille = m.group(1)
            continue
        if ligne.startswith("## "):
            famille = None
        if famille and re.match(r"\|\s*[A-Z]{1,4}-[0-9A-Z-]+\s*\|", ligne):
            statut = ligne.rstrip().rstrip("|").split("|")[-1]
            c = comptes.setdefault(famille, [0, 0, 0, 0, 0])
            c[0] += 1
            c[1 + INDICES[categorie(statut) or "autres"]] += 1
    return comptes


def resume_faux(origines):
    erreurs, vus = [], set()
    reels = comptes_reels(origines)
    total = [0, 0, 0, 0, 0]
    for famille, c in reels.items():
        total = [a + b for a, b in zip(total, c)]
    for ligne in origines.splitlines():
        m = re.match(r"\|\s*\[(\w+)\]\(#\w+\)\s*\|", ligne)
        if m:
            vus.add(m.group(1))  # ligne « | [AB](#ab) | source | » : famille présente, sans nombre
        m = re.match(r"\|\s*\[(\w+)\]\(#\w+\)\s*\|[^|]*\|" + r"\s*(\d+)\s*\|" * 5, ligne)
        if m:
            famille, annonce = m.group(1), [int(x) for x in m.groups()[1:]]
            vus.add(famille)
            if annonce != reels.get(famille, [0] * 5):
                erreurs.append("Résumé d'ORIGINES.md faux pour %s : %s annoncé, %s compté (fonctions, faites, en cours, prévues, autres)"
                               % (famille, annonce, reels.get(famille, [0] * 5)))
        m = re.match(r"\|\s*\*\*Total\*\*\s*\|[^|]*\|" + r"\s*\*\*(\d+)\*\*\s*\|" * 5, ligne)
        if m and [int(x) for x in m.groups()] != total:
            erreurs.append("Total du résumé d'ORIGINES.md faux : %s annoncé, %s compté" % ([int(x) for x in m.groups()], total))
    for famille in sorted(set(reels) - vus):
        erreurs.append("Famille %s d'ORIGINES.md absente du résumé" % famille)
    return erreurs


def familles_mal_rangees(racine):
    """docs/ORIGINES.md et docs/origines/ : chaque titre « ## XX » de famille renvoie, par une seule
    ligne, à son fichier docs/origines/XX.md ; chaque fichier de famille est renvoyé une fois ; les
    familles (titres et tableau du résumé) sont rangées par ordre alphabétique, pour qu'une nouvelle
    famille s'insère à sa place et que deux PR ne se disputent plus la fin du document."""
    erreurs = []
    with open(os.path.join(racine, "docs", "ORIGINES.md"), encoding="utf-8") as fh:
        brut = fh.read()
    lignes = brut.split("\n")
    renvoyees = origines_familles.familles_renvoyees(brut)
    titres = [l[3:].strip() for l in lignes if re.match(r"^## [A-Z]+\s*$", l)]
    for i, l in enumerate(lignes):
        m = re.match(r"^## ([A-Z]+)\s*$", l)
        if m and (i + 2 >= len(lignes) or lignes[i + 1] != "" or
                  origines_familles.LIGNE_FAMILLE.match(lignes[i + 2]) is None or
                  origines_familles.LIGNE_FAMILLE.match(lignes[i + 2]).group(1) != m.group(1) or
                  (i + 3 < len(lignes) and lignes[i + 3] != "")):
            erreurs.append("docs/ORIGINES.md, famille %s : sous son titre, une ligne vide puis seulement "
                           "« Lignes de cette famille : [origines/%s.md](origines/%s.md). » ; ses lignes vont dans "
                           "docs/origines/%s.md" % (m.group(1), m.group(1), m.group(1), m.group(1)))
    for l in lignes:
        if re.match(r"^\|\s*[A-Z]+-(?:NF-)?[A-Z]?\d+\s*\|", l):
            erreurs.append("docs/ORIGINES.md : ligne de fonction « %s » écrite ici ; elle va dans le fichier de sa famille, "
                           "docs/origines/<FAMILLE>.md" % l[:60])
    for fam in sorted({f for f in renvoyees if renvoyees.count(f) > 1}):
        erreurs.append("docs/ORIGINES.md renvoie plusieurs fois à docs/origines/%s.md" % fam)
    if titres != sorted(titres):
        rang = next(i for i in range(1, len(titres)) if titres[i - 1] > titres[i])
        erreurs.append("docs/ORIGINES.md : familles pas rangées par ordre alphabétique : « ## %s » doit venir avant « ## %s »"
                       % (titres[rang], titres[rang - 1]))
    resume = [re.sub(r"^\[(\w+)\].*$", r"\1", ligne[0]) for ligne in (tableau_resume(brut) or []) if ligne and ligne[0].startswith("[")]
    if resume and resume != sorted(resume):
        rang = next(i for i in range(1, len(resume)) if resume[i - 1] > resume[i])
        erreurs.append("Résumé de docs/ORIGINES.md : familles pas rangées par ordre alphabétique : %s doit venir avant %s"
                       % (resume[rang], resume[rang - 1]))
    dossier, cache = os.path.join(racine, "docs", "origines"), {}
    fichiers = sorted(f[:-3] for f in os.listdir(dossier) if f.endswith(".md")) if os.path.isdir(dossier) else []
    for fam in fichiers:
        if fam not in renvoyees:
            erreurs.append("docs/origines/%s.md n'est renvoyé par aucun titre « ## %s » de docs/ORIGINES.md (ses lignes "
                           "ne seraient lues par personne)" % (fam, fam))
            continue
        with open(os.path.join(dossier, fam + ".md"), encoding="utf-8") as fh:
            texte = fh.read()
        for ligne in sans_code(texte, en_ligne=False).split("\n")[1:]:
            if re.match(r"^#{1,6} ", ligne):
                erreurs.append("docs/origines/%s.md : titre « %s » interdit après la 1re ligne (il couperait la section "
                               "de la famille dans le document assemblé)" % (fam, ligne))
        sans = sans_code(texte)
        if re.search(r"\]\(\s*<", sans) or LIEN_REF.search(sans):
            erreurs.append("docs/origines/%s.md : lien entre < > ou défini à part (« [nom]: cible ») ; écrire [texte](cible), "
                           "seule forme que l'assemblage remet d'aplomb" % fam)
        for cible in cibles(texte):
            if re.match(r"[a-zA-Z][a-zA-Z0-9+.-]*:", cible) or cible.startswith(("//", "#")):
                continue
            fichier, _, ancre = cible.partition("#")
            chemin = os.path.normpath(os.path.join(dossier, urllib.parse.unquote(fichier)))
            if not cible.startswith("../"):
                erreurs.append("docs/origines/%s.md : lien relatif « %s » à écrire depuis docs/origines/ (« ../%s »)"
                               % (fam, cible, cible))
            elif not os.path.exists(chemin):
                erreurs.append("Lien cassé dans docs/origines/%s.md : %s" % (fam, cible))
            elif ancre and chemin.endswith(".md") and os.path.isfile(chemin) \
                    and urllib.parse.unquote(ancre).lower() not in ancres(chemin, cache):
                erreurs.append("Ancre absente dans docs/origines/%s.md : %s (titre renommé ou traduit ?)" % (fam, cible))
    return erreurs


def lire_origines(racine):
    """docs/ORIGINES.md complet, ses familles remises à leur place (origines_familles.assembler)."""
    return origines_familles.assembler(racine)


def verifier(racine, tester_liens=False, sortie=sys.stdout):
    erreurs = []
    try:
        origines = lire_origines(racine)
    except ValueError as e:
        print("::error::%s" % e if os.environ.get("GITHUB_ACTIONS") else str(e), file=sortie)
        return 1
    erreurs += familles_mal_rangees(racine)
    with open(os.path.join(racine, "docs", "PROJETS.md"), encoding="utf-8") as fh:
        projets = fh.read()
    connus = ids_documentes(origines)
    for ident, ou in sorted(ids_cites(racine, origines).items()):
        if ident not in connus:
            erreurs.append("Identifiant %s cité dans %s, absent de docs/ORIGINES.md" % (ident, ", ".join(sorted(ou))))
    bas = projets.lower()
    for genre, nom, cles in dependances(racine):
        if not any(c.lower() in bas for c in cles):
            erreurs.append("%s « %s » absent de docs/PROJETS.md" % (genre.capitalize(), nom))
    if "## Résumé" in origines:
        erreurs += resume_faux(origines)
    erreurs += correctifs_manquants(racine)
    erreurs += adr_incompletes(racine)
    erreurs += specs_manquantes(racine)
    erreurs += versions_anglaises_manquantes(racine)
    erreurs += liens_internes_casses(racine)
    erreurs += resume_incoherent(origines)
    tous = liens(projets)
    for url in tous:
        if re.match(r"[a-zA-Z][a-zA-Z0-9+.-]*:", url) and not url.startswith("https://"):
            erreurs.append("Lien non chiffré ou mal formé dans PROJETS.md (https exigé) : %s" % url)
    tous = [u for u in tous if u.startswith("https://")]
    if tester_liens:
        for url in sorted(set(tous)):
            try:
                req = urllib.request.Request(url, method="HEAD", headers={"User-Agent": "partage-p2p-verifier-origines"})
                with urllib.request.urlopen(req, timeout=20) as r:
                    code = r.status
            except Exception as e:  # noqa: BLE001 - on rapporte toute panne de lien
                code = getattr(e, "code", None)
                if code in (403, 405, 429):
                    continue  # site qui refuse HEAD ou les robots : pas une panne du lien
                erreurs.append("Lien qui ne répond pas : %s (%s)" % (url, e))
                continue
            if code >= 400 and code not in (403, 405, 429):
                erreurs.append("Lien en erreur %d : %s" % (code, url))
    for e in erreurs:
        print("::error::" + e if os.environ.get("GITHUB_ACTIONS") else e, file=sortie)
    if tableau_resume(origines) is not None:
        resume = resume_markdown(origines)
        print("Comptes de docs/ORIGINES.md (calculés depuis la colonne Statut) :\n" + resume, file=sortie)
        if os.environ.get("GITHUB_STEP_SUMMARY"):
            with open(os.environ["GITHUB_STEP_SUMMARY"], "a", encoding="utf-8") as fh:
                fh.write("## Comptes de docs/ORIGINES.md\n\n" + resume)
    if not erreurs:
        print("Origines et projets à jour : %d identifiants documentés, %d dépendances citées, %d liens." % (len(connus), len(dependances(racine)), len(tous)), file=sortie)
    return 1 if erreurs else 0


if __name__ == "__main__":
    racine = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
    if "--resume" in sys.argv:
        print(resume_markdown(lire_origines(racine)), end="")
        sys.exit(0)
    sys.exit(verifier(racine, tester_liens="--liens" in sys.argv))
