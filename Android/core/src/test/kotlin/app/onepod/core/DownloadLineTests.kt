package app.onepod.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

// Ported from Native/OnePodCore/Tests/OnePodCoreTests/DownloadLineTests.swift.

class DownloadLineTests {
    private fun <Job> keys(entries: List<DownloadLine.Entry<Job>>): List<String> = entries.map { it.key }

    @Test fun testOneRunsAtATimeAndTheRestWaitInTheOrderPicked() {
        var line = DownloadLine<String>()
        assertTrue(line.isEmpty)
        val (afterFirst, joined) = line.add("album/1", "Blue")
        line = afterFirst
        val first = assertIs<DownloadLine.Joined.Started<String>>(joined, "the first starts at once").entry
        assertEquals("album/1", first.key)
        assertEquals("Blue", first.job)
        line.add("playlist/7", "Road").let { (next, second) ->
            assertIs<DownloadLine.Joined.Waiting>(second, "the second waits")
            line = next
        }
        line.add("album/2", "Green").let { (next, third) ->
            assertIs<DownloadLine.Joined.Waiting>(third, "the third waits")
            line = next
        }
        assertEquals(listOf("album/1"), keys(line.running))
        assertEquals(listOf("playlist/7", "album/2"), keys(line.waiting))

        // Each row says where it stands, and one not in the line says nothing.
        assertEquals("…", line.hint("album/1"))
        line = line.count(first.ticket, done = 3, of = 12)
        assertEquals("3 of 12", line.hint("album/1"))
        assertEquals("Waiting", line.hint("playlist/7"))
        assertEquals("Waiting", line.hint("album/2"))
        assertNull(line.hint("album/3"))

        // The first ends, and the next in line runs.
        val (afterOne, next) = line.finish(first.ticket)
        line = afterOne
        assertEquals(listOf("playlist/7"), keys(next))
        assertEquals("Road", next.firstOrNull()?.job)
        assertEquals(listOf("playlist/7"), keys(line.running))
        assertEquals("…", line.hint("playlist/7"), "a new one has not counted yet")
        assertNull(line.hint("album/1"))
        val (afterTwo, last) = line.finish(next.single().ticket)
        line = afterTwo
        assertEquals(listOf("album/2"), keys(last))
        val (afterAll, none) = line.finish(last.single().ticket)
        line = afterAll
        assertEquals(0, none.size)
        assertTrue(line.isEmpty)
    }

    @Test fun testPickingOneAlreadyInTheLineAddsNothing() {
        var line = DownloadLine<Int>()
        line = line.add("Music/Live", 1).first
        line = line.add("Music/Demos", 2).first
        val (same, running) = line.add("Music/Live", 3)
        assertEquals(DownloadLine.Joined.Already(running = true), running, "the running one is in line")
        val (still, waiting) = same.add("Music/Demos", 4)
        assertEquals(DownloadLine.Joined.Already(running = false), waiting, "the waiting one is in line")
        line = still
        assertEquals(listOf("Music/Live"), keys(line.running))
        assertEquals(listOf("Music/Demos"), keys(line.waiting))
        assertEquals(2, line.waiting.firstOrNull()?.job, "the first pick stands")
        assertTrue(line.contains("Music/Live"))
        assertTrue(line.isRunning("Music/Live"))
        assertTrue(line.isWaiting("Music/Demos"))
        assertFalse(line.contains("Music"))
    }

    @Test fun testSeveralLanesRunTogetherAndAFreedLaneTakesTheNext() {
        var line = DownloadLine<String>(lanes = 3)
        val started = mutableListOf<DownloadLine.Entry<String>>()
        for (episode in listOf("e1", "e2", "e3", "e4", "e5")) {
            val (next, joined) = line.add(episode, episode)
            line = next
            if (joined is DownloadLine.Joined.Started) started += joined.entry
        }
        assertEquals(listOf("e1", "e2", "e3"), keys(started))
        assertEquals(listOf("e4", "e5"), keys(line.waiting))
        // The second one ends first. The first waiting takes its lane.
        line.finish(started[1].ticket).let { (next, freed) ->
            assertEquals(listOf("e4"), keys(freed))
            line = next
        }
        assertEquals(listOf("e1", "e3", "e4"), keys(line.running))
        assertEquals("Waiting", line.hint("e5"))
        line.finish(started[0].ticket).let { (next, freed) ->
            assertEquals(listOf("e5"), keys(freed))
            line = next
        }
        line.finish(started[2].ticket).let { (next, freed) ->
            assertEquals(0, freed.size)
            line = next
        }
        assertEquals(listOf("e4", "e5"), keys(line.running))
        // A line of no lanes would never run anything, so it has one.
        assertEquals(1, DownloadLine<String>(lanes = 0).lanes)
    }

    @Test fun testSigningOutEmptiesTheLineAndTheStoppedOneCannotMoveItOn() {
        var line = DownloadLine<String>()
        val (withOne, joined) = line.add("album/1", "Blue")
        val stopped = assertIs<DownloadLine.Joined.Started<String>>(joined).entry
        line = withOne.add("album/2", "Green").first
        val (emptied, halted) = line.clear()
        line = emptied
        assertEquals(listOf("album/1"), keys(halted), "the running one is handed back, to be stopped")
        assertTrue(line.isEmpty)
        assertNull(line.hint("album/2"))

        // Signed in again, the same album is picked before the stopped one has wound down.
        val (refilled, joinedAgain) = line.add("album/1", "Blue")
        val again = assertIs<DownloadLine.Joined.Started<String>>(joinedAgain, "an empty line starts it at once").entry
        assertNotEquals(stopped.ticket, again.ticket)
        line = refilled.add("album/3", "Red").first
        // The stopped one ends late. It neither counts nor moves the line on.
        line = line.count(stopped.ticket, done = 9, of = 10)
        val (unmoved, none) = line.finish(stopped.ticket)
        line = unmoved
        assertEquals(0, none.size)
        assertEquals(listOf("album/1"), keys(line.running))
        assertEquals("…", line.hint("album/1"))
        assertEquals("Waiting", line.hint("album/3"))
    }

    @Test fun testCancellingOneTakesItOutAndTheNextRuns() {
        var line = DownloadLine<String>(lanes = 2)
        for (name in listOf("a", "b", "c", "d")) line = line.add(name, name).first
        val (without, waited) = line.leave("d")
        assertNull(waited.stopped, "one that waits has nothing to stop")
        assertFalse(without.contains("d"))
        val (next, left) = without.leave("a")
        assertEquals("a", left.stopped?.key)
        assertEquals(listOf("c"), keys(left.started))
        assertEquals(listOf("b", "c"), keys(next.running))
        assertTrue(next.leave("nothing").second.started.isEmpty())
        // Both lanes are taken, so it waits; it can be asked for again.
        val (again, joined) = next.add("a", "a")
        assertEquals(DownloadLine.Joined.Waiting, joined)
        assertTrue(again.isWaiting("a"))
    }
}
