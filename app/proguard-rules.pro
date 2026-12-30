# Keep Shizuku UserService entry point, AIDL stubs, and JNI callbacks
-keep class com.sakib.gamingbooster.vip.shizuku.** { *; }
-keep interface com.sakib.gamingbooster.vip.shizuku.** { *; }
-keep class rikka.shizuku.** { *; }
-keep class org.lsposed.hiddenapibypass.** { *; }

# Keep kotlinx.serialization generated serializers
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.sakib.gamingbooster.vip.engine.**$$serializer { *; }
-keepclassmembers class com.sakib.gamingbooster.vip.engine.** {
    *** Companion;
}
-keepclasseswithmembers class com.sakib.gamingbooster.vip.engine.** {
    kotlinx.serialization.KSerializer serializer(...);
}
