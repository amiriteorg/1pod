package app.onepod.player

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Binder
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.ForwardingSimpleBasePlayer
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import app.onepod.core.EqualizerPreset
import app.onepod.core.SessionCommand
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture

// New on Android. The iPhone plays in the background because its audio session says so; Android
// keeps an app's sound going with the screen off only from a foreground service. This is that
// service. It owns the one ExoPlayer, which MediaEngine drives in-process, and the media session
// that the notification, the lock screen, a headset and Bluetooth talk to. What they ask for goes
// to the app's own queue logic through SystemAudio's `install(onCommand:)`, as MPRemoteCommandCenter
// does on the iPhone, and never straight to the player.

/**
 * Plays with the screen off. Started and stopped by Media3: in the foreground while sound plays,
 * in the background while paused. Bound by MediaEngine for as long as the app may play.
 */
@OptIn(UnstableApi::class)
class PlaybackService : MediaSessionService() {
    /** The player MediaEngine drives. Only this service creates or releases it. */
    lateinit var player: ExoPlayer
        private set
    private lateinit var remote: RemotePlayer
    private lateinit var session: MediaSession
    private val engineBinder = Binder()

    override fun onCreate() {
        super.onCreate()
        // HTTPS only, as everywhere in 1Pod: a redirect to plain HTTP is refused. No cache, so a
        // server address, which carries the listener's token, is never written down. Seeking in a
        // stream is done with range requests.
        val web = DefaultHttpDataSource.Factory().setAllowCrossProtocolRedirects(false)
        val sources = DefaultMediaSourceFactory(DefaultDataSource.Factory(this, web), Extractors())
        val music = AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build()
        player = ExoPlayer.Builder(this, ShapedRenderers(this))
            .setMediaSourceFactory(sources)
            // SystemAudio holds the audio focus and hears the headphones go, so the app's model
            // decides what happens, as on the iPhone. The player does neither by itself.
            .setAudioAttributes(music, /* handleAudioFocus= */ false)
            .setHandleAudioBecomingNoisy(false)
            // Keeps the processor, and the Wi-Fi for a stream, awake while sound plays.
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()
        remote = RemotePlayer(player)
        // A tap on the notification or the lock screen opens the player itself. The launch intent
        // would name the icon alias enabled now, which Settings › App icon can disable later.
        val open = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        session = MediaSession.Builder(this, remote)
            .setSessionActivity(PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            .build()
        PlaybackHub.serviceCreated(this)
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession = session

    override fun onBind(intent: Intent?): IBinder? {
        val binder = super.onBind(intent)
        return if (intent?.action == PlaybackHub.engineAction) engineBinder else binder
    }

    /**
     * The app was swiped away. Playing, it keeps playing, as Media3 does. Paused, nothing is left
     * behind: the notification goes and the service ends, as the iPhone's app would be gone.
     */
    override fun onTaskRemoved(rootIntent: Intent?) {
        // Media3 stops the service unless it is in the foreground with sound moving.
        val keepsPlaying = isPlaybackOngoing() && player.isPlaying
        super.onTaskRemoved(rootIntent)
        if (!keepsPlaying) {
            player.playWhenReady = false
            PlaybackHub.letGo(this)
        }
    }

    override fun onDestroy() {
        PlaybackHub.serviceDestroyed(this)
        session.release()
        // Releases the ExoPlayer it wraps as well.
        remote.release()
        super.onDestroy()
    }

    /** The notification and the lock screen controls appear from the first time something plays. */
    internal fun showControls() {
        if (!isSessionAdded(session)) addSession(session)
    }

    /** What SystemAudio shows has changed. */
    internal fun refresh() = remote.refresh()
}

/**
 * The player as the session sees it. It shows what SystemAudio was last told, and turns what the
 * notification, the lock screen, a headset or a car ask for into the core's `SessionCommand`s for
 * the app. Seeking to the next or previous song, playing, pausing and moving the playhead are all
 * the app's to decide, as on the iPhone; this player does none of them itself while the app listens.
 */
@OptIn(UnstableApi::class)
internal class RemotePlayer(player: Player) : ForwardingSimpleBasePlayer(player) {
    private val main = Handler(Looper.getMainLooper())

    fun refresh() = invalidateState()

    override fun getState(): State {
        val state = super.getState()
        val shown = PlaybackHub.shown
        // What the iPhone enables on MPRemoteCommandCenter, and what reading them needs. There is
        // no queue to read, as on the iPhone: the player holds one song, and a queue of it, which
        // has no title of its own, would keep a Bluetooth car waiting for it to match the title.
        val commands = Player.Commands.Builder().addAll(
            Player.COMMAND_PLAY_PAUSE,
            Player.COMMAND_PREPARE,
            Player.COMMAND_SEEK_TO_NEXT,
            Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
            Player.COMMAND_SEEK_TO_PREVIOUS,
            Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
            Player.COMMAND_GET_CURRENT_MEDIA_ITEM,
            Player.COMMAND_GET_METADATA,
            Player.COMMAND_GET_AUDIO_ATTRIBUTES,
            Player.COMMAND_RELEASE,
        )
        // A station has no playhead to move.
        if (shown?.live != true) commands.add(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)
        val builder = state.buildUpon().setAvailableCommands(commands.build())
        if (!state.timeline.isEmpty) {
            // Until the app says what plays, the file's own tags are shown.
            builder.setPlaylist(state.timeline, state.currentTracks, shown?.metadata)
        }
        return builder.build()
    }

    override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
        val command = if (playWhenReady) SessionCommand.RemotePlay else SessionCommand.RemotePause
        return ask(command) { super.handleSetPlayWhenReady(playWhenReady) }
    }

    override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int): ListenableFuture<*> {
        val command = when (seekCommand) {
            Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM -> SessionCommand.RemoteNext
            Player.COMMAND_SEEK_TO_PREVIOUS, Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM -> SessionCommand.RemotePrevious
            Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM, Player.COMMAND_SEEK_TO_MEDIA_ITEM ->
                SessionCommand.RemoteSeek(if (positionMs == C.TIME_UNSET) 0.0 else maxOf(0L, positionMs) / 1000.0)
            else -> null
        } ?: return super.handleSeek(mediaItemIndex, positionMs, seekCommand)
        return ask(command) {
            // With no app listening there is no queue: only the playhead moves.
            if (command is SessionCommand.RemoteSeek) super.handleSeek(mediaItemIndex, positionMs, seekCommand) else Futures.immediateVoidFuture()
        }
    }

