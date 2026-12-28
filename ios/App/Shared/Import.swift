import Foundation
import Observation

/// From pictures to accounts on the server. The app and the Share sheet both use it.
@MainActor @Observable final class Import {
    enum State: Equatable {
        case ready, reading, sending(Int), done, stopped(Trouble)
        var stage: Int { switch self { case .ready: 0; case .reading: 1; case .sending: 2; case .done: 3; case .stopped: 4 } }
    }
    enum Trouble: Equatable { case noCode, notAccounts, paused, unreachable, removed, oldServer, noServer }
    struct Account: Identifiable, Equatable { let name: String; let result: String; var id: String { name } }

    private(set) var state = State.ready
    private(set) var accounts: [Account] = []
    private(set) var parts = Parts()
    /// Pictures without a code that could be read.
    private(set) var missed = 0
    /// Photos the person picked, so that the app can offer to delete them.
    var photos: [String] = []
    /// Only until the server has them, so that "Try again" works.
    @ObservationIgnored private var waiting: [AccountCode] = []

    /// The capsule travels at least once through the tube, so that the person sees it go.
    var pace = Duration.seconds(1.1)
    var server: () -> Server? = { Phone.link.map { Server(link: $0) } }
    var here: Int { accounts.filter { $0.result == "added" || $0.result == "already here" }.count }

    func read(_ pictures: [Data]) async {
        guard !pictures.isEmpty else { return }
        state = .reading
        let found = await Task.detached(priority: .userInitiated) { pictures.map(QRCode.read) }.value
        await take(found.flatMap { $0 }, missed: found.filter(\.isEmpty).count)
    }

    func take(_ texts: [String], missed: Int = 0) async {
        self.missed = missed
        let codes = texts.compactMap(AccountCode.init)
        guard !codes.isEmpty else { state = .stopped(texts.isEmpty ? .noCode : .notAccounts); return }
        waiting += codes.filter { !waiting.contains($0) }
        await send()
    }

    func send() async {
        guard !waiting.isEmpty else { return }
        guard let server = server() else { state = .stopped(.noServer); return }
        state = .sending(waiting.reduce(0) { $0 + $1.accounts })
        do {
            let start = ContinuousClock.now
            let results = try await server.add(accounts: waiting.map(\.uri))
            try? await Task.sleep(until: start + pace)
            let order = results.keys.sorted { $0.localizedStandardCompare($1) == .orderedAscending }
            accounts.removeAll { results[$0.name] != nil }
            accounts = order.map { Account(name: $0, result: results[$0]!) } + accounts
            waiting.forEach { parts.add($0) }
            waiting = []; state = .done
        } catch {
            switch error {
            case Server.Problem.paused: state = .stopped(.paused)
            case Server.Problem.removed: waiting = []; state = .stopped(.removed)
            case Server.Problem.refused(400): waiting = []; state = .stopped(.notAccounts)
            case Server.Problem.refused(404): waiting = []; state = .stopped(.oldServer)
            default: state = .stopped(.unreachable)
            }
        }
    }

    func again() { waiting = []; state = accounts.isEmpty ? .ready : .done }
}
