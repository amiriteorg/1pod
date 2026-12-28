package app.onepod.core

import java.io.File
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.KeepGeneratedSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.nullable
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.JsonTransformingSerializer

// Ported from Native/OnePodCore/Sources/OnePodCore/Model.swift. Seconds are Doubles, as
// TimeInterval is. Enum constants keep the Swift case names, which are also their saved names.

/** The JSON every file the app keeps is read and written with. A missing key takes its default. */
val storedJson = Json {
    ignoreUnknownKeys = true
    coerceInputValues = true
    encodeDefaults = true
}

/** A non-empty id with no slash. Saved as a plain string. */
@Serializable(with = TrackIDSerializer::class)
class TrackID private constructor(val rawValue: String) {
    companion object {
        /** Null when the text is empty, longer than 200 characters, or holds a slash. */
        fun of(rawValue: String): TrackID? {
            val trimmed = trimmingWhitespacesAndNewlines(rawValue)
            if (trimmed.isEmpty() || trimmed.codePointCount(0, trimmed.length) > 200 || trimmed.contains('/')) return null
            return TrackID(trimmed)
        }
    }

    /** A song on the listener's own music server, played from there and not kept in the library. */
    val isFromServer: Boolean get() = rawValue.startsWith("server-")

    /** An internet radio station from the listener's music server's list. It plays from the station. */
    val isRadio: Boolean get() = rawValue.startsWith("radio-")

    /**
     * A song or book in the phone's own music library (Android's media store), played from where
     * it is. Takes the place of the iPhone's iTunes library (`itunes-` ids).
     */
    val isFromPhoneLibrary: Boolean get() = rawValue.startsWith("phone-")

    /** A book in the phone's own music library. */
    val isPhoneAudiobook: Boolean get() = rawValue.startsWith("phone-book-")

    override fun equals(other: Any?): Boolean = other is TrackID && other.rawValue == rawValue
    override fun hashCode(): Int = rawValue.hashCode()
    override fun toString(): String = rawValue
}

object TrackIDSerializer : KSerializer<TrackID> {
    override val descriptor = PrimitiveSerialDescriptor("app.onepod.core.TrackID", PrimitiveKind.STRING)
    override fun serialize(encoder: Encoder, value: TrackID) = encoder.encodeString(value.rawValue)
    override fun deserialize(decoder: Decoder): TrackID {
        val text = decoder.decodeString()
        return TrackID.of(text) ?: throw kotlinx.serialization.SerializationException("Not a track id: $text")
    }
}

@Serializable
enum class CollectionKind { demo, owned }

@Serializable
enum class AudioFormat {
    mp3, flac, m4a, m4b, mp4a, wav, aiff, aif, aac, ogg, opus, alac;

    val rawValue: String get() = name
    val label: String get() = name.uppercase()

    companion object {
        fun fromExtension(ext: String): AudioFormat? = entries.firstOrNull { it.name == ext.lowercase() }
    }
}

@Serializable
enum class ShellFinish(val title: String) {
    violet("Atomic violet"),
    smoke("Clear smoke"),
    glacier("Glacier"),
    cobalt("Cobalt"),
    ember("Ember"),
    rose("Rose"),
    bone("Bone");

    /** The same finishes read as dyes in plastic and as anodized colors in metal. */
    fun title(material: ShellMaterial): String {
        if (material != ShellMaterial.metal) return title
        return when (this) {
            violet -> "Violet"
            smoke -> "Black"
            glacier -> "Green"
            cobalt -> "Blue"
            ember -> "Orange"
            rose -> "Pink"
            bone -> "Silver"
        }
    }
}

/** What the housing is made of: clear dyed plastic, or an anodized aluminum face on a polished steel back. */
@Serializable
enum class ShellMaterial(val title: String) { clear("Transparent"), metal("Metal") }

/** Dimming of the case and the screen for dark rooms. `auto` follows the phone's own brightness. */
@Serializable
enum class DimMode(val title: String) { off("Off"), on("On"), auto("Auto") }

