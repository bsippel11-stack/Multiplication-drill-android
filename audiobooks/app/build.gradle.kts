plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.bsippel.audiobooks"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.bsippel.audiobooks"
        minSdk = 29
        targetSdk = 35
        versionCode = 24
        versionName = "3.0.1"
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
        // Shrinks the Claude SDK (about 60 MB of generated code) to what the app uses.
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
    packaging {
        resources.excludes += setOf("META-INF/*.md", "META-INF/LICENSE*", "META-INF/NOTICE*", "META-INF/versions/**",
            "META-INF/DEPENDENCIES")
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    // Checks the server for new books every 15 minutes (adjustable), even when the app is closed.
    implementation("androidx.work:work-runtime-ktx:2.10.0")
    // The player: plays in the background, lock screen and headphone buttons.
    implementation("androidx.media3:media3-exoplayer:1.6.1")
    implementation("androidx.media3:media3-session:1.6.1")
    // SFTP to the seedbox.
    implementation("com.github.mwiede:jsch:0.2.21")
    // Claude, to look up series, published date, summary and cover.
    implementation("com.anthropic:anthropic-java:3.25.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    testImplementation("org.robolectric:robolectric:4.14.1")
    testImplementation("androidx.work:work-testing:2.10.0")
    // A real SFTP server for the tests.
    testImplementation("org.apache.sshd:sshd-core:2.12.1")
    testImplementation("org.apache.sshd:sshd-sftp:2.12.1")
}
