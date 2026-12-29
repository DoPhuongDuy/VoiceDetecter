# Use Flutter's bundled rules so R8 can remove unused Play Store deferred components.

# Keep ONNX Runtime
-keep class com.microsoft.onnxruntime.** { *; }

# Keep Sherpa ONNX
-keep class com.k2fsa.sherpa.onnx.** { *; }

# Keep JNI methods
-keepclasseswithmembernames class * {
    native <methods>;
}

# Keep project data models and JNI bindings
-keep class com.example.project_1.** { *; }
