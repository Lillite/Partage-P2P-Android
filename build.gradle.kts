plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.android.test) apply false
    alias(libs.plugins.baselineprofile) apply false
    alias(libs.plugins.kover) apply false
    alias(libs.plugins.detekt)
}

// ---------------------------------------------------------------------------------------------
// Garde-fous du code (workflow qualite.yml). Rien de tout ceci n'entre dans l'APK.

// Detekt : erreurs Kotlin courantes, code trop complexe, et le style ktlint (règles ktlint
// exécutées par detekt). Les défauts déjà présents sont rangés dans config/detekt/baseline.xml
// (ligne de base) : seuls les NOUVEAUX défauts sont signalés.
// Commandes : ./gradlew detekt (contrôle), ./gradlew detektBaseline (refaire la ligne de base).
val kotlinSources = listOf("app", "core", "search", "net-bittorrent", "net-ed2k", "baselineprofile")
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
}
