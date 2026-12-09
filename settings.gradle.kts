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
    ":third-party:jed2k",
    ":fuzz",
)
