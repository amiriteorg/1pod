package app.onepod.core

import java.util.Locale
import java.util.UUID
import kotlinx.serialization.Required
import kotlinx.serialization.Serializable

// Ported from Native/OnePodCore/Sources/OnePodCore/Playlists.swift.

/**
 * A playlist the listener made. Its songs are kept by id, in the listener's order, and a song can
 * be in it more than once.
 */
@Serializable
data class UserPlaylist(
    val id: String,
    val name: String,
    /** Required when read back, as Swift's decoder requires it, although a new playlist starts empty. */
    @Required val items: List<String> = emptyList(),
) {
    val trackIDs: List<TrackID> get() = items.mapNotNull { TrackID.of(it) }
}

/**
 * The listener's own playlists and On-The-Go, the one that is made on the way by holding the
 * center on songs. Kept as a file of its own on the phone.
 *
 * A value, as in Swift: each change returns the new playlists, paired with what the change made
 * where the Swift method returns it.
 */
@Serializable
data class UserPlaylists(
    val onTheGo: List<String> = emptyList(),
    val lists: List<UserPlaylist> = emptyList(),
) {
    /** The playlists, A to Z. */
    val sorted: List<UserPlaylist> get() = sortedByName(lists) { it.name }

    val onTheGoIDs: List<TrackID> get() = onTheGo.mapNotNull { TrackID.of(it) }

    fun list(id: String): UserPlaylist? = lists.firstOrNull { it.id == id }

    fun addToOnTheGo(ids: List<TrackID>): UserPlaylists = copy(onTheGo = onTheGo + ids.map { it.rawValue })

    /** A new, empty playlist called "Playlist" and the first number no other one has. */
    fun create(id: String = newPlaylistID(), named: String? = null): Pair<UserPlaylists, UserPlaylist> {
        val playlist = UserPlaylist(id = id, name = named ?: freeName("Playlist"))
        return Pair(copy(lists = lists + playlist), playlist)
    }

    fun add(ids: List<TrackID>, playlist: String): UserPlaylists {
        val at = lists.indexOfFirst { it.id == playlist }
        if (at < 0) return this
        return changing(at) { it.copy(items = it.items + ids.map { id -> id.rawValue }) }
    }

    /** Takes out the song at a place in a playlist, or in On-The-Go when `playlist` is null. */
    fun remove(place: Int, playlist: String?): UserPlaylists {
        if (playlist == null) {
            if (place !in onTheGo.indices) return this
            return copy(onTheGo = onTheGo.filterIndexed { index, _ -> index != place })
        }
        val at = lists.indexOfFirst { it.id == playlist }
        if (at < 0 || place !in lists[at].items.indices) return this
        return changing(at) { it.copy(items = it.items.filterIndexed { index, _ -> index != place }) }
    }

    fun rename(playlist: String, name: String): UserPlaylists {
        val trimmed = name.trimmingWhitespacesAndNewlines()
        val at = lists.indexOfFirst { it.id == playlist }
        if (trimmed.isEmpty() || at < 0) return this
        return changing(at) { it.copy(name = CharacterView.of(trimmed).prefix(80)) }
    }

    fun delete(playlist: String): UserPlaylists = copy(lists = lists.filter { it.id != playlist })

    /** Keeps On-The-Go as a playlist of its own, "On-The-Go 1", "On-The-Go 2" and on, and empties it. */
    fun saveOnTheGo(id: String = newPlaylistID()): Pair<UserPlaylists, UserPlaylist?> {
        if (onTheGo.isEmpty()) return Pair(this, null)
        val playlist = UserPlaylist(id = id, name = freeName("On-The-Go"), items = onTheGo)
        return Pair(copy(onTheGo = emptyList(), lists = lists + playlist), playlist)
    }

    /** Songs that are gone from the phone are taken out of every playlist. */
    fun forget(ids: Set<TrackID>): UserPlaylists {
        val gone = ids.map { it.rawValue }.toSet()
        return copy(onTheGo = onTheGo.filter { it !in gone }, lists = lists.map { list -> list.copy(items = list.items.filter { it !in gone }) })
    }

    /** Puts one copy of a song in the place of another, for when the other is deleted. */
    fun replace(copies: Map<TrackID, TrackID>): UserPlaylists {
        val names = copies.entries.associate { (gone, kept) -> gone.rawValue to kept.rawValue }
        return copy(onTheGo = onTheGo.map { names[it] ?: it }, lists = lists.map { list -> list.copy(items = list.items.map { names[it] ?: it }) })
    }

    private fun changing(at: Int, change: (UserPlaylist) -> UserPlaylist): UserPlaylists =
        copy(lists = lists.mapIndexed { index, list -> if (index == at) change(list) else list })

    private fun freeName(stem: String): String {
        val taken = lists.map { it.name }.toSet()
        var number = 1
        while ("$stem $number" in taken) number += 1
        return "$stem $number"
    }
}

/** Swift's `UUID().uuidString`, which is in capitals. */
private fun newPlaylistID(): String = UUID.randomUUID().toString().uppercase(Locale.ROOT)
