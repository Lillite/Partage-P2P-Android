pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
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
    ":third-party:jed2k",
)
