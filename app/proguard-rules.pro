# Keep PDFBox Android classes
-keep class com.tom_roush.pdfbox.** { *; }
-dontwarn com.tom_roush.pdfbox.**

# Keep Sherpa-ONNX JNI classes
-keep class com.k2fsa.sherpa.onnx.** { *; }
-dontwarn com.k2fsa.sherpa.onnx.**

# OkHttp
-dontwarn okhttp3.**
-dontwarn okio.**
