package app.onepod.player

import app.onepod.core.AutoDownload
import app.onepod.core.LatestEpisode
import app.onepod.core.ListenState
import app.onepod.core.Page
import app.onepod.core.PodcastEpisode
import app.onepod.core.PodcastRef
import app.onepod.core.Track
import app.onepod.core.episodesToFetch
import app.onepod.core.latestEpisodes
import app.onepod.core.sizeText
import app.onepod.core.storedBytes
import kotlinx.coroutines.delay

// Ported from iOS/1Pod/PodcastPages.swift. There is no Apple Watch row.

// MARK: Podcasts

internal fun AppModel.podcastRows(): List<PageRow> {
    val rows = mutableListOf(PageRow("Search", "›") { open(Page.PodcastSearch(index = 0)) })
    if (podcasts.shows.isNotEmpty()) rows.add(PageRow("Latest Episodes", "›") { openLatest() })
    podcasts.shows.mapTo(rows) { show ->
        val new = unheardEpisodes(show.feed)
        PageRow(
            LCDRow(title = show.title, hint = if (new > 0) "$new new" else "›", thumb = LCDRow.Thumb.Image(podcasts.cover(show.feed))),
            press = { openShow(show.ref) },
            hold = { open(Page.PodcastMenu(show.ref, index = 0)) },
        )
    }
    rows.add(PageRow("Add by address", "+") { askForLink(LinkAdder.Kind.podcast) })
    return rows
}

/** The episodes of every show that are part heard or new, in one list. */
private val AppModel.latest: List<LatestEpisode>
    get() = latestEpisodes(podcasts.shows.map { it.ref to (podcasts.episodes[it.feed] ?: emptyList()) }, now = System.currentTimeMillis()) { episode ->
        if (episode.id in podcasts.heard) return@latestEpisodes ListenState.Played to 0L
        val kept = ownedTrack(episode) ?: return@latestEpisodes null
        resumePoints.state(kept.id) to (resumePoints.points[kept.id.rawValue]?.updatedMillis ?: 0L)
    }

internal val AppModel.latestOnPhone: List<Track> get() = latest.mapNotNull { ownedTrack(it.episode) }

private fun AppModel.openLatest() {
    podcasts.refreshAll()
    openWhenReady(Page.LatestEpisodes(index = 0)) { podcasts.loading.isEmpty() }
}

internal fun AppModel.latestRows(): List<PageRow> {
    val found = latest
    if (found.isEmpty()) return listOf(PageRow(if (podcasts.loading.isEmpty()) "Nothing new" else "Loading episodes…"))
    val onPhone = found.mapNotNull { ownedTrack(it.episode) }
    return found.map { entry ->
        PageRow(
            episodeRow(entry.episode).copy(thumb = LCDRow.Thumb.Image(podcasts.cover(entry.show.feed))),
            press = { play(entry.episode, entry.show, onPhone) },
            hold = { holdEpisode(entry.episode, entry.show) },
        )
    }
}

internal fun AppModel.showRows(show: PodcastRef): List<PageRow> {
    // The way to all that can be done with the show, for those who never hold the center.
    val menu = { open(Page.PodcastMenu(show, index = 0)) }
    val art = LCDRow.Thumb.Image(podcasts.cover(show.feed))
    val rows = mutableListOf(
        if (podcasts.isSubscribed(show)) {
            PageRow(LCDRow(title = "Subscribed", hint = "›", thumb = art), press = menu, hold = menu)
        } else {
            PageRow(LCDRow(title = "Subscribe", hint = "+", thumb = art), press = { toggleSubscription(show) }, hold = menu)
        },
    )
    val list = podcasts.episodes[show.feed] ?: emptyList()
    if (show.feed in podcasts.locked) {
        rows.add(PageRow("Sign in to this podcast", "›") { askForLink(LinkAdder.Kind.privatePodcast, address = show.feed) })
    } else if (list.isEmpty()) {
        rows.add(PageRow(if (show.feed in podcasts.failed) "Could not load. Press to retry." else "Loading episodes…") { podcasts.refresh(show, force = true) })
    }
    list.mapTo(rows) { episode ->
        PageRow(episodeRow(episode), press = { play(episode, show, episodeTracks(show.feed)) }, hold = { holdEpisode(episode, show) })
    }
    return rows
}

private fun AppModel.episodeRow(episode: PodcastEpisode): LCDRow {
    podcasts.progress[episode.id]?.let { fraction ->
        return LCDRow(title = episode.title, hint = "${(fraction * 100).toInt()}%", progress = fraction)
    }
    if (podcasts.isWaiting(episode)) return LCDRow(title = episode.title, hint = "Waiting")
    ownedTrack(episode)?.let { return LCDRow(title = episode.title, hint = listenHint(it.id)) }
    return LCDRow(title = episode.title, hint = if (episode.id in podcasts.heard) "✓" else episodeHint(episode))
}

