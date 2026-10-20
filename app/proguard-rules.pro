# dadb (ADB over Wi-Fi) builds its key pair and messages with java.security / okio; keep it whole.
-keep class dadb.** { *; }
-dontwarn dadb.**
-dontwarn org.bouncycastle.**
-dontwarn org.conscrypt.**
-dontwarn org.openjsse.**
-dontwarn javax.annotation.**
