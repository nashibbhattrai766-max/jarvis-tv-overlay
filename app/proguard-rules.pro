# The page calls these through window.Android
-keepclassmembers class com.home.jarvisoverlay.Overlay$Bridge {
    @android.webkit.JavascriptInterface <methods>;
}
