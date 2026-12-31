plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.bsippel.sonos"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.bsippel.sonos"
        minSdk = 29          // AudioPlaybackCapture (mirror phone audio) needs Android 10+.
        targetSdk = 35
        versionCode = 2
        versionName = "1.1"
    }
    signingConfigs {
        // The repo's shared key, so new builds install over old ones and keep their data.
        getByName("debug") {
            storeFile = file("../../signing/private-dns.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }
    buildFeatures {
        buildConfig = true
    }
    buildTypes {
        // Debug stays readable (no shrinking), so problem reports show real line numbers.
        getByName("debug") {
            isMinifyEnabled = false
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
    // FileProvider, for the in-app updater to hand a downloaded APK to the installer.
    implementation("androidx.core:core:1.13.1")
    testImplementation("junit:junit:4.13.2")
    // Android ships org.json; plain JVM unit tests need the real one.
    testImplementation("org.json:json:20240303")
}
