-keepattributes Signature, InnerClasses, EnclosingMethod, RuntimeVisibleAnnotations, RuntimeVisibleParameterAnnotations
-keepclassmembers class * {
    @kotlinx.serialization.Serializable <fields>;
}
-keepclassmembers class **$$serializer { *; }
-keep class **$$serializer { *; }
-keep class com.aistudio.atlas.domain.model.** { *; }
-keep class com.aistudio.atlas.data.db.** { *; }
-keep class com.aistudio.atlas.data.settings.** { *; }
-dontwarn kotlinx.serialization.**
-keepattributes *Annotation*