// implements: [T1]
// Maven Central geeft bij bursts 429 achter de proxy (DV5): Google-mirror van Central eerst, Central als terugval.
val centralMirror = "https://maven-central.storage-download.googleapis.com/maven2/"

pluginManagement {
    repositories {
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
        gradlePluginPortal()
        mavenCentral()
    }
}

dependencyResolutionManagement {
    repositoriesMode = RepositoriesMode.FAIL_ON_PROJECT_REPOS
    repositories {
        maven(centralMirror)
        mavenCentral()
    }
}

rootProject.name = "voorraad"
include("backend")
