plugins {
    id("org.jetbrains.kotlin.jvm")
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    // XZ (REPLACE_XZ ops) and BZip2 (REPLACE_BZ ops) in the OTA payload.
    // commons-compress is pinned to 1.21: 1.26+ BZip2 pulls in commons-io at runtime.
    implementation("org.tukaani:xz:1.10")
    implementation("org.apache.commons:commons-compress:1.21")
}

// Offline regression harness — the Kotlin port of the C# `--self-test`.
// Usage: ./gradlew :core:selfTest -Prom=<firmware.zip> -Pdata=<dataDir> [-Preport=<out.txt>]
// dataDir must hold init_boot_p.img, Magisk-v30.4.apk, magisk.sha256, factory-run-as.bin
tasks.register<JavaExec>("selfTest") {
    group = "verification"
    description = "Run the offline flasher self-test against a real firmware ZIP."
    mainClass.set("org.rootflasher.core.SelfTest")
    classpath = sourceSets["test"].runtimeClasspath
    val rom = project.findProperty("rom") as String?
    val data = project.findProperty("data") as String?
    val report = project.findProperty("report") as String?
    if (rom != null && data != null) {
        args = listOfNotNull(rom, data, report)
    } else {
        doFirst { throw GradleException("Provide -Prom=<firmware.zip> and -Pdata=<dataDir>.") }
    }
}
