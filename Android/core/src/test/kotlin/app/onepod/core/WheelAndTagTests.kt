package app.onepod.core

import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.PI
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

// Ported from Native/OnePodCore/Tests/OnePodCoreTests/WheelAndTagTests.swift.

class WheelAndTagTests {
    @Test fun testTwentyFourExactStepsCompleteARevolution() {
        val gesture = WheelGesture(-PI)
        var angle = -PI
        var total = 0
        repeat(WheelGesture.stops) {
            angle += WheelGesture.step
            if (angle > PI) angle -= 2 * PI
            total += gesture.rotate(angle)
        }
        assertEquals(24, total)
        assertEquals(0.0, gesture.remainder, 1e-9)
    }

    @Test fun testClockwiseCrossesTheAngleDiscontinuityByOneStop() {
        val gesture = WheelGesture(3.1)
        assertEquals(0, gesture.rotate(-3.1))
        val next = -3.1 + WheelGesture.step
        assertEquals(1, gesture.rotate(next))
    }

    @Test fun testReversalHalfwayBetweenStopsCancels() {
        val gesture = WheelGesture(0.0)
        assertEquals(0, gesture.rotate(WheelGesture.step / 2))
        assertFalse(gesture.moved)
        assertEquals(0, gesture.rotate(0.0))
        assertEquals(0.0, gesture.remainder, 1e-9)
    }

    @Test fun testDragPastTheThresholdSuppressesAFollowingTap() {
        val gesture = WheelGesture(0.0)
        gesture.rotate(0.2)
        assertTrue(gesture.moved)
        assertTrue(gesture.distance > WheelGesture.dragThreshold)
    }

    @Test fun testSessionRevolutionAndWrapThenLiftAddsNoControl() {
        val session = WheelSession()
        var angle = -PI
        session.send(WheelEvent.Down(WheelPoint(angle, 0.4)), 320.0)
        var total = 0
        repeat(WheelGesture.stops) {
            angle += WheelGesture.step
            if (angle > PI) angle -= 2 * PI
            total += session.send(WheelEvent.Move(WheelPoint(angle, 0.4)), 320.0).steps
        }
        assertEquals(24, total)
        val lift = session.send(WheelEvent.Up(WheelPoint(angle, 0.4)), 320.0)
        assertEquals(0, lift.steps)
        assertNull(lift.action)
        assertFalse(lift.centerDown)

        val wrapped = WheelSession()
        wrapped.send(WheelEvent.Down(WheelPoint(3.1, 0.4)), 320.0)
        assertEquals(0, wrapped.send(WheelEvent.Move(WheelPoint(-3.1, 0.4)), 320.0).steps)
        val across = wrapped.send(WheelEvent.Move(WheelPoint(-3.1 + WheelGesture.step, 0.4)), 320.0)
        assertEquals(1, across.steps)
        assertNull(wrapped.send(WheelEvent.Up(WheelPoint(-3.1 + WheelGesture.step, 0.4)), 320.0).action)
    }

    @Test fun testReversalHalfwayThenLiftDoesNotSkip() {
        val session = WheelSession()
        val origin = WheelPoint(0.0, 0.4)
        session.send(WheelEvent.Down(origin), 320.0)
        assertEquals(0, session.send(WheelEvent.Move(WheelPoint(WheelGesture.step / 2, 0.4)), 320.0).steps)
        assertEquals(0, session.send(WheelEvent.Move(origin), 320.0).steps)
        val lift = session.send(WheelEvent.Up(origin), 320.0)
        assertEquals(0, lift.steps)
        assertNull(lift.action)
    }

