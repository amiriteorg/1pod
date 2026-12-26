package app.onepod.core

import kotlin.math.abs
import kotlin.math.sign
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

// Ported from Native/OnePodCore/Tests/OnePodCoreTests/WheelSpinTests.swift.

/** Long lists under a fast wheel. */
class WheelSpinTests {
    private data class Turned(val rows: Int, val end: Double)

    /** Turns the wheel one step at a time at a pace, and says how far the list moved. */
    private fun turn(spin: WheelSpin, steps: Int, perSecond: Double, count: Int, from: Double): Turned {
        var now = from
        var rows = 0
        repeat(abs(steps)) {
            now += 1 / perSecond
            rows += spin.rows(steps.sign, count = count, at = now)
        }
        return Turned(rows, now)
    }

    @Test fun testASlowTurnMovesOneRowAStepInAnyList() {
        val spin = WheelSpin()
        assertEquals(96, turn(spin, steps = 96, perSecond = 8.0, count = 10_000, from = 0.0).rows)
        assertEquals(1, spin.stride)
    }

    @Test fun testAShortListIsNeverRushed() {
        val spin = WheelSpin()
        assertEquals(200, turn(spin, steps = 200, perSecond = 40.0, count = WheelSpin.longList, from = 0.0).rows)
    }

    @Test fun testAFastTurnCrossesALongList() {
        for ((count, turns) in listOf(500 to 8, 5_000 to 10, 40_000 to 45)) {
            val spin = WheelSpin()
            var now = 0.0
            var row = 0
            var steps = 0
            while (row < count) {
                now += 1.0 / 30
                row += spin.rows(1, count = count, at = now)
                steps += 1
            }
            assertTrue(steps <= turns * WheelGesture.stops, "$count rows")
        }
    }

    @Test fun testTheFirstFastTurnStaysClose() {
        // A flick through the next screen or two must not throw the list.
        val spin = WheelSpin()
        assertTrue(turn(spin, steps = 12, perSecond = 30.0, count = 5_000, from = 0.0).rows < 20)
    }

    @Test fun testSlowingDownPutsTheListBackInHand() {
        val spin = WheelSpin()
        val fast = turn(spin, steps = 120, perSecond = 30.0, count = 5_000, from = 0.0)
        assertTrue(spin.stride > 10)
        // Four slow steps later a step is a row again.
        val slow = turn(spin, steps = 8, perSecond = 5.0, count = 5_000, from = fast.end)
        assertEquals(1, spin.stride)
        assertEquals(3, turn(spin, steps = 3, perSecond = 5.0, count = 5_000, from = slow.end).rows)
    }

    @Test fun testTurningBackAndRestingStartAfresh() {
        // Swift copies one turned wheel. Here each is turned the same way.
        val back = WheelSpin()
        val fast = turn(back, steps = 120, perSecond = 30.0, count = 5_000, from = 0.0)
        assertEquals(-1, back.rows(-1, count = 5_000, at = fast.end + 0.03))
        val rested = WheelSpin()
        assertEquals(fast, turn(rested, steps = 120, perSecond = 30.0, count = 5_000, from = 0.0))
        assertEquals(1, rested.rows(1, count = 5_000, at = fast.end + 1))
        // The clock standing still, as when several steps arrive at once, breaks nothing.
        assertEquals(0, rested.rows(0, count = 5_000, at = fast.end + 1))
        assertTrue(rested.rows(2, count = 5_000, at = fast.end + 1) > 0)
    }

    @Test fun testTheLetterIsTheOneTheListIsSortedBy() {
        assertEquals(listOf("B", "E", "B", "#", "#", "#", "A", "A", "東"), listOf("The Beatles", "Émilie", "björk", "2Pac", "...And Justice", "  ", "A", "Ärzte", "東京").map(::indexLetter))
    }
}
