import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Release signing credentials come from keystore.properties (gitignored). If it's
// absent (e.g. a fresh clone or CI without the key), release builds stay unsigned
// rather than failing.
val keystorePropsFile = rootProject.file("keystore.properties")
val keystoreProps = Properties().apply {
    if (keystorePropsFile.exists()) keystorePropsFile.inputStream().use { load(it) }
}

android {
    namespace = "org.rootflasher"
    compileSdk = 34

    defaultConfig {
        applicationId = "org.rootflasher"
        minSdk = 26
        targetSdk = 34
        versionCode = 4
        versionName = "1.4.0"
    }

    signingConfigs {
        if (keystorePropsFile.exists()) {
            create("release") {
                storeFile = rootProject.file(keystoreProps.getProperty("storeFile"))
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (keystorePropsFile.exists()) signingConfig = signingConfigs.getByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }

    buildFeatures { compose = true }

    // The 8 MiB patched init_boot and the Magisk APK are shipped as assets; do not
    // let AAPT compress them (we hash the exact bytes).
    androidResources {
        noCompress += listOf("img", "apk", "bin")
    }

    packaging {
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
        // BouncyCastle ships duplicate OSGI metadata across its jars.
        resources.excludes += "/META-INF/versions/9/OSGI-INF/MANIFEST.MF"
        // Extract the bundled adb (libadb.so) to the native-lib dir so it can be exec'd,
        // and don't strip it (it's an executable, not a loadable library).
        jniLibs.useLegacyPackaging = true
        jniLibs.keepDebugSymbols += "**/libadb.so"
    }
}

dependencies {
    implementation(project(":core"))
    implementation(project(":transport-local"))

    // ADB-over-TLS (wireless debugging) + keying-material export.
    implementation("org.conscrypt:conscrypt-android:2.5.3")
    // Self-signed X.509 cert generation from the adb RSA key (for the TLS client cert).
    implementation("org.bouncycastle:bcprov-jdk18on:1.78.1")
    implementation("org.bouncycastle:bcpkix-jdk18on:1.78.1")
    // SPAKE2 (adb pairing), BoringSSL-compatible, via JitPack. GPL-3.0 — see README.
    implementation("com.github.flyfish233:spake2-java:main-SNAPSHOT")

    val composeBom = platform("androidx.compose:compose-bom:2024.09.00")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-compose:1.9.2")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.6")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.6")
    implementation("androidx.documentfile:documentfile:1.0.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")

    debugImplementation("androidx.compose.ui:ui-tooling")
}
