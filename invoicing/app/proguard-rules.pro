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

# The Claude SDK's JSON reader (jackson-module-kotlin) asks Kotlin reflection about every model class it reads,
# which needs each class's @kotlin.Metadata. R8 keeps that annotation only on classes a rule matches, and the SDK's
# own rules miss classes like ServerToolUseBlock$Name (a web search answer), so the phone build crashed with
# "KotlinReflectionInternalError: Unresolved class". Match them all; unused ones can still be removed.
-keep,allowshrinking,allowoptimization class com.anthropic.**
