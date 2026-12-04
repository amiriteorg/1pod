package app.onepod.player

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.onepod.core.DemoCatalog
import app.onepod.core.NowPlayingGate
import app.onepod.core.PlaybackController
import app.onepod.core.PlaybackSession
import app.onepod.core.SessionAction
import app.onepod.core.SessionCommand
import app.onepod.core.Track
import app.onepod.core.mediaLibraryNotice
import app.onepod.core.nowPlayingInfo
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

// TEMPORARY, debug builds only: a bare screen that drives MediaEngine, SystemAudio and PhoneLibrary
// the way AppModel will, so playback, the notification and the phone's library can be checked on
// a device before AppModel is ported. Not part of the app; delete it once AppModel is in.

/** The playback parts, kept for the life of the process so playback outlives this screen. */
object DebugRig {
    lateinit var engine: MediaEngine
    lateinit var system: SystemAudio
    lateinit var library: PhoneLibrary
    lateinit var controller: PlaybackController
    private lateinit var demoDirectory: File
    lateinit var demo: List<Track>
        private set
    private val session = PlaybackSession()
    private val gate = NowPlayingGate()
    private var sleeve: ImageBitmap? = null
    private var started = false

    var queue by mutableStateOf(emptyList<Track>())
        private set
    var tick by mutableIntStateOf(0)
        private set
    var streamTitle by mutableStateOf("")
        private set
    var heard by mutableStateOf(emptyList<String>())
        private set

    fun start(context: Context) {
        if (started) return
        started = true
        demoDirectory = demoAudioDirectory(context)
        demo = DemoCatalog.tracks(demoDirectory)
        sleeve = context.assets.open("art/Classic.jpg").use { BitmapFactory.decodeStream(it) }.asImageBitmap()
        engine = MediaEngine(context)
        system = SystemAudio(context)
        library = PhoneLibrary(context)
        controller = PlaybackController(engine)
        engine.onChange = {
            tick += 1
            session.notePlayback(engine.isPlaying)
            publish()
        }
        engine.onEnded = {
            controller.advanceAfterEnd(queue, ::urlFor)
            publish()
        }
        engine.onStreamTitle = {
            // As AppModel: a station leads with the song it says it is playing.
            streamTitle = it?.trim() ?: ""
            publish()
        }
        library.onArrival = { publish() }
        library.onChange = { _, _ -> tick += 1 }
        system.install { command ->
            heard = (listOf(describe(command)) + heard).take(6)
            when (val action = session.handle(command)) {
                SessionAction.Play -> if (!engine.isPlaying) controller.toggle()
                SessionAction.Pause -> controller.pause()
                SessionAction.Toggle -> controller.toggle()
                SessionAction.Next -> controller.skip(1, queue, ::urlFor)
                SessionAction.Previous -> controller.skip(-1, queue, ::urlFor)
                is SessionAction.Seek -> controller.seekTo(action.time)
                SessionAction.None -> {}
            }
            session.notePlayback(engine.isPlaying)
            publish()
        }
        if (library.isAuthorized) library.start()
        // As AppModel's launch: the last place is restored, paused, before the service is there.
        demo.getOrNull(1)?.let { track ->
            val url = urlFor(track) ?: return@let
            queue = demo
            controller.restore(app.onepod.core.PlaybackCheckpoint(track.collection, track.id, 5.0, wasPlaying = false), track, url)
            restoredBeforeService = PlaybackHub.service == null
            publish()
        }
    }

    /** True when the launch restore ran with no player yet, the path AppModel takes. */
    var restoredBeforeService = false
        private set

    fun urlFor(track: Track): String? =
        if (track.id.isFromServer || track.id.isRadio) streams[track.id.rawValue] else if (track.id.isFromPhoneLibrary) library.url(track.id) else DemoCatalog.fileURL(track.id, demoDirectory)?.let { Uri.fromFile(it).toString() }

    fun play(list: List<Track>, index: Int) {
        val track = list.getOrNull(index) ?: return
        val url = urlFor(track) ?: return
        queue = list
        controller.play(track, url, track.collection, index)
        session.notePlayback(true)
        publish()
    }

    fun publish() {
        val track = controller.track
        if (track == null) {
            gate.reset()
            system.clear()
            return
        }
        val index = controller.place(queue)
        val known = engine.duration
        val shown = if (track.id.isRadio && streamTitle.isNotEmpty()) track.copy(title = streamTitle, artist = track.title) else track
        val info = nowPlayingInfo(shown, engine.position, if (known > 0) known else library.duration(track.id), engine.isPlaying)
        val own = if (track.id.isFromPhoneLibrary) library.cover(track.id).image else null
        val cover = if (own != null) Pair(track.id.rawValue + "/cover", own) else sleeve?.let { Pair("sleeve/Classic", it) }
        val extra = "${track.id.rawValue}|${cover?.first ?: ""}|${index ?: -1}|${queue.size}"
        if (!gate.pass(info, extra, SystemClock.uptimeMillis() / 1000.0)) return
        system.update(info, cover, index, queue.size, live = track.id.isRadio)
    }

    private fun describe(command: SessionCommand): String = command.toString()

