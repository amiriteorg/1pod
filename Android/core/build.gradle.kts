// The rules of the player, ported from Native/OnePodCore. Plain Kotlin on the JVM: nothing from
// Android, so every test runs on the Mac. What needs the phone (pictures, the database) is an
// interface here and is filled in by the app.
plugins {
    id("org.jetbrains.kotlin.jvm")
    id("org.jetbrains.kotlin.plugin.serialization")
}

kotlin { jvmToolchain(17) }

dependencies {
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.11.0")
    // The library index. Bundles its own SQLite, as the iPhone app does, and runs the same code on
    // Android and on the JVM.
    implementation("androidx.sqlite:sqlite-bundled:2.7.1")
    testImplementation(kotlin("test-junit"))
    testImplementation("junit:junit:4.13.2")
}

tasks.test {
    // Fixtures such as Assets/Audio are read from the repository.
    systemProperty("onepod.repo", rootProject.projectDir.parentFile.absolutePath)
    testLogging { events("failed"); exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
}
