// Fin Android — Gradle root.
//
// AGP 9 compiles Kotlin itself (built-in Kotlin), so no kotlin-android plugin
// is applied anywhere: Kotlin source sets come from the Android plugin and the
// Kotlin Gradle plugin version is pinned on the root buildscript classpath.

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

rootProject.name = "FinAndroid"
include(":app")
