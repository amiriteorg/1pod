import Foundation

/// Downloads the listener asked for, in the order they were asked for. So many run at once, its
/// `lanes`, and the rest wait their turn: Keep on this iPhone and Add this folder run one at a
/// time, podcast episodes a few. Each is known by a key, the album, playlist, folder or episode it
/// brings in, and asking again for one that is in the line adds nothing.
///
/// Each download gets a ticket of its own when it joins, and hands it back with `finish` when it
/// ends. A download stopped by signing out then cannot move on a line that was emptied, and
/// perhaps filled again, since. The line is held in memory only: it does not outlive the app.
public struct DownloadLine<Job: Sendable>: Sendable {
    /// How far a running download has got: the item it is on, and how many there are.
    public struct Count: Equatable, Sendable {
        public var done: Int
        public var total: Int
    }

    public struct Entry: Sendable {
        public let key: String
        public let ticket: Int
        public let job: Job
        /// Nil until it has counted what it brings in.
        public fileprivate(set) var count: Count?
    }

    /// What asking for a download did.
    public enum Joined: Sendable {
        /// It runs now: start it.
        case started(Entry)
        /// It waits for the ones ahead of it.
        case waiting
        /// It was in the line already, running or waiting, and nothing was added.
        case already(running: Bool)
    }

    public let lanes: Int
    public private(set) var running: [Entry] = []
    public private(set) var waiting: [Entry] = []
    private var tickets = 0

    public init(lanes: Int = 1) {
        self.lanes = max(1, lanes)
    }

    public var isEmpty: Bool { running.isEmpty && waiting.isEmpty }

    public func contains(_ key: String) -> Bool { isRunning(key) || isWaiting(key) }

    public func isRunning(_ key: String) -> Bool { running.contains { $0.key == key } }

    public func isWaiting(_ key: String) -> Bool { waiting.contains { $0.key == key } }

    /// Puts a download at the end of the line, or starts it when a lane is free.
    public mutating func add(_ key: String, _ job: Job) -> Joined {
        if isRunning(key) { return .already(running: true) }
        if isWaiting(key) { return .already(running: false) }
        tickets += 1
        let entry = Entry(key: key, ticket: tickets, job: job, count: nil)
        guard running.count < lanes else {
            waiting.append(entry)
            return .waiting
        }
        running.append(entry)
        return .started(entry)
    }

    /// How far a running download has got. A ticket that is not running is passed over.
    public mutating func count(_ ticket: Int, done: Int, of total: Int) {
        guard let at = running.firstIndex(where: { $0.ticket == ticket }) else { return }
        running[at].count = Count(done: done, total: total)
    }

    /// A running download ended: done, failed or stopped. Hands back the ones that run in its
    /// place, first come first, to be started. A ticket that is not running changes nothing.
    public mutating func finish(_ ticket: Int) -> [Entry] {
        guard let at = running.firstIndex(where: { $0.ticket == ticket }) else { return [] }
        running.remove(at: at)
        var started: [Entry] = []
        while running.count < lanes, !waiting.isEmpty {
            let next = waiting.removeFirst()
            running.append(next)
            started.append(next)
        }
        return started
    }

    /// Takes one download out of the line, as cancelling it does. Hands back the one that was running
    /// under that key, to be stopped, and those that run in its place, to be started.
    public mutating func leave(_ key: String) -> (stopped: Entry?, started: [Entry]) {
        if let entry = running.first(where: { $0.key == key }) { return (entry, finish(entry.ticket)) }
        waiting.removeAll { $0.key == key }
        return (nil, [])
    }

    /// Empties the line, as signing out does. Hands back the ones that were running, to be stopped.
    @discardableResult
    public mutating func clear() -> [Entry] {
        let stopped = running
        running = []
        waiting = []
        return stopped
    }

    /// What the row of a download shows: how far it has got while it runs ("3 of 12", or "…"
    /// before it has counted), "Waiting" until its turn, and nil when it is not in the line.
    public func hint(_ key: String) -> String? {
        if let entry = running.first(where: { $0.key == key }) {
            return entry.count.map { "\($0.done) of \($0.total)" } ?? "…"
        }
        return isWaiting(key) ? "Waiting" : nil
    }
}
