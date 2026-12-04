// The Android app. The rules are in :core; this module is the phone's part: the player on
// screen, playback, the phone's own music library, and the requests to the listener's servers.
import java.awt.Image
import java.awt.image.BufferedImage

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
    // The small pictures of the app icons that Settings › App icon lists.
    "../iOS/1Pod/Assets.xcassets/IconPreview-launch.imageset/launch.png" to "art/icons/launch.png",
    "../iOS/1Pod/Assets.xcassets/IconPreview-night.imageset/night.png" to "art/icons/night.png",
    "../iOS/1Pod/Assets.xcassets/IconPreview-black.imageset/black.png" to "art/icons/black.png",
    "../iOS/1Pod/Assets.xcassets/IconPreview-white.imageset/white.png" to "art/icons/white.png",
    "../iOS/1Pod/Assets.xcassets/IconPreview-steel.imageset/steel.png" to "art/icons/steel.png",
    "../iOS/1Pod/Assets.xcassets/IconPreview-row.imageset/row.png" to "art/icons/row.png",
    "../iOS/1Pod/Assets.xcassets/IconPreview-cord.imageset/cord.png" to "art/icons/cord.png",
    "../iOS/1Pod/Assets.xcassets/IconPreview-wheel.imageset/wheel.png" to "art/icons/wheel.png",
    "../iOS/1Pod/Assets.xcassets/IconPreview-wheel-silver.imageset/wheel-silver.png" to "art/icons/wheel-silver.png",
    "../iOS/1Pod/Assets.xcassets/IconPreview-wheel-black.imageset/wheel-black.png" to "art/icons/wheel-black.png",
    "../iOS/1Pod/Assets.xcassets/IconPreview-wheel-violet.imageset/wheel-violet.png" to "art/icons/wheel-violet.png",
    "../iOS/1Pod/Assets.xcassets/IconPreview-wheel-green.imageset/wheel-green.png" to "art/icons/wheel-green.png",
    "../iOS/1Pod/Assets.xcassets/IconPreview-wheel-blue.imageset/wheel-blue.png" to "art/icons/wheel-blue.png",
    "../iOS/1Pod/Assets.xcassets/IconPreview-wheel-orange.imageset/wheel-orange.png" to "art/icons/wheel-orange.png",
    "../iOS/1Pod/Assets.xcassets/IconPreview-wheel-pink.imageset/wheel-pink.png" to "art/icons/wheel-pink.png",
    "../iOS/1Pod/Assets.xcassets/IconPreview-wheel-plum.imageset/wheel-plum.png" to "art/icons/wheel-plum.png",
)

val gatherAssets = tasks.register<GatherAssets>("gatherAssets") {
    sources.from(shared.map { rootProject.file(it.first) })
    names.set(shared.map { "${it.first}|${it.second}" })
    outputDir.set(layout.buildDirectory.dir("generated/sharedAssets"))
}


/**
 * The other app icons, which Settings › App icon switches between. They are the iPhone's own
 * 1024-pixel icons, scaled at build time to the launcher's largest size; the launcher scales them
 * down for the rest. The default icon is `ic_launcher`.
 */
abstract class GatherIcons : DefaultTask() {
    @get:InputFiles abstract val sources: ConfigurableFileCollection
    @get:Input abstract val names: ListProperty<String>
    @get:OutputDirectory abstract val outputDir: DirectoryProperty

    @TaskAction fun gather() {
        val folder = outputDir.get().asFile.resolve("mipmap-xxxhdpi")
        outputDir.get().asFile.deleteRecursively()
        folder.mkdirs()
        val side = 192
        for ((from, to) in names.get().map { it.substringBefore('|') to it.substringAfter('|') }) {
            val source = javax.imageio.ImageIO.read(project.rootDir.resolve(from))
            val scaled = BufferedImage(side, side, BufferedImage.TYPE_INT_RGB)
            val pen = scaled.createGraphics()
            pen.drawImage(source.getScaledInstance(side, side, Image.SCALE_AREA_AVERAGING), 0, 0, null)
            pen.dispose()
            javax.imageio.ImageIO.write(scaled, "png", folder.resolve(to))
        }
    }
}

val icons = listOf(
    "../iOS/1Pod/Assets.xcassets/AppIcon-Night.appiconset/AppIcon-Night.png" to "ic_launcher_night.png",
    "../iOS/1Pod/Assets.xcassets/AppIcon-Black.appiconset/AppIcon-Black.png" to "ic_launcher_black.png",
    "../iOS/1Pod/Assets.xcassets/AppIcon-White.appiconset/AppIcon-White.png" to "ic_launcher_white.png",
    "../iOS/1Pod/Assets.xcassets/AppIcon-Steel.appiconset/AppIcon-Steel.png" to "ic_launcher_steel.png",
    "../iOS/1Pod/Assets.xcassets/AppIcon-Row.appiconset/AppIcon-Row.png" to "ic_launcher_row.png",
    "../iOS/1Pod/Assets.xcassets/AppIcon-Cord.appiconset/AppIcon-Cord.png" to "ic_launcher_cord.png",
    "../iOS/1Pod/Assets.xcassets/AppIcon-Wheel.appiconset/AppIcon-Wheel.png" to "ic_launcher_wheel.png",
    "../iOS/1Pod/Assets.xcassets/AppIcon-Wheel-Silver.appiconset/AppIcon-Wheel-Silver.png" to "ic_launcher_wheel_silver.png",
    "../iOS/1Pod/Assets.xcassets/AppIcon-Wheel-Black.appiconset/AppIcon-Wheel-Black.png" to "ic_launcher_wheel_black.png",
    "../iOS/1Pod/Assets.xcassets/AppIcon-Wheel-Violet.appiconset/AppIcon-Wheel-Violet.png" to "ic_launcher_wheel_violet.png",
    "../iOS/1Pod/Assets.xcassets/AppIcon-Wheel-Green.appiconset/AppIcon-Wheel-Green.png" to "ic_launcher_wheel_green.png",
    "../iOS/1Pod/Assets.xcassets/AppIcon-Wheel-Blue.appiconset/AppIcon-Wheel-Blue.png" to "ic_launcher_wheel_blue.png",
    "../iOS/1Pod/Assets.xcassets/AppIcon-Wheel-Orange.appiconset/AppIcon-Wheel-Orange.png" to "ic_launcher_wheel_orange.png",
    "../iOS/1Pod/Assets.xcassets/AppIcon-Wheel-Pink.appiconset/AppIcon-Wheel-Pink.png" to "ic_launcher_wheel_pink.png",
    "../iOS/1Pod/Assets.xcassets/AppIcon-Wheel-Plum.appiconset/AppIcon-Wheel-Plum.png" to "ic_launcher_wheel_plum.png",
)

val gatherIcons = tasks.register<GatherIcons>("gatherIcons") {
    sources.from(icons.map { rootProject.file(it.first) })
    names.set(icons.map { "${it.first}|${it.second}" })
    outputDir.set(layout.buildDirectory.dir("generated/icons"))
}

androidComponents {
    onVariants { variant ->
        variant.sources.assets?.addGeneratedSourceDirectory(gatherAssets, GatherAssets::outputDir)
        variant.sources.res?.addGeneratedSourceDirectory(gatherIcons, GatherIcons::outputDir)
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
