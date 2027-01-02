// Outils de compilation (jamais dans l'APK) : AGP tire de vieilles versions de ces bibliothèques,
// signalées par Dependabot (BouncyCastle, Guava, jdom2, FreeMarker, Wire…). Ces contraintes imposent les versions
// corrigées tant qu'AGP ne les embarque pas lui-même ; à retirer quand les alertes disparaissent.
buildscript {
    dependencies {
        constraints {
            classpath("org.bouncycastle:bcprov-jdk18on:1.87")
            classpath("org.bouncycastle:bcpkix-jdk18on:1.87")
            classpath("org.bouncycastle:bcutil-jdk18on:1.87")
            classpath("com.google.guava:guava:33.8.0-jre")
            classpath("org.bitbucket.b_c:jose4j:0.9.7")
            classpath("org.jdom:jdom2:2.0.6.1")
            classpath("org.apache.commons:commons-lang3:3.22.0")
            classpath("org.apache.httpcomponents:httpclient:4.5.14")
            classpath("org.freemarker:freemarker:2.3.35")
            classpath("com.squareup.wire:wire-runtime:7.2.2")
            classpath("com.squareup.wire:wire-runtime-jvm:7.2.2")
            // Alertes du 30 déc. 2026 : JSON-java (GHSA-3vqj-43w4-2q58, GHSA-4jq9-2xhw-jpx7,
            // GHSA-ghc9-756g-vrcv), tirée en 20160810 par le greffon Gradle de Chaquopy.
            classpath("org.json:json:20261213")
        }
    }
}

// Même chose pour les configurations des modules (lint, outils d'AGP, Detekt…) qui tirent ces
// bibliothèques hors du classpath ci-dessus : une version trop ancienne est relevée au minimum
// corrigé, jamais abaissée, dans toutes les configurations de tous les modules.
val versionsMinimales = mapOf(
    "org.bouncycastle:bcprov-jdk18on" to "1.87",
    "org.bouncycastle:bcpkix-jdk18on" to "1.87",
    "org.bouncycastle:bcutil-jdk18on" to "1.87",
    "com.google.guava:guava" to "33.8.0",
    "org.apache.commons:commons-lang3" to "3.22.0",
    "org.apache.httpcomponents:httpclient" to "4.5.14",
    "org.bitbucket.b_c:jose4j" to "0.9.7",
    "org.jdom:jdom2" to "2.0.6.1",
    // Alertes du 10 déc. 2026 : FreeMarker (CVE-2026-84939, critique) et Wire (CVE-2026-63126, haute).
    "org.freemarker:freemarker" to "2.3.35",
    "com.squareup.wire:wire-runtime" to "7.2.2",
    "com.squareup.wire:wire-runtime-jvm" to "7.2.2",
    // Alertes du 30 déc. 2026 : JSON-java (greffon Chaquopy) et OpenTelemetry (GHSA-rcgg-9c38-7xpx,
    // GHSA-ccrj-gw8r-854m), tirée en 1.41.0 par l'Analysis API de Kotlin dans Detekt.
    "org.json:json" to "20261213",
    "io.opentelemetry:opentelemetry-api" to "1.67.0",
    "io.opentelemetry:opentelemetry-context" to "1.67.0",
)

fun plusAncienne(version: String, minimum: String): Boolean {
    fun parties(v: String) = v.substringBefore('-').split('.').map { it.toIntOrNull() ?: 0 }
    val a = parties(version)
    val b = parties(minimum)
    for (i in 0 until maxOf(a.size, b.size)) {
        val x = a.getOrElse(i) { 0 }
        val y = b.getOrElse(i) { 0 }
        if (x != y) return x < y
    }
    return false
}

