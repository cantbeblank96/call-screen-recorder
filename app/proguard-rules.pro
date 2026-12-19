# CallScreenRecorder Release R8 / ProGuard Rules

# 1. Shizuku SDK & Binder IPC
-keep class rikka.shizuku.** { *; }
-keep class moe.shizuku.** { *; }
-dontwarn rikka.shizuku.**
-dontwarn moe.shizuku.**

# 2. Custom AIDL interfaces & Stubs
-keep class com.callrecorder.screen.IShizukuAudioService { *; }
-keep class com.callrecorder.screen.IShizukuAudioService$* { *; }
-keep class com.callrecorder.screen.IOverlayActionCallback { *; }
-keep class com.callrecorder.screen.IOverlayActionCallback$* { *; }

# 3. Shizuku UserService (instantiated via reflection by Shizuku server process!)
-keep class com.callrecorder.screen.shizuku.ShizukuAudioService { *; }
-keep class com.callrecorder.screen.shizuku.ShellContextHelper { *; }
-keep class com.callrecorder.screen.shizuku.PrivilegedFloatingOverlay { *; }

# 4. Enums serialized by .name / valueOf()
-keepclassmembers enum com.callrecorder.screen.** {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}

# 5. Keep Parcelable / ViewBinding / Kotlin Metadata safety
-keepclassmembers class * implements android.os.Parcelable {
    public static final ** CREATOR;
}
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
