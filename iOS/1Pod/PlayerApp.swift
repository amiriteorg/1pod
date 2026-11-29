import SwiftUI
import UIKit
import WebKit
import AVFAudio
import UniformTypeIdentifiers

@main
struct PlayerApp: App {
    var body: some Scene {
        WindowGroup {
            PlayerSurface()
                .ignoresSafeArea()
                .preferredColorScheme(.light)
        }
    }
}

struct PlayerSurface: UIViewRepresentable {
    final class Bridge: NSObject, WKScriptMessageHandler, WKNavigationDelegate, UIDocumentPickerDelegate {
        private weak var importView: WKWebView?
        private var busy = false

        @MainActor private func pickAlbum(in web: WKWebView) {
            guard !busy, let root = web.window?.rootViewController else { return }
            busy = true
            importView = web
            var presenter = root
            while let next = presenter.presentedViewController { presenter = next }
            let picker = UIDocumentPickerViewController(forOpeningContentTypes: [.folder])
            picker.delegate = self
            presenter.present(picker, animated: true)
        }

        func documentPickerWasCancelled(_ controller: UIDocumentPickerViewController) { busy = false }

        @MainActor func documentPicker(_ controller: UIDocumentPickerViewController, didPickDocumentsAt urls: [URL]) {
            guard let folder = urls.first, let web = importView else { busy = false; return }
            Task { @MainActor in
                defer { busy = false }
                let access = folder.startAccessingSecurityScopedResource()
                defer { if access { folder.stopAccessingSecurityScopedResource() } }
                func call(_ script: String, _ values: [String: Any] = [:]) async throws -> Any? {
                    try await web.callAsyncJavaScript(script, arguments: values, in: nil, contentWorld: .page)
                }
                var failed = 0, imported = 0, duplicates = 0, temporary = 0
                _ = try? await call("providerImport.status(msg)", ["msg":"Reading album folder…"])
                do {
                    let listing = try await Task.detached { () throws -> ([URL], Int) in
                        let keys: [URLResourceKey] = [.isRegularFileKey,.isSymbolicLinkKey]
                        var unreadable = 0
                        guard let scan = FileManager.default.enumerator(at: folder, includingPropertiesForKeys: keys, options: [.skipsHiddenFiles,.skipsPackageDescendants], errorHandler: { _,_ in unreadable += 1; return true }) else { throw CocoaError(.fileReadUnknown) }
                        var files = [URL]()
                        let formats = Set(["flac","mp3","m4a","mp4a","wav","aiff","aif","aac","ogg","opus"])
                        for case let url as URL in scan {
                            guard let values = try? url.resourceValues(forKeys: Set(keys)) else { unreadable += 1; continue }
                            if values.isSymbolicLink == true { scan.skipDescendants(); continue }
                            if values.isRegularFile == true && formats.contains(url.pathExtension.lowercased()) { files.append(url) }
                        }
                        return (files.sorted { $0.path < $1.path }, unreadable)
                    }.value
                    failed += listing.1
                    for (index,url) in listing.0.enumerated() {
                        do {
                            _ = try await call("providerImport.status(msg)", ["msg":"Reading \(index+1) of \(listing.0.count) · \(url.lastPathComponent)"])
                            let copy = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
                            defer { try? FileManager.default.removeItem(at: copy) }
                            let modified = try await Task.detached { () throws -> Double in
                                var coordination: NSError?, copyError: Error?
                                var stamp = 0.0
                                NSFileCoordinator().coordinate(readingItemAt: url, options: [], error: &coordination) { readable in
                                    do {
                                        stamp = ((try? readable.resourceValues(forKeys: [.contentModificationDateKey]))?.contentModificationDate?.timeIntervalSince1970 ?? 0)*1000
                                        try FileManager.default.copyItem(at: readable, to: copy)
                                    } catch { copyError = error }
                                }
                                if let error = coordination { throw error }
                                if let error = copyError { throw error }
                                return stamp
                            }.value
                            let handle = try FileHandle(forReadingFrom: copy)
                            defer { try? handle.close() }
                            _ = try await call("providerImport.begin()")
                            while let bytes = try handle.read(upToCount: 384*1024), !bytes.isEmpty {
                                _ = try await call("providerImport.append(chunk)", ["chunk":bytes.base64EncodedString()])
                            }
                            let path = ([folder.lastPathComponent] + Array(url.pathComponents.dropFirst(folder.pathComponents.count))).joined(separator:"/")
                            let summary = try await call("return await providerImport.finish(path, modified)", ["path":path,"modified":modified]) as? String ?? ""
                            if summary.contains("already") { duplicates += 1 } else { imported += 1 }
                            if summary.contains("session only") { temporary += 1 }
                        } catch { failed += 1 }
                    }
                    _ = try? await call("providerImport.status(msg)", ["msg":"\(imported) added · \(duplicates) already indexed · \(failed) unreadable · \(temporary) session only"])
                } catch {
                    _ = try? await call("providerImport.status(msg)", ["msg":"Could not read this folder. Check the Files location and try again."])
                }
            }
        }

        private let press = UIImpactFeedbackGenerator(style: .medium)
        private let selection = UISelectionFeedbackGenerator()

        func userContentController(_ controller: WKUserContentController, didReceive message: WKScriptMessage) {
            guard message.frameInfo.isMainFrame,
                  message.frameInfo.request.url?.isFileURL == true,
                  let event = message.body as? String else { return }
            switch event {
            case "folder":
                if let web = message.webView { pickAlbum(in: web) }
            case "press":
                press.impactOccurred(intensity: 0.72)
                press.prepare()
            case "tick":
                selection.selectionChanged()
                selection.prepare()
            case "audio":
                let session = AVAudioSession.sharedInstance()
                do {
                    try session.setCategory(.playback, mode: .default)
                    try session.setActive(true)
                } catch {
                    // WebKit can still attempt playback using its current audio session.
                }
            default:
                break
            }
        }

        func webView(_ webView: WKWebView, decidePolicyFor navigationAction: WKNavigationAction,
                     decisionHandler: @escaping (WKNavigationActionPolicy) -> Void) {
            guard navigationAction.targetFrame?.isMainFrame == true else {
                decisionHandler(.cancel)
                return
            }
            decisionHandler(navigationAction.request.url?.isFileURL == true ? .allow : .cancel)
        }
    }

    func makeCoordinator() -> Bridge { Bridge() }

    func makeUIView(context: Context) -> WKWebView {
        let config = WKWebViewConfiguration()
        config.allowsInlineMediaPlayback = true
        config.websiteDataStore = .default()
        config.userContentController.add(context.coordinator, name: "1Pod")
        let view = WKWebView(frame: .zero, configuration: config)
        view.navigationDelegate = context.coordinator
        view.scrollView.contentInsetAdjustmentBehavior = .never
        view.scrollView.bounces = false
        view.isOpaque = false
        view.backgroundColor = UIColor(white: 0.93, alpha: 1)
        if let entry = Bundle.main.url(forResource: "1Pod-Player", withExtension: "html") {
            view.loadFileURL(entry, allowingReadAccessTo: entry.deletingLastPathComponent())
        }
        return view
    }

    func updateUIView(_ uiView: WKWebView, context: Context) {}

    static func dismantleUIView(_ uiView: WKWebView, coordinator: Bridge) {
        uiView.configuration.userContentController.removeScriptMessageHandler(forName: "1Pod")
        uiView.navigationDelegate = nil
    }
}
