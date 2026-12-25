# Keep readable crash stack traces in Play Console
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# Kotlin Serialization & Core/Mobile serializable models
-keepattributes *Annotation*, Signature
-keepattributes RuntimeVisibleAnnotations,AnnotationDefault
-keepclassmembers class app.wristblackbox.core.model.** { *; }
-keepclassmembers class app.wristblackbox.mobile.data.ImportedClip { *; }
-keep class kotlinx.serialization.** { *; }
-keepclassmembers class * {
    @kotlinx.serialization.SerialName <fields>;
    @kotlinx.serialization.Serializable <fields>;
}
-keep,includedescriptorclasses class app.wristblackbox.core.model.**$$serializer { *; }
-keep,includedescriptorclasses class app.wristblackbox.mobile.data.ImportedClip$$serializer { *; }
-keepclassmembers class app.wristblackbox.core.model.** {
    *** Companion;
}
-keepclasseswithmembers class app.wristblackbox.core.model.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-dontwarn kotlinx.serialization.**

# Google Play Billing Library 9.0.0 & Wear OS Data Layer
-keep class com.android.billingclient.api.** { *; }
-dontwarn com.android.billingclient.**
-keep class com.google.android.gms.wearable.** { *; }
-dontwarn com.google.android.gms.wearable.**
