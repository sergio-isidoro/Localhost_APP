# Keep stack trace line numbers for crash diagnostics
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# Room entities, DAOs, and Database
-keep class * extends androidx.room.RoomDatabase { *; }
-keep @androidx.room.Entity class com.example.data.model.** { *; }
-keep class com.example.data.model.** { *; }
-keep class com.example.data.local.** { *; }
-dontwarn androidx.room.paging.**

# Android app components referenced by Manifest
-keep class com.example.LocalHostApplication { *; }
-keep class com.example.MainActivity { *; }
-keep class com.example.service.FileServerForegroundService { *; }
-keep class com.example.service.BootCompletedReceiver { *; }
-keep class com.example.service.BackgroundKeepAliveReceiver { *; }

# Keep reflected SNI / Conscrypt and Java socket option lookups
-keepclassmembers class javax.net.ssl.** {
    public *** getRequestedServerName();
    *** delegate;
}
-keepclassmembers class * extends javax.net.ssl.SSLSession {
    public *** getRequestedServerName();
    *** delegate;
}
-dontwarn java.net.StandardSocketOptions
-dontwarn com.android.org.conscrypt.**
-dontwarn org.conscrypt.**

# Keep Kotlin metadata and coroutines internals safely
-keepattributes RuntimeVisibleAnnotations,AnnotationDefault,Signature,InnerClasses,EnclosingMethod
-keepclassmembers class kotlinx.coroutines.** { *; }
