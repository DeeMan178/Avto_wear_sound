plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.custom.autosoundwatch"
    compileSdk = 35
    buildToolsVersion = "35.0.0"

    defaultConfig {
        applicationId = "com.custom.autosoundwatch"
        minSdk = 26
        targetSdk = 34
        versionCode = 6
        val runId = System.getenv("GITHUB_RUN_ID") ?: "local"
        val runAttempt = System.getenv("GITHUB_RUN_ATTEMPT") ?: "0"
        versionName = "1.3.2-build$runId-$runAttempt"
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
