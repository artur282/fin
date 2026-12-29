import java.io.File
import java.util.Properties

// :app — the Fin Android client. Single module on purpose: the scaffold has one
// screen per tab and no feature modules yet.
//
// No kotlin-android plugin: AGP 9 has built-in Kotlin (see root build file).
plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
}

// Release signing: CI supplies ANDROID_KEYSTORE_PATH and the credentials as
// environment variables; a local build reads ~/.local/share/fin-keys/fin-release.properties.
// Without a keystore the release variant stays unsigned, never silently debug-signed.
val signingProperties = Properties().apply {
    val configured = System.getenv("ANDROID_SIGNING_PROPERTIES")?.let(::File)
        ?: File(System.getProperty("user.home"), ".local/share/fin-keys/fin-release.properties")
    if (configured.isFile) {
        configured.inputStream().use { load(it) }
    }
}
val releaseKeystore: File? = System.getenv("ANDROID_KEYSTORE_PATH")?.let(::File)
    ?: signingProperties.getProperty("storeFile")?.let(::File)

android {
    namespace = "com.artur282.fin"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.artur282.fin"
        minSdk = 26
        targetSdk = 37
        versionCode = 30
        versionName = "0.13.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

    }

    signingConfigs {
        if (releaseKeystore?.isFile == true) {
            create("release") {
                storeFile = releaseKeystore
                storePassword = System.getenv("ANDROID_KEYSTORE_PASSWORD")
                    ?: signingProperties.getProperty("storePassword")
                keyAlias = System.getenv("ANDROID_KEY_ALIAS")
                    ?: signingProperties.getProperty("keyAlias")
                keyPassword = System.getenv("ANDROID_KEY_PASSWORD")
                    ?: signingProperties.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        // Overridable for a real device: -Pfin.apiBaseUrl=https://fin.example.com
        val configuredApiBaseUrl: String? = providers.gradleProperty("fin.apiBaseUrl").orNull
        debug {
            // Debug allows cleartext against the emulator host during development.
            buildConfigField(
                "String",
                "DEFAULT_API_BASE_URL",
                "\"${configuredApiBaseUrl ?: "http://10.0.2.2:8000"}\"",
            )
        }
        release {
            // Release permits HTTPS only, so it must not prefill a cleartext URL.
            buildConfigField(
                "String",
                "DEFAULT_API_BASE_URL",
                "\"${configuredApiBaseUrl ?: ""}\"",
            )
            isMinifyEnabled = false
            signingConfigs.findByName("release")?.let { signingConfig = it }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
    }

    sourceSets {
        // MigrationTestHelper reads the exported schemas from the test assets.
        getByName("androidTest").assets.srcDir("$projectDir/schemas")
    }
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.security.crypto)
    implementation(libs.sqlcipher.android)

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.graphics)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.material3)
    debugImplementation(libs.compose.ui.tooling)

    implementation(libs.ktor.client.core)
    implementation(libs.ktor.client.okhttp)
    implementation(libs.ktor.client.content.negotiation)
    implementation(libs.ktor.serialization.kotlinx.json)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.android)

    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)

    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.pdfbox.android)

    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.room.testing)
    testImplementation(libs.androidx.work.testing)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.ktor.client.mock)

    androidTestImplementation(libs.junit)
    androidTestImplementation(libs.androidx.test.core)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.room.testing)
}
