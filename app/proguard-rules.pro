# JNI entry points in AdblockNative match Rust symbol names in adblock-jni.
-keepclasseswithmembernames class de.couchbrowser.tv.AdblockNative {
    native <methods>;
}

# Methods reachable from page JavaScript through the document-start bridge.
-keepclassmembers class de.couchbrowser.tv.AdblockBridge {
    @android.webkit.JavascriptInterface <methods>;
}
