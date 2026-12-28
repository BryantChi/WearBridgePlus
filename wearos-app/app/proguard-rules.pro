# Keep ANCS model classes
-keep class com.wearos.ancsbridge.model.** { *; }
-keep class com.wearos.ancsbridge.data.** { *; }

# 正式版移除一般訊息的 Log（保留 Log.e）。內容本來就不寫入通知文字，這是第二道防線。
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
    public static int i(...);
    public static int w(...);
}
