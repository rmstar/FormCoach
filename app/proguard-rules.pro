# FormCoach Release Hardening Rules (M6)

# Kotlinx Serialization
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.example.formcoach.**$$serializer { *; }
-keepclassmembers class com.example.formcoach.** {
    *** Companion;
}
-keepclasseswithmembers class com.example.formcoach.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# Room entities & DAOs
-keep class * extends androidx.room.RoomDatabase
-keep @androidx.room.Entity class * { *; }
-dontwarn androidx.room.paging.**

# MediaPipe Tasks Vision & JNI
-keep class com.google.mediapipe.** { *; }
-dontwarn com.google.mediapipe.**

# ONNX Runtime Android & JNI (PLT-14)
-keep class ai.onnxruntime.** { *; }
-dontwarn ai.onnxruntime.**

# OkHttp / Okio
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.conscrypt.**