    @Test fun testRapidSpinThenLiftStopsWhereTheFingerStops() {
        val clockwise = WheelSession()
        clockwise.send(WheelEvent.Down(WheelPoint(0.0, 0.4)), 320.0)
        val forward = clockwise.send(WheelEvent.Move(WheelPoint(WheelGesture.step * 10.4, 0.4)), 320.0)
        assertEquals(10, forward.steps)
        val forwardLift = clockwise.send(WheelEvent.Up(WheelPoint(WheelGesture.step * 10.4, 0.4)), 320.0)
        assertEquals(0, forwardLift.steps)
        assertNull(forwardLift.action)

        val backward = WheelSession()
        backward.send(WheelEvent.Down(WheelPoint(0.0, 0.4)), 320.0)
        assertEquals(-10, backward.send(WheelEvent.Move(WheelPoint(-WheelGesture.step * 10.4, 0.4)), 320.0).steps)

        val partial = WheelSession()
        partial.send(WheelEvent.Down(WheelPoint(0.0, 0.4)), 320.0)
        assertEquals(1, partial.send(WheelEvent.Move(WheelPoint(WheelGesture.step * 1.4, 0.4)), 320.0).steps)
        val partialLift = partial.send(WheelEvent.Up(WheelPoint(WheelGesture.step * 1.4, 0.4)), 320.0)
        assertEquals(0, partialLift.steps)
        assertNull(partialLift.action)

        val jump = WheelSession()
        jump.send(WheelEvent.Down(WheelPoint(3.0, 0.42)), 320.0)
        val landed = wrapAngle(3.0 + WheelGesture.step * 5)
        assertEquals(5, jump.send(WheelEvent.Move(WheelPoint(landed, 0.42)), 320.0).steps)
        assertNull(jump.send(WheelEvent.Up(WheelPoint(landed, 0.42)), 320.0).action)
    }

    @Test fun testLiftAfterDragDoesNotSelectOrSkip() {
        for (angle in listOf(0.0, PI, -PI / 2, PI / 2)) {
            val session = WheelSession()
            val origin = WheelPoint(angle, 0.34)
            session.send(WheelEvent.Down(origin), 320.0)
            val moved = session.send(WheelEvent.Move(WheelPoint(angle + 0.4, 0.34)), 320.0)
            assertTrue(moved.steps > 0)
            val lift = session.send(WheelEvent.Up(origin), 320.0)
            assertNull(lift.action)
            assertEquals(0, lift.steps)
        }
    }

    @Test fun testTapReachesEveryControlAndASmallWobbleStillTaps() {
        val taps = listOf(
            WheelPoint(-PI / 2, 0.34) to WheelControl.menu,
            WheelPoint(PI, 0.34) to WheelControl.previous,
            WheelPoint(0.0, 0.34) to WheelControl.next,
            WheelPoint(PI / 2, 0.34) to WheelControl.play,
            WheelPoint(0.4, 0.05) to WheelControl.select,
        )
        for ((point, expected) in taps) {
            val session = WheelSession()
            val down = session.send(WheelEvent.Down(point), 320.0)
            assertNull(down.action)
            assertEquals(0, down.steps)
            assertEquals(expected == WheelControl.select, down.centerDown)
            val up = session.send(WheelEvent.Up(point), 320.0)
            assertEquals(expected, up.action)
            assertFalse(up.centerDown)
            assertEquals(0, up.steps)
        }

        val wobble = WheelSession()
        val next = WheelPoint(0.0, 0.34)
        wobble.send(WheelEvent.Down(next), 320.0)
        wobble.send(WheelEvent.Move(WheelPoint(0.05, 0.34)), 320.0)
        wobble.send(WheelEvent.Move(next), 320.0)
        assertEquals(WheelControl.next, wobble.send(WheelEvent.Up(next), 320.0).action)
    }

    @Test fun testCenterCapIsDownOnlyWhileTheFingerStaysOnIt() {
        val press = WheelSession()
        val center = WheelPoint(0.2, 0.05)
        assertTrue(press.send(WheelEvent.Down(center), 320.0).centerDown)
        assertTrue(press.send(WheelEvent.Move(WheelPoint(1.2, 0.1)), 320.0).centerDown)
        val released = press.send(WheelEvent.Up(center), 320.0)
        assertFalse(released.centerDown)
        assertEquals(WheelControl.select, released.action)

        val slide = WheelSession()
        assertTrue(slide.send(WheelEvent.Down(center), 320.0).centerDown)
        val left = slide.send(WheelEvent.Move(WheelPoint(-PI / 2, 0.30)), 320.0)
        assertFalse(left.centerDown)
        assertEquals(0, left.steps)
        val spun = slide.send(WheelEvent.Move(WheelPoint(-PI / 2 + WheelGesture.step * 2, 0.40)), 320.0)
        assertEquals(2, spun.steps)
        val backward = WheelSession()
        backward.send(WheelEvent.Down(WheelPoint(PI / 2, 0.4)), 320.0)
        assertEquals(
            -2,
            backward.send(WheelEvent.Move(WheelPoint(PI / 2 - WheelGesture.step * 2, 0.4)), 320.0).steps,
        )
        assertFalse(spun.centerDown)
        val lift = slide.send(WheelEvent.Up(WheelPoint(-PI / 2 + WheelGesture.step * 2, 0.40)), 320.0)
        assertNull(lift.action)
        assertFalse(lift.centerDown)

        val ring = WheelSession()
        assertFalse(ring.send(WheelEvent.Down(WheelPoint(0.0, 0.4)), 320.0).centerDown)
    }

