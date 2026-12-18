# ===================== Gson =====================
# Gson uses reflection to (de)serialize fields by name, so obfuscated/renamed fields break
# JSON round-tripping (chat history, command list, backups). Keep our model classes intact.
-keepattributes Signature
-keepattributes *Annotation*
-keepattributes EnclosingMethod
-keepattributes InnerClasses

-keep class com.example.smscontrol.MessageItem { *; }
-keep class com.example.smscontrol.CommandItem { *; }

-dontwarn com.google.gson.**
-keep class com.google.gson.reflect.TypeToken { *; }
-keep class * extends com.google.gson.reflect.TypeToken

# Gson's generic-type handling depends on reflective access to fields with these annotations.
-keepclassmembers,allowobfuscation class * {
    @com.google.gson.annotations.SerializedName <fields>;
}

# ===================== AndroidX / AppCompat / Material =====================
-keep class androidx.appcompat.** { *; }
-keep class com.google.android.material.** { *; }
-dontwarn androidx.**

# ===================== SmsManager PendingIntent broadcast receivers =====================
# Anonymous BroadcastReceiver subclasses used for SENT/DELIVERED status callbacks must keep
# their onReceive method reachable (they're invoked reflectively by the system via Intent).
-keepclassmembers class * extends android.content.BroadcastReceiver {
    public void onReceive(android.content.Context, android.content.Intent);
}

# ===================== General Android component safety =====================
-keep public class * extends android.app.Activity
-keep public class * extends android.app.Application

# Keep line numbers for readable crash stack traces even in a minified release build.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
