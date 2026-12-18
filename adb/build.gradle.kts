// Wireless-debugging client used by the one-time setup.
// Source copied from (see README.md):
//   libadb-android 3.1.1            https://github.com/MuntashirAkon/libadb-android
//   spake2-java 2.2.1, android part https://github.com/MuntashirAkon/spake2-java (JNI + spake2-c)
// Copied rather than downloaded because both are only published on JitPack.
plugins {
    id("com.android.library")
}

android {
    namespace = "io.github.muntashirakon.adb"
    compileSdk = 35
    ndkVersion = "27.0.12077973"
    defaultConfig {
        minSdk = 28
        externalNativeBuild {
            cmake {
                // 16 KB page alignment, required by newer Android versions.
                cppFlags += "-Wl,-z,max-page-size=16384"
            }
        }
    }
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    lint {
        abortOnError = false
    }
}

dependencies {
    implementation("androidx.annotation:annotation:1.9.1")
    api("org.bouncycastle:bcprov-jdk15to18:1.81")
    // TLS 1.3 with exported keying material, needed for pairing.
    api("org.conscrypt:conscrypt-android:2.5.3")
}
