package app.onepod.core

// Ported from Native/OnePodCore/Sources/OnePodCore/PlaybackController.swift. An address is a
// String: `file://` for owned and demo files, `content://media/…` for a track of the phone's own
// music library, `https://` for a song or station from the listener's music server. The iPhone's
// `ipod-library://` and `apple-music://` addresses have no counterpart but the phone library's.

/** Plays one address at a time. The app implements it with the phone's player. */
interface PlaybackEngine {
    /** Loads an address, ready to play from its start. May throw when it cannot be opened. */
    fun load(url: String)
    fun play()
    fun pause()
    val isPlaying: Boolean
    /** Seconds. */
    val position: Double
    fun seek(to: Double)
    /** Seconds. Not finite, or 0, while the length is not known. */
    val duration: Double
    val loadedURL: String?
}



/** The scheme of an address in lower case, or null when it does not start with one. */
private fun schemeOf(url: String): String? {
    val colon = url.indexOf(':')
    if (colon <= 0) return null
    val scheme = url.substring(0, colon)
    if (scheme[0] !in 'a'..'z' && scheme[0] !in 'A'..'Z') return null
    if (!scheme.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '+' || it == '-' || it == '.' }) return null
    return scheme.lowercase()
}

/** `URL.isFileURL`: a `file:` address. */
private fun isFileURL(url: String): Boolean = schemeOf(url) == "file"

/**
 * An address in the phone's own music library: `content://media/…`, the media store. Other
 * content providers can stand for files elsewhere, on the network too, so only this one counts.
 */
private fun isPhoneLibraryURL(url: String): Boolean {
    if (schemeOf(url) != "content") return false
    val rest = url.substring(url.indexOf(':') + 1)
    if (!rest.startsWith("//")) return false
    val authority = rest.substring(2).takeWhile { it != '/' && it != '?' && it != '#' }
    return authority == "media"
}

/**
 * The track that plays, where it is in its list, and the place to come back to. One owner (the
 * app's model) drives it; it holds the engine.
 */
class PlaybackController(val engine: PlaybackEngine) {
    var track: Track? = null
        private set
    var collection: CollectionKind? = null
        private set
    var checkpoint: PlaybackCheckpoint? = null
        private set

    /**
     * Where the track is in the list it plays from. A song can be in a list twice, so its id alone
     * does not say which time it is playing.
     */
    var listIndex: Int? = null
        private set

    /**
     * Plays a track and remembers its place in the list it plays from.
     *
     * @throws PlaybackRefusal.NotLocal when the address is not one this track may play from.
     */
    fun play(track: Track, url: String, collection: CollectionKind, at: Int? = null) {
        if (!track.available) return
        // Files on the phone play. So do tracks of the phone's own music library, from the media
        // store (content://media/), and songs or radio stations from the listener's own music
        // server streamed over HTTPS. Nothing else plays from the network.
        val onDeviceLibrary = track.id.isFromPhoneLibrary && isPhoneLibraryURL(url)
        val streamed = (track.id.isFromServer || track.id.isRadio) && schemeOf(url) == "https"
        if (!(isFileURL(url) || onDeviceLibrary || streamed)) throw PlaybackRefusal.NotLocal
        if (this.track?.id != track.id || engine.loadedURL != url) {
            engine.load(url)
        }
        this.track = track
        this.collection = collection
        listIndex = at
        engine.play()
        storeCheckpoint(position = engine.position, wasPlaying = true)
    }

    /** The list was put in another order around the track that plays, which is now at `to`. */
    fun moved(to: Int?) {
        listIndex = to
    }

    /** The place of the track in a list: the one remembered when it matches, or its first. */
    fun place(tracks: List<Track>): Int? {
        val track = track ?: return null
        val listIndex = listIndex
        if (listIndex != null && listIndex in tracks.indices && tracks[listIndex].id == track.id) return listIndex
        return tracks.indexOfFirst { it.id == track.id }.takeIf { it >= 0 }
    }

    /** Notes where playback is now, so the place is kept if the app is closed while it plays. */
    fun remember() {
        if (track == null) return
        storeCheckpoint(position = engine.position, wasPlaying = engine.isPlaying)
    }

    fun pause() {
        engine.pause()
        storeCheckpoint(position = engine.position, wasPlaying = false)
    }

    fun toggle() {
        if (engine.isPlaying) {
            pause()
            return
        }
        if (track == null) return
        engine.play()
        storeCheckpoint(position = engine.position, wasPlaying = true)
    }

    /** Swift's `seek(by:)`. Seconds, forward or back. */
    fun seekBy(delta: Double) {
        seekTo(engine.position + delta)
    }

    /** Swift's `seek(to:)`. Held inside the track when its length is known, and never before 0. */
    fun seekTo(time: Double) {
        val upper = engine.duration
        val clamped = if (upper.isFinite() && upper > 0) {
            swiftMin(swiftMax(0.0, time), upper)
        } else {
            swiftMax(0.0, time)
        }
        engine.seek(clamped)
        storeCheckpoint(position = engine.position, wasPlaying = engine.isPlaying)
    }

