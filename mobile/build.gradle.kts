plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val ciRunNumber = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 0
val ciRunAttempt = System.getenv("GITHUB_RUN_ATTEMPT")?.toIntOrNull() ?: 0

android {
    namespace = "com.custom.autosoundwatch"
    compileSdk = 35
    buildToolsVersion = "35.0.0"

    defaultConfig {
        applicationId = "com.custom.autosoundwatch"
        minSdk = 26
        targetSdk = 34
        versionCode = if (ciRunNumber > 0) 1_000 + ciRunNumber * 100 + ciRunAttempt else 7
        val runId = System.getenv("GITHUB_RUN_ID") ?: "local"
        versionName = "1.3.3-build$runId-$ciRunAttempt"
    }

    signingConfigs {
        create("stableCi") {
            storeFile = rootProject.file("signing/ci-debug-signing.p12")
            storeType = "PKCS12"
            storePassword = "asw-public-test-only"
            keyAlias = "aswdebug"
            keyPassword = "asw-public-test-only"
        }
    }

    buildTypes {
        getByName("debug") {
            signingConfig = signingConfigs.getByName("stableCi")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.work:work-runtime:2.10.1")
    implementation("com.google.android.gms:play-services-wearable:18.2.0")
}
