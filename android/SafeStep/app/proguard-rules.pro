# Only used by the small (-Pmini=true) release build.
# Keep the on-phone detector library and our own code untouched: the shrinker
# may only remove third-party code we genuinely never call.

-keep class org.tensorflow.lite.** { *; }
-keep class org.tensorflow.lite.task.** { *; }
-keep class com.safestep.app.** { *; }

# CameraX loads implementations by name.
-keep class androidx.camera.** { *; }

-keepattributes *Annotation*
-dontwarn org.tensorflow.lite.**
