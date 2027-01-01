#!/usr/bin/env python3
"""Vérification locale avant une PR, dans un conteneur sans accès à Google Maven (dl.google.com).

Le vrai build a besoin du plugin Android (Google Maven) : il ne se configure pas là où ce dépôt est
bloqué. Ce script construit donc à part, dans un dossier temporaire, un « miroir JVM » des modules
qui n'ont besoin que de la JVM (core, search, net-i2p, net-ed2k, net-bittorrent, third-party/jed2k,
third-party/libtorrent4j) : mêmes sources, mêmes dépendances (lues dans chaque build.gradle.kts et
dans gradle/libs.versions.toml), mêmes réglages de test essentiels. Il lance ensuite :

  1. les contrôles Python de .github/scripts (tests, origines, confidentialité, réglages) ;
  2. la compilation et les tests JVM des modules choisis ;
  3. Detekt (avec ses règles ktlint) sur tout le code, avec la configuration et la ligne de base
     du dépôt : seuls les nouveaux défauts comptent, comme en CI.

La CI reste la seule référence (émulateurs, Lint, APK, natif Android) : ce script évite seulement les
allers-retours pour une erreur qu'on pouvait voir avant de pousser.

Usage :
  python3 scripts/verifier-local.py                 # modules touchés par rapport à origin/main
  python3 scripts/verifier-local.py --tout          # tous les modules JVM
  python3 scripts/verifier-local.py core search     # modules nommés
  python3 scripts/verifier-local.py core --tests '*CatalogFetchTest*'   # --tests : un seul module
  Options : --sans-tests (compilation seule), --sans-detekt, --sans-python, --garder (affiche le
  dossier du miroir et le garde).

Réseau : Maven Central par le miroir de Google (Maven Central répond souvent 429), bibliothèques
AndroidX par Google Maven (dl.google.com, seule source publiée ; si le conteneur ne l'atteint pas, le
bilan nomme la dépendance qui manque), plugins par le portail Gradle ; le proxy du conteneur est pris dans JAVA_TOOL_OPTIONS / HTTPS_PROXY comme d'habitude.
Il faut une commande « gradle » (8.14 ou plus) et Python 3.11 ou plus.
"""
import os
import re
import shutil
import subprocess
import sys
import tempfile
import tomllib

RACINE = os.path.abspath(os.path.join(os.path.dirname(__file__), ".."))
MIROIR_MAVEN = "https://maven-central.storage-download.googleapis.com/maven2/"
# Les bibliothèques AndroidX, même celles qui ont une version JVM (androidx.sqlite:sqlite-bundled
# de core, depuis la PR 80), ne sont publiées que sur Google Maven : ce dépôt est donc ajouté,
# limité à leurs groupes. Sans accès à dl.google.com, le bilan dit lequel manque.
GOOGLE_MAVEN = 'google { content { includeGroupByRegex("androidx\\\\..*"); includeGroupByRegex("com\\\\.google\\\\.android\\\\..*") } }'
# Modules du miroir JVM, dans l'ordre des dépendances.
MODULES = ["third-party/jed2k", "third-party/libtorrent4j", "core", "extension-python-contrat", "search", "net-i2p", "net-ed2k", "net-tribler", "net-bittorrent"]
# Les dépendances Android n'existent pas sur la JVM : leur équivalent JVM (même bibliothèque).
EQUIVALENTS = {"coroutines-android": "coroutines-core"}
CONFIGS = ("api", "implementation", "compileOnly", "runtimeOnly", "testImplementation", "testRuntimeOnly", "testCompileOnly",
           "robotImplementation")
DEP = re.compile(r'^[ \t]*"?(%s)"?\((.+)\)[ \t]*$' % "|".join(CONFIGS), re.M)
# Toute ligne qui ressemble à une dépendance sans avoir la forme reconnue arrête le script : une
# dépendance oubliée en silence donnerait un « OK » local et un échec en CI.
RESSEMBLE = re.compile(r'^[ \t]*"?(\w*(Implementation|implementation|Only|api|Api))"?\s*\(|^[ \t]*add\(\s*"', re.M)


