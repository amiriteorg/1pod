package app.onepod.core

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

// Ported from Native/OnePodCore/Tests/OnePodCoreTests/SessionTests.swift.

class SessionTests {
    @Test fun testRemoteCommandsPauseSeekAndResumeTheSameFile() {
        val engine = ManualEngine()
        val controller = PlaybackController(engine)
        val file = fileAddress(File(Fixture.audio, "glass.mp3"))
        val track = sampleTrack(id = "g", title = "Glass Hours").copy(format = AudioFormat.mp3)
        controller.play(track, url = file, collection = CollectionKind.owned)
        val session = PlaybackSession(playing = true)
        assertEquals(SessionAction.Pause, session.handle(SessionCommand.RemotePause))
        controller.pause()
        assertFalse(engine.isPlaying)
        assertEquals(false, controller.checkpoint?.wasPlaying)
        assertEquals(SessionAction.Play, session.handle(SessionCommand.RemotePlay))
        controller.play(track, url = file, collection = CollectionKind.owned)
        assertTrue(engine.isPlaying)
        assertEquals(file, engine.loadedURL)
        assertEquals(SessionAction.Seek(6.0), session.handle(SessionCommand.RemoteSeek(6.0)))
        controller.seekTo(6.0)
        assertEquals(6.0, engine.position)
        assertEquals(SessionAction.Toggle, session.handle(SessionCommand.RemoteToggle))
        assertFalse(session.playing)
        assertEquals(SessionAction.Next, session.handle(SessionCommand.RemoteNext))
        assertEquals(SessionAction.Previous, session.handle(SessionCommand.RemotePrevious))
        assertEquals<PlaybackRefusal?>(
            PlaybackRefusal.NotLocal,
            assertFails { controller.play(track, url = "https://example.com/a.mp3", collection = CollectionKind.owned) } as? PlaybackRefusal,
        )
        assertEquals(file, engine.loadedURL)
        assertEquals(track.id, controller.track?.id)
        assertEquals(AudioFormat.mp3, track.format)

        // A song from the listener's music server streams over HTTPS, and over nothing else.
        val song = ServerSong(id = "s-1", title = "Shout", artist = "Tears for Fears", album = "Songs From The Big Chair", albumArtist = "", track = 1, disc = 1, seconds = 393, suffix = "flac", byteLength = 1, cover = null)
        val streamed = assertNotNull(serverTrack(song))
        assertTrue(streamed.id.isFromServer)
        assertFalse(track.id.isFromServer)
        for (refused in listOf("http://music.example.org/rest/stream.view?id=s-1", "ftp://music.example.org/a.flac")) {
            assertEquals<PlaybackRefusal?>(
                PlaybackRefusal.NotLocal,
                assertFails { controller.play(streamed, url = refused, collection = CollectionKind.owned) } as? PlaybackRefusal,
            )
        }
        assertEquals(file, engine.loadedURL)
        val stream = "https://music.example.org/rest/stream.view?id=s-1"
        controller.play(streamed, url = stream, collection = CollectionKind.owned)
        assertEquals(stream, engine.loadedURL)
        assertEquals(streamed.id, controller.track?.id)
        // A library track whose id only looks like one is still refused the network.
        val lookalike = track.copy(id = assertNotNull(TrackID.of("cloud-1")))
        assertFails { controller.play(lookalike, url = stream, collection = CollectionKind.owned) }
    }

