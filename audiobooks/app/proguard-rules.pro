# Optional classes some libraries mention but Android doesn't have.
-dontwarn org.slf4j.**
-dontwarn javax.annotation.**
-dontwarn org.jetbrains.annotations.**
-dontwarn com.google.errorprone.annotations.**
-dontwarn io.swagger.**
-dontwarn com.google.auto.value.AutoValue
-dontwarn org.ietf.jgss.**
-dontwarn com.sun.jna.**
-dontwarn org.newsclub.**
-dontwarn org.bouncycastle.**
-dontwarn org.apache.logging.log4j.**
-dontwarn javax.naming.**

# Keep real class names and line numbers, so error reports (Copy details) are readable.
-dontobfuscate
-keepattributes SourceFile,LineNumberTable

# JSch loads its ciphers, key exchanges and signatures by class name from its config.
-keep class com.jcraft.jsch.** { *; }

# The Claude SDK's JSON reader asks Kotlin reflection about every model class; keep their @kotlin.Metadata.
-keep,allowshrinking,allowoptimization class com.anthropic.**