    fun skip(delta: Int, tracks: List<Track>, url: (Track) -> String?) {
        if (tracks.isEmpty()) return
        val wasPlaying = engine.isPlaying
        if (delta < 0 && engine.position > 3) {
            seekTo(0.0)
            return
        }
        if (delta == 0 || !playNearest(place(tracks) ?: 0, delta, tracks, wraps = true, url)) return
        if (!wasPlaying) pause()
    }

    /**
     * Plays the song `by` places on from one in a list, or the nearest past it that can play: a
     * song whose file is gone or cannot be opened is passed over. Going round, the song it started
     * from comes last, and plays from its start. False when there is none, unless one could not be
     * opened: then that is thrown.
     */
    private fun playNearest(from: Int, by: Int, tracks: List<Track>, wraps: Boolean, url: (Track) -> String?): Boolean {
        val count = tracks.size
        var place = from + by
        var refusal: Exception? = null
        for (step in 0 until count) {
            if (!wraps && place !in tracks.indices) break
            val at = (place % count + count) % count
            place += if (by < 0) -1 else 1
            val next = tracks[at]
            val file = (if (next.available) url(next) else null) ?: continue
            if (next.id == track?.id && engine.loadedURL == file) engine.seek(0.0)
            try {
                play(next, file, next.collection, at)
                return true
            } catch (error: Exception) {
                refusal = error
            }
        }
        if (refusal != null) throw refusal
        return false
    }

    /**
     * A track has played to its end. Repeat one plays it again, repeat all goes round to the
     * start of the list, and otherwise the list stops at its end. Songs whose files are gone or
     * cannot be opened are passed over.
     */
    fun advanceAfterEnd(tracks: List<Track>, url: (Track) -> String?, repeatMode: RepeatMode = RepeatMode.off) {
        val index = if (track != null) place(tracks) else null
        if (index == null) {
            pause()
            return
        }
        if (repeatMode == RepeatMode.one) {
            engine.seek(0.0)
            engine.play()
            storeCheckpoint(position = engine.position, wasPlaying = true)
            return
        }
        try {
            if (!playNearest(index, 1, tracks, wraps = repeatMode == RepeatMode.all, url)) pause()
        } catch (error: Exception) {
            pause()
            throw error
        }
    }

    /**
     * The file that will follow when the song playing has ended, as `advanceAfterEnd` chooses it, so
     * it can be made ready and start without a gap. Null when nothing follows, and when the same
     * song does: that one is only started over.
     */
    fun following(tracks: List<Track>, url: (Track) -> String?, repeatMode: RepeatMode = RepeatMode.off): String? {
        val track = track
        if (repeatMode == RepeatMode.one || track == null) return null
        val index = place(tracks) ?: return null
        for (step in 1..tracks.size) {
            if (repeatMode == RepeatMode.off && index + step >= tracks.size) return null
            val next = tracks[(index + step) % tracks.size]
            if (!next.available) continue
            val file = url(next) ?: continue
            return if (next.id == track.id) null else file
        }
        return null
    }

    /**
     * Loads the track a checkpoint names at its place, paused. Only a file or a track of the
     * phone's own music library is restored; nothing is fetched at launch.
     *
     * @throws PlaybackRefusal.NotLocal for any other address.
     */
    fun restore(checkpoint: PlaybackCheckpoint, track: Track, url: String) {
        if (track.id != checkpoint.trackID || !track.available) return
        val onDeviceLibrary = track.id.isFromPhoneLibrary && isPhoneLibraryURL(url)
        if (!(isFileURL(url) || onDeviceLibrary)) throw PlaybackRefusal.NotLocal
        engine.load(url)
        engine.seek(checkpoint.position)
        engine.pause()
        this.track = track
        this.collection = checkpoint.collection
        listIndex = null
        this.checkpoint = PlaybackCheckpoint(
            collection = checkpoint.collection,
            trackID = checkpoint.trackID,
            position = engine.position,
            wasPlaying = checkpoint.wasPlaying,
        )
    }

    /** Updates the tracked item when the underlying system player advances to the next track on its own. */
    fun syncExternalTrack(track: Track, collection: CollectionKind) {
        listIndex = null
        this.track = track
        this.collection = collection
        storeCheckpoint(position = engine.position, wasPlaying = engine.isPlaying)
    }

    /** Pauses and forgets the loaded track, e.g. after disconnecting the source it came from. */
    fun clear() {
        engine.pause()
        listIndex = null
        track = null
        collection = null
        checkpoint = null
    }

    private fun storeCheckpoint(position: Double, wasPlaying: Boolean) {
        val track = track ?: return
        val collection = collection ?: return
        checkpoint = PlaybackCheckpoint(
            collection = collection,
            trackID = track.id,
            position = position,
            wasPlaying = wasPlaying,
        )
    }
}

/** Why an address was not played. */
sealed class PlaybackRefusal(message: String) : Exception(message) {
    /** The address is not a file on the phone, nor one this track may stream from. */
    object NotLocal : PlaybackRefusal("This address may not be played.") { private fun readResolve(): Any = NotLocal }
}

