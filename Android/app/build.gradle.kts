// The Android app. The rules are in :core; this module is the phone's part: the player on
// screen, playback, the phone's own music library, and the requests to the listener's servers.
import java.awt.Image
import java.awt.RenderingHints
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
        versionCode = 2
        versionName = "1.0.1"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    // Signed only by Scripts/release-android.sh, which reads the password from the Mac's Keychain.
    // The key is kept outside the repository; see Release/Android.md.
    val keystore = providers.environmentVariable("ONEPOD_ANDROID_KEYSTORE").orNull
    val password = providers.environmentVariable("ONEPOD_ANDROID_KEY_PASSWORD").orNull
    if (keystore != null && password != null) {
        signingConfigs {
            create("release") {
                storeFile = file(keystore)
                storePassword = password
                keyAlias = "1pod"
                keyPassword = password
                storeType = "PKCS12"
            }
        }
    }
    buildFeatures { compose = true }
    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
        release {
            optimization { enable = true }
            signingConfigs.findByName("release")?.let { signingConfig = it }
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
 * The app icons: the default one and the others Settings › App icon switches between. They are the
 * iPhone's own 1024-pixel icons. Android masks an icon to the launcher's shape from a 108 dp layer
 * of which only the middle 72 dp shows, so each becomes an adaptive icon: the picture filling that
 * middle, over the colour of its own edge, which shows only when the launcher moves the layers.
 */
abstract class GatherIcons : DefaultTask() {
    @get:InputFiles abstract val sources: ConfigurableFileCollection
    @get:Input abstract val names: ListProperty<String>
    @get:OutputDirectory abstract val outputDir: DirectoryProperty

    @TaskAction fun gather() {
        val out = outputDir.get().asFile
        out.deleteRecursively()
        val pictures = out.resolve("drawable-nodpi").apply { mkdirs() }
        val adaptive = out.resolve("mipmap-anydpi").apply { mkdirs() }
        // 108 dp at the densest screens (4 pixels a dp), with the picture in the middle 72 dp.
        val layer = 432
        val shown = 288
        for ((from, name) in names.get().map { it.substringBefore('|') to it.substringAfter('|') }) {
            val source = javax.imageio.ImageIO.read(project.rootDir.resolve(from))
            val front = BufferedImage(layer, layer, BufferedImage.TYPE_INT_ARGB)
            val pen = front.createGraphics()
            pen.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC)
            val margin = (layer - shown) / 2
            pen.drawImage(source.getScaledInstance(shown, shown, Image.SCALE_AREA_AVERAGING), margin, margin, null)
            pen.dispose()
            javax.imageio.ImageIO.write(front, "png", pictures.resolve("${name}_fg.png"))
            // The average colour along the picture's edge.
            var r = 0L; var g = 0L; var b = 0L; var n = 0L
            for (i in 0 until source.width) for (y in listOf(0, source.height - 1)) {
                val c = source.getRGB(i, y); r += (c shr 16) and 0xFF; g += (c shr 8) and 0xFF; b += c and 0xFF; n++
            }
            for (i in 0 until source.height) for (x in listOf(0, source.width - 1)) {
                val c = source.getRGB(x, i); r += (c shr 16) and 0xFF; g += (c shr 8) and 0xFF; b += c and 0xFF; n++
            }
            val back = BufferedImage(4, 4, BufferedImage.TYPE_INT_RGB)
            val edge = ((r / n).toInt() shl 16) or ((g / n).toInt() shl 8) or (b / n).toInt()
            for (x in 0 until 4) for (y in 0 until 4) back.setRGB(x, y, edge)
            javax.imageio.ImageIO.write(back, "png", pictures.resolve("${name}_bg.png"))
            adaptive.resolve("$name.xml").writeText(
                """<?xml version="1.0" encoding="utf-8"?>
                |<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">
                |    <background android:drawable="@drawable/${name}_bg" />
                |    <foreground android:drawable="@drawable/${name}_fg" />
                |</adaptive-icon>
                |""".trimMargin()
            )
        }
    }
}

val icons = listOf(
    "../iOS/1Pod/Assets.xcassets/AppIcon.appiconset/AppIcon.png" to "ic_launcher",
    "../iOS/1Pod/Assets.xcassets/AppIcon-Night.appiconset/AppIcon-Night.png" to "ic_launcher_night",
    "../iOS/1Pod/Assets.xcassets/AppIcon-Black.appiconset/AppIcon-Black.png" to "ic_launcher_black",
    "../iOS/1Pod/Assets.xcassets/AppIcon-White.appiconset/AppIcon-White.png" to "ic_launcher_white",
    "../iOS/1Pod/Assets.xcassets/AppIcon-Steel.appiconset/AppIcon-Steel.png" to "ic_launcher_steel",
    "../iOS/1Pod/Assets.xcassets/AppIcon-Row.appiconset/AppIcon-Row.png" to "ic_launcher_row",
    "../iOS/1Pod/Assets.xcassets/AppIcon-Cord.appiconset/AppIcon-Cord.png" to "ic_launcher_cord",
    "../iOS/1Pod/Assets.xcassets/AppIcon-Wheel.appiconset/AppIcon-Wheel.png" to "ic_launcher_wheel",
    "../iOS/1Pod/Assets.xcassets/AppIcon-Wheel-Silver.appiconset/AppIcon-Wheel-Silver.png" to "ic_launcher_wheel_silver",
    "../iOS/1Pod/Assets.xcassets/AppIcon-Wheel-Black.appiconset/AppIcon-Wheel-Black.png" to "ic_launcher_wheel_black",
    "../iOS/1Pod/Assets.xcassets/AppIcon-Wheel-Violet.appiconset/AppIcon-Wheel-Violet.png" to "ic_launcher_wheel_violet",
    "../iOS/1Pod/Assets.xcassets/AppIcon-Wheel-Green.appiconset/AppIcon-Wheel-Green.png" to "ic_launcher_wheel_green",
    "../iOS/1Pod/Assets.xcassets/AppIcon-Wheel-Blue.appiconset/AppIcon-Wheel-Blue.png" to "ic_launcher_wheel_blue",
    "../iOS/1Pod/Assets.xcassets/AppIcon-Wheel-Orange.appiconset/AppIcon-Wheel-Orange.png" to "ic_launcher_wheel_orange",
    "../iOS/1Pod/Assets.xcassets/AppIcon-Wheel-Pink.appiconset/AppIcon-Wheel-Pink.png" to "ic_launcher_wheel_pink",
    "../iOS/1Pod/Assets.xcassets/AppIcon-Wheel-Plum.appiconset/AppIcon-Wheel-Plum.png" to "ic_launcher_wheel_plum",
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
    // Radio stations that stream as HLS (.m3u8), as AVPlayer plays them on the iPhone.
    implementation("androidx.media3:media3-exoplayer-hls:1.11.1")
    implementation("androidx.media3:media3-session:1.11.1")
    // Camera under Extras. Frames stay on the device.
    implementation("androidx.camera:camera-camera2:1.7.0")
    implementation("androidx.camera:camera-lifecycle:1.7.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.11.0")
    debugImplementation("androidx.compose.ui:ui-tooling")
    testImplementation("junit:junit:4.13.2")
    // On an emulator or phone: ./gradlew :app:connectedDebugAndroidTest
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test:core:1.7.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
}