def catalogue():
    with open(os.path.join(RACINE, "gradle", "libs.versions.toml"), "rb") as fh:
        return tomllib.load(fh)


def coordonnees(cat, alias):
    """libs.okhttp.mockwebserver -> « com.squareup.okhttp3:mockwebserver3:5.5.1 »."""
    cle = EQUIVALENTS.get(alias, alias)
    lib = cat["libraries"].get(cle)
    if lib is None:
        raise SystemExit("Bibliothèque « %s » absente de gradle/libs.versions.toml" % cle)
    module = lib["module"] if isinstance(lib, dict) else lib.rsplit(":", 1)[0]
    version = lib.get("version") if isinstance(lib, dict) else lib.rsplit(":", 1)[1]
    if isinstance(version, dict):  # version.ref = "…" (tomllib : {"version": {"ref": "…"}})
        version = cat["versions"][version["ref"]]
    return module + (":" + version if version else "")


def dependances(cat, module):
    """[(configuration, notation Gradle)] lues dans le build.gradle.kts du module."""
    with open(os.path.join(RACINE, module, "build.gradle.kts"), encoding="utf-8") as fh:
        texte = re.sub(r"//[^\n]*", "", fh.read())
    sortie = []
    bloc = "\n".join(re.findall(r"^dependencies\s*\{(.*?)^\}", texte, flags=re.M | re.S))
    reconnues = {m.start() for m in DEP.finditer(bloc)}
    for m in RESSEMBLE.finditer(bloc):
        debut = bloc.rfind("\n", 0, m.start()) + 1
        if debut not in reconnues:
            ligne = bloc[debut:bloc.find("\n", m.start())].strip()
            raise SystemExit("%s/build.gradle.kts : dépendance de forme inconnue pour le miroir : %s" % (module, ligne))
    for conf, arg in DEP.findall(bloc):
        arg = arg.strip()
        m = re.fullmatch(r'project\("([^"]+)"\)', arg)
        if m:
            sortie.append((conf, 'project("%s")' % m.group(1)))
            continue
        m = re.fullmatch(r"platform\(libs\.([\w.]+)\)", arg)
        if m:
            sortie.append((conf, 'platform("%s")' % coordonnees(cat, m.group(1).replace(".", "-"))))
            continue
        m = re.fullmatch(r"libs\.([\w.]+)", arg)
        if m:
            sortie.append((conf, '"%s"' % coordonnees(cat, m.group(1).replace(".", "-"))))
            continue
        # « groupe:module:${libs.versions.nom.get()} » : une variante de la bibliothèque (ex. SQLite pour JVM des tests)
        m = re.fullmatch(r'"([\w.-]+:[\w.-]+):\$\{libs\.versions\.([\w.]+)\.get\(\)\}"', arg)
        if m:
            nom = m.group(2).replace(".", "-")
            version = cat["versions"].get(nom) or cat["versions"].get(m.group(2))
            if version is None:
                raise SystemExit("%s/build.gradle.kts : version inconnue du catalogue : %s" % (module, m.group(2)))
            sortie.append((conf, '"%s:%s"' % (m.group(1), version)))
            continue
        raise SystemExit("%s/build.gradle.kts : dépendance non reconnue par le miroir : %s(%s)" % (module, conf, arg))
    return sortie


def plugins(module):
    with open(os.path.join(RACINE, module, "build.gradle.kts"), encoding="utf-8") as fh:
        texte = fh.read()
    java_seul = "`java-library`" in texte and "kotlin" not in texte.split("dependencies")[0]
    ids = ["java-library"] if java_seul else ['org.jetbrains.kotlin.jvm']
    if "kotlin.serialization" in texte or "plugin.serialization" in texte:
        ids.append("org.jetbrains.kotlin.plugin.serialization")
    return ids


