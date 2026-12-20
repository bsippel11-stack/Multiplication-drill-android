plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.sippel.invoice"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.sippel.invoice"
        minSdk = 29
        targetSdk = 35
        versionCode = 24
        versionName = "2.22"
    }
    signingConfigs {
        // The repo's shared key, so new builds install over old ones.
        getByName("debug") {
            storeFile = file("../../signing/private-dns.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }
    buildFeatures { buildConfig = true }
    buildTypes {
        // Shrinks the Claude SDK (about 60 MB of generated code) to what the app uses, with the SDK's own rules.
        getByName("debug") {
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    testOptions { unitTests.isIncludeAndroidResources = true }
    // The Claude SDK's libraries carry duplicate license/module files.
    packaging {
        resources.excludes += setOf("META-INF/*.md", "META-INF/LICENSE*", "META-INF/NOTICE*", "META-INF/versions/**", "META-INF/*.kotlin_module")
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    // Uploads to the Google Sheet whenever the phone gets internet, even if the app is closed.
    implementation("androidx.work:work-runtime-ktx:2.10.0")
    // Claude, for "find the cheapest Kohler toilet at Home Depot".
    implementation("com.anthropic:anthropic-java:3.25.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    testImplementation("org.robolectric:robolectric:4.14.1")
}
