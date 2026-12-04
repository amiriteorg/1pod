package app.onepod.core

// Ported from Native/OnePodCore/Sources/OnePodCore/Recent.swift.

/**
 * The last few things used, kept whatever else happens, the least recently used going first
 * when there are too many. A cache that lets things go under pressure is fine for what nobody
 * looks at, but what is on screen must stay: let go, it is made again, and its arrival draws the
 * screen again, which can ask for the next thing let go, and so on without end.
 *
 * One owner's private cache, so a class that changes in place where Swift's struct has mutating
 * methods. It is not safe to use from two threads at once.
 */
class RecentItems<Value : Any>(capacity: Int) {
    val capacity: Int = maxOf(1, capacity)
    private val values = HashMap<String, Value>()
    private val order = ArrayList<String>()

    val count: Int get() = values.size

    /** The value, which becomes the most recently used. */
    fun value(key: String): Value? {
        val value = values[key] ?: return null
        touch(key)
        return value
    }

    fun set(value: Value, key: String) {
        values[key] = value
        touch(key)
        while (order.size > capacity) {
            values.remove(order.removeAt(0))
        }
    }

    fun remove(key: String) {
        values.remove(key)
        order.removeAll { it == key }
    }

    fun removeAll() {
        values.clear()
        order.clear()
    }

    private fun touch(key: String) {
        val at = order.lastIndexOf(key)
        if (at >= 0) order.removeAt(at)
        order.add(key)
    }
}