def script_module(cat, module):
    src = os.path.join(RACINE, module, "src")
    p = plugins(module)
    lignes = ["plugins {"] + ['    id("%s")' % i for i in p] + ["}", ""]
    jeux = ["main", "test"] + (["robot"] if os.path.isdir(os.path.join(src, "robot")) else [])
    lignes += ["sourceSets {"]
    if "robot" in jeux:
        lignes.append('    create("robot") {')
        lignes.append("        compileClasspath += sourceSets.main.get().output + sourceSets.main.get().compileClasspath")
        lignes.append("        runtimeClasspath += output + compileClasspath + sourceSets.main.get().runtimeClasspath")
        lignes.append("    }")
    for jeu in jeux:
        dossiers = {k: os.path.join(src, jeu, k) for k in ("kotlin", "java", "resources")}
        lignes.append(('    named("%s") {' if jeu == "robot" else "    %s {") % jeu)
        if "org.jetbrains.kotlin.jvm" in p:
            lignes.append('        kotlin.setSrcDirs(listOf(%s))' % ", ".join('"%s"' % d for k, d in dossiers.items() if k != "resources"))
        lignes.append('        java.setSrcDirs(listOf("%s"))' % dossiers["java"])
        lignes.append('        resources.setSrcDirs(listOf("%s"))' % dossiers["resources"])
        lignes.append("    }")
    lignes += ["}", ""]
    # Comme le vrai build : code Java et Kotlin en version 17 (un appel Java 21 doit échouer ici aussi).
    lignes.append("java { toolchain { languageVersion.set(JavaLanguageVersion.of(21)) }; sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }")
    lignes.append("tasks.withType<JavaCompile>().configureEach { options.release.set(17) }")
    if "org.jetbrains.kotlin.jvm" in p:
        lignes.append("kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }")
    lignes.append('tasks.withType<JavaCompile>().configureEach { options.encoding = "UTF-8"; options.compilerArgs.addAll(listOf("-Xlint:none", "-nowarn")) }')
    lignes += ["", "dependencies {"]
    lignes += ['    "%s"(%s)' % (c, n) if c == "robotImplementation" else "    %s(%s)" % (c, n) for c, n in dependances(cat, module)]
    lignes += ["}", ""]
    # Réglages de test des vrais modules qui changent le résultat (encodage, moteur natif, signaux).
    if "robot" in jeux:
        lignes.append('tasks.named("test") { dependsOn("compileRobotKotlin") }')
    lignes.append("tasks.withType<Test>().configureEach {")
    lignes.append('    jvmArgs("-Dstdout.encoding=UTF-8", "-Dfile.encoding=UTF-8")')
    # Comme Gradle dans le vrai dépôt : les tests tournent depuis le dossier du module (ils lisent ../docs, etc.).
    lignes.append('    workingDir = file("%s")' % os.path.join(RACINE, module))
    lignes.append('    testLogging { events("failed", "skipped"); exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }')
    if module == "net-bittorrent":
        natif = os.path.join(RACINE, "native", "out", "linux-x86_64", "libtorrent4j.so")
        lignes.append('    doFirst { check(file("%s").isFile) { "Moteur natif absent : lancer native/build-native.sh linux-x86_64" } }' % natif)
        lignes.append('    systemProperty("libtorrent4j.jni.path", "%s")' % natif)
        lignes.append('    systemProperty("i2psnark.classes", "%s")' % os.path.join(RACINE, "build", "i2psnark", "classes"))
        lignes.append('    val jsig = File(System.getProperty("java.home"), "lib/libjsig.so"); if (jsig.isFile) environment("LD_PRELOAD", jsig.absolutePath)')
        lignes.append('    rootProject.findProject(":net-ed2k")?.let { mustRunAfter(it.tasks.withType<Test>()) }')
    if module == "net-i2p":
        natif = os.path.join(RACINE, "native", "out", "linux-x86_64", "libi2pd4j.so")
        lignes.append('    doFirst { check(file("%s").isFile) { "Moteur natif absent : lancer native/build-native.sh linux-x86_64" } }' % natif)
        lignes.append('    systemProperty("i2pd4j.jni.path", "%s")' % natif)
    lignes.append("}")
    return "\n".join(lignes) + "\n"


