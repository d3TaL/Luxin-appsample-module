# Keep WebView JS bridge
-keepclassmembers class com.appsample.export.JsBridge {
    @android.webkit.JavascriptInterface <methods>;
}