    /** A song or station at an HTTPS address given at launch, as the music server's would be. */
    fun playStream(url: String, radio: Boolean) {
        val id = app.onepod.core.TrackID.of(if (radio) "radio-test" else "server-test") ?: return
        val track = Track(
            id = id,
            collection = app.onepod.core.CollectionKind.owned,
            relativePath = "Server/Test/${if (radio) "Radio" else "Song"}.mp3",
            byteLength = 0,
            modifiedAtMillis = 0,
            title = if (radio) "1Pod Test Radio" else "Streamed Song",
            artist = "Test Server",
            album = "Stream",
            albumArtist = "",
            disc = 1,
            trackNumber = 1,
            format = app.onepod.core.AudioFormat.mp3,
            folder = "Server",
            available = true,
        )
        streams[id.rawValue] = url
        queue = listOf(track)
        controller.play(track, url, track.collection, 0)
        publish()
    }
    private val streams = HashMap<String, String>()
}

class DebugPlaybackActivity : ComponentActivity() {
    private val scope = MainScope()
    private var asked: CompletableDeferred<Boolean>? = null
    private val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        asked?.complete(granted)
        asked = null
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        DebugRig.start(this)
        DebugRig.library.requestPermission = {
            val answer = CompletableDeferred<Boolean>()
            asked = answer
            permission.launch(PhoneLibrary.permission)
            answer.await()
        }
        setContent { DebugScreen(this) }
    }

    override fun onResume() {
        super.onResume()
        DebugRig.library.refreshAuthorization()
    }

    override fun onDestroy() {
        DebugRig.library.requestPermission = null
        scope.cancel()
        super.onDestroy()
    }

    /** As AppModel's connectMediaLibrary: ask, then scan. */
    fun connect() {
        scope.launch {
            val library = DebugRig.library
            if (library.requestAccess()) library.start(userRequested = true)
        }
    }
}

private val plain = TextStyle(color = Color.White, fontSize = 15.sp)
private val dim = TextStyle(color = Color(0xFFB0B0B0), fontSize = 13.sp)

@Composable
private fun Button(label: String, action: () -> Unit) {
    Box(
        Modifier
            .padding(4.dp)
            .background(Color(0xFF2C3E66))
            .clickable(onClick = action)
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) { BasicText(label, style = plain) }
}

@Composable
private fun DebugScreen(activity: DebugPlaybackActivity) {
    val rig = DebugRig
    val library = rig.library
    @Suppress("UNUSED_VARIABLE") val observed = rig.tick
    val engine = rig.engine
    val track = rig.controller.track
    Column(Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding().padding(8.dp)) {
        BasicText("1Pod playback test (debug only)", style = plain.copy(fontSize = 18.sp))
        BasicText("Now: ${track?.title ?: "—"} · ${track?.artist ?: ""}", style = plain)
        BasicText(
            "playing=${engine.isPlaying} advancing=${engine.isAdvancing} failed=${engine.failed} " +
                "pos=${"%.1f".format(engine.position)} dur=${"%.1f".format(engine.duration)} rate=${engine.playbackRate}",
            style = dim,
        )
        BasicText("place=${rig.controller.listIndex?.plus(1) ?: "-"} of ${rig.queue.size} · stream title: ${rig.streamTitle.ifEmpty { "-" }}", style = dim)
        BasicText("heard: ${rig.heard.joinToString(", ").ifEmpty { "-" }}", style = dim)
        BasicText("restored before service: ${rig.restoredBeforeService}", style = dim)
        FlowRow {
            Button("Play demo") { rig.play(rig.demo, 0) }
            Button("Play/Pause") { rig.controller.toggle(); rig.publish() }
            Button("Prev") { rig.controller.skip(-1, rig.queue, rig::urlFor); rig.publish() }
            Button("Next") { rig.controller.skip(1, rig.queue, rig::urlFor); rig.publish() }
            Button("+30 s") { rig.controller.seekBy(30.0); rig.publish() }
            Button(if (engine.playbackRate == 1f) "Speed 1.5×" else "Speed 1×") { engine.setRate(if (engine.playbackRate == 1f) 1.5f else 1f) }
            Button("Connect phone music") { activity.connect() }
            Button("Play phone list") { rig.play(library.tracks, 0) }
            // Addresses given at launch with --es stream <url> and --es radio <url>.
            activity.intent.getStringExtra("stream")?.let { url -> Button("Play stream") { rig.playStream(url, radio = false) } }
            activity.intent.getStringExtra("radio")?.let { url -> Button("Play radio") { rig.playStream(url, radio = true) } }
        }
        BasicText(
            "Phone music: ${library.authorization} · loading=${library.loading} loaded=${library.loaded} · " +
                "${library.tracks.size} songs, ${library.audiobooks.size} books, ${library.playlists.size} playlists",
            style = dim,
        )
        if (library.loaded) BasicText(mediaLibraryNotice(library.currentScan), style = dim)
        LazyColumn(Modifier.fillMaxWidth()) {
            itemsIndexed(library.tracks + library.audiobooks) { index, item ->
                Row(
                    Modifier.fillMaxWidth().clickable {
                        val list = if (item.isAudiobook) library.audiobooks else library.tracks
                        rig.play(list, list.indexOfFirst { it.id == item.id })
                    }.padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val picture = library.cover(item.id).image
                    if (picture != null) Image(picture, null, Modifier.size(40.dp)) else Box(Modifier.size(40.dp).background(Color.DarkGray))
                    Column {
                        BasicText("${index + 1}. ${item.title}", style = plain)
                        BasicText("${item.artist} · ${item.album} · ${item.format.label} · ${item.genre.ifEmpty { "-" }} · ${item.id.rawValue}", style = dim)
                    }
                }
            }
        }
    }
}