    /**
     * Adapted: Android has no AVAudioSession port names. The app reads each device's type and
     * hands `routeCommand` an `OutputRoute` (see its KDoc), so the ports below are the routes
     * they stood for: "Speaker" is `speaker`, "BluetoothA2DPOutput" and "BluetoothHFP" are
     * `bluetooth`, "Headphones" is `wired`.
     */
    @Test fun testRouteChangeKeepsTheCodecAndUnplugPauses() {
        val track = sampleTrack(id = "o", title = "Low Orbit").copy(format = AudioFormat.flac)
        val session = PlaybackSession(route = OutputRoute.speaker, playing = true)
        val bluetooth = routeCommand(reason = RouteChangeReason.other, previous = OutputRoute.speaker, current = OutputRoute.bluetooth)
        assertEquals(SessionCommand.RouteChanged(OutputRoute.bluetooth), bluetooth)
        assertEquals(SessionAction.None, session.handle(bluetooth))
        assertTrue(session.playing)
        assertEquals(OutputRoute.bluetooth, session.route)
        assertEquals(AudioFormat.flac, track.format)
        val wired = routeCommand(reason = RouteChangeReason.other, previous = OutputRoute.bluetooth, current = OutputRoute.wired)
        assertEquals(SessionCommand.RouteChanged(OutputRoute.wired), wired)
        assertEquals(SessionAction.None, session.handle(wired))
        assertTrue(session.playing)
        assertEquals(OutputRoute.wired, session.route)
        val unplug = routeCommand(reason = RouteChangeReason.oldDeviceUnavailable, previous = OutputRoute.wired, current = OutputRoute.speaker)
        assertEquals(SessionCommand.RouteDeviceRemoved(OutputRoute.wired), unplug)
        assertEquals(SessionAction.Pause, session.handle(unplug))
        assertFalse(session.playing)
        assertEquals(OutputRoute.speaker, session.route)
        assertEquals(AudioFormat.flac, track.format)
        val dropped = routeCommand(reason = RouteChangeReason.oldDeviceUnavailable, previous = OutputRoute.bluetooth, current = null)
        assertEquals(SessionCommand.RouteDeviceRemoved(OutputRoute.bluetooth), dropped)
        // Swift checks `outputRoute(portType:)` here: "USBAudio" is wired and "AirPlay" is other.
        // That mapping is the app's on Android, from AudioDeviceInfo types, and USB audio is a
        // route of its own there. What stays in core: a USB device that goes away is reported as
        // USB, and a route nobody knows is `other`.
        assertEquals(SessionCommand.RouteDeviceRemoved(OutputRoute.usb), routeCommand(reason = RouteChangeReason.oldDeviceUnavailable, previous = OutputRoute.usb, current = OutputRoute.speaker))
        assertEquals(SessionCommand.RouteChanged(OutputRoute.other), routeCommand(reason = RouteChangeReason.other, previous = OutputRoute.speaker, current = null))
    }

    @Test fun testInterruptionResumesOnlyWhenAudioWasPlaying() {
        val playing = PlaybackSession(playing = true)
        assertEquals(SessionAction.Pause, playing.handle(SessionCommand.InterruptionBegan))
        assertTrue(playing.resumeAfterInterruption)
        assertFalse(playing.playing)
        assertEquals(SessionAction.Play, playing.handle(SessionCommand.InterruptionEnded(shouldResume = true)))
        assertTrue(playing.playing)
        assertFalse(playing.resumeAfterInterruption)

        val quiet = PlaybackSession(playing = false)
        assertEquals(SessionAction.Pause, quiet.handle(SessionCommand.InterruptionBegan))
        assertFalse(quiet.resumeAfterInterruption)
        assertEquals(SessionAction.None, quiet.handle(SessionCommand.InterruptionEnded(shouldResume = true)))
        assertFalse(quiet.playing)

        val blocked = PlaybackSession(playing = true)
        blocked.handle(SessionCommand.InterruptionBegan)
        assertEquals(SessionAction.None, blocked.handle(SessionCommand.InterruptionEnded(shouldResume = false)))
        assertFalse(blocked.playing)
    }

    @Test fun testSubsequentTrackReplacesTheLoadedFileOnce() {
        val engine = LoadLog()
        val controller = PlaybackController(engine)
        val first = fileAddress(File(Fixture.audio, "glass.mp3"))
        val second = fileAddress(File(Fixture.audio, "orbit.flac"))
        val glass = sampleTrack(id = "g", title = "glass")
        val orbit = sampleTrack(id = "o", title = "orbit").copy(format = AudioFormat.flac)
        controller.play(glass, url = first, collection = CollectionKind.owned)
        val before = engine.loads.size
        controller.advanceAfterEnd(tracks = listOf(glass, orbit), url = { if (it.id == glass.id) first else second })
        assertEquals(1, engine.loads.size - before)
        assertEquals(listOf(first, second), engine.loads)
        assertEquals(second, engine.loadedURL)
        assertEquals(AudioFormat.flac, controller.track?.format)
        assertTrue(engine.isPlaying)
    }

