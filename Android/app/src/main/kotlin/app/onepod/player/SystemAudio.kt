package app.onepod.player

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaMetadata
import app.onepod.core.NowPlayingInfo
import app.onepod.core.OutputRoute
import app.onepod.core.RouteChangeReason
import app.onepod.core.SessionCommand
import app.onepod.core.routeCommand
import java.io.ByteArrayOutputStream
import kotlin.math.roundToLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// Ported from iOS/1Pod/SystemAudio.swift. On the iPhone this is the audio session, the remote
// command center and the now playing info. On Android it is the audio focus, the headphones
// going, and the media session of PlaybackService, which the notification, the lock screen, a
// headset, Bluetooth and a car read from and send their buttons to.
//
// Adapted: the iPhone activates its audio session as the app starts, which stops other apps'
// sound at once. Android asks for the audio focus only when sound is to play, as apps there do.
// The playhead and rate that `update` is handed are not passed on: the session reads them from the
// player itself, which is where they come from. RemotePlayer forwards ExoPlayer's playback
// parameters, so an audiobook at 1.5× shows as 1.5× there too.

/** What the system outside the app shows of playback, and what it asks of it. One per app. */
class SystemAudio(context: Context) {
    private val app = context.applicationContext
    private var installed = false
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    init {
        appContext = app
    }

