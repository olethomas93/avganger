# Kartsiden kaller disse metodene fra JavaScript – de må ikke fjernes eller gis nye navn.
-keepclassmembers class no.avgangswidget.MapActivity$Bridge {
    @android.webkit.JavascriptInterface <methods>;
}
-keepattributes JavascriptInterface
