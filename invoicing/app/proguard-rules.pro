# The Claude SDK brings its own rules (META-INF/proguard in its jar).
# Optional classes some libraries mention but Android doesn't have.
-dontwarn org.slf4j.**
-dontwarn javax.annotation.**
-dontwarn org.jetbrains.annotations.**
-dontwarn com.google.errorprone.annotations.**
-dontwarn io.swagger.**
-dontwarn com.google.auto.value.AutoValue

# Keep real class names and line numbers, so error reports (Copy details) are readable.
-dontobfuscate
-keepattributes SourceFile,LineNumberTable
