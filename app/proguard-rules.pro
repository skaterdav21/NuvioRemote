# dadb (ADB over Wi-Fi) builds its key pair and messages with java.security / okio; keep it whole.
-keep class dadb.** { *; }
-dontwarn dadb.**
-dontwarn org.bouncycastle.**
-dontwarn org.conscrypt.**
-dontwarn org.openjsse.**
-dontwarn javax.annotation.**

# The watch party's helper runs on the TV, started by name with app_process from this APK: keep it as it is.
-keep class dev.nuvioremote.agent.TvAgent { *; }
