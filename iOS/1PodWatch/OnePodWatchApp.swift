import SwiftUI

/// 1Pod on the Apple Watch: the player is the whole app, on black.
@main
struct OnePodWatchApp: App {
    @State private var player = ShufflePlayer()

    var body: some Scene {
        WindowGroup {
            ShuffleView(player: player)
        }
    }
}
