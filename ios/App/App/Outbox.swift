import Foundation

/// One line of the list on the home screen. There is no place for the message on purpose.
struct Entry: Codable, Equatable, Identifiable {
    enum Kind: String, Codable { case text, test, accounts }
    var id = UUID()
    var at = Date()
    let kind: Kind
    let result: Server.Outcome
    var count = 0
}

enum History {
    static func all(_ defaults: UserDefaults = .standard) -> [Entry] {
        defaults.data(forKey: "history").flatMap { try? JSONDecoder().decode([Entry].self, from: $0) } ?? []
    }
    static func add(_ entry: Entry, _ defaults: UserDefaults = .standard) {
        defaults.set(try? JSONEncoder().encode(Array(([entry] + all(defaults)).prefix(20))), forKey: "history")
    }
    static func clear() { for key in ["history", "read", "arrived", "daytime", "imported", "hushed"] { UserDefaults.standard.removeObject(forKey: key) } }
}

/// Every text from Shortcuts goes through here.
enum Outbox {
    static func send(_ text: String, from sender: String, through server: Server) async throws -> Server.Outcome {
        do {
            let result = try await server.send(text, from: sender)
            History.add(Entry(kind: .text, result: result))
            return result
        } catch Server.Problem.paused {
            History.add(Entry(kind: .text, result: .paused))
            return .paused
        } catch {
            History.add(Entry(kind: .text, result: .failed))
            throw error
        }
    }
}
