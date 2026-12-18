plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.bsippel.privatedns"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.bsippel.privatedns"
        minSdk = 28 // Private DNS was added in Android 9; the self-setup needs Android 11
        targetSdk = 35
        versionCode = 2
        versionName = "2.0"
        // Phones (and the x86_64 emulator); leaves out old 32-bit x86 to keep the APK small.
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64") }
    }

    // Always sign with the same key so a new version installs over the old one
    // (Android refuses an update signed with a different key).
    signingConfigs {
        create("stable") {
            storeFile = rootProject.file("signing/private-dns.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("stable")
        }
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("stable")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    packaging {
        resources.excludes += setOf("META-INF/versions/9/OSGI-INF/MANIFEST.MF")
    }
}

dependencies {
    implementation(project(":adb"))
    // Makes the self-signed certificate the phone's Wireless debugging needs to pair with us.
    implementation("org.bouncycastle:bcpkix-jdk15to18:1.81")
}
