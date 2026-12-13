# MB-CAL ProGuard / R8 Rules

# Keep ONNX Runtime Java/JNI entrypoints
-keep class ai.onnxruntime.** { *; }
-dontwarn ai.onnxruntime.**

# Keep CameraX reflection classes
-keep class androidx.camera.** { *; }
-dontwarn androidx.camera.**

# Keep Kotlin metadata and custom views referenced from XML layouts
-keep class com.example.calculator.*View {
    public <init>(android.content.Context);
    public <init>(android.content.Context, android.util.AttributeSet);
    public <init>(android.content.Context, android.util.AttributeSet, int);
}
-keep class com.example.calculator.CasioDisplayView {
    public <init>(android.content.Context);
    public <init>(android.content.Context, android.util.AttributeSet);
    public <init>(android.content.Context, android.util.AttributeSet, int);
}
