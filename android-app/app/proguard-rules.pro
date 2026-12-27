# Keep QR unlock data models
-keep class com.accessqr.unlock.data.** { *; }

# Keep ZXing QR reader cleanly
-dontwarn com.google.zxing.**

# Keep BiometricPrompt callbacks
-keep class androidx.biometric.** { *; }
-dontwarn androidx.biometric.**

# Keep CameraX reflection-based classes
-keep class androidx.camera.** { *; }
-dontwarn androidx.camera.**