/**
 * Where the sound goes. The app reads it from the output device: `AudioDeviceInfo.getType()` of
 * the device playing. TYPE_BUILTIN_SPEAKER is `speaker`; TYPE_WIRED_HEADPHONES,
 * TYPE_WIRED_HEADSET, TYPE_LINE_ANALOG, TYPE_LINE_DIGITAL, TYPE_AUX_LINE, TYPE_HDMI and
 * TYPE_DOCK are `wired`; TYPE_BLUETOOTH_A2DP, TYPE_BLUETOOTH_SCO, TYPE_BLE_HEADSET,
 * TYPE_BLE_SPEAKER, TYPE_BLE_BROADCAST and TYPE_HEARING_AID are `bluetooth`; TYPE_USB_DEVICE,
 * TYPE_USB_HEADSET and TYPE_USB_ACCESSORY are `usb`; anything else, the earpiece
 * (TYPE_BUILTIN_EARPIECE) included, is `other`.
 *
 * On the iPhone this came from AVAudioSession's port names, with USB counted as wired and the
 * earpiece as a route of its own.
 */
enum class OutputRoute { speaker, wired, bluetooth, usb, other }

/**
 * Why the output changed. `oldDeviceUnavailable` is the device that was playing going away:
 * Android announces it with ACTION_AUDIO_BECOMING_NOISY, before the sound moves to the speaker.
 * Anything else, such as an AudioDeviceCallback reporting a device added, is `other`.
 */
enum class RouteChangeReason { oldDeviceUnavailable, other }

/**
 * What a change of output means for playback. The device that went away is `previous`: for
 * ACTION_AUDIO_BECOMING_NOISY, the route that was playing. For any other change it is the route
 * now playing, `current`. An unknown route is `other`.
 */
fun routeCommand(reason: RouteChangeReason, previous: OutputRoute?, current: OutputRoute?): SessionCommand {
    if (reason == RouteChangeReason.oldDeviceUnavailable) {
        return SessionCommand.RouteDeviceRemoved(previous ?: OutputRoute.other)
    }
    return SessionCommand.RouteChanged(current ?: OutputRoute.other)
}

/**
 * What the system asks of playback. The remote commands come from the media session's callbacks.
 * An interruption is the loss of audio focus: AUDIOFOCUS_LOSS_TRANSIENT begins one, AUDIOFOCUS_GAIN
 * ends it with `shouldResume` true, and a permanent AUDIOFOCUS_LOSS begins one that never ends.
 */
sealed interface SessionCommand {
    data object RemotePlay : SessionCommand
    data object RemotePause : SessionCommand
    data object RemoteToggle : SessionCommand
    data object RemoteNext : SessionCommand
    data object RemotePrevious : SessionCommand
    /** Seconds. */
    data class RemoteSeek(val time: Double) : SessionCommand
    data object InterruptionBegan : SessionCommand
    data class InterruptionEnded(val shouldResume: Boolean) : SessionCommand
    data class RouteChanged(val route: OutputRoute) : SessionCommand
    data class RouteDeviceRemoved(val route: OutputRoute) : SessionCommand
}

sealed interface SessionAction {
    data object Play : SessionAction
    data object Pause : SessionAction
    data object Toggle : SessionAction
    data object Next : SessionAction
    data object Previous : SessionAction
    /** Seconds. */
    data class Seek(val time: Double) : SessionAction
    data object None : SessionAction
}

/**
 * What the system's commands mean for playback: unplugging pauses, an interruption pauses and
 * resumes only what was playing. One owner (the app's audio session glue) keeps it, so it is a
 * class with its own state where Swift has a struct.
 */
class PlaybackSession(var route: OutputRoute = OutputRoute.speaker, playing: Boolean = false) {
    var playing: Boolean = playing
        private set
    var resumeAfterInterruption: Boolean = false
        private set

    fun notePlayback(isPlaying: Boolean) {
        playing = isPlaying
    }

    fun handle(command: SessionCommand): SessionAction = when (command) {
        SessionCommand.RemotePlay -> {
            playing = true
            SessionAction.Play
        }
        SessionCommand.RemotePause -> {
            playing = false
            SessionAction.Pause
        }
        SessionCommand.RemoteToggle -> {
            playing = !playing
            SessionAction.Toggle
        }
        SessionCommand.RemoteNext -> SessionAction.Next
        SessionCommand.RemotePrevious -> SessionAction.Previous
        is SessionCommand.RemoteSeek -> SessionAction.Seek(command.time)
        SessionCommand.InterruptionBegan -> {
            resumeAfterInterruption = playing
            playing = false
            SessionAction.Pause
        }
        is SessionCommand.InterruptionEnded -> {
            val resume = command.shouldResume && resumeAfterInterruption
            resumeAfterInterruption = false
            if (resume) {
                playing = true
                SessionAction.Play
            } else {
                SessionAction.None
            }
        }
        is SessionCommand.RouteChanged -> {
            route = command.route
            SessionAction.None
        }
        is SessionCommand.RouteDeviceRemoved -> {
            route = OutputRoute.speaker
            playing = false
            SessionAction.Pause
        }
    }
}
