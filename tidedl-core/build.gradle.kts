// TideDL core — pure-Kotlin module (JVM / stdlib only).
// No Android, Room, WorkManager or coroutine dependency here on purpose:
// those are integration points owned by the Seal-based Android shell.
// See README.md for the integration steps.
//
// !!! IN-REPO COPY !!!
// This file is the in-repo variant of ~/workspace/tidedl/tidedl-core/
// build.gradle.kts (the standalone source of truth). It differs in two
// places and must NOT be overwritten by rsync (exclude build.gradle.kts
// when syncing):
// - kotlin("jvm") WITHOUT a version: the root build already puts the
//   Kotlin plugin (2.0.20, via the version catalog) on the classpath, so
//   a versioned request fails with "already on the classpath with an
//   unknown version" (cloud run 48316383839).
// - jvmToolchain(21): Seal requires toolchain 21, not 17.
plugins {
    kotlin("jvm")
}

group = "com.tidedl"
version = "0.1.0"

kotlin {
    jvmToolchain(21)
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