    @Test fun testKeyboardAndLabelsReachEveryCoreAction() {
        val commands = WheelKey.entries.associateWith { command(it) }
        assertEquals(WheelCommand.Steps(-1), commands[WheelKey.up])
        assertEquals(WheelCommand.Steps(1), commands[WheelKey.down])
        assertEquals(WheelCommand.Control(WheelControl.previous), commands[WheelKey.left])
        assertEquals(WheelCommand.Control(WheelControl.next), commands[WheelKey.right])
        assertEquals(WheelCommand.Control(WheelControl.menu), commands[WheelKey.escape])
        assertEquals(WheelCommand.Control(WheelControl.select), commands[WheelKey.enter])
        assertEquals(WheelCommand.Control(WheelControl.play), commands[WheelKey.space])
        for (control in WheelControl.entries) {
            assertTrue(commands.values.contains(WheelCommand.Control(control)))
            assertFalse(accessibilityLabel(control).isEmpty())
        }
        assertEquals("Select or switch seek mode", accessibilityLabel(WheelControl.select))
        assertEquals("Menu or back", accessibilityLabel(WheelControl.menu))
        assertEquals("Previous track or item", accessibilityLabel(WheelControl.previous))
        assertEquals("Next track or item", accessibilityLabel(WheelControl.next))
        assertEquals("Play or pause", accessibilityLabel(WheelControl.play))
        assertEquals("Move up", accessibilityLabel(WheelKey.up))
        assertEquals("Move down", accessibilityLabel(WheelKey.down))
        assertEquals(WheelControl.entries.size, WheelControl.entries.map { accessibilityLabel(it) }.toSet().size)
    }

    @Test fun testBoundaryMoveIsSilentAndSelectionDiffersFromCenterImpact() {
        val track = sampleTrack(id = "a")
        val both = PlayerSettings(haptics = true, clicks = true)
        val rows = menuRows(Page.Home(index = 0), listOf(track), CollectionKind.demo, both)
        val top = NavigationState(surface = Surface.player, page = Page.Home(index = 0), collection = CollectionKind.demo, selectedTrackID = track.id, settings = both)
        val above = reduce(top, NavCommand.Wheel(-1), listOf(track))
        assertEquals(Page.Home(index = 0), above.state.page)
        assertEquals(emptyList(), outputs(above))

        val moved = reduce(top, NavCommand.Wheel(1), listOf(track))
        assertEquals(Page.Home(index = 1), moved.state.page)
        assertEquals(listOf(SensoryOutput.selectionTick, SensoryOutput.click), outputs(moved))
        assertFalse(outputs(moved).contains(SensoryOutput.centerImpact))

        val bottom = NavigationState(
            surface = Surface.player,
            page = Page.Home(index = rows.size - 1),
            collection = CollectionKind.demo,
            selectedTrackID = track.id,
            settings = both,
        )
        val below = reduce(bottom, NavCommand.Wheel(1), listOf(track))
        assertEquals(rows.size - 1, below.state.page.index)
        assertEquals(emptyList(), outputs(below))

        val shelf = NavigationState(surface = Surface.player, page = Page.Shelf(index = 0), collection = CollectionKind.demo, selectedTrackID = track.id, settings = both)
        val stuckShelf = reduce(shelf, NavCommand.Wheel(1), listOf(track))
        assertEquals(Page.Shelf(index = 0), stuckShelf.state.page)
        assertEquals(emptyList(), outputs(stuckShelf))

        val selected = reduce(moved.state, NavCommand.Select, listOf(track))
        assertEquals(listOf(SensoryOutput.centerImpact, SensoryOutput.click), outputs(selected))
        assertFalse(outputs(selected).contains(SensoryOutput.selectionTick))
    }

