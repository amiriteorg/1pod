package app.onepod.player

import android.content.Context
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Metadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.extractor.metadata.icy.IcyInfo
import androidx.media3.extractor.metadata.id3.TextInformationFrame
import app.onepod.core.EqualizerPreset
import app.onepod.core.PlaybackEngine
import java.io.File

// Ported from iOS/1Pod/AVPlayerEngine.swift, as MediaEngine. AVPlayer becomes Media3's ExoPlayer,
// which PlaybackService owns so that sound goes on with the screen off; this engine drives it
// in-process. It plays `file://` addresses (owned and demo files), `content://media/` addresses
// (the phone's own music library), and `https://` addresses (songs and stations from the
// listener's music server, streamed with range requests and never cached; a station may be HLS).
//
// Left out: the hand-off of `apple-music://` addresses to MPMusicPlayerController, with
// `resolveMediaItems`, `onExternalItemChange` and `usesSystemMusicPlayer`. Android has no system
// music player to hand a library item to; every phone library track plays here.

/**
 * Plays one address at a time on the service's player. Everything here runs on the main thread,
 * and every callback comes on a later turn of it, never inside the call that caused it.
 */
@OptIn(UnstableApi::class)
class MediaEngine(context: Context) : PlaybackEngine {
    private val app = context.applicationContext

    /** Called with a title from the stream, and with null when a new item is loaded. */
    var onStreamTitle: ((String?) -> Unit)? = null
    var onEnded: (() -> Unit)? = null
    /** Called when the position, the duration, or the playing state moves. */
    var onChange: (() -> Unit)? = null

    override var loadedURL: String? = null
        private set

    /** Desired playback rate (1.0 for music, 1.0–2.0 for audiobooks). */
    var playbackRate: Float = 1.0f
        private set

    /**
     * True when the loaded item could not be opened: a stream the server refused or could not be
     * reached for, a stream whose connection broke part way, or a file the player cannot read.
     */
    var failed: Boolean = false
        private set

    /** How loud, under the phone's own volume: 1 is as recorded. */
    var level: Float = 1f
        set(value) {
            if (value == field) return
            field = value
            player?.volume = value * gain
        }

    /** How far the loaded song is turned down, for Sound Check. */
    private var gain = 1f

    /** What a song about to be loaded is turned down by. */
    var gainFor: ((String) -> Float)? = null
    private var gainRamp: Runnable? = null

    /** Changes how far the song is turned down while it plays: over half a second, not at a stroke. */
    fun setGain(new: Float) {
        gainRamp?.let(main::removeCallbacks)
        gainRamp = null
        val from = gain
        if (!isAdvancing || new == from) {
            gain = new
            player?.volume = level * gain
            return
        }
        var steps = 0
        val ramp = object : Runnable {
            override fun run() {
                steps += 1
                gain = if (steps >= 10) new else from + (new - from) * steps / 10
                player?.volume = level * gain
                if (steps < 10) main.postDelayed(this, 50) else gainRamp = null
            }
        }
        gainRamp = ramp
        main.postDelayed(ramp, 50)
    }

    /** The equalizer. The service's player reads it as it plays, so a change is heard in the same song. */
    var equalizer: EqualizerPreset by PlaybackHub::equalizer

    /** The file that follows the song playing, or null when the player is to stop at its end. */
    var following: (() -> String?)? = null
    /** The next song, in line behind the one playing and already read, so it starts without a gap. */
    private var ready: String? = null
    /** A file that could not be made ready. It is not tried again and again while the song ends. */
    private var refused: String? = null
    /** The song has played to its end, and what follows is being chosen. */
    private var ending = false

    /** The service's player, while the service is there. */
    private var player: ExoPlayer? = null
    /** Play was asked for. Kept so a player that arrives later starts playing. */
    private var wantsPlay = false
    /** Play was asked for while another app holds the sound. It starts when the focus comes back. */
    private var heldForFocus = false
    /** Where playback is while no player holds it. */
    private var pinnedPosition: Double? = null
    /** Only a stream says what it is playing; files are not asked. */
    private var listensForTitles = false
    /** Goes up with every load, so what an earlier item says late is not taken for this one. */
    private var generation = 0

    private val main = Handler(Looper.getMainLooper())
    private var changePosted = false
    private var ticking = false
    /** While sound moves, the playhead is reported five times a second, as AVPlayer's time observer does. */
    private val tick = object : Runnable {
        override fun run() {
            makeReady()
            onChange?.invoke()
            if (ticking) main.postDelayed(this, 200)
        }
    }

