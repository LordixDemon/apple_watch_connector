import SwiftUI
import WatchConnectivity

/// Minimal watchOS SwiftUI demo exercising all core WatchConnectivity channels:
/// - sendMessage (with reply handler)
/// - updateApplicationContext
/// - transferUserInfo
/// - transferFile
final class DemoWatchSessionModel: NSObject, ObservableObject, WCSessionDelegate {
    @Published var reachable = false
    @Published var lastReceived = "Waiting for companion…"
    @Published var lastReply = "—"

    override init() {
        super.init()
        if WCSession.isSupported() {
            let session = WCSession.default
            session.delegate = self
            session.activate()
        }
    }

    func sendPingMessage() {
        let session = WCSession.default
        guard session.activationState == .activated else { return }
        session.sendMessage(
            ["op": "ping", "sentAt": Date().timeIntervalSince1970],
            replyHandler: { [weak self] reply in
                DispatchQueue.main.async {
                    self?.lastReply = "\(reply)"
                }
            },
            errorHandler: { [weak self] error in
                DispatchQueue.main.async {
                    self?.lastReply = "Error: \(error.localizedDescription)"
                }
            }
        )
    }

    func pushApplicationContext() {
        do {
            try WCSession.default.updateApplicationContext([
                "watchState": "active",
                "updatedAt": Int(Date().timeIntervalSince1970)
            ])
        } catch {
            DispatchQueue.main.async {
                self.lastReply = "Context error: \(error.localizedDescription)"
            }
        }
    }

    func sendUserInfo() {
        WCSession.default.transferUserInfo([
            "kind": "workoutSummary",
            "calories": 320
        ])
    }

    func sendSampleFile() {
        let tmp = FileManager.default.temporaryDirectory
            .appendingPathComponent("watch-note.txt")
        let body = "Hello from Apple Watch at \(Date())\n"
        do {
            try body.data(using: .utf8)?.write(to: tmp, options: .atomic)
            WCSession.default.transferFile(tmp, metadata: ["source": "watchOS"])
        } catch {
            DispatchQueue.main.async {
                self.lastReply = "File error: \(error.localizedDescription)"
            }
        }
    }

    // MARK: - WCSessionDelegate

    func session(
        _ session: WCSession,
        activationDidCompleteWith activationState: WCSessionActivationState,
        error: Error?
    ) {
        DispatchQueue.main.async {
            self.reachable = session.isReachable
            if let error {
                self.lastReceived = "Activation error: \(error.localizedDescription)"
            }
        }
    }

    func sessionReachabilityDidChange(_ session: WCSession) {
        DispatchQueue.main.async {
            self.reachable = session.isReachable
        }
    }

    func session(
        _ session: WCSession,
        didReceiveMessage message: [String: Any],
        replyHandler: @escaping ([String: Any]) -> Void
    ) {
        DispatchQueue.main.async {
            self.lastReceived = "Message: \(message)"
        }
        replyHandler(["ack": true, "echo": message["greeting"] ?? "ok"])
    }

    func session(
        _ session: WCSession,
        didReceiveApplicationContext applicationContext: [String: Any]
    ) {
        DispatchQueue.main.async {
            self.lastReceived = "Context: \(applicationContext)"
        }
    }

    func session(
        _ session: WCSession,
        didReceiveUserInfo userInfo: [String: Any] = [:]
    ) {
        DispatchQueue.main.async {
            self.lastReceived = "UserInfo: \(userInfo)"
        }
    }

    func session(_ session: WCSession, didReceive file: WCSessionFile) {
        let text = (try? String(contentsOf: file.fileURL, encoding: .utf8)) ?? "<binary>"
        DispatchQueue.main.async {
            self.lastReceived = "File (\(file.fileURL.lastPathComponent)): \(text)"
        }
    }
}

struct ContentView: View {
    @StateObject private var model = DemoWatchSessionModel()

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 8) {
                HStack {
                    Circle()
                        .fill(model.reachable ? Color.green : Color.orange)
                        .frame(width: 8, height: 8)
                    Text(model.reachable ? "Companion Reachable" : "Offline")
                        .font(.caption2)
                }

                Button("Send Message") { model.sendPingMessage() }
                Button("Update Context") { model.pushApplicationContext() }
                Button("Transfer UserInfo") { model.sendUserInfo() }
                Button("Transfer File") { model.sendSampleFile() }

                Divider()
                Text("Last RX:").font(.caption2).foregroundStyle(.secondary)
                Text(model.lastReceived).font(.footnote)
                Text("Last Reply:").font(.caption2).foregroundStyle(.secondary)
                Text(model.lastReply).font(.footnote)
            }
            .padding(.horizontal, 6)
        }
    }
}
