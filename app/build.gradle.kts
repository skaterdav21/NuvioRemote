plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    // The check's test video is served with openFd, which needs it stored uncompressed.
    androidResources { noCompress += "mp4" }
    namespace = "dev.nuvioremote"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.dave.nuvioremote"
        minSdk = 26
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        targetSdk = 36
        // CI run number keeps every build installable over the last one.
        versionCode = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 1
        versionName = "4.3.1"
        // The commit this build is from: the in-app updater lists what changed since.
        resValue("string", "build_commit", System.getenv("GITHUB_SHA") ?: "")
    }

    // CI writes ci-debug.keystore at the repo root so every build is signed with the same key.
    val ciKeystore = rootProject.file("ci-debug.keystore")
    signingConfigs {
        create("ci") {
            storeFile = ciKeystore
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName(if (ciKeystore.exists()) "ci" else "debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        // NewPipe's extractor uses java.nio.file and newer java.time below Android 13.
        isCoreLibraryDesugaringEnabled = true
    }
    // The pretend Watch Together, for the tests on the computer and in the emulator.
    sourceSets {
        getByName("test").java.srcDir("src/sharedTest/java")
        getByName("androidTest").java.srcDir("src/sharedTest/java")
    }
    buildFeatures {
        compose = true
    }
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2025.12.00")
    implementation(composeBom)
    implementation("androidx.activity:activity-compose:1.10.1")
    // Material 3 Expressive (MaterialExpressiveTheme, flexible app bars, toggle buttons, loading indicator, shapes):
    // public only in 1.5; alpha18 is the last one for compileSdk 36 and AGP 8 (alpha19+ need 37 and AGP 9.1).
    implementation("androidx.compose.material3:material3:1.5.0-alpha18")
    implementation("androidx.compose.material:material-icons-core:1.7.8")
    // Posters and backdrops from Cinemeta.
    implementation("io.coil-kt.coil3:coil-compose:3.3.0")
    implementation("io.coil-kt.coil3:coil-network-okhttp:3.3.0")
    // The live channel of Nuvio's Watch Together (the one coil already brings).
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    // Talks ADB to the TV over Wi-Fi, from the phone (the same "am start" you'd run from a computer).
    implementation("dev.mobile:dadb:1.2.10")
    implementation("com.github.TeamNewPipe:NewPipeExtractor:v0.27.1")
    // This device as a party screen: the player, and FFmpeg for sound the device can't decode (AC3, E-AC3, DTS, TrueHD).
    implementation("androidx.media3:media3-exoplayer:1.8.0")
    implementation("androidx.media3:media3-ui:1.8.0")
    // Live channels and YouTube's live streams (.m3u8), when they play on this phone.
    implementation("androidx.media3:media3-exoplayer-hls:1.8.0")
    implementation("org.jellyfin.media3:media3-ffmpeg-decoder:1.8.0+1")
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs_nio:2.1.4")

    testImplementation("junit:junit:4.13.2")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    androidTestImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
    // org.json is part of Android; plain JVM tests need the real one.
    testImplementation("org.json:json:20250517")
}