    private val listener = object : Player.Listener {
        override fun onPlaybackStateChanged(playbackState: Int) {
            // Only an item that played to its end has ended, as AVPlayer says. ExoPlayer is ENDED too
            // when the playhead is put at the end while paused: scrubbed there, or opened again where
            // the last song stopped. Play there starts the song again from 0:00 (AppModel.remotePlay).
            if (playbackState == Player.STATE_ENDED && player?.playWhenReady == true) {
                val ended = generation
                main.post { if (ended == generation) onEnded?.invoke() }
            }
            changed()
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) = changed()

        override fun onIsPlayingChanged(isPlaying: Boolean) = changed()

        /** The song has ended and the one in line has begun. */
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO && ready != null) endedIntoNext()
        }

        override fun onPlayerError(error: PlaybackException) {
            // The next song may be what cannot be read. It is taken out of the line, and this one
            // plays to its end; if the fault is its own, it says so again.
            val exo = player
            if (ready != null && exo != null) {
                refused = ready
                forgetReady()
                exo.prepare()
                return
            }
            // A stream whose connection is lost part way through says so here.
            failed = true
            changed()
        }

        override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) = changed()

        override fun onTimelineChanged(timeline: Timeline, reason: Int) = changed()

        override fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) = changed()

        override fun onMetadata(metadata: Metadata) {
            if (!listensForTitles) return
            val heardFor = generation
            for (index in 0 until metadata.length()) {
                val text = when (val entry = metadata.get(index)) {
                    is IcyInfo -> entry.title
                    is TextInformationFrame -> if (entry.id == "TIT2") entry.values.firstOrNull() else null
                    else -> null
                } ?: continue
                main.post { if (heardFor == generation) onStreamTitle?.invoke(text) }
            }
        }
    }

    init {
        SystemAudio.appContext = app
        PlaybackHub.register(this)
        PlaybackHub.connect(app)
    }

    fun setRate(rate: Float) {
        // Swift's min and max: a rate that is not a number ends at the top.
        val upper = if (rate < 2.5f) rate else 2.5f
        val clamped = if (upper >= 0.5f) upper else 0.5f
        playbackRate = clamped
        player?.setPlaybackSpeed(clamped)
    }

    /**
     * Loads an address, ready to play from its start. Plays on at once when sound was playing.
     *
     * @throws IllegalArgumentException for an address that is not a file, the media store or HTTPS.
     */
    override fun load(url: String) {
        val scheme = url.substringBefore(':', "").lowercase()
        if (scheme != "file" && scheme != "content" && scheme != "https") {
            throw IllegalArgumentException("Not an address 1Pod plays from.")
        }
        generation += 1
        // The song before has just ended, and this one was in line: it is playing already.
        val begun = ending && ready == url
        ready = null
        refused = null
        listensForTitles = scheme == "https"
        onStreamTitle?.invoke(null)
        gainRamp?.let(main::removeCallbacks)
        gainRamp = null
        gain = gainFor?.invoke(url) ?: 1f
        player?.volume = level * gain
        loadedURL = url
        failed = false
        val exo = player
        if (exo == null) {
            pinnedPosition = 0.0
            PlaybackHub.connect(app)
            return
        }
        pinnedPosition = null
        if (begun) exo.removeMediaItem(0) else open(exo, url, at = null)
    }

    /**
     * Puts the next song in line while the last seconds of this one play. Looked at again at every
     * step of the clock, so a song put next, a new shuffle or the sleep timer still counts. Only
     * what is on the phone is made ready; a stream is asked for when its turn comes.
     */
    private fun makeReady() {
        val exo = player ?: return
        if (exo.mediaItemCount == 0 || !exo.playWhenReady) return
        val length = duration
        val wanted = if (length > 0 && length - position < 8) following?.invoke() else null
        if (ready != null && ready != wanted) forgetReady()
        if (ready != null || wanted == null || wanted == refused || !isOnPhone(wanted)) return
        ready = wanted
        exo.addMediaItem(MediaItem.fromUri(wanted))
    }

    private fun forgetReady() {
        ready = null
        player?.let { if (it.mediaItemCount > 1) it.removeMediaItems(1, it.mediaItemCount) }
    }

    /**
     * The player went from a song that ended to the one in line. What follows is chosen as after any
     * song, and nearly always it is that one: `load` finds it playing and leaves it be.
     */
    private fun endedIntoNext() {
        val goesOn = player?.playWhenReady == true
        ending = true
        onEnded?.invoke()
        ending = false
        // Something else was chosen in the last moment, such as this song again. The player goes back to it.
        val url = loadedURL
        if (ready != null && url != null) {
            val plays = player?.playWhenReady == true
            load(url)
            if (plays) play()
        }
        // Paused in the very moment the song ended: the next one waits.
        if (!goesOn) pause()
    }

    /**
     * Hands the address to the player, at `at` milliseconds or, for null, where the item starts
     * (a live stream's edge). An address the player has no way to play fails as a stream that cannot
     * be reached does, so a station's next address is tried and the listener is told, as AVPlayer's
     * failed item is on the iPhone.
     */
    private fun open(exo: ExoPlayer, url: String, at: Long?) {
        try {
            if (at == null) exo.setMediaItem(MediaItem.fromUri(url)) else exo.setMediaItem(MediaItem.fromUri(url), at)
            exo.prepare()
        } catch (refused: RuntimeException) {
            failed = true
            changed()
        }
    }

    override fun play() {
        wantsPlay = true
        if (!SystemAudio.activatePlayback()) {
            heldForFocus = true
            changed()
            return
        }
        heldForFocus = false
        val exo = player
        if (exo == null) {
            PlaybackHub.connect(app)
            changed()
            return
        }
        start(exo)
    }

    override fun pause() {
        wantsPlay = false
        heldForFocus = false
        player?.playWhenReady = false
        changed()
    }

    /** Unloads the current item cleanly, e.g. after disconnecting its source with nothing left to play. */
    fun unload() {
        generation += 1
        wantsPlay = false
        heldForFocus = false
        ready = null
        player?.let {
            it.playWhenReady = false
            it.clearMediaItems()
        }
        loadedURL = null
        failed = false
        pinnedPosition = null
        listensForTitles = false
        onStreamTitle?.invoke(null)
    }

    /** True only while sound is moving: not while it loads. */
    val isAdvancing: Boolean
        get() = player?.isPlaying == true

    /** True from the moment play is asked for, so the display does not show Paused while audio buffers. */
    override val isPlaying: Boolean
        get() {
            if (heldForFocus) return true
            val exo = player ?: return wantsPlay && loadedURL != null && !failed
            if (failed || !exo.playWhenReady) return false
            return exo.playbackState == Player.STATE_BUFFERING || exo.playbackState == Player.STATE_READY
        }

    /** Seconds. */
    override val position: Double
        get() {
            pinnedPosition?.let { return it }
            val exo = player ?: return 0.0
            return maxOf(0L, exo.currentPosition) / 1000.0
        }

    override fun seek(to: Double) {
        val clamped = if (to >= 0.0) to else 0.0
        val exo = player
        if (exo == null) {
            pinnedPosition = clamped
            changed()
            return
        }
        if (exo.mediaItemCount == 0) return
        exo.seekTo((clamped * 1000).toLong())
    }

    /** Seconds. 0 while the length is not known, as for a station. */
    override val duration: Double
        get() {
            val millis = player?.duration ?: C.TIME_UNSET
            return if (millis == C.TIME_UNSET || millis <= 0) 0.0 else millis / 1000.0
        }

    /** The service's player has arrived. What was asked for before is handed to it. */
    internal fun attach(exo: ExoPlayer) {
        if (player === exo) return
        player = exo
        exo.addListener(listener)
        exo.setPlaybackSpeed(playbackRate)
        exo.volume = level * gain
        val url = loadedURL
        if (url != null) {
            open(exo, url, at = ((pinnedPosition ?: 0.0) * 1000).toLong())
            if (wantsPlay && !heldForFocus) start(exo)
        }
        pinnedPosition = null
        changed()
    }

    /** The service is going. Where playback was is kept for the next one. */
    internal fun detach() {
        val exo = player ?: return
        pinnedPosition = if (loadedURL != null) maxOf(0L, exo.currentPosition) / 1000.0 else null
        wantsPlay = false
        heldForFocus = false
        exo.removeListener(listener)
        ready = null
        player = null
        changed()
    }

    /** The audio focus came back after play was asked for without it. */
    internal fun focusReturned() {
        if (!heldForFocus) return
        heldForFocus = false
        play()
    }

    private fun start(exo: ExoPlayer) {
        // A player stopped by the system is prepared again; a failed one waits for a new load.
        if (exo.playbackState == Player.STATE_IDLE && exo.mediaItemCount > 0 && exo.playerError == null) exo.prepare()
        exo.playWhenReady = true
        PlaybackHub.playing()
    }

    /** Reports a change once, on the main thread's next turn, and keeps the playhead ticking while sound moves. */
    private fun changed() {
        val advancing = isAdvancing
        if (advancing && !ticking) {
            ticking = true
            main.postDelayed(tick, 200)
        } else if (!advancing && ticking) {
            ticking = false
            main.removeCallbacks(tick)
        }
        if (changePosted) return
        changePosted = true
        main.post {
            changePosted = false
            onChange?.invoke()
        }
    }
}

/**
 * Where the demo recordings are as files. They ship in the app's assets under `audio/`, and are
 * copied out to `filesDir/Demo` once (again after the app is updated), so that they play as
 * `file://` addresses and DemoCatalog can read their tags. The iPhone reads them from its bundle.
 * Blocking file work, about 1.8 MB the first time and a few small reads after.
 */
fun demoAudioDirectory(context: Context): File {
    val directory = File(context.filesDir, "Demo")
    val stamp = File(directory, ".copied")
    val version = try {
        context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime.toString()
    } catch (e: PackageManager.NameNotFoundException) {
        "0"
    }
    val names = context.assets.list("audio").orEmpty()
    if (stamp.isFile && stamp.readText() == version && names.all { File(directory, it).isFile }) return directory
    directory.mkdirs()
    for (name in names) {
        val target = File(directory, name)
        val partial = File(directory, "$name.partial")
        context.assets.open("audio/$name").use { input -> partial.outputStream().use { input.copyTo(it) } }
        if (!partial.renameTo(target)) {
            target.delete()
            partial.renameTo(target)
        }
    }
    stamp.writeText(version)
    return directory
}
