# ProGuard rules for Elderly Assistant
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.elderly.assistant.core.network.**$$serializer { *; }
-keepclassmembers class com.elderly.assistant.core.network.** {
    *** Companion;
}
-keepclasseswithmembers class com.elderly.assistant.core.network.** {
    kotlinx.serialization.KSerializer serializer(...);
}