allprojects {
    configurations.configureEach {
        // LZ4 Java (org.lz4:lz4-java 1.7.1, tirée par l'Analysis API de Kotlin dans Detekt) n'est plus
        // maintenue et n'a aucun correctif pour 7 alertes du 30 déc. 2026 (GHSA-vqf4-7m7x-wgfc,
        // GHSA-mcr4-qmvw-px4g…). Sa suite officielle at.yawk.lz4:lz4-java garde les mêmes paquets
        // (net.jpountz) et corrige toutes ces failles : elle la remplace partout.
        resolutionStrategy.dependencySubstitution {
            substitute(module("org.lz4:lz4-java"))
                .because("LZ4 Java abandonnée, failles corrigées seulement dans sa suite (outil de compilation)")
                .using(module("at.yawk.lz4:lz4-java:1.17.1"))
        }
        resolutionStrategy.eachDependency {
            val minimum = versionsMinimales["${requested.group}:${requested.name}"] ?: return@eachDependency
            val demandee = requested.version ?: return@eachDependency
            if (plusAncienne(demandee, minimum)) {
                // Guava garde sa variante (-jre ou -android) : seul le numéro change. Sans variante
                // demandée (lint d'AGP), -jre : Guava n'est publié qu'avec un suffixe.
                val variante = "-" + demandee.substringAfter('-', "").ifEmpty { "jre" }
                useVersion(if (requested.name == "guava") "$minimum$variante" else minimum)
                because("version corrigée d'une faille signalée par Dependabot (outil de compilation)")
            }
        }
    }
}

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.android.test) apply false
    alias(libs.plugins.baselineprofile) apply false
    alias(libs.plugins.kover) apply false
    alias(libs.plugins.test.retry) apply false
    alias(libs.plugins.chaquopy) apply false
    alias(libs.plugins.detekt)
}

// ---------------------------------------------------------------------------------------------
// Garde-fous du code (workflow qualite.yml). Rien de tout ceci n'entre dans l'APK.

// Detekt : erreurs Kotlin courantes, code trop complexe, et le style ktlint (règles ktlint
// exécutées par detekt). Les défauts déjà présents sont rangés dans config/detekt/baseline.xml
// (ligne de base) : seuls les NOUVEAUX défauts sont signalés.
// Commandes : ./gradlew detekt (contrôle), ./gradlew detektBaseline (refaire la ligne de base).
val kotlinSources = listOf("app", "core", "search", "net-bittorrent", "net-ed2k", "baselineprofile", "fuzz", "extension-rar", "extension-rar-contrat", "extension-python", "extension-python-contrat", "net-i2p")
    .flatMap { m -> listOf("main", "test", "androidTest").map { "$m/src/$it/kotlin" } }
    .filter { file(it).isDirectory }
detekt {
    buildUponDefaultConfig = true
    parallel = true
    config.setFrom("config/detekt/detekt.yml")
    baseline = file("config/detekt/baseline.xml")
    basePath = layout.projectDirectory
    source.setFrom(kotlinSources)
}
dependencies { detektPlugins(libs.detekt.ktlint) }
tasks.withType<dev.detekt.gradle.Detekt>().configureEach {
    reports {
        sarif.required = true
        html.required = true
        markdown.required = false
        checkstyle.required = false
    }
}

// Couverture des tests (Kover) : seulement quand on la demande (./gradlew -Pcouverture
// koverHtmlReport koverXmlReport), pour ne jamais ralentir ni changer la compilation habituelle.
if (providers.gradleProperty("couverture").isPresent) {
    val covered = listOf(":core", ":search", ":net-bittorrent", ":net-ed2k", ":third-party:jed2k")
    apply(plugin = "org.jetbrains.kotlinx.kover")
    covered.forEach { project(it).apply(plugin = "org.jetbrains.kotlinx.kover") }
    dependencies { covered.forEach { add("kover", project(it)) } }
    // Les tests sont déjà exigés par le job build ; ici on mesure seulement. L'instrumentation de
    // Kover ralentit les tests d'interopérabilité avec aMule (délais), sans changer le code testé.
    covered.forEach { project(it).tasks.withType<Test>().configureEach { ignoreFailures = true } }
}

// Tests instables connus (cahier CI, point e ; docs/ROBOTS.md, « Tests instables connus »). Le
// greffon test-retry relance un test en échec ; à la fin de chaque tâche de tests,
// .github/scripts/tests-instables.py lit les rapports JUnit : seul un test inscrit dans
// config/tests-instables.txt (avec le ticket de sa cause) qui échoue UNE fois puis réussit est
// accepté, et sa rechute est toujours signalée (journal, annotation GitHub, puis commentaire sur
// le ticket par tests-instables.yml). Tout autre échec rattrapé par une relance fait échouer la
// tâche, comme failOnPassedAfterRetry avant. Sans python3 ou sans le script (archive de sources),
// rien ne change : les modules gardent failOnPassedAfterRetry (strict).
val listeInstables = file("config/tests-instables.txt")
val scriptInstables = file(".github/scripts/tests-instables.py")
val python3 = System.getenv("PATH").orEmpty().split(File.pathSeparator).filter { it.isNotEmpty() }
    .map { File(it, "python3") }.firstOrNull { it.isFile && it.canExecute() }
    ?.takeIf { scriptInstables.isFile && listeInstables.isFile }
