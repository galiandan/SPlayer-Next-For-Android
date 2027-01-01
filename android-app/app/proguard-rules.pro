# 保留 WebView JavascriptInterface 全部桥接方法
-keepattributes JavascriptInterface,*Annotation*,Signature,InnerClasses,EnclosingMethod
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
-keep class top.imsyy.splayer.android.MainActivity$AndroidBridge { *; }

# 保留 Rust JNI 音频引擎与原生数据结构
-keep class top.imsyy.splayer.android.audio.** { *; }
-keepclasseswithmembernames class * {
    native <methods>;
}

# 保留 rustls-platform-verifier 供 Rust JNI 反射调用
-keep class org.rustls.platformverifier.** { *; }

# 保留 Android 组件与 Gson/JSON 交互类
-keep class top.imsyy.splayer.android.service.** { *; }
-dontwarn org.jetbrains.annotations.**