    @Test fun testSoundAndHapticsStayIndependentWhileTransportContinues() {
        val track = sampleTrack(id = "a")
        val quiet = PlayerSettings(haptics = false, clicks = false)
        val playing = NavigationState(
            surface = Surface.player,
            page = Page.NowPlaying(seekMode = false),
            collection = CollectionKind.demo,
            selectedTrackID = track.id,
            settings = quiet,
        )
        val seek = reduce(playing, NavCommand.Wheel(3), listOf(track))
        assertEquals(Page.NowPlaying(seekMode = true), seek.state.page)
        assertEquals(TransportRequest.Seek(by = 6.0), seek.effect.transport)
        assertEquals(emptyList(), outputs(seek))
        val toggled = reduce(seek.state, NavCommand.PlayPause, listOf(track))
        assertEquals(TransportRequest.Toggle, toggled.effect.transport)
        assertEquals(emptyList(), outputs(toggled))
        val skipped = reduce(playing, NavCommand.Next, listOf(track))
        assertEquals(TransportRequest.Skip(1), skipped.effect.transport)
        assertEquals(emptyList(), outputs(skipped))
        val restarted = reduce(playing, NavCommand.Previous, listOf(track))
        assertEquals(TransportRequest.Skip(-1), restarted.effect.transport)
        assertEquals(emptyList(), outputs(restarted))

        val soundOnly = NavigationState(
            surface = Surface.player,
            page = Page.Home(index = 0),
            collection = CollectionKind.demo,
            selectedTrackID = track.id,
            settings = PlayerSettings(haptics = false, clicks = true),
        )
        assertEquals(listOf(SensoryOutput.click), outputs(reduce(soundOnly, NavCommand.Wheel(1), listOf(track))))
        assertEquals(listOf(SensoryOutput.click), outputs(reduce(soundOnly, NavCommand.Select, listOf(track))))

        val hapticOnly = NavigationState(
            surface = Surface.player,
            page = Page.Home(index = 0),
            collection = CollectionKind.demo,
            selectedTrackID = track.id,
            settings = PlayerSettings(haptics = true, clicks = false),
        )
        assertEquals(listOf(SensoryOutput.selectionTick), outputs(reduce(hapticOnly, NavCommand.Wheel(1), listOf(track))))
        assertEquals(listOf(SensoryOutput.centerImpact), outputs(reduce(hapticOnly, NavCommand.Select, listOf(track))))
    }

    @Test fun testFiveTargetsStayReachableAtTheThreePhoneFrameCaps() {
        val phones = listOf(440.0 to 956.0, 402.0 to 874.0, 390.0 to 844.0)
        for ((width, height) in phones) {
            val diameters = listOf(minOf(320.0, height * 0.42, width), minOf(width * 0.72, 320.0), 168.0)
            for (diameter in diameters) {
                val targets = wheelTargets(diameter)
                assertEquals(WheelControl.entries, targets.map { it.control })
                assertTrue(diameter >= 44)
                for (target in targets) {
                    assertTrue(target.width >= 44, "$diameter")
                    assertTrue(target.height >= 44, "$diameter")
                    assertTrue(target.x >= 0)
                    assertTrue(target.y >= 0)
                    assertTrue(target.x + target.width <= diameter + 1e-6)
                    assertTrue(target.y + target.height <= diameter + 1e-6)
                }
                assertEquals(WheelControl.menu, control(WheelPoint(-PI / 2, 0.34), diameter))
                assertEquals(WheelControl.previous, control(WheelPoint(PI, 0.34), diameter))
                assertEquals(WheelControl.next, control(WheelPoint(0.0, 0.34), diameter))
                assertEquals(WheelControl.play, control(WheelPoint(PI / 2, 0.34), diameter))
                assertEquals(WheelControl.select, control(WheelPoint(0.0, 0.02), diameter))
            }
        }
    }

