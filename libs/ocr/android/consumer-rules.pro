# ONNX Runtime reaches its native session through JNI; the Java API surface must survive shrinking.
-keep class ai.onnxruntime.** { *; }
-dontwarn ai.onnxruntime.**
