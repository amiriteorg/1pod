import Foundation

/// What the iPhone and the Apple Watch player say to each other through WatchConnectivity,
/// which goes straight between the two over Bluetooth or Wi-Fi. Both apps build this file.
///
/// - The phone's application context names every file the watch should hold (`wanted`), the
///   lists they make up, each with its name and its files in order (`lists`, each a dictionary
///   of `title` and `ids`), and the color of the player (`finish`).
/// - Each file goes on its own, with its track in the file's metadata (`id`, `track`).
/// - The watch's application context names the files it holds (`holding`).
/// - With nothing of its own, the watch sends the pad's presses to the phone as messages
///   (`command`), and the phone answers with what it is playing (`title`, `artist`, `playing`).
enum WatchProtocol {
    static let wanted = "wanted"
    static let lists = "lists"
    static let ids = "ids"
    static let finish = "finish"
    static let id = "id"
    static let track = "track"
    static let holding = "holding"
    static let command = "command"
    static let title = "title"
    static let artist = "artist"
    static let playing = "playing"

    /// The presses the phone acts on.
    enum Command: String {
        case toggle
        case next
        case previous
        /// Asks only what is playing, for the button that says it.
        case ask
    }
}
