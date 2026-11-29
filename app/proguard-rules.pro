-keep class com.wrmndfzzy.atomize.engine.NativePngQuant { *; }
-keep interface com.wrmndfzzy.atomize.engine.NativePngQuant$ProgressCallback { *; }
-keepclassmembers class * implements com.wrmndfzzy.atomize.engine.NativePngQuant$ProgressCallback {
    public boolean onProgress(int);
}

# Preserve BouncyCastle Ed25519 verification path while allowing R8 to strip unused ciphers
-keep class org.bouncycastle.crypto.signers.Ed25519Signer { *; }
-keep class org.bouncycastle.crypto.params.Ed25519PublicKeyParameters { *; }
-keep class org.bouncycastle.math.ec.rfc8032.Ed25519 { *; }
-keep class org.bouncycastle.util.encoders.** { *; }
-dontwarn org.bouncycastle.**
-dontwarn javax.naming.**
