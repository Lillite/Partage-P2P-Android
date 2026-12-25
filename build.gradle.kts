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

// #332 : android.r8.threadPoolSize (gradle.properties) rend R8 reproductible. AGP ignore sans rien
// dire une option qu'il ne connaît pas : avant chaque passe R8, on vérifie que l'AGP chargé connaît
// bien cette option, pour qu'une mise à jour d'AGP qui la renomme ou la retire fasse échouer la
// compilation au lieu de rendre la version publiée de nouveau non reproductible.
val optionR8Reproductible = "android.r8.threadPoolSize"
val verifierOptionR8 by tasks.registering {
    description = "Vérifie qu'AGP connaît $optionR8Reproductible (#332)"
    val jars = buildscript.configurations.getByName("classpath").filter { it.name.matches(Regex("gradle-\\d.*\\.jar")) }
    val valeur = providers.gradleProperty(optionR8Reproductible)
    doLast {
        check(valeur.orNull == "1") { "$optionR8Reproductible doit valoir 1 dans gradle.properties (#332)" }
        val motif = optionR8Reproductible.toByteArray()
        val connue = jars.files.any { jar ->
            java.util.zip.ZipFile(jar).use { zip ->
                zip.entries().asSequence()
                    .filter { it.name.startsWith("com/android/build/gradle/options/") && it.name.endsWith(".class") }
                    .any { entree -> zip.getInputStream(entree).use { it.readBytes() }.let { contient(it, motif) } }
            }
        }
        check(connue) {
            "L'Android Gradle Plugin chargé ne connaît pas $optionR8Reproductible : R8 tournerait sur plusieurs " +
                "fils et la version publiée redeviendrait non reproductible (#332). Trouver l'option qui la remplace."
        }
    }
}

fun contient(octets: ByteArray, motif: ByteArray): Boolean =
    (0..octets.size - motif.size).any { i -> motif.indices.all { octets[i + it] == motif[it] } }

subprojects {
    tasks.matching { it.name.startsWith("minify") && it.name.endsWith("WithR8") }.configureEach {
        dependsOn(verifierOptionR8)
    }
}
