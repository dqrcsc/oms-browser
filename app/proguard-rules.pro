# Keep Android entry points & same-signature IPC endpoints
-keep class com.oms.browser.OmsBrowserApplication { *; }
-keep class com.oms.browser.MainActivity { *; }
-keep class com.oms.browser.ipc.** { *; }

# Keep AndroidX WebKit & ProxyController reflection bridges
-keep class androidx.webkit.** { *; }
-dontwarn androidx.webkit.**

# Keep Kotlin coroutines & metadata needed at runtime
-keepattributes Signature, InnerClasses, EnclosingMethod, RuntimeVisibleAnnotations
-dontwarn kotlinx.coroutines.**

# Keep OkHttp / Conscrypt / Platform TLS reflection safe
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