    @Test fun testTaggedMP3AndFLACAndDamagedBytes() {
        val mp3 = id3(title = "Glass Hours", artist = "Sora Vale", album = "Crosslight", disc = "2/3", track = "4/12")
        val tags = readTags(mp3)
        assertEquals("Glass Hours", tags.title)
        assertEquals("Sora Vale", tags.artist)
        assertEquals("Crosslight", tags.album)
        assertEquals(2, tags.disc)
        assertEquals(4, tags.trackNumber)

        val flac = flacComment(title = "Low Orbit", artist = "Phase Index", album = "Soft Relay", pictureBytes = 32)
        val flacTags = readTags(flac)
        assertEquals("Low Orbit", flacTags.title)
        assertEquals("Phase Index", flacTags.artist)
        assertEquals("Soft Relay", flacTags.album)

        assertEquals(AudioTags(), readTags(byteArrayOf(1, 2, 3, 4)))
        val real = File(Fixture.audio, "glass.mp3").readBytes()
        assertNull(readTags(real).title)
        assertEquals(AudioFormat.mp3, sniffFormat(real.copyOfRange(0, minOf(16, real.size)), "glass.mp3"))
        val orbit = File(Fixture.audio, "orbit.flac").readBytes()
        assertEquals(AudioFormat.flac, sniffFormat(orbit.copyOfRange(0, minOf(16, orbit.size)), "orbit.flac"))
    }

    @Test fun testRawAACIsNotTakenForMP3() {
        // An ADTS frame starts with the same eleven bits as an MP3 frame. Its layer bits are zero.
        val adts = dataOf(0xFF, 0xF1, 0x50, 0x80, 0x2B, 0x1F, 0xFC, 0xDC)
        assertEquals(AudioFormat.aac, sniffFormat(adts, "song.aac"))
        assertEquals(AudioFormat.aac, sniffFormat(adts, "song.mp3"))
        assertEquals(AudioFormat.aac, sniffFormat(dataOf(0xFF, 0xF9, 0x50, 0x80), "song"))
        // MPEG-1 and MPEG-2 layer III frames are still MP3.
        assertEquals(AudioFormat.mp3, sniffFormat(dataOf(0xFF, 0xFB, 0x90, 0x64), "song.aac"))
        assertEquals(AudioFormat.mp3, sniffFormat(dataOf(0xFF, 0xF3, 0x90, 0x64), "song"))
    }

    @Test fun testFilenameFallbackAndDiscOrder() {
        val described = describeTrack("Rips/glass.mp3", AudioTags())
        assertEquals("glass", described.title)
        assertEquals("Unknown artist", described.artist)
        assertEquals("Rips", described.album)
        assertEquals("Rips", described.folder)
        assertEquals(1, described.disc)

        val albums = groupAlbums(
            listOf(
                sampleTrack(id = "b", title = "Second", disc = 1, number = 2),
                sampleTrack(id = "a", title = "First", disc = 1, number = 1),
                sampleTrack(id = "c", title = "Disc two", disc = 2, number = 1),
            ),
        )
        assertEquals(1, albums.size)
        assertEquals(listOf("a", "b", "c"), albums[0].tracks.map { it.id.rawValue })
    }

    @Test fun testTiltSettlesToLevelHoweverThePhoneIsHeld() {
        // Held still at an angle from the first sample: that pose is level, and stays level.
        val held = TiltFilter()
        repeat(600) {
            val tilt = held.feed(gravityX = 0.35, gravityY = -0.62)
            assertEquals(0.0, tilt.x, 1e-9)
            assertEquals(0.0, tilt.y, 1e-9)
        }

        // Tip it and hold: the tilt answers within half a second, then lets go again.
        val tipped = TiltFilter()
        repeat(120) { tipped.feed(gravityX = 0.0, gravityY = -0.75) }
        var peak = 0.0
        repeat(30) { peak = maxOf(peak, tipped.feed(gravityX = 0.30, gravityY = -0.75).x) }
        assertTrue(peak > 0.45, "a 17 degree roll should be clearly felt")
        assertTrue(peak <= 1)
        repeat(1200) { tipped.feed(gravityX = 0.30, gravityY = -0.75) }
        assertTrue(abs(tipped.x) < 0.02, "a held angle becomes the new level")
        assertTrue(abs(tipped.y) < 0.02)
    }

