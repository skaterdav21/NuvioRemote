plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "dev.standin"
    compileSdk = 36
    defaultConfig {
        minSdk = 26
        targetSdk = 36
    }
    flavorDimensions += "app"
    productFlavors {
        create("nuvio") { dimension = "app"; applicationId = "com.nuvio.tv.launcher"; versionName = "1.3.0-beta.3" }
        create("justplayer") { dimension = "app"; applicationId = "com.brouken.player" }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin { jvmToolchain(17) }