    @Test fun testTheLockScreenIsToldWhenWhatItShowsIsNoLongerTrue() {
        fun info(title: String = "Shout", duration: Double = 300.0, elapsed: Double, rate: Double = 1.0): NowPlayingInfo =
            NowPlayingInfo(title = title, artist = "Tears for Fears", album = "Songs From The Big Chair", duration = duration, elapsed = elapsed, rate = rate)
        val gate = NowPlayingGate()
        assertTrue(gate.isStale(info(elapsed = 0.0), now = 100.0))
        assertTrue(gate.pass(info(elapsed = 0.0), extra = "a", now = 100.0))
        // It moves by itself: ten seconds on, at ten seconds, there is nothing to tell.
        assertEquals(10.0, gate.shown(110.0))
        assertFalse(gate.pass(info(elapsed = 10.0), extra = "a", now = 110.0))
        assertFalse(gate.pass(info(elapsed = 10.8), extra = "a", now = 110.0))
        // Another song, as at the end of one or from a button on the lock screen.
        assertTrue(gate.pass(info("The Working Hour", duration = 0.0, elapsed = 0.0), extra = "b", now = 111.0))
        // Its length, once it is known.
        assertTrue(gate.pass(info("The Working Hour", duration = 390.0, elapsed = 0.2), extra = "b", now = 111.2))
        // It stood still while it loaded, so the playhead is ahead of the sound.
        assertFalse(gate.isStale(info("The Working Hour", duration = 390.0, elapsed = 0.2), now = 112.0))
        assertTrue(gate.pass(info("The Working Hour", duration = 390.0, elapsed = 0.3), extra = "b", now = 114.0))
        // A seek, a pause, a cover that came later, and a place in another list.
        assertTrue(gate.pass(info("The Working Hour", duration = 390.0, elapsed = 200.0), extra = "b", now = 115.0))
        assertTrue(gate.pass(info("The Working Hour", duration = 390.0, elapsed = 201.0, rate = 0.0), extra = "b", now = 116.0))
        assertFalse(gate.pass(info("The Working Hour", duration = 390.0, elapsed = 201.0, rate = 0.0), extra = "b", now = 900.0), "paused, it stays")
        assertTrue(gate.pass(info("The Working Hour", duration = 390.0, elapsed = 201.0, rate = 0.0), extra = "c", now = 901.0))
        // Asked to say it again, it does.
        gate.reset()
        assertTrue(gate.pass(info("The Working Hour", duration = 390.0, elapsed = 201.0, rate = 0.0), extra = "c", now = 902.0))
    }

    @Test fun testTheLockScreenIsToldTheSpeedABookPlaysAt() {
        val book = sampleTrack(id = "book", title = "Chapter One")
        val gate = NowPlayingGate()
        val start = nowPlayingInfo(book, position = 0.0, duration = 3600.0, playing = true, speed = 1.5)
        assertEquals(1.5, start.rate)
        assertEquals(1.5, start.defaultRate)
        assertTrue(gate.pass(start, extra = "a", now = 100.0))
        // At 1.5×, the playhead the system moves by itself keeps up with the sound: nothing to tell.
        for (second in 1..60) {
            val now = 100.0 + second
            val info = nowPlayingInfo(book, position = second * 1.5, duration = 3600.0, playing = true, speed = 1.5)
            assertFalse(gate.pass(info, extra = "a", now = now), "told again at $second s")
        }
        // Paused, it stands still, and still says the speed it plays at.
        val paused = nowPlayingInfo(book, position = 90.0, duration = 3600.0, playing = false, speed = 1.5)
        assertEquals(0.0, paused.rate)
        assertEquals(1.5, paused.defaultRate)
        assertTrue(gate.pass(paused, extra = "a", now = 161.0))
        // Another speed while paused is told too.
        assertTrue(gate.pass(nowPlayingInfo(book, position = 90.0, duration = 3600.0, playing = false, speed = 2.0), extra = "a", now = 162.0))
    }
}

private class LoadLog : PlaybackEngine {
    private val inner = ManualEngine()
    var loads: List<String> = emptyList()
        private set

    override fun load(url: String) {
        loads = loads + url
        inner.load(url)
    }

    override fun play() { inner.play() }
    override fun pause() { inner.pause() }
    override val isPlaying: Boolean get() = inner.isPlaying
    override val position: Double get() = inner.position
    override fun seek(to: Double) { inner.seek(to) }
    override val duration: Double get() = inner.duration
    override val loadedURL: String? get() = inner.loadedURL
}

/** Swift's `URL(fileURLWithPath:)`, as the address the engine is given: `file:///…`. */
private fun fileAddress(file: File): String = file.toPath().toUri().toString()
