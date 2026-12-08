# dadb (ADB over Wi-Fi) builds its key pair and messages with java.security / okio; keep it whole.
-keep class dadb.** { *; }
-dontwarn dadb.**
-dontwarn org.bouncycastle.**
-dontwarn org.conscrypt.**
-dontwarn org.openjsse.**
-dontwarn javax.annotation.**

# The watch party's helper runs on the TV, started by name with app_process from this APK: keep it as it is.
-keep class dev.nuvioremote.agent.TvAgent { *; }

# NewPipe's extractor (YouTube): parsers found by reflection, Rhino for YouTube's player code.
-keep class org.schabi.newpipe.extractor.** { *; }
-keep class org.mozilla.javascript.** { *; }
-keep class org.mozilla.classfile.ClassFileWriter
-keep class com.grack.nanojson.** { *; }
-dontwarn org.mozilla.javascript.**
-dontwarn org.mozilla.classfile.**
-dontwarn javax.script.**
-dontwarn java.beans.**
-dontwarn jdk.dynalink.**
-dontwarn org.jspecify.**
-dontwarn com.google.errorprone.annotations.**
-dontwarn org.slf4j.**
