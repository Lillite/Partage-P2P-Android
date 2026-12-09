pluginManagement {
    repositories {
        google()
        // Miroir officiel de Maven Central chez Google : Maven Central renvoie souvent 429
        // (trop de requêtes) aux jobs de CI. Maven Central reste en secours.
        maven("https://maven-central.storage-download.googleapis.com/maven2/") { name = "MavenCentralMirror" }
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        // Miroir officiel de Maven Central chez Google : Maven Central renvoie souvent 429
        // (trop de requêtes) aux jobs de CI. Maven Central reste en secours.
        maven("https://maven-central.storage-download.googleapis.com/maven2/") { name = "MavenCentralMirror" }
        mavenCentral()
    }
}

rootProject.name = "PartageP2P"

include(
    ":app",
    ":core",
    ":search",
    ":net-bittorrent",
    ":net-ed2k",
    ":net-i2p",
    ":third-party:jed2k",
    ":third-party:libtorrent4j",
    ":fuzz",
    // Extension RAR : APK séparé (UnRAR sous licence RARLAB, notre code sous Apache-2.0).
    // L'appli n'en dépend pas et l'extension ne dépend d'aucun module GPL : seul le contrat est commun.
    ":extension-rar-contrat",
    ":extension-rar",
)
