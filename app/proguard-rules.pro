# The encryption library finds these by name from native code.
-keep class com.sun.jna.** { *; }
-keep class * implements com.sun.jna.** { *; }
-keep class org.matrix.rustcomponents.sdk.crypto.** { *; }
-keep class uniffi.** { *; }
-dontwarn java.awt.**
# The MMS format classes read constants through reflection.
-keep class com.google.android.mms.** { *; }
-dontwarn com.squareup.okhttp.**
-dontwarn okhttp3.**
-dontwarn org.apache.http.**
-dontwarn android.net.**
