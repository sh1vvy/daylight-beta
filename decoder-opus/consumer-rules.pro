# Proguard rules specific to the Opus extension.

# This prevents the names of native methods from being obfuscated.
-keepclasseswithmembernames class * {
    native <methods>;
}

# Some members of this class are being accessed from native methods. Keep them unobfuscated.
-keep class androidx.media3.decoder.SimpleDecoderOutputBuffer {
    *;
}

# Daylight: DefaultRenderersFactory finds the renderer by name (extension mode PREFER).
-keep class androidx.media3.decoder.opus.LibopusAudioRenderer { <init>(...); }
