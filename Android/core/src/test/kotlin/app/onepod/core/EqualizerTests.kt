package app.onepod.core

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

// Ported from Native/OnePodCore/Tests/OnePodCoreTests/EqualizerTests.swift.

class EqualizerTests {
    private fun decibels(ratio: Double): Double = 20 * log10(ratio)

    /** A tone, its channels in turn. */
    private fun tone(frequency: Double, level: Double = 1.0, seconds: Double, rate: Double = 48_000.0, channels: Int = 1): FloatArray =
        FloatArray((seconds * rate).toInt() * channels) { (level * sin(2 * PI * frequency * (it / channels) / rate)).toFloat() }

    @Test fun testEveryPresetHasTenBandsAndDoesWhatItSays() {
        assertEquals(EqualizerPreset.off, EqualizerPreset.entries.first())
        for (preset in EqualizerPreset.entries) {
            assertEquals(EqualizerPreset.frequencies.size, preset.gains.size, preset.title)
            assertTrue(preset.gains.maxOf { abs(it) } <= 6, preset.title)
        }
        fun gain(preset: EqualizerPreset, frequency: Double): Double =
            decibels(preset.filters(44_100.0).fold(1.0) { all, filter -> all * filter.response(frequency, 44_100.0) })
        assertTrue(gain(EqualizerPreset.bassBooster, 60.0) > 5)
        assertEquals(0.0, gain(EqualizerPreset.bassBooster, 8000.0), 0.3)
        assertTrue(gain(EqualizerPreset.bassReducer, 60.0) < -5)
        assertTrue(gain(EqualizerPreset.trebleBooster, 10_000.0) > 4)
        assertTrue(gain(EqualizerPreset.vocalBooster, 1000.0) - gain(EqualizerPreset.vocalBooster, 80.0) > 6)
        assertTrue(EqualizerPreset.off.filters(44_100.0).isEmpty())
        assertEquals(1.0, EqualizerPreset.off.headroom(44_100.0))
    }

    @Test fun testNoToneAtFullScaleGoesOverIt() {
        for (rate in listOf(8_000.0, 22_050.0, 44_100.0, 48_000.0, 96_000.0)) {
            for (preset in EqualizerPreset.entries) {
                val filters = preset.filters(rate)
                val headroom = preset.headroom(rate)
                var frequency = 25.0
                while (frequency < minOf(20_000.0, rate / 2)) {
                    val gain = filters.fold(headroom) { all, filter -> all * filter.response(frequency, rate) }
                    assertTrue(gain < 1.02, "${preset.title} $frequency Hz at $rate")
                    frequency += 37
                }
            }
        }
    }

    @Test fun testTheFiltersDoToSoundWhatTheirResponseSays() {
        for (frequency in listOf(64.0, 1000.0, 8000.0)) {
            val rate = 48_000.0
            val bank = FilterBank(EqualizerPreset.rock, rate = rate, channels = 1)
            val sound = tone(frequency, level = 0.5, seconds = 0.5)
            // In uneven pieces, as the system hands them over.
            var at = 0
            var piece = 1
            while (at < sound.size) {
                val count = minOf(piece, sound.size - at)
                bank.process(sound, count = count, channel = 0, start = at)
                at += count
                piece *= 3
            }
            // From its power, since at 8 kHz no sample need fall on the top of the wave.
            val peak = sqrt(sound.takeLast(9600).sumOf { it.toDouble() * it } / 9600 * 2)
            val told = EqualizerPreset.rock.filters(rate).fold(EqualizerPreset.rock.headroom(rate)) { all, filter -> all * filter.response(frequency, rate) }
            assertEquals(0.5 * told, peak, 0.004, "$frequency Hz")
        }
    }

    @Test fun testChannelsDoNotLeakIntoEachOther() {
        val bank = FilterBank(EqualizerPreset.dance, rate = 44_100.0, channels = 2)
        val sound = tone(200.0, seconds = 0.1, rate = 44_100.0, channels = 2)
        for (i in 1 until sound.size step 2) sound[i] = 0f
        for (channel in 0 until 2) bank.process(sound, count = sound.size / 2, channel = channel, stride = 2, start = channel)
        assertTrue((1 until sound.size step 2).all { sound[it] == 0f })
        assertTrue((0 until sound.size step 2).any { sound[it] != 0f })
    }