    /**
     * Sends the system's requests to `onCommand` on a main-thread turn of their own, never inside
     * the system's call, so `onCommand` acts at once: play, pause, next, previous and seek from the
     * notification, the lock screen, a headset or Bluetooth; the loss and return of the audio focus
     * as interruptions; and changes of where the sound goes.
     */
    fun install(onCommand: (SessionCommand) -> Unit) {
        if (installed) return
        installed = true
        PlaybackHub.onCommand = onCommand
        val audio = app.getSystemService(AudioManager::class.java)
        route = currentRoute(audio)
        // The headphones are pulled out, or the Bluetooth device goes: Android says so before the
        // sound moves to the speaker.
        val noisy = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action != AudioManager.ACTION_AUDIO_BECOMING_NOISY) return
                send(routeCommand(RouteChangeReason.oldDeviceUnavailable, previous = route, current = currentRoute(audio)))
            }
        }
        ContextCompat.registerReceiver(app, noisy, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY), ContextCompat.RECEIVER_NOT_EXPORTED)
        audio.registerAudioDeviceCallback(object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) = routeMoved(audio)
            override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) = routeMoved(audio)
        }, Handler(Looper.getMainLooper()))
    }

    private var coverKey = ""
    private var cover: ByteArray? = null
    private var coverJob: Job? = null
    private var shown: Pending? = null

    /** What `update` was last handed, kept to show again when its cover is ready. */
    private class Pending(val info: NowPlayingInfo, val index: Int?, val count: Int?, val live: Boolean, val pictured: Boolean)

    /**
     * What the notification, the lock screen, Bluetooth and a car show. Android draws all of them
     * from this, so the cover handed over here is the one the LCD shows. The place in the list
     * goes as the track number and count, which is what a car's display shows.
     */
    fun update(info: NowPlayingInfo, cover: Pair<String, ImageBitmap>? = null, index: Int? = null, count: Int? = null, live: Boolean = false) {
        if (cover != null && (cover.first != coverKey || this.cover == null && coverJob == null)) {
            // The same bytes while the cover is the same, so the system does not redraw it on every
            // update. A new one is encoded off the main thread; until then the last one stays.
            val key = cover.first
            val image = cover.second
            coverKey = key
            coverJob?.cancel()
            coverJob = scope.launch {
                val bytes = withContext(Dispatchers.Default) { jpeg(image) }
                if (coverKey != key) return@launch
                this@SystemAudio.cover = bytes
                coverJob = null
                publish()
            }
        }
        shown = Pending(info, index, count, live, cover != null)
        publish()
    }

    fun clear() {
        coverJob?.cancel()
        coverJob = null
        coverKey = ""
        cover = null
        shown = null
        PlaybackHub.shown = null
        PlaybackHub.refresh()
    }

    private fun publish() {
        val pending = shown ?: return
        val info = pending.info
        val metadata = MediaMetadata.Builder()
            .setTitle(info.title)
            .setArtist(info.artist)
            .setAlbumTitle(info.album)
            .setMediaType(if (pending.live) MediaMetadata.MEDIA_TYPE_RADIO_STATION else MediaMetadata.MEDIA_TYPE_MUSIC)
        if (!pending.live && info.duration.isFinite() && info.duration > 0) {
            metadata.setDurationMs((info.duration * 1000).roundToLong())
        }
        val index = pending.index
        val count = pending.count
        if (index != null && count != null && count > 0) {
            metadata.setTrackNumber(index + 1).setTotalTrackCount(count)
        }
        if (pending.pictured) {
            cover?.let { metadata.setArtworkData(it, MediaMetadata.PICTURE_TYPE_FRONT_COVER) }
        }
        PlaybackHub.shown = Shown(metadata.build(), pending.live)
        PlaybackHub.refresh()
    }

    companion object {
        /** Set by the first SystemAudio or MediaEngine made. */
        internal var appContext: Context? = null

        private val main = Handler(Looper.getMainLooper())
        private var focusRequest: AudioFocusRequest? = null
        private var hasFocus = false
        /** The focus went for a while, or was asked for and is still to come. */
        private var interrupted = false
        /** With no app listening, what was playing when the focus went, to play again when it is back. */
        private var resumeAlone = false
        private var route: OutputRoute = OutputRoute.speaker

        /**
         * Asks for the audio focus before sound plays. True when it may play now. While another
         * app holds the sound, such as a call, it is false; the app hears an interruption begin,
         * and its end when the focus comes back.
         */
        fun activatePlayback(): Boolean {
            if (hasFocus) return true
            val context = appContext ?: return true
            val audio = context.getSystemService(AudioManager::class.java)
            val request = focusRequest ?: AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(
                    AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build(),
                )
                .setAcceptsDelayedFocusGain(true)
                // Ducking for a navigation prompt is left to the system, as on the iPhone.
                .setOnAudioFocusChangeListener(::focusChanged, main)
                .build()
                .also { focusRequest = it }
            return when (audio.requestAudioFocus(request)) {
                AudioManager.AUDIOFOCUS_REQUEST_GRANTED -> {
                    hasFocus = true
                    true
                }
                AudioManager.AUDIOFOCUS_REQUEST_DELAYED -> {
                    interrupted = true
                    send(SessionCommand.InterruptionBegan)
                    false
                }
                else -> {
                    send(SessionCommand.InterruptionBegan)
                    false
                }
            }
        }

        private fun focusChanged(change: Int) {
            when (change) {
                AudioManager.AUDIOFOCUS_GAIN -> {
                    hasFocus = true
                    if (interrupted) {
                        interrupted = false
                        send(SessionCommand.InterruptionEnded(shouldResume = true))
                    }
                }
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                    // A call, or another app's sound for a while. The request stays registered, so
                    // the focus comes back by itself when it ends; until then Play asks again, and
                    // during a call it is held, not played over the call.
                    hasFocus = false
                    interrupted = true
                    send(SessionCommand.InterruptionBegan)
                }
                AudioManager.AUDIOFOCUS_LOSS -> {
                    // Another app has taken the sound for good. The interruption never ends, and
                    // the focus is asked for again when the listener next plays.
                    hasFocus = false
                    interrupted = false
                    focusRequest?.let { request -> appContext?.getSystemService(AudioManager::class.java)?.abandonAudioFocusRequest(request) }
                    send(SessionCommand.InterruptionBegan)
                }
            }
        }

        private fun routeMoved(audio: AudioManager) {
            val now = currentRoute(audio)
            if (now == route) return
            val previous = route
            route = now
            send(routeCommand(RouteChangeReason.other, previous = previous, current = now))
        }

        /**
         * Tells the app on the main thread's next turn. With no app listening, an interruption or
         * the headphones going still pauses the sound, and the end of an interruption resumes it.
         */
        private fun send(command: SessionCommand) {
            if (command is SessionCommand.RouteDeviceRemoved) route = OutputRoute.speaker
            main.post {
                val handler = PlaybackHub.onCommand
                if (handler != null) {
                    handler(command)
                    return@post
                }
                val engine = PlaybackHub.engine ?: return@post
                when (command) {
                    SessionCommand.InterruptionBegan, is SessionCommand.RouteDeviceRemoved -> {
                        resumeAlone = command == SessionCommand.InterruptionBegan && engine.isPlaying
                        engine.pause()
                    }
                    is SessionCommand.InterruptionEnded -> {
                        if (command.shouldResume && resumeAlone) engine.play() else engine.focusReturned()
                        resumeAlone = false
                    }
                    else -> {}
                }
            }
        }

        /**
         * Where media sound goes now. From Android 13 the phone says; before, the device it would
         * pick: a hearing aid or Bluetooth, then wired, then USB, then the speaker.
         */
        private fun currentRoute(audio: AudioManager): OutputRoute {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val media = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build()
                audio.getAudioDevicesForAttributes(media).firstOrNull()?.let { return outputRoute(it.type) }
            }
            val routes = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).map { outputRoute(it.type) }
            return listOf(OutputRoute.bluetooth, OutputRoute.wired, OutputRoute.usb).firstOrNull { it in routes } ?: OutputRoute.speaker
        }

        /** The core's names for Android's output devices, as PlaybackController.kt lists them. */
        internal fun outputRoute(type: Int): OutputRoute = when (type) {
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> OutputRoute.speaker
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_LINE_ANALOG,
            AudioDeviceInfo.TYPE_LINE_DIGITAL, AudioDeviceInfo.TYPE_AUX_LINE, AudioDeviceInfo.TYPE_HDMI, AudioDeviceInfo.TYPE_DOCK,
            -> OutputRoute.wired
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BLE_HEADSET,
            AudioDeviceInfo.TYPE_BLE_SPEAKER, AudioDeviceInfo.TYPE_BLE_BROADCAST, AudioDeviceInfo.TYPE_HEARING_AID,
            -> OutputRoute.bluetooth
            AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_ACCESSORY -> OutputRoute.usb
            else -> OutputRoute.other
        }

        /** A cover as JPEG for the session, which decodes it again for each screen that shows it. */
        private fun jpeg(image: ImageBitmap): ByteArray {
            var bitmap = image.asAndroidBitmap()
            if (bitmap.config == Bitmap.Config.HARDWARE) bitmap = bitmap.copy(Bitmap.Config.ARGB_8888, false)
            val out = ByteArrayOutputStream()
            bitmap.compress(Bitmap.CompressFormat.JPEG, 90, out)
            return out.toByteArray()
        }
    }
}
