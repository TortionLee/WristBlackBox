# Keep readable crash stack traces in Play Console
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# Kotlin Serialization & Core domain models
-keepattributes *Annotation*, Signature
-keepattributes RuntimeVisibleAnnotations,AnnotationDefault
-keepclassmembers class app.wristblackbox.core.model.** { *; }
-keep class kotlinx.serialization.** { *; }
-keepclassmembers class * {
    @kotlinx.serialization.SerialName <fields>;
    @kotlinx.serialization.Serializable <fields>;
}
-keep,includedescriptorclasses class app.wristblackbox.core.model.**$$serializer { *; }
-keepclassmembers class app.wristblackbox.core.model.** {
    *** Companion;
}
-keepclasseswithmembers class app.wristblackbox.core.model.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-dontwarn kotlinx.serialization.**

# Wear OS Data Layer
-keep class com.google.android.gms.wearable.** { *; }
-dontwarn com.google.android.gms.wearable.**