    @Test fun testThePresetIsChosenOnItsPageAndKept() {
        fun rows(state: NavigationState) = menuRows(state.page, emptyList(), CollectionKind.demo, state.settings)
        var state = NavigationState(
            surface = Surface.player,
            page = Page.SettingsGroup(SettingsGroup.sound, index = 0),
            collection = CollectionKind.demo,
            selectedTrackID = null,
            settings = PlayerSettings(equalizer = EqualizerPreset.jazz),
        )
        state = state.copy(page = Page.SettingsGroup(SettingsGroup.sound, index = rows(state).indexOfFirst { it.title == "EQ" }))
        assertEquals("Jazz", rows(state)[state.page.index].hint)
        state = reduce(state, NavCommand.Select, emptyList()).state
        // It opens on the one in use.
        assertEquals(Page.Equalizer(index = EqualizerPreset.jazz.ordinal), state.page)
        state = reduce(reduce(state, NavCommand.Wheel(-100), emptyList()).state, NavCommand.Wheel(2), emptyList()).state
        state = reduce(state, NavCommand.Select, emptyList()).state
        assertEquals(EqualizerPreset.bassBooster, state.settings.equalizer)
        assertEquals(Page.Equalizer(index = 2), state.page, "the page stays, to try another")
        assertEquals(listOf("Bass Booster"), rows(state).filter { it.hint == "✓" }.map { it.title })
        val kept = state.settings.copy(soundCheck = true)
        assertEquals(kept, storedJson.decodeFromString<PlayerSettings>(storedJson.encodeToString(PlayerSettings.serializer(), kept)))
        assertEquals(EqualizerPreset.off, storedJson.decodeFromString<PlayerSettings>("""{"equalizer":"from a later version"}""").equalizer)
    }

    // MARK: Loudness

    private fun loudness(sound: FloatArray, rate: Double = 48_000.0, channels: Int = 1): Double? {
        val meter = LoudnessMeter(rate = rate, channels = channels)
        // The meter changes what it is handed, and Swift hands it a copy.
        meter.add(sound.copyOf())
        return meter.loudness
    }

    @Test fun testLoudnessIsWhatTheStandardSays() {
        // BS.1770: a 997 Hz tone at full scale in one channel reads -3.01, and in two 0.
        for (rate in listOf(44_100.0, 48_000.0)) {
            assertEquals(-3.01, assertNotNull(loudness(tone(997.0, seconds = 3.0, rate = rate), rate = rate)), 0.05)
            assertEquals(0.0, assertNotNull(loudness(tone(997.0, seconds = 3.0, rate = rate, channels = 2), rate = rate, channels = 2)), 0.05)
        }
        // EBU Tech 3341, case 1: -23 dBFS in both channels reads -23.
        assertEquals(-23.0, assertNotNull(loudness(tone(1000.0, level = 10.0.pow(-23.0 / 20), seconds = 20.0, channels = 2), channels = 2)), 0.1)
    }

    @Test fun testQuietStretchesDoNotCount() {
        // EBU Tech 3341, case 3: 10 seconds at -36, 60 at -23, 10 at -36 read -23.
        val quiet = tone(1000.0, level = 10.0.pow(-36.0 / 20), seconds = 10.0, rate = 8000.0, channels = 2)
        val sound = quiet + tone(1000.0, level = 10.0.pow(-23.0 / 20), seconds = 60.0, rate = 8000.0, channels = 2) + quiet
        assertEquals(-23.0, assertNotNull(loudness(sound, rate = 8000.0, channels = 2)), 0.15)
        assertNull(loudness(FloatArray(48_000)))
        assertNull(loudness(tone(1000.0, seconds = 0.3)))
    }

    @Test fun testLoudSongsAreTurnedDownAndQuietOnesLeft() {
        assertEquals(10.0.pow(-0.5), LoudnessMeter.gain(loudness = -8.0), 0.001)
        assertEquals(1.0, LoudnessMeter.gain(loudness = -18.0))
        assertEquals(1.0, LoudnessMeter.gain(loudness = -30.0))
    }
}