def generer(dossier, cat):
    kotlin = cat["versions"]["kotlin"]
    detekt = cat["versions"]["detekt"]
    with open(os.path.join(dossier, "settings.gradle.kts"), "w", encoding="utf-8") as fh:
        fh.write('pluginManagement { repositories { maven("%s"); gradlePluginPortal() } }\n' % MIROIR_MAVEN)
        fh.write('dependencyResolutionManagement { repositories { maven("%s"); %s } }\n' % (MIROIR_MAVEN, GOOGLE_MAVEN))
        fh.write('rootProject.name = "partage-verification-locale"\n')
        for m in MODULES:
            fh.write('include(":%s")\n' % m.replace("/", ":"))
    sources = ", ".join('"%s"' % os.path.join(RACINE, m, "src", j, "kotlin")
                        for m in ["app", "core", "search", "net-bittorrent", "net-ed2k", "baselineprofile", "fuzz", "architecture",
                                  "extension-rar", "extension-rar-contrat", "extension-python", "extension-python-contrat", "net-i2p"]
                        for j in ("main", "test", "androidTest") if os.path.isdir(os.path.join(RACINE, m, "src", j, "kotlin")))
    with open(os.path.join(dossier, "build.gradle.kts"), "w", encoding="utf-8") as fh:
        fh.write('plugins {\n    id("org.jetbrains.kotlin.jvm") version "%s" apply false\n'
                 '    id("org.jetbrains.kotlin.plugin.serialization") version "%s" apply false\n'
                 '    id("dev.detekt") version "%s"\n}\n' % (kotlin, kotlin, detekt))
        # Detekt comme dans le build racine : configuration, ligne de base et chemins du dépôt.
        fh.write('detekt {\n    buildUponDefaultConfig = true\n    parallel = true\n'
                 '    config.setFrom("%s")\n    baseline = file("%s")\n    basePath = layout.dir(provider { file("%s") })\n'
                 '    source.setFrom(%s)\n}\n' % (os.path.join(RACINE, "config", "detekt", "detekt.yml"),
                                                os.path.join(RACINE, "config", "detekt", "baseline.xml"), RACINE, sources))
        fh.write('dependencies { detektPlugins("dev.detekt:detekt-rules-ktlint-wrapper:%s") }\n' % detekt)
        fh.write("repositories { maven(\"%s\") }\n" % MIROIR_MAVEN)
    for m in MODULES:
        d = os.path.join(dossier, *m.split("/"))
        os.makedirs(d, exist_ok=True)
        with open(os.path.join(d, "build.gradle.kts"), "w", encoding="utf-8") as fh:
            fh.write(script_module(cat, m))


def modules_touches():
    try:
        sortie = subprocess.run(["git", "diff", "--name-only", "origin/main...HEAD"], cwd=RACINE, capture_output=True, text=True, check=True).stdout
        sortie += subprocess.run(["git", "diff", "--name-only", "HEAD"], cwd=RACINE, capture_output=True, text=True, check=True).stdout
        sortie += subprocess.run(["git", "ls-files", "--others", "--exclude-standard"], cwd=RACINE, capture_output=True, text=True, check=True).stdout
    except (subprocess.CalledProcessError, FileNotFoundError):
        return list(MODULES)
    fichiers = set(sortie.split())
    if any(f.startswith("gradle/") or f.endswith("settings.gradle.kts") or f == "build.gradle.kts" for f in fichiers):
        return list(MODULES)  # catalogue ou build racine changés : tout peut changer
    touches = [m for m in MODULES if any(f.startswith(m + "/") for f in fichiers)]
    # Un module dont dépendent les autres entraîne ses dépendants (dans le doute, ils tournent).
    if any(m in touches for m in ("core", "third-party/jed2k", "third-party/libtorrent4j")):
        return list(MODULES)
    return touches


MANQUES = []  # dépendances introuvables, rappelées dans le bilan avec leur cause probable


def lancer(titre, commande, **kw):
    """Lance la commande en affichant sa sortie au fil de l'eau ; retient les dépendances que
    Gradle n'a pas trouvées (« Could not find » ou « Could not resolve groupe:nom:version »)."""
    print("\n=== %s\n$ %s" % (titre, " ".join(commande)), flush=True)
    with subprocess.Popen(commande, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True,
                          encoding="utf-8", errors="replace", **kw) as p:
        for ligne in p.stdout:
            sys.stdout.write(ligne)
            m = re.search(r"Could not (?:find|resolve) ([\w.-]+:[\w.-]+:[\w.+-]+)", ligne)
            dep = m.group(1).rstrip(".") if m else None
            if dep and dep not in MANQUES:
                MANQUES.append(dep)
        sys.stdout.flush()
        return p.wait() == 0


