plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.bsippel.thermo"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.bsippel.thermo"
        minSdk = 29
        targetSdk = 35
        versionCode = 15
        versionName = "2.10"
    }

    // Always sign with the repo's shared key so a new version installs over the old one.
    signingConfigs {
        create("stable") {
            storeFile = rootProject.file("../signing/private-dns.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }
    buildTypes {
        debug { signingConfig = signingConfigs.getByName("stable") }
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("stable")
        }
    }
    buildFeatures { buildConfig = true }
    testOptions { unitTests.isIncludeAndroidResources = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    // FileProvider, for handing a downloaded update APK to the installer.
    implementation("androidx.core:core:1.13.1")
    // Live probe readings arrive over ThermoMaven's AWS IoT MQTT broker.
    implementation("org.eclipse.paho:org.eclipse.paho.client.mqttv3:1.2.5")
    // The GE oven is reached over a websocket.
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    // Decodes the zstd-compressed JSON the thermometer sends over Bluetooth (pure Java, no native libs).
    implementation("io.airlift:aircompressor:0.27")
    testImplementation("junit:junit:4.13.2")
    // Android's org.json is a stub in local unit tests; this is the real thing.
    testImplementation("org.json:json:20240303")
    // Renders the screen in a unit test, to check the layout fits without scrolling.
    testImplementation("org.robolectric:robolectric:4.14.1")
}
