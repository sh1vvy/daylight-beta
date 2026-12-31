pluginManagement {
    repositories { google(); mavenCentral(); gradlePluginPortal() }
    plugins {
        id("com.android.test") version "8.13.2"
        id("androidx.baselineprofile") version "1.5.0"
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories { google(); mavenCentral(); maven("https://jitpack.io") }
}
rootProject.name = "DaylightNext"
include(":core", ":library-core", ":lyrics", ":provider-youtube", ":airplay", ":addons", ":decoder-opus", ":app", ":baselineprofile")