/** How hard the wheel's detents and presses land. */
@Serializable
enum class HapticStrength(val title: String, /** What every haptic's intensity is multiplied by. */ val scale: Double) {
    light("Light", 0.5),
    medium("Medium", 0.78),
    strong("Strong", 1.0),
}

@Serializable
enum class WheelTint(val title: String) { original("Original black"), carbon("Carbon"), plum("Plum") }

@Serializable
enum class LCDAccent(val title: String) { blue("Blue"), violet("Violet"), green("Green"), pink("Pink") }

/** How a list plays. Songs: in any order. Albums: the albums in any order, each album's songs in order. */
@Serializable
enum class ShuffleMode(val title: String) { off("Off"), songs("Songs"), albums("Albums") }

/** What happens when a song ends: the next one, until the list ends; the same one again; or the list from its start. */
@Serializable
enum class RepeatMode(val title: String) { off("Off"), one("One"), all("All") }

@OptIn(ExperimentalSerializationApi::class)
@KeepGeneratedSerializer
@Serializable(with = PlayerSettingsSerializer::class)
data class PlayerSettings(
    val shell: ShellFinish = ShellFinish.violet,
    val wheel: WheelTint = WheelTint.original,
    val lcd: LCDAccent = LCDAccent.blue,
    val haptics: Boolean = true,
    val clicks: Boolean = false,
    val material: ShellMaterial = ShellMaterial.clear,
    /**
     * Off until the listener turns it on. When on, album and artist names are sent to an open
     * music database to find missing covers and artist details.
     */
    val lookup: Boolean = false,
    val dim: DimMode = DimMode.off,
    /** Sits the player at the bottom of the screen instead of the middle, to bring the wheel under the thumb. */
    val lowered: Boolean = false,
    val hapticStrength: HapticStrength = HapticStrength.medium,
    /** True while the listener is signed in to a music server of their own. The home menu then has a row for it. */
    val server: Boolean = false,
    /**
     * True while the listener has let 1Pod read the phone's own music library. On the iPhone this
     * is the iTunes library; there is no Apple Music opt-in on Android.
     */
    val mediaLibrary: Boolean = false,
    /** Playback speed for audiobooks. Music always plays at 1.0×. */
    val audiobookSpeed: AudiobookSpeed = AudiobookSpeed.x1_0,
    val shuffle: ShuffleMode = ShuffleMode.off,
    @SerialName("repeat") val repeatMode: RepeatMode = RepeatMode.off,
    /**
     * Advanced › Lyrics. Null, and off, until the listener turns it on and gives the address of a
     * Lyrica server they run. Turning it off forgets the address.
     */
    @Serializable(with = KeptAddressSerializer::class) val lyricsServer: String? = null,
    /** How the sound is shaped. */
    val equalizer: EqualizerPreset = EqualizerPreset.off,
    /** Plays loud songs quieter, so all sound about as loud as each other. */
    val soundCheck: Boolean = false,
    /** Playback speed for podcast episodes. */
    val podcastSpeed: AudiobookSpeed = AudiobookSpeed.x1_0,
    /** A book or an episode goes on a few seconds before where it was left, more after a longer pause. */
    val smartRewind: Boolean = true,
    /** How many of each subscribed show's newest episodes are fetched by themselves. */
    val autoDownload: AutoDownload = AutoDownload.off,
    /** Takes an episode off the phone once it has been heard to its end. */
    val removeHeard: Boolean = false,
)

/**
 * The settings as they are saved. One that cannot be read, such as a choice a later version added,
 * falls back to its default, as a missing one does. The others are kept.
 */
@OptIn(ExperimentalSerializationApi::class)
object PlayerSettingsSerializer : JsonTransformingSerializer<PlayerSettings>(PlayerSettings.generatedSerializer()) {
    override fun transformDeserialize(element: JsonElement): JsonElement {
        if (element !is JsonObject) return element
        return JsonObject(element.filter { (key, value) ->
            runCatching { storedJson.decodeFromJsonElement(PlayerSettings.generatedSerializer(), JsonObject(mapOf(key to value))) }.isSuccess
        })
    }
}

