# Keep JavascriptInterface methods for window.PulseNative bridge
-keepclassmembers class app.deepsyq.pulse.bridge.PulseJsBridge {
    @android.webkit.JavascriptInterface <methods>;
}
-keepattributes JavascriptInterface