    @Test fun testTiltIgnoresTremorAndCannotOvershoot() {
        val shaky = TiltFilter()
        var worst = 0.0
        for (sample in 0 until 600) {
            val wobble = if (sample % 2 == 0) 0.012 else -0.012
            val tilt = shaky.feed(gravityX = wobble, gravityY = -0.75 - wobble)
            worst = maxOf(worst, abs(tilt.x), abs(tilt.y))
        }
        // Under one percent of full deflection. The little there is comes from the first
        // sample being taken as the resting pose before the average is known.
        assertTrue(worst < 0.01, "hand tremor must not move the player")

        // Thrown hard over: it reaches full deflection, never passes it, and then starts to settle.
        val thrown = TiltFilter()
        thrown.feed(gravityX = 0.0, gravityY = -1.0)
        var peak = 0.0
        repeat(200) {
            val tilt = thrown.feed(gravityX = 1.0, gravityY = 1.0)
            assertTrue(abs(tilt.x) <= 1)
            assertTrue(abs(tilt.y) <= 1)
            peak = maxOf(peak, tilt.x)
        }
        assertTrue(peak > 0.95)
        assertTrue(thrown.x < peak, "by now it has begun to treat the new pose as level")
    }
}

private fun outputs(step: NavStep): List<SensoryOutput> =
    sensoryOutputs(haptic = step.effect.feedback.haptic, click = step.effect.feedback.click)

private fun wrapAngle(angle: Double): Double {
    var value = angle
    while (value > PI) value -= 2 * PI
    while (value <= -PI) value += 2 * PI
    return value
}

/** Swift's `Data([...])`: bytes written as numbers from 0 to 255. */
private fun dataOf(vararg values: Int): ByteArray = ByteArray(values.size) { values[it].toByte() }

private fun id3(title: String, artist: String, album: String, disc: String, track: String): ByteArray {
    fun frame(id: String, text: String): ByteArray {
        val body = byteArrayOf(3) + text.toByteArray(Charsets.UTF_8)
        var size = body.size
        val encoded = ByteArray(4)
        for (index in 3 downTo 0) {
            encoded[index] = (size and 0x7F).toByte()
            size = size shr 7
        }
        return id.toByteArray(Charsets.UTF_8) + encoded + byteArrayOf(0, 0) + body
    }
    val frames = frame("TIT2", title) + frame("TPE1", artist) + frame("TALB", album) + frame("TPOS", disc) + frame("TRCK", track)
    var size = frames.size
    val encoded = ByteArray(4)
    for (index in 3 downTo 0) {
        encoded[index] = (size and 0x7F).toByte()
        size = size shr 7
    }
    return "ID3".toByteArray(Charsets.UTF_8) + byteArrayOf(4, 0, 0) + encoded + frames
}

private fun flacComment(title: String, artist: String, album: String, pictureBytes: Int): ByteArray {
    /** Swift's `UInt32(value).littleEndian`, as four bytes. */
    fun littleEndian(value: Int): ByteArray =
        byteArrayOf(value.toByte(), (value shr 8).toByte(), (value shr 16).toByte(), (value shr 24).toByte())
    fun row(key: String, value: String): ByteArray {
        val text = "$key=$value".toByteArray(Charsets.UTF_8)
        return littleEndian(text.size) + text
    }
    val vendor = "test".toByteArray(Charsets.UTF_8)
    val block = littleEndian(vendor.size) + vendor + littleEndian(3) +
        row("TITLE", title) + row("ARTIST", artist) + row("ALBUM", album)
    val data = ByteArrayOutputStream()
    data.write("fLaC".toByteArray(Charsets.UTF_8))
    if (pictureBytes > 0) {
        data.write(6)
        data.write((pictureBytes shr 16) and 0xFF)
        data.write((pictureBytes shr 8) and 0xFF)
        data.write(pictureBytes and 0xFF)
        data.write(ByteArray(pictureBytes))
    }
    data.write(0x84)
    data.write((block.size shr 16) and 0xFF)
    data.write((block.size shr 8) and 0xFF)
    data.write(block.size and 0xFF)
    data.write(block)
    return data.toByteArray()
}