/**
 * An address kept in the settings. Anything there that is not text reads as none, so an address
 * that cannot be read turns its feature off rather than losing every other setting.
 */
object KeptAddressSerializer : KSerializer<String?> {
    @OptIn(ExperimentalSerializationApi::class)
    override val descriptor = PrimitiveSerialDescriptor("app.onepod.core.KeptAddress", PrimitiveKind.STRING).nullable

    @OptIn(ExperimentalSerializationApi::class)
    override fun serialize(encoder: Encoder, value: String?) {
        if (value == null) encoder.encodeNull() else encoder.encodeString(value)
    }

    override fun deserialize(decoder: Decoder): String? {
        val json = decoder as? JsonDecoder ?: return decoder.decodeString()
        val value = json.decodeJsonElement()
        return if (value is JsonPrimitive && value !is JsonNull && value.isString) value.content else null
    }
}

@Serializable
data class Track(
    val id: TrackID,
    val collection: CollectionKind,
    val relativePath: String,
    val byteLength: Long,
    val modifiedAtMillis: Long,
    val title: String,
    val artist: String,
    val album: String,
    val albumArtist: String,
    val disc: Int,
    val trackNumber: Int,
    val format: AudioFormat,
    val folder: String,
    val available: Boolean,
    /** Empty when the file names none. */
    val genre: String = "",
    /** Marked as part of a compilation of several artists. */
    val compilation: Boolean = false,
) {
    val groupingArtist: String get() = albumArtist.ifEmpty { artist }

    /**
     * True when this track belongs in Audiobooks rather than Music: `.m4b` files, tracks imported
     * under `Audiobooks/`, or books from the phone's own music library.
     */
    val isAudiobook: Boolean
        get() = format == AudioFormat.m4b ||
            id.isPhoneAudiobook ||
            relativePath.startsWith("Audiobooks/") ||
            folder == "Audiobooks" ||
            folder.startsWith("Audiobooks/")
}

@Serializable
data class AlbumKey(val artist: String, val title: String) {
    // Equal and hashed as Swift's struct of two Strings is: by canonical equivalence, so an album
    // whose names are written in another Unicode form is the same album. The first spelling met is
    // the one a map keeps, as a Swift dictionary does.
    override fun equals(other: Any?): Boolean =
        other is AlbumKey && sameText(artist, other.artist) && sameText(title, other.title)

    override fun hashCode(): Int = 31 * canonicalForm(artist).hashCode() + canonicalForm(title).hashCode()
}

data class Album(val key: AlbumKey, val title: String, val artist: String, val tracks: List<Track>)

@Serializable
data class PlaybackCheckpoint(
    val collection: CollectionKind,
    val trackID: TrackID,
    val position: Double,
    val wasPlaying: Boolean,
)

data class NowPlayingInfo(
    val title: String,
    val artist: String,
    val album: String,
    val duration: Double,
    val elapsed: Double,
    /** How fast the playhead moves now: 0 while paused. */
    val rate: Double,
    /** How fast it moves while the track plays: an audiobook's chosen speed, 1 otherwise. */
    val defaultRate: Double = 1.0,
)

/**
 * Decides when the lock screen has to be told again. Between two tellings the system moves the
 * playhead by itself, so it is told when something changed, or when the playhead it must be
 * showing is no longer where the sound is. Owned by one caller; not shared.
 */
class NowPlayingGate {
    private var last: NowPlayingInfo? = null
    private var also = ""
    private var at = 0.0

    /** What the system shows as the playhead at a moment, from what it was told last. */
    fun shown(now: Double): Double? = last?.let { it.elapsed + maxOf(0.0, now - at) * it.rate }

