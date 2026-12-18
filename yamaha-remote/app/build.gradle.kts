plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.bsippel.yamaha"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.bsippel.yamaha"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "1.0"
    }
    signingConfigs {
        // The repo's shared debug keystore, so new builds install over old ones.
        getByName("debug") {
            storeFile = file("../../signing/private-dns.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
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
    testImplementation("junit:junit:4.13.2")
    // Android ships org.json; plain JVM unit tests need the real one.
    testImplementation("org.json:json:20240303")
}
