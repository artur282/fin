// Root build file.
//
// AGP 9 ships built-in Kotlin with KGP 2.2.10 as its default. This project
// builds with Kotlin 2.4.20, so the KGP version is pinned on the buildscript
// classpath (the supported way to choose a KGP version with built-in Kotlin).
// The Kotlin plugins themselves are declared `apply false` here so each module
// only opts in to what it needs.
buildscript {
    repositories {
        google()
        mavenCentral()
    }
    dependencies {
        classpath("org.jetbrains.kotlin:kotlin-gradle-plugin:${libs.versions.kotlin.get()}")
    }
}

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.ksp) apply false
}