    /** True when the names, the length, the rate or the playhead are not what was told. */
    fun isStale(info: NowPlayingInfo, now: Double): Boolean {
        val last = last ?: return true
        val shown = shown(now) ?: return true
        return info.title != last.title || info.artist != last.artist || info.album != last.album ||
            info.rate != last.rate || info.defaultRate != last.defaultRate ||
            kotlin.math.abs(info.duration - last.duration) > 0.5 ||
            kotlin.math.abs(info.elapsed - shown) > 1
    }

    /**
     * Records a telling and says whether it has to be made. `extra` is whatever else is shown:
     * which cover, and where the track is in its list.
     */
    fun pass(info: NowPlayingInfo, extra: String, now: Double): Boolean {
        if (extra == also && !isStale(info, now)) return false
        last = info
        also = extra
        at = now
        return true
    }

    /** The next telling is made whatever it says. */
    fun reset() { last = null }
}

/** `speed` is the rate the track plays at: an audiobook's chosen speed, 1 otherwise. */
fun nowPlayingInfo(track: Track, position: Double, duration: Double, playing: Boolean, speed: Double = 1.0): NowPlayingInfo =
    NowPlayingInfo(
        title = track.title,
        artist = track.artist,
        album = track.album,
        duration = duration,
        elapsed = position,
        rate = if (playing) speed else 0.0,
        defaultRate = speed,
    )

sealed class LibraryError(message: String) : Exception(message) {
    object CorruptIndex : LibraryError("The library index is damaged.") { private fun readResolve(): Any = CorruptIndex }
    class MissingFile(val id: TrackID) : LibraryError("The file for $id is missing.") {
        override fun equals(other: Any?) = other is MissingFile && other.id == id
        override fun hashCode() = id.hashCode()
    }
    object Interrupted : LibraryError("The import was interrupted.") { private fun readResolve(): Any = Interrupted }
}

data class ImportSource(
    val relativePath: String,
    val modifiedAtMillis: Long,
    val file: File,
    /**
     * True when `file` is a copy made for this import. The library then takes the file itself,
     * where it would otherwise copy it a second time.
     */
    val staged: Boolean = false,
    /** Tags that were read from the file already, so the library does not read them again. */
    val tags: AudioTags? = null,
)

sealed interface ImportItemResult {
    data class Added(val id: TrackID) : ImportItemResult
    data class Duplicate(val id: TrackID) : ImportItemResult
    data class Failed(val filename: String, val reason: ImportFailureReason) : ImportItemResult
}

enum class ImportFailureReason { unreadable, unsupportedType, noSpace }

/** Thrown where Swift throws an `ImportFailureReason`. */
class ImportFailure(val reason: ImportFailureReason) : Exception(reason.name)

data class ImportReport(val results: List<ImportItemResult>) {
    val added: List<TrackID> get() = results.mapNotNull { (it as? ImportItemResult.Added)?.id }
    val duplicates: List<TrackID> get() = results.mapNotNull { (it as? ImportItemResult.Duplicate)?.id }
    val failures: List<ImportItemResult.Failed> get() = results.filterIsInstance<ImportItemResult.Failed>()
}

fun importNotice(report: ImportReport): String {
    val parts = mutableListOf<String>()
    if (report.added.isNotEmpty()) parts += "${report.added.size} added"
    if (report.duplicates.isNotEmpty()) parts += "${report.duplicates.size} already in your collection"
    val unreadable = report.failures.filter { it.reason == ImportFailureReason.unreadable || it.reason == ImportFailureReason.unsupportedType }
    val full = report.failures.filter { it.reason == ImportFailureReason.noSpace }
    if (unreadable.isNotEmpty()) parts += "${unreadable.size} unreadable"
    if (full.isNotEmpty()) parts += "storage full for ${full.joinToString(", ") { it.filename }}"
    return if (parts.isEmpty()) "No audio files selected." else parts.joinToString(" · ")
}

internal enum class CrashPoint { afterPartial, afterInsert, afterPromote }