/** Unsubscribing leaves the episodes on the phone, and says so. */
private fun AppModel.toggleSubscription(show: PodcastRef) {
    podcasts.toggleSubscription(show)
    val kept = downloads(of = show.feed).size
    if (!podcasts.isSubscribed(show) && kept > 0) {
        notice = if (kept == 1) "Unsubscribed. 1 episode stays on this phone." else "Unsubscribed. $kept episodes stay on this phone."
    }
}

/** Held on an episode: one on the phone has a song's menu, and any other a short one of its own. */
private fun AppModel.holdEpisode(episode: PodcastEpisode, show: PodcastRef) {
    val track = ownedTrack(episode)
    if (track != null) {
        heldTracks = listOf(track)
        open(Page.SongMenu(track.id, index = 0))
    } else {
        open(Page.EpisodeMenu(show, episode.id, index = 0))
    }
}

internal fun AppModel.episodeMenuRows(id: String, show: PodcastRef): List<PageRow> {
    val episode = podcasts.episodes[show.feed]?.firstOrNull { it.id == id } ?: return listOf(PageRow("This episode is gone"))
    if (podcasts.isComing(episode)) {
        return listOf(
            PageRow("Cancel Download") {
                podcasts.cancel(episode)
                if (playWhenDownloaded == episode.id) playWhenDownloaded = null
                leaveMenu()
            },
        )
    }
    val heard = id in podcasts.heard
    return listOf(
        PageRow("Download", "↓") {
            if (canAddToLibrary()) {
                podcasts.download(episode, from = show)
                leaveMenu()
            }
        },
        PageRow(if (heard) "Mark as Unplayed" else "Mark as Played") {
            podcasts.mark(listOf(episode), heard = !heard)
            leaveMenu()
        },
    )
}

/** The first row of a subscribed show, or the center held on a show under Podcasts. */
internal fun AppModel.showMenuRows(show: PodcastRef): List<PageRow> {
    val kept = downloads(of = show.feed)
    val rows = mutableListOf(
        PageRow("Mark All as Played") {
            markAllPlayed(show)
            leaveMenu()
        },
        PageRow(if (podcasts.isSubscribed(show)) "Unsubscribe" else "Subscribe") {
            toggleSubscription(show)
            leaveMenu()
        },
    )
    if (kept.isNotEmpty()) {
        val name = if (kept.size == 1) "1 episode" else "${kept.size} episodes"
        rows.add(
            PageRow(if (kept.size == 1) "Delete 1 Episode" else "Delete ${kept.size} Episodes", sizeText(storedBytes(kept))) {
                askToDelete(AppModel.Deletion.Named(kept, name))
            },
        )
    }
    if (podcasts.shows.any { it.feed == show.feed }) {
        rows.add(PageRow("Remove Podcast", "›") { askToDelete(AppModel.Deletion.Show(show)) })
    }
    return rows
}

private fun AppModel.markAllPlayed(show: PodcastRef) {
    val now = System.currentTimeMillis()
    val kept = episodeTracks(show.feed)
    val ids = kept.map { it.id }.toSet()
    letGo { it.id in ids }
    for (track in kept) resumePoints = resumePoints.mark(track.id, played = true, atMillis = now)
    podcasts.mark((podcasts.episodes[show.feed] ?: emptyList()).filter { ownedTrack(it) == null }, heard = true)
    saveResumePoints()
    notice = "Marked all as played"
}

// MARK: By itself

/**
 * Reads the feeds again and fetches what is new, when Settings says so. Asked for when the app
 * is opened or comes back.
 */
internal fun AppModel.freshenPodcasts() {
    tidyHeard()
    if (navigation.settings.autoDownload != AutoDownload.off) podcasts.refreshAll()
}

/** Auto-download was changed. A press goes on to the next setting, so what it stops at counts. */
internal fun AppModel.autoDownloadChanged() {
    autoDownloadSoon?.cancel()
    autoDownloadSoon = task {
        delay(2_000)
        if (navigation.settings.autoDownload == AutoDownload.off) {
            podcasts.cancelUnasked()
            return@task
        }
        for (show in podcasts.subscriptions) fetchNew(show.ref)
        podcasts.refreshAll()
    }
}

/** A show's feed was read: its newest episodes are fetched, if that is on. */
internal fun AppModel.fetchNew(of: PodcastRef) {
    val keep = navigation.settings.autoDownload
    if (keep == AutoDownload.off || !libraryOpened || !podcasts.isSubscribed(of)) return
    val list = podcasts.episodes[of.feed] ?: emptyList()
    val here = list.filter { ownedTrack(it) != null || podcasts.isComing(it) }.map { it.id }.toSet()
    for (episode in episodesToFetch(list, keep, onPhone = here, letGo = podcasts.letGo + podcasts.heard)) {
        podcasts.download(episode, from = of, asked = false)
    }
}

/**
 * Takes episodes heard to their end off the phone, when Settings says so. The one the player is
 * on stays until something else is played.
 */
internal fun AppModel.tidyHeard() {
    if (!navigation.settings.removeHeard) return
    val heard = owned.filter { podcasts.holds(it.id) && it.id != playback.track?.id && resumePoints.state(it.id) == ListenState.Played }
    if (heard.isNotEmpty()) deleteFromPhone(heard, copies = false, quietly = true)
}
