# ML Kit looks its components up by class at runtime (firebase-components). R8 full mode
# optimizations (class merging, interface removal) break those lookups and getClient() then
# fails with a NullPointerException in release builds only, so ML Kit is kept as shipped.
-keep class com.google.mlkit.** { *; }
-keep class com.google.android.gms.internal.mlkit_** { *; }
-keep class com.google.firebase.components.** { *; }

# LiteRT calls back into its Java classes from native code.
-keep class org.tensorflow.lite.** { *; }
-keep class com.google.ai.edge.litert.** { *; }