def principal(args):
    tests = []
    for i, a in enumerate(list(args)):
        if a.startswith("--tests="):
            tests = ["--tests", a.split("=", 1)[1]]
            args = args[:i] + args[i + 1:]
            break
        if a == "--tests":
            if i + 1 >= len(args):
                raise SystemExit("--tests attend un motif (exemple : core --tests '*NomTest*')")
            tests = ["--tests", args[i + 1]]
            args = args[:i] + args[i + 2:]
            break
    connues = {"--tout", "--sans-tests", "--sans-detekt", "--sans-python", "--garder"}
    options = {a for a in args if a.startswith("--")}
    if options - connues:
        raise SystemExit("Option inconnue : %s (options : %s, --tests)" % (", ".join(sorted(options - connues)), ", ".join(sorted(connues))))
    noms = [a for a in args if not a.startswith("--")]
    if tests and len(noms) != 1:
        raise SystemExit("--tests s'utilise avec un seul module nommé (exemple : core --tests '*Nom*')")
    for n in noms:
        if n not in MODULES:
            raise SystemExit("Module « %s » inconnu ; modules JVM : %s" % (n, ", ".join(MODULES)))
    modules = list(MODULES) if "--tout" in options else (noms or modules_touches())
    resultats = {}
    if "--sans-python" not in options:
        s = os.path.join(RACINE, ".github", "scripts")
        resultats["Contrôles Python"] = all([
            lancer("Tests des contrôles", [sys.executable, "-m", "unittest", "discover", "-s", s, "-p", "test_*.py"], cwd=RACINE),
            lancer("Origines", [sys.executable, os.path.join(s, "verifier-origines.py")], cwd=RACINE),
            lancer("Confidentialité", [sys.executable, os.path.join(s, "verifier-confidentialite.py")], cwd=RACINE),
            lancer("Réglages", [sys.executable, os.path.join(s, "reglages.py")], cwd=RACINE),
        ])
    gradle = shutil.which("gradle")
    if gradle is None:
        print("Commande « gradle » introuvable : compilation, tests et Detekt sautés.")
        resultats["Gradle"] = False
    else:
        dossier = tempfile.mkdtemp(prefix="partage-verif-")
        generer(dossier, catalogue())
        if not modules:
            print("\nAucun module JVM touché par rapport à origin/main : compilation et tests sautés (--tout pour tout lancer).")
        taches = []
        for m in modules:
            p = ":" + m.replace("/", ":")
            # La tâche de test en dernier : Gradle attache « --tests » à la tâche qui le précède.
            taches += [p + ":testClasses", p + (":classes" if "--sans-tests" in options else ":test")]
        if taches:
            resultats["Compilation et tests (%s)" % ", ".join(modules)] = lancer(
                "Compilation et tests JVM", [gradle, "-q", "-p", dossier, "--continue"] + taches + tests)
        if "--sans-detekt" not in options:
            resultats["Detekt et ktlint"] = lancer("Detekt (nouveaux défauts seulement)", [gradle, "-q", "-p", dossier, "detekt"])
        if "--garder" in options:
            print("\nMiroir JVM gardé dans", dossier)
        else:
            shutil.rmtree(dossier, ignore_errors=True)
    print("\n=== Bilan")
    for nom, ok in resultats.items():
        print("%s  %s" % ("OK    " if ok else "ÉCHEC ", nom))
    for dep in MANQUES:
        if dep.startswith(("androidx.", "com.google.android.")):
            print("Introuvable : %s, publiée seulement sur Google Maven (dl.google.com). Ce n'est pas un défaut du "
                  "code : ouvrir l'accès réseau à dl.google.com, ou vérifier en CI." % dep)
        else:
            print("Introuvable : %s (introuvable sur Maven Central, par son miroir)." % dep)
    return 0 if resultats and all(resultats.values()) else 1


if __name__ == "__main__":
    sys.exit(principal(sys.argv[1:]))
