import OnePodCore
import SwiftUI

extension AppModel {
    // MARK: Podcasts

    func podcastRows() -> [PageRow] {
        var rows = [PageRow("Search", "›") { [weak self] in self?.open(.podcastSearch(index: 0)) }]
        if !podcasts.shows.isEmpty { rows.append(PageRow("Latest Episodes", "›") { [weak self] in self?.openLatest() }) }
        rows += podcasts.shows.map { show in
            let new = unheardEpisodes(of: show.feed)
            return PageRow(
                LCDRow(title: show.title, hint: new > 0 ? "\(new) new" : "›", thumb: .image(podcasts.cover(for: show.feed))),
                press: { [weak self] in self?.openShow(show.ref) },
                hold: { [weak self] in self?.open(.podcastMenu(show.ref, index: 0)) }
            )
        }
        rows.append(PageRow("Add by address", "+") { [weak self] in self?.askForLink(.podcast) })
        return rows
    }

    /// The episodes of every show that are part heard or new, in one list.
    private var latest: [LatestEpisode] {
        latestEpisodes(podcasts.shows.map { ($0.ref, podcasts.episodes[$0.feed] ?? []) }, now: .now) { episode in
            if podcasts.heard.contains(episode.id) { return (.played, 0) }
            guard let kept = ownedTrack(for: episode) else { return nil }
            return (resumePoints.state(kept.id), resumePoints.points[kept.id.rawValue]?.updatedMillis ?? 0)
        }
    }

    var latestOnPhone: [Track] { latest.compactMap { ownedTrack(for: $0.episode) } }

    private func openLatest() {
        podcasts.refreshAll()
        openWhenReady(.latestEpisodes(index: 0)) { self.podcasts.loading.isEmpty }
    }

    func latestRows() -> [PageRow] {
        let found = latest
        guard !found.isEmpty else { return [PageRow(podcasts.loading.isEmpty ? "Nothing new" : "Loading episodes…")] }
        let onPhone = found.compactMap { ownedTrack(for: $0.episode) }
        return found.map { entry in
            var row = episodeRow(entry.episode)
            row.thumb = .image(podcasts.cover(for: entry.show.feed))
            return PageRow(row, press: { [weak self] in
                self?.play(entry.episode, from: entry.show, in: onPhone)
            }, hold: { [weak self] in
                self?.holdEpisode(entry.episode, of: entry.show)
            })
        }
    }

    func showRows(_ show: PodcastRef) -> [PageRow] {
        let subscribed = podcasts.isSubscribed(show)
        // The way to all that can be done with the show, for those who never hold the center.
        let menu: () -> Void = { [weak self] in self?.open(.podcastMenu(show, index: 0)) }
        let art = LCDRow.Thumb.image(podcasts.cover(for: show.feed))
        var rows = [
            subscribed ? PageRow(LCDRow(title: "Subscribed", hint: "›", thumb: art), press: menu, hold: menu)
                : PageRow(LCDRow(title: "Subscribe", hint: "+", thumb: art), press: { [weak self] in self?.toggleSubscription(show) }, hold: menu),
        ]
        let list = podcasts.episodes[show.feed] ?? []
        if podcasts.locked.contains(show.feed) {
            rows.append(PageRow("Sign in to this podcast", "›") { [weak self] in self?.askForLink(.privatePodcast, address: show.feed) })
        } else if list.isEmpty {
            rows.append(PageRow(podcasts.failed.contains(show.feed) ? "Could not load. Press to retry." : "Loading episodes…") { [weak self] in
                self?.podcasts.refresh(show, force: true)
            })
        }
        rows += list.map { episode in
            PageRow(episodeRow(episode), press: { [weak self] in
                self?.play(episode, from: show, in: self?.episodeTracks(of: show.feed) ?? [])
            }, hold: { [weak self] in
                self?.holdEpisode(episode, of: show)
            })
        }
        return rows
    }

    private func episodeRow(_ episode: PodcastEpisode) -> LCDRow {
        if let fraction = podcasts.progress[episode.id] {
            return LCDRow(title: episode.title, hint: "\(Int(fraction * 100))%", progress: fraction)
        }
        if podcasts.isWaiting(episode) { return LCDRow(title: episode.title, hint: "Waiting") }
        if let kept = ownedTrack(for: episode) { return LCDRow(title: episode.title, hint: listenHint(kept.id)) }
        return LCDRow(title: episode.title, hint: podcasts.heard.contains(episode.id) ? "✓" : episodeHint(episode))
    }

    /// Unsubscribing leaves the episodes on the phone, and says so.
    private func toggleSubscription(_ show: PodcastRef) {
        podcasts.toggleSubscription(show)
        let kept = episodeTracks(of: show.feed).count
        if !podcasts.isSubscribed(show), kept > 0 {
            notice = kept == 1 ? "Unsubscribed. 1 episode stays on this iPhone." : "Unsubscribed. \(kept) episodes stay on this iPhone."
        }
    }

