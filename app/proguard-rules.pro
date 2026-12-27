# BouncyCastle: only the Argon2 generator is used; silence warnings for the rest.
-dontwarn org.bouncycastle.**
-keep class org.bouncycastle.crypto.generators.Argon2BytesGenerator { *; }
-keep class org.bouncycastle.crypto.params.Argon2Parameters** { *; }

# Bt dispatches protocol and piece handlers by annotations, and Guice constructs
# its services reflectively. Preserve this small engine rather than silently
# stripping handlers that are exercised only by remote peers.
-keep class bt.** { *; }
-keep class app.veil.download.bt.** { *; }
-keepattributes RuntimeVisibleAnnotations,RuntimeInvisibleAnnotations,AnnotationDefault,Signature,InnerClasses,EnclosingMethod
-keep class com.google.inject.** { *; }
-keep class javax.inject.** { *; }
# SnakeYAML derives tag names from package metadata and loads serializers by name.
-keep class org.yaml.snakeyaml.** { *; }
-keep class lbms.plugins.mldht.** { *; }
-keep class the8472.** { *; }

# Tesseract calls Java progress and bitmap helpers through JNI by their original names.
-keep class com.googlecode.tesseract.android.** { *; }
-keep class com.googlecode.leptonica.android.** { *; }