    /**
     * Hands a command to the app on the main thread's next turn, as the iPhone's command center
     * does, so the app never acts inside the session's own call. The app acts inside that turn, so
     * the request is complete only once it has. Until then the session shows what it asked for.
     */
    private fun ask(command: SessionCommand, fallback: () -> ListenableFuture<*>): ListenableFuture<*> {
        if (PlaybackHub.onCommand == null) return fallback()
        val done = SettableFuture.create<Any?>()
        main.post {
            PlaybackHub.onCommand?.invoke(command)
            done.set(null)
        }
        return done
    }
}

/** What the session shows: SystemAudio's metadata, and whether it is a station. */
internal class Shown(val metadata: MediaMetadata, val live: Boolean)

/**
 * Where MediaEngine, SystemAudio and the service find each other in the one process. Everything
 * here runs on the main thread.
 */
internal object PlaybackHub {
    /** The action MediaEngine binds with, to keep the service and its player alive. */
    const val engineAction = "app.onepod.player.ENGINE"

    var service: PlaybackService? = null
        private set
    var engine: MediaEngine? = null
        private set
    /** Set by SystemAudio's `install`. */
    var onCommand: ((SessionCommand) -> Unit)? = null
    /** Set by SystemAudio's `update` and `clear`. */
    var shown: Shown? = null
    /** Set by MediaEngine. Read where the sound is made, on a thread of the player's own. */
    @Volatile var equalizer = EqualizerPreset.off

    private var bound = false
    private var played = false
    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {}
        override fun onServiceDisconnected(name: ComponentName?) {}
    }

    fun register(engine: MediaEngine) {
        this.engine = engine
        service?.let { engine.attach(it.player) }
    }

    /** Creates the service if it is not there, and keeps it while the engine may play. */
    fun connect(context: Context) {
        if (bound) return
        val intent = Intent(context, PlaybackService::class.java).setAction(engineAction)
        bound = context.applicationContext.bindService(intent, connection, Context.BIND_AUTO_CREATE)
    }

    /** Lets the service end. The engine binds again when it is next asked to play. */
    fun letGo(context: Context) {
        if (!bound) return
        bound = false
        context.applicationContext.unbindService(connection)
    }

    fun serviceCreated(service: PlaybackService) {
        this.service = service
        engine?.attach(service.player)
        if (played) service.showControls()
    }

    fun serviceDestroyed(service: PlaybackService) {
        if (this.service !== service) return
        engine?.detach()
        this.service = null
        played = false
    }

    /** Sound has been asked for: from now on the notification and the lock screen show it. */
    fun playing() {
        played = true
        service?.showControls()
    }

    fun refresh() {
        service?.refresh()
    }
}
