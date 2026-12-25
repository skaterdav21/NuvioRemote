pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        // NewPipe's extractor (YouTube without sign-in) is published there only.
        maven("https://jitpack.io") { content { includeGroupByRegex("com\\.github\\.(?i)teamnewpipe.*") } }
    }
}
rootProject.name = "nuvio-remote"
include(":app")
// Pretend Nuvio and Just Player for the emulator check; never shipped.
include(":standin")