subprojects {
    plugins.withId("org.gradle.test-retry") {
        afterEvaluate {
            tasks.withType<Test>().configureEach {
                val python = python3 ?: return@configureEach
                extensions.getByType<org.gradle.testretry.TestRetryTaskExtension>().failOnPassedAfterRetry.set(false)
                inputs.file(listeInstables).withPropertyName("testsInstables").withPathSensitivity(PathSensitivity.RELATIVE)
                inputs.file(scriptInstables).withPropertyName("scriptInstables").withPathSensitivity(PathSensitivity.RELATIVE)
                val xml = reports.junitXml
                // Le greffon test-retry passe la tâche en ignoreFailures pendant ses relances : la
                // valeur voulue (vraie seulement pour la couverture) est lue avant les tests.
                var souple = false
                doFirst {
                    souple = ignoreFailures
                    // Sans rapports JUnit séparés par essai, le contrôle ne verrait pas les relances.
                    if (!xml.required.get() || xml.mergeReruns.get()) {
                        throw GradleException("Tests instables : rapports JUnit requis, sans mergeReruns (docs/ROBOTS.md, « Tests instables connus »)")
                    }
                }
                doLast {
                    val commande = mutableListOf(python.path, "-I", scriptInstables.path, "verifier",
                        "--resultats", xml.outputLocation.get().asFile.path, "--liste", listeInstables.path)
                    if (souple) commande += "--souple"
                    val processus = ProcessBuilder(commande).redirectErrorStream(true).start()
                    val sortie = processus.inputStream.bufferedReader().readText()
                    val code = processus.waitFor()
                    if (sortie.isNotBlank()) logger.warn(sortie.trimEnd())
                    if (code != 0) {
                        throw GradleException("Tests : échec intermittent refusé (voir ci-dessus et docs/ROBOTS.md, « Tests instables connus »)")
                    }
                }
            }
        }
    }
}

// Tests en parties (CI, cahier « contrôle plus court », 2 janv. 2027) : -Ppartie=:net-ed2k:2/3 ne
// lance, dans ce module, que les classes de test dont le nom (classe englobante) tombe dans la
// part 2 sur 3 (CRC32 du nom). Chaque classe tombe dans une seule part, toujours la même. Chaque
// part écrit dans build/parties/<tâche>.txt toutes les classes vues (« = ») et celles gardées
// (« + ») : .github/scripts/verifier-parties.py refuse la série si une classe manque ou tourne
// deux fois. Sans la propriété, rien ne change. Aucun test n'est retiré ni allégé.
providers.gradleProperty("partie").orNull?.let { partie ->
    val m = Regex("^(:[A-Za-z0-9_-]+(?::[A-Za-z0-9_-]+)*):(\\d+)/(\\d+)$").matchEntire(partie)
        ?: throw GradleException("partie : attendu :module:i/n, reçu « $partie »")
    val (chemin, iTexte, nTexte) = m.destructured
    val i = iTexte.toInt()
    val n = nTexte.toInt()
    if (n < 2 || i !in 1..n) throw GradleException("partie : i doit être entre 1 et n, et n au moins 2 (« $partie »)")
    project(chemin).tasks.withType<Test>().configureEach {
        val vues = java.util.concurrent.ConcurrentSkipListSet<String>()
        val gardees = java.util.concurrent.ConcurrentSkipListSet<String>()
        val liste = project.layout.buildDirectory.file("parties/$name.txt")
        inputs.property("partie", partie)
        outputs.file(liste)
        // Une part peut ne garder aucune classe (petit module) : c'est verifier-parties.py, pas
        // Gradle, qui juge alors que toutes les classes ont bien tourné ailleurs.
        failOnNoDiscoveredTests.set(false)
        exclude { e ->
            if (e.isDirectory || !e.name.endsWith(".class")) return@exclude false
            val classe = e.relativePath.pathString.removeSuffix(".class").substringBefore('$').replace('/', '.')
            val crc = java.util.zip.CRC32().apply { update(classe.toByteArray(Charsets.UTF_8)) }.value
            val garder = (crc % n).toInt() == i - 1
            vues += classe
            if (garder) gardees += classe
            !garder
        }
        doLast {
            val f = liste.get().asFile
            f.parentFile.mkdirs()
            f.writeText(buildString {
                appendLine("# partie $partie")
                vues.forEach { appendLine("= $it") }
                gardees.forEach { appendLine("+ $it") }
            })
        }
    }
}