    /// Held on an episode: one on the phone has a song's menu, and any other a short one of its own.
    private func holdEpisode(_ episode: PodcastEpisode, of show: PodcastRef) {
        if let track = ownedTrack(for: episode) {
            heldTracks = [track]
            open(.songMenu(track.id, index: 0))
        } else {
            open(.episodeMenu(show, episode.id, index: 0))
        }
    }

    func episodeMenuRows(_ id: String, of show: PodcastRef) -> [PageRow] {
        guard let episode = podcasts.episodes[show.feed]?.first(where: { $0.id == id }) else { return [PageRow("This episode is gone")] }
        if podcasts.isComing(episode) {
            return [PageRow("Cancel Download") { [weak self] in
                self?.podcasts.cancel(episode)
                if self?.playWhenDownloaded == episode.id { self?.playWhenDownloaded = nil }
                self?.leaveMenu()
            }]
        }
        let heard = podcasts.heard.contains(id)
        return [
            PageRow("Download", "↓") { [weak self] in
                guard let self, self.canAddToLibrary() else { return }
                self.podcasts.download(episode, from: show)
                self.leaveMenu()
            },
            PageRow(heard ? "Mark as Unplayed" : "Mark as Played") { [weak self] in
                self?.podcasts.mark([episode], heard: !heard)
                self?.leaveMenu()
            },
        ]
    }

    /// The first row of a subscribed show, or the center held on a show under Podcasts.
    func showMenuRows(_ show: PodcastRef) -> [PageRow] {
        let kept = episodeTracks(of: show.feed)
        var rows = [
            PageRow("Mark All as Played") { [weak self] in
                self?.markAllPlayed(show)
                self?.leaveMenu()
            },
            PageRow(podcasts.isSubscribed(show) ? "Unsubscribe" : "Subscribe") { [weak self] in
                self?.toggleSubscription(show)
                self?.leaveMenu()
            },
        ]
        if !kept.isEmpty {
            rows.append(PageRow(watchRow(.podcast(show.feed)), press: { [weak self] in self?.toggleWatch(.podcast(show.feed)) }))
            rows.append(PageRow(kept.count == 1 ? "Delete 1 Episode" : "Delete \(kept.count) Episodes", sizeText(storedBytes(kept))) { [weak self] in
                self?.askToDelete(.named(kept, kept.count == 1 ? "1 episode" : "\(kept.count) episodes"))
            })
        }
        if podcasts.shows.contains(where: { $0.feed == show.feed }) {
            rows.append(PageRow("Remove Podcast", "›") { [weak self] in self?.askToDelete(.show(show)) })
        }
        return rows
    }

    private func markAllPlayed(_ show: PodcastRef) {
        let now = Int64(Date.now.timeIntervalSince1970 * 1000)
        let list = podcasts.episodes[show.feed] ?? []
        let kept = episodeTracks(of: show.feed)
        letGo { track in kept.contains { $0.id == track.id } }
        for track in kept { resumePoints.mark(track.id, played: true, atMillis: now) }
        podcasts.mark(list.filter { ownedTrack(for: $0) == nil }, heard: true)
        saveResumePoints()
        notice = "Marked all as played"
    }

    // MARK: By itself

    /// Reads the feeds again and fetches what is new, when Settings says so. Asked for when the app
    /// is opened or comes back.
    func freshenPodcasts() {
        tidyHeard()
        if navigation.settings.autoDownload != .off { podcasts.refreshAll() }
    }

    /// Auto-download was changed. A press goes on to the next setting, so what it stops at counts.
    func autoDownloadChanged() {
        autoDownloadSoon?.cancel()
        autoDownloadSoon = Task { [weak self] in
            try? await Task.sleep(for: .seconds(2))
            guard !Task.isCancelled, let self else { return }
            guard self.navigation.settings.autoDownload != .off else { return self.podcasts.cancelUnasked() }
            for show in self.podcasts.subscriptions { self.fetchNew(of: show.ref) }
            self.podcasts.refreshAll()
        }
    }

    /// A show's feed was read: its newest episodes are fetched, if that is on.
    func fetchNew(of show: PodcastRef) {
        guard navigation.settings.autoDownload != .off, libraryOpened, podcasts.isSubscribed(show) else { return }
        let list = podcasts.episodes[show.feed] ?? []
        let here = Set(list.filter { ownedTrack(for: $0) != nil || podcasts.isComing($0) }.map(\.id))
        for episode in episodesToFetch(list, keep: navigation.settings.autoDownload, onPhone: here, letGo: podcasts.letGo.union(podcasts.heard)) {
            podcasts.download(episode, from: show, asked: false)
        }
    }

    /// Takes episodes heard to their end off the phone, when Settings says so. The one the player
    /// is on stays until something else is played.
    func tidyHeard() {
        guard navigation.settings.removeHeard else { return }
        let heard = owned.filter { podcasts.holds($0.id) && $0.id != playback.track?.id && resumePoints.state($0.id) == .played }
        if !heard.isEmpty { deleteFromPhone(heard, copies: false, quietly: true) }
    }
}
