# kotlinx.serialization, OkHttp, Media3 and AndroidX ship their own consumer rules.
# Keep the generated serializers of our API models (belt and braces for R8 full mode).
-keepclassmembers @kotlinx.serialization.Serializable class com.paar.astra.** {
    *** Companion;
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.paar.astra.**$$serializer { *; }
# Strip verbose/debug logging from release builds.
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
}
