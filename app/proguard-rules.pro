-keepattributes Signature,InnerClasses,EnclosingMethod,*Annotation*
-keep class org.schabi.newpipe.extractor.** { *; }
-dontwarn javax.annotation.**
# Rhino executes extracted JavaScript. Optional desktop bean/JSR-223 APIs are
# absent on Android; the extractor does not use those integrations.
# Compatibility reference: https://github.com/TeamNewPipe/NewPipe/blob/dev/app/proguard-rules.pro
-keep class org.mozilla.javascript.** { *; }
-keep class org.mozilla.classfile.ClassFileWriter { *; }
-dontwarn java.beans.BeanDescriptor
-dontwarn java.beans.BeanInfo
-dontwarn java.beans.IntrospectionException
-dontwarn java.beans.Introspector
-dontwarn java.beans.PropertyDescriptor
-dontwarn javax.script.**
-dontwarn jdk.dynalink.**
-keep class com.sh1vvy.daylight.next.playback.DaylightCastOptions { *; }
# JNA and PhononTTS (gradium-ai/xn-ptts): keep JNA's reflective bridges and Structure fields.
-keep class com.sun.jna.** { *; }
-dontwarn java.awt.**
-keep class com.sh1vvy.daylight.next.playback.PhononTTS { *; }
-keep class com.sh1vvy.daylight.next.playback.PhononTTS$* { *; }
# Open source: keep crash traces readable.
-keepattributes SourceFile,LineNumberTable
-allowaccessmodification
