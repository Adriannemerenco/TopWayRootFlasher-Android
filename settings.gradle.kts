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
        // SPAKE2-Java (adb pairing SPAKE2, BoringSSL-compatible) is published via JitPack.
        maven { url = uri("https://jitpack.io") }
    }
}

rootProject.name = "TopWayRootFlasher"
// transport-adb (dadb) dropped: Wi-Fi now uses the TLS-capable org.rootflasher.wifi client.
include(":core", ":transport-local", ":app")
