import Foundation

/// The only code here that uses the network, and it talks only to the paired link. See docs/protocol.md.
struct Server {
    enum Problem: Error { case paused, unreachable, removed, refused(Int) }

    let link: Link
    /// Every request passes here first, so "Paused. Nothing leaves this phone." is true for the whole app.
    var paused: () -> Bool = { Phone.paused }
    var session = Server.session

    static let session: URLSession = {
        let c = URLSessionConfiguration.ephemeral
        c.timeoutIntervalForRequest = 10
        c.urlCache = nil; c.httpCookieStorage = nil
        c.httpAdditionalHeaders = ["User-Agent": "pingthrough-ios"]
        return URLSession(configuration: c, delegate: StayHere(), delegateQueue: nil)
    }()

    /// A redirect would take the secret link to another host.
    private final class StayHere: NSObject, URLSessionTaskDelegate {
        func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse, newRequest request: URLRequest) async -> URLRequest? { nil }
    }

    func address(_ path: String) -> URL { path.isEmpty ? link.url : URL(string: link.url.absoluteString + "/" + path)! }

    func call<Answer: Decodable>(_ path: String = "", _ body: (any Encodable)? = nil) async throws -> Answer {
        if paused() { throw Problem.paused }
        var request = URLRequest(url: address(path))
        if let body {
            request.httpMethod = "POST"
            request.setValue("application/json", forHTTPHeaderField: "Content-Type")
            request.httpBody = try JSONEncoder().encode(body)
        }
        guard let (data, response) = try? await session.data(for: request), let status = (response as? HTTPURLResponse)?.statusCode else { throw Problem.unreachable }
        if status == 403 { throw Problem.removed }
        let decoder = JSONDecoder(); decoder.keyDecodingStrategy = .convertFromSnakeCase
        guard status == 200, let answer = try? decoder.decode(Answer.self, from: data) else { throw Problem.refused(status) }
        return answer
    }

    // MARK: Is it there, and what came last

    struct Check: Decodable { let ok: Bool; let device: String; let last: Last? }
    struct Last: Decodable, Equatable { let result: Outcome; let secondsAgo: Double }
    func check() async throws -> Check { try await call() }

    // MARK: Messages

    /// What became of a message. The first five are the server's own words.
    enum Outcome: String, Codable { case kept, duplicate, heldBack = "held-back", noCode = "no-code", empty, failed, paused }
    private struct Message: Encodable { let app, sender, text: String }
    private struct Taken: Decodable { let result: Outcome }
    func send(_ text: String, from sender: String, app: String = "Messages") async throws -> Outcome {
        let taken: Taken = try await call("", Message(app: app, sender: String(sender.prefix(200)), text: String(text.prefix(8000))))
        return taken.result
    }

    // MARK: Questions and notices

    struct Question: Decodable, Equatable, Identifiable { let id, text, from: String; let choices: [String]; let wait, secondsLeft: Double }
    struct Ended: Decodable, Equatable, Identifiable { let id, text, from: String; let answer, choice: String?; let by: String; let secondsAgo: Double }
    struct Now: Decodable { var device = ""; var questions: [Question] = []; var recent: [Ended] = [] }
    func now() async throws -> Now { try await call("now") }

    enum Answer: Equatable { case yes, no, choice(String) }
    private struct Reply: Encodable { let id, answer: String; let choice: String? }
    private struct Done: Decodable { let ok: Bool }
    /// False when it came too late: out of time, answered already, or the agent has gone.
    func answer(_ id: String, _ answer: Answer) async throws -> Bool {
        let reply = switch answer {
        case .yes: Reply(id: id, answer: "yes", choice: nil)
        case .no: Reply(id: id, answer: "no", choice: nil)
        case .choice(let text): Reply(id: id, answer: "choice", choice: text)
        }
        do { let done: Done = try await call("answer", reply); return done.ok }
        catch Problem.refused(409) { return false }
    }

    // MARK: Authenticator accounts

    private struct Accounts: Encodable { let uris: [String] }
    private struct Added: Decodable { let accounts: [String: String] }
    /// The name of each account, and what happened to it.
    func add(accounts uris: [String]) async throws -> [String: String] {
        var all: [String: String] = [:]
        for start in stride(from: 0, to: uris.count, by: 50) {      // the server takes 50 at a time
            let added: Added = try await call("accounts", Accounts(uris: Array(uris[start..<min(start + 50, uris.count)])))
            all.merge(added.accounts) { $1 }
        }
        return all
    }
}
