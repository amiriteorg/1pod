package app.onepod.core

import kotlinx.serialization.Required
import kotlinx.serialization.Serializable
import kotlin.math.abs

// Ported from Native/OnePodCore/Sources/OnePodCore/Resume.swift.

/**
 * Where the listener is in one podcast episode, and whether it has been heard. Every key is
 * required when it is read back, as Swift's decoder requires them; only the constructor has
 * defaults.
 */
@Serializable
data class ResumePoint(
    @Required val position: Double = 0.0,
    @Required val duration: Double = 0.0,
    @Required val played: Boolean = false,
    @Required val updatedMillis: Long = 0,
) {
    companion object {
        /** As Swift's init does: a position or length that is negative or not finite counts as 0. */
        fun of(position: Double = 0.0, duration: Double = 0.0, played: Boolean = false, updatedMillis: Long = 0) = ResumePoint(
            position = if (position.isFinite()) swiftMax(0.0, position) else 0.0,
            duration = if (duration.isFinite()) swiftMax(0.0, duration) else 0.0,
            played = played,
            updatedMillis = updatedMillis,
        )
    }
}

/** How an episode stands for the listener. */
sealed interface ListenState {
    data object Unplayed : ListenState

    data class InProgress(val left: Double) : ListenState

    data object Played : ListenState
}

/**
 * Places in episodes, kept on the phone, so an episode goes on where it was left and its row
 * says whether it is new, part heard, or heard. A value: each change returns the new places.
 */
@Serializable
data class ResumePoints(val points: Map<String, ResumePoint> = emptyMap()) {
    /** Where playback is now. Being there does not make an episode played; only reaching its end does. */
    fun note(id: TrackID, position: Double, duration: Double, atMillis: Long): ResumePoints {
        if (!position.isFinite() || !(position >= 0)) return this
        val before = points[id.rawValue]
        var point = (before ?: ResumePoint()).copy(position = position)
        if (duration.isFinite() && duration > 0) point = point.copy(duration = duration)
        // One that has not moved was heard when it was heard, however late it is noted again.
        if (before == null || abs(before.position - position) >= 0.5) point = point.copy(updatedMillis = atMillis)
        // Listening again to one that was heard makes it part heard once more. One that stays loaded
        // at its end has not been started again.
        val atEnd = point.duration > 0 && position >= point.duration - tail
        if (point.played && position >= lead && !atEnd) point = point.copy(played = false)
        return copy(points = points + (id.rawValue to point))
    }

    /** The episode played to its end. */
    fun finished(id: TrackID, atMillis: Long): ResumePoints = mark(id, played = true, atMillis = atMillis)

    fun mark(id: TrackID, played: Boolean, atMillis: Long): ResumePoints {
        val point = (points[id.rawValue] ?: ResumePoint()).copy(played = played, position = 0.0, updatedMillis = atMillis)
        return copy(points = points + (id.rawValue to point))
    }

    /** Where to start the episode, or null to start at the beginning. */
    fun resume(id: TrackID): Double? {
        val point = points[id.rawValue] ?: return null
        if (point.played || !(point.position >= lead)) return null
        if (point.duration > 0 && point.position >= point.duration - tail) return null
        return point.position
    }

    fun state(id: TrackID): ListenState {
        val point = points[id.rawValue] ?: return ListenState.Unplayed
        if (point.played) return ListenState.Played
        if (resume(id) != null) return ListenState.InProgress(left = swiftMax(0.0, point.duration - point.position))
        return ListenState.Unplayed
    }

    fun forget(ids: Set<TrackID>): ResumePoints = copy(points = points - ids.map { it.rawValue }.toSet())

    companion object {
        /** Too little to come back to: the first seconds, or the last, which are credits and goodbyes. */
        internal const val lead: Double = 10.0
        internal const val tail: Double = 15.0
    }
}
