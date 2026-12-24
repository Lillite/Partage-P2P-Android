pluginManagement {
    repositories {
        google()
        // Miroir officiel de Maven Central chez Google : Maven Central renvoie souvent 429
        // (trop de requêtes) aux jobs de CI. Maven Central reste en secours.
        maven("https://maven-central.storage-download.googleapis.com/maven2/") { name = "MavenCentralMirror" }
        mavenCentral()
        // Plugins publiés seulement sur le portail Gradle : les y chercher directement, sinon un 429
        // de Maven Central interrompt la recherche avant d'atteindre le portail.
        exclusiveContent {
            forRepository { gradlePluginPortal() }
            filter {
                includeGroup("org.gradle.test-retry")
                includeModule("org.gradle", "test-retry-gradle-plugin")
            }
        }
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
// Mesure des performances et profil de démarrage (tests sur Android, jamais dans l'APK).
include(":baselineprofile")

include(
    ":app",
    ":core",
    ":search",
    ":net-bittorrent",
    ":net-ed2k",
    ":net-i2p",
    // Réseau Tribler (lot 7, LH-1..24) : IPv8, recherche Content Discovery, tunnels anonymes.
    ":net-tribler",
    ":third-party:jed2k",
    ":third-party:libtorrent4j",
    // Décodeurs logiciels de Media3 (FFmpeg, dav1d ; lot 6c) : la partie Java d'androidx/media.
    ":third-party:media3-decodeurs",
    ":fuzz",
    // Extension RAR : APK séparé (UnRAR sous licence RARLAB, notre code sous Apache-2.0).
    // L'appli n'en dépend pas et l'extension ne dépend d'aucun module GPL : seul le contrat est commun.
    ":extension-rar-contrat",
    ":extension-rar",
    // Extension Python (LD-39) : APK séparé qui fait tourner les extensions de recherche de qBittorrent
    // (Python 3.15 par Chaquopy, sans accès à Internet). Même frontière : seul le contrat est commun.
    ":extension-python-contrat",
    ":extension-python",
)
