# 0.7 Kotlin native — R8 keep rules for the perf/release-grade build.
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod,Exceptions

# WebView JS bridges (official readers and the power fallback shell).
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}

# Room generated database implementations and entities are looked up reflectively.
-keep class * extends androidx.room.RoomDatabase { *; }
-keep class cn.nynu.campusdemo.**_Impl { *; }
-keepclassmembers class cn.nynu.campusdemo.** {
    @androidx.room.* <fields>;
}
-keepclassmembers class * implements android.os.Parcelable {
    static ** CREATOR;
}

# SQLCipher (net.zetetic) native bindings and reflection entry points.
-keep class net.zetetic.** { *; }
-dontwarn net.zetetic.**
-dontwarn org.slf4j.**
