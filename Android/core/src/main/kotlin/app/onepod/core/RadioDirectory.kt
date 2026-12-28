package app.onepod.core

import java.util.Locale
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray

// Ported from Native/OnePodCore/Sources/OnePodCore/RadioDirectory.swift.
//
// Internet radio from Radio Browser, an open directory anyone can add a station to. A search
// sends what was typed and nothing else. This file builds addresses, reads replies and keeps the
// listener's own stations; the app's radio directory code sends the requests.

/** What the Radio pages list. */
@Serializable
sealed interface RadioList {
    @Serializable @SerialName("popular")
    data object Popular : RadioList

    /** The stations of one country, by its two letters. */
    @Serializable @SerialName("country")
    data class Country(val code: String) : RadioList

    @Serializable @SerialName("genre")
    data class Genre(val name: String) : RadioList

    val title: String
        get() = when (this) {
            Popular -> "Popular"
            is Country -> Locale("", code).getDisplayCountry(Locale.US).ifEmpty { code }
            is Genre -> name
        }

    companion object {
        /** Kinds of station to pick with the wheel, so nothing has to be typed. */
        val genres: List<String> = listOf(
            "Ambient", "Blues", "Classical", "Country", "Dance", "Electronic", "Folk", "Hip Hop", "Indie", "Jazz", "Latin", "Lounge",
            "Metal", "News", "Oldies", "Pop", "Reggae", "Rock", "Soul", "Sports", "Talk", "World",
        )
    }
}

private const val radioDirectory = "https://all.api.radio-browser.info/json"

/** Only stations that answered when last checked, over HTTPS, the most listened to first. */
private fun radioAddress(items: List<Pair<String, String>>, limit: Int): String? = serverAddress(
    radioDirectory,
    "stations/search",
    items + listOf("is_https" to "true", "hidebroken" to "true", "order" to "clickcount", "reverse" to "true", "limit" to limit.toString()),
)

fun radioListURL(list: RadioList, limit: Int = 60): String? = when (list) {
    RadioList.Popular -> radioAddress(emptyList(), limit)
    is RadioList.Country -> radioAddress(listOf("countrycode" to list.code.uppercase(Locale.ROOT)), limit)
    is RadioList.Genre -> radioAddress(listOf("tag" to swiftLowercased(list.name)), limit)
}

/** A search looks at the stations' names, and then at the kinds they say they are. */
fun radioSearchURLs(term: String, limit: Int = 40): List<String> {
    val words = trimmingWhitespacesAndNewlines(term)
    if (words.isEmpty()) return emptyList()
    return listOf("name" to words, "tag" to swiftLowercased(words)).mapNotNull { radioAddress(listOf(it), limit) }
}

/** Null when the answer cannot be read. A station listed twice, or without an HTTPS address, is left out. */
fun parseRadioStations(data: ByteArray): List<ServerStation>? {
    class Entry(val stationuuid: String?, val name: String?, val url: String?, val urlResolved: String?, val countrycode: String?)
    val entries = try {
        with(ReplyJSON) {
            (parse(data) as? JsonArray ?: return null).map { element ->
                val entry = element.asObject()
                Entry(
                    stationuuid = entry.optionalString("stationuuid"),
                    name = entry.optionalString("name"),
                    url = entry.optionalString("url"),
                    urlResolved = entry.optionalString("url_resolved"),
                    countrycode = entry.optionalString("countrycode"),
                )
            }
        }
    } catch (e: ReplyJSON.Mismatch) {
        return null
    }
    val seen = mutableSetOf<String>()
    return entries.mapNotNull { entry ->
        val address = listOfNotNull(entry.urlResolved, entry.url).map(::trimmingWhitespacesAndNewlines).firstOrNull { it.startsWith("https://", ignoreCase = true) }
        if (address == null || WebAddress.url(address)?.urlHost.isNullOrEmpty()) return@mapNotNull null
        val id = entry.stationuuid
        if (id.isNullOrEmpty()) return@mapNotNull null
        val name = (entry.name ?: "").map { if (it.isWhitespace()) ' ' else it }.joinToString("").split(' ').filter { it.isNotEmpty() }.joinToString(" ")
        if (name.isEmpty() || !seen.add(nameKey(swiftLowercased(name)))) return@mapNotNull null
        ServerStation(id = id, name = name, address = address, country = (entry.countrycode ?: "").uppercase(Locale.ROOT))
    }
}

/** The stations the listener saved, by name. Kept on the phone. A value: each change returns the new stations. */
@Serializable
data class SavedStations(val stations: List<ServerStation> = emptyList()) {
    fun holds(station: ServerStation): Boolean = stations.any { it.id == station.id || it.address == station.address }

    fun save(station: ServerStation): SavedStations {
        if (holds(station)) return this
        // A cover is on the server the station came from, not on every one.
        return SavedStations((stations + station.copy(cover = null)).sortedWith { a, b -> standardCompare(a.name, b.name) })
    }

    fun remove(station: ServerStation): SavedStations = SavedStations(stations.filterNot { it.id == station.id || it.address == station.address })
}
