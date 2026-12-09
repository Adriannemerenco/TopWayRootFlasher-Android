// Root build file. Versions are pinned to what the local Android Studio already caches
// (AGP 8.7.3, Kotlin 2.0.20, Compose BOM 2024.09.00). If your Studio pins a different
// Gradle, adjust gradle/wrapper/gradle-wrapper.properties to a version AGP 8.7.3 supports.
plugins {
    id("com.android.application") version "8.7.3" apply false
    id("com.android.library") version "8.7.3" apply false
    id("org.jetbrains.kotlin.android") version "2.0.20" apply false
    id("org.jetbrains.kotlin.jvm") version "2.0.20" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.0.20" apply false
}
