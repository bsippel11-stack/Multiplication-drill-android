plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.bsippel.yamahascan"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.bsippel.yamahascan"
        minSdk = 26
        targetSdk = 35
        versionCode = 3
        versionName = "1.2"
    }
    // Shares the receiver code (and its fake receiver for tests) with Stereo Remote.
    sourceSets {
        getByName("main").java.srcDir("../../yamaha-remote/app/src/main/java/com/bsippel/yamaha/core")
        getByName("test").java.srcDir("../../yamaha-remote/app/src/test/java/com/bsippel/yamaha/core")
    }
    signingConfigs {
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
    // FileProvider, to share the report as a file.
    implementation("androidx.core:core:1.13.1")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
