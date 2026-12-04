// The Android app. The rules are in :core; this module is the phone's part: the player on
// screen, playback, the phone's own music library, and the requests to the listener's servers.
plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

android {
    namespace = "app.onepod.player"
    compileSdk = 37
    defaultConfig {
        // Android ids cannot have a segment that starts with a digit, so app.1pod.player is not allowed.
        applicationId = "app.onepod.player"
        minSdk = 29
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"
    }
    buildFeatures { compose = true }
    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
        release {
            optimization { enable = true }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

/**
 * The pictures, typeface and demo recordings are the iPhone app's own files. They are gathered
 * into the app's assets at build time, not copied into the repository a second time.
 */
abstract class GatherAssets : DefaultTask() {
    @get:InputFiles abstract val sources: ConfigurableFileCollection
    @get:Input abstract val names: ListProperty<String>
    @get:OutputDirectory abstract val outputDir: DirectoryProperty

    @TaskAction fun gather() {
        val out = outputDir.get().asFile
        out.deleteRecursively()
        val pairs = names.get().map { it.substringBefore('|') to it.substringAfter('|') }
        for ((from, to) in pairs) {
            val source = project.rootDir.resolve(from)
            val target = out.resolve(to)
            target.parentFile.mkdirs()
            source.copyTo(target, overwrite = true)
        }
    }
}

val shared = listOf(
    "../Assets/Audio/orbit.flac" to "audio/orbit.flac",
    "../Assets/Audio/glass.mp3" to "audio/glass.mp3",
    "../Assets/Audio/drift.m4a" to "audio/drift.m4a",
    "../iOS/1Pod/Assets.xcassets/Faceplate.imageset/Faceplate.png" to "art/Faceplate.png",
    "../iOS/1Pod/Assets.xcassets/Classic.imageset/Classic.jpg" to "art/Classic.jpg",
    "../iOS/1Pod/Assets.xcassets/Sleeve-Soft-Relay.imageset/Soft-Relay.png" to "art/Soft-Relay.png",
    "../iOS/1Pod/Assets.xcassets/Sleeve-Crosslight.imageset/Crosslight.svg" to "art/Crosslight.svg",
    "../iOS/1Pod/Assets.xcassets/Sleeve-Tidal-Forms.imageset/Tidal-Forms.svg" to "art/Tidal-Forms.svg",
    "../iOS/1Pod/Fonts/SourceSans3-Bold.ttf" to "fonts/SourceSans3-Bold.ttf",
    "../iOS/1Pod/Fonts/SourceSans3-Semibold.ttf" to "fonts/SourceSans3-Semibold.ttf",
    "../iOS/1Pod/Fonts/SourceSans3-OFL.txt" to "fonts/SourceSans3-OFL.txt",
)

val gatherAssets = tasks.register<GatherAssets>("gatherAssets") {
    sources.from(shared.map { rootProject.file(it.first) })
    names.set(shared.map { "${it.first}|${it.second}" })
    outputDir.set(layout.buildDirectory.dir("generated/sharedAssets"))
}

androidComponents {
    onVariants { variant ->
        variant.sources.assets?.addGeneratedSourceDirectory(gatherAssets, GatherAssets::outputDir)
    }
}

dependencies {
    implementation(project(":core"))
    implementation(platform("androidx.compose:compose-bom:2026.09.00"))
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.media3:media3-exoplayer:1.11.1")
    implementation("androidx.media3:media3-session:1.11.1")
    // Camera under Extras. Frames stay on the device.
    implementation("androidx.camera:camera-camera2:1.7.0")
    implementation("androidx.camera:camera-lifecycle:1.7.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.11.0")
    debugImplementation("androidx.compose.ui:ui-tooling")
    testImplementation("junit:junit:4.13.2")
}
