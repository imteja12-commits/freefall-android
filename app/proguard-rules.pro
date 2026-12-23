# Keep kotlinx.serialization serializers & descriptors
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod
-keepclassmembers class kotlinx.serialization.json.** { *; }
-keep,includedescriptorclasses class com.freefall.android.**$$serializer { *; }
-keepclassmembers class com.freefall.android.** {
    *** Companion;
}
-keepclasseswithmembers class com.freefall.android.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# OkHttp & Kotlin Coroutines
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.codehaus.mojo.animal_sniffer.IgnoreJRERequirement
