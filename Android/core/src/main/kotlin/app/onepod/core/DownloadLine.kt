package app.onepod.core

// Ported from Native/OnePodCore/Sources/OnePodCore/DownloadLine.swift.

/**
 * Downloads the listener asked for, in the order they were asked for. So many run at once, its
 * `lanes`, and the rest wait their turn: Keep on this phone and Add this folder run one at a
 * time, podcast episodes a few. Each is known by a key, the album, playlist, folder or episode it
 * brings in, and asking again for one that is in the line adds nothing.
 *
 * Each download gets a ticket of its own when it joins, and hands it back with `finish` when it
 * ends. A download stopped by signing out then cannot move on a line that was emptied, and
 * perhaps filled again, since. The line is held in memory only: it does not outlive the app.
 *
 * A value, as in Swift: each change returns the new line, paired with what the change made where
 * the Swift method returns it.
 */
class DownloadLine<Job> private constructor(
    val lanes: Int,
    val running: List<Entry<Job>>,
    val waiting: List<Entry<Job>>,
    private val tickets: Int,
) {
    constructor(lanes: Int = 1) : this(maxOf(1, lanes), emptyList(), emptyList(), 0)

    /** How far a running download has got: the item it is on, and how many there are. */
    data class Count(val done: Int, val total: Int)

    data class Entry<Job>(
        val key: String,
        val ticket: Int,
        val job: Job,
        /** Null until it has counted what it brings in. */
        val count: Count? = null,
    )

    /** What asking for a download did. */
    sealed interface Joined<out Job> {
        /** It runs now: start it. */
        data class Started<Job>(val entry: Entry<Job>) : Joined<Job>

        /** It waits for the ones ahead of it. */
        data object Waiting : Joined<Nothing>

        /** It was in the line already, running or waiting, and nothing was added. */
        data class Already(val running: Boolean) : Joined<Nothing>
    }

    /** What taking a download out of the line did: the one to stop, if it ran, and the ones to start. */
    data class Left<Job>(val stopped: Entry<Job>?, val started: List<Entry<Job>>)

    val isEmpty: Boolean get() = running.isEmpty() && waiting.isEmpty()

    fun contains(key: String): Boolean = isRunning(key) || isWaiting(key)

    fun isRunning(key: String): Boolean = running.any { it.key == key }

    fun isWaiting(key: String): Boolean = waiting.any { it.key == key }

    /** Puts a download at the end of the line, or starts it when a lane is free. */
    fun add(key: String, job: Job): Pair<DownloadLine<Job>, Joined<Job>> {
        if (isRunning(key)) return Pair(this, Joined.Already(running = true))
        if (isWaiting(key)) return Pair(this, Joined.Already(running = false))
        val entry = Entry(key = key, ticket = tickets + 1, job = job)
        if (running.size >= lanes) return Pair(DownloadLine(lanes, running, waiting + entry, tickets + 1), Joined.Waiting)
        return Pair(DownloadLine(lanes, running + entry, waiting, tickets + 1), Joined.Started(entry))
    }

    /** How far a running download has got. A ticket that is not running is passed over. */
    fun count(ticket: Int, done: Int, of: Int): DownloadLine<Job> {
        val at = running.indexOfFirst { it.ticket == ticket }
        if (at < 0) return this
        val counted = running.toMutableList().also { it[at] = it[at].copy(count = Count(done = done, total = of)) }
        return DownloadLine(lanes, counted, waiting, tickets)
    }

    /**
     * A running download ended: done, failed or stopped. Hands back the ones that run in its
     * place, first come first, to be started. A ticket that is not running changes nothing.
     */
    fun finish(ticket: Int): Pair<DownloadLine<Job>, List<Entry<Job>>> {
        val at = running.indexOfFirst { it.ticket == ticket }
        if (at < 0) return Pair(this, emptyList())
        val nowRunning = running.toMutableList().also { it.removeAt(at) }
        val stillWaiting = waiting.toMutableList()
        val started = mutableListOf<Entry<Job>>()
        while (nowRunning.size < lanes && stillWaiting.isNotEmpty()) {
            val next = stillWaiting.removeAt(0)
            nowRunning += next
            started += next
        }
        return Pair(DownloadLine(lanes, nowRunning, stillWaiting, tickets), started)
    }

    /**
     * Takes one download out of the line, as cancelling it does. Hands back the one that was running
     * under that key, to be stopped, and those that run in its place, to be started.
     */
    fun leave(key: String): Pair<DownloadLine<Job>, Left<Job>> {
        val entry = running.firstOrNull { it.key == key }
        if (entry != null) {
            val (line, started) = finish(entry.ticket)
            return Pair(line, Left(stopped = entry, started = started))
        }
        return Pair(DownloadLine(lanes, running, waiting.filter { it.key != key }, tickets), Left(stopped = null, started = emptyList()))
    }

    /** Empties the line, as signing out does. Hands back the ones that were running, to be stopped. */
    fun clear(): Pair<DownloadLine<Job>, List<Entry<Job>>> =
        Pair(DownloadLine(lanes, emptyList(), emptyList(), tickets), running)

    /**
     * What the row of a download shows: how far it has got while it runs ("3 of 12", or "…"
     * before it has counted), "Waiting" until its turn, and null when it is not in the line.
     */
    fun hint(key: String): String? {
        val entry = running.firstOrNull { it.key == key }
        if (entry != null) return entry.count?.let { "${it.done} of ${it.total}" } ?: "…"
        return if (isWaiting(key)) "Waiting" else null
    }
}
