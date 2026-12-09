// TideDL core — pure-Kotlin module (JVM / stdlib only).
// No Android, Room, WorkManager or coroutine dependency here on purpose:
// those are integration points owned by the Seal-based Android shell.
// See README.md for the integration steps.
plugins {
    kotlin("jvm") version "2.0.21"
}

group = "com.tidedl"
version = "0.1.0"

kotlin {
    jvmToolchain(17)
}

sourceSets {
    // The Android foreground-service skeleton lives under service/android/
    // and is NOT compiled by this JVM build: it references android.app.*
    // and is compiled only by the Android app module. Keep it excluded.
    named("main") {
        kotlin {
            exclude("**/service/android/**")
        }
    }
}

dependencies {
    // Room / WorkManager / kotlinx-coroutines are intentionally NOT added
    // here. When the module is integrated into the Seal shell, add them in
    // the app module and wire the TODOs in queue/TaskStore.kt,
    // queue/QueueScheduler.kt and service/android/DownloadForegroundService.kt.
    testImplementation(kotlin("test"))
}

tasks.test {
    useJUnitPlatform()
}
