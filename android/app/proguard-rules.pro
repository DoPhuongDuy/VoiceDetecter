# Use Flutter's bundled rules so R8 can remove unused Play Store deferred components.

# ONNX Runtime JNI looks up Java classes and members by name, including TensorInfo.
-keep class ai.onnxruntime.** { *; }

# Keep Sherpa ONNX
-keep class com.k2fsa.sherpa.onnx.** { *; }

# Keep JNI methods
-keepclasseswithmembernames class * {
    native <methods>;
}

# Keep project data models and JNI bindings
-keep class com.example.project_1.** { *; }
