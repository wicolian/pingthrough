import Foundation

/// Messages from the person's agents and machines: docs/phone-api.md. A server without the hub answers 404 to all of this.
struct Message: Decodable, Equatable, Identifiable {
    struct Button: Decodable, Equatable, Identifiable {
        let id, label, action: String
        var url: String?, value: String?
    }
    let id: String, event: String, time: Double, topic: String
    var message: String?, priority: Int?, title: String?, actions: [Button]?, click: String?, sequenceId: String?, expires: Double?
    var attachment: Something?, receipt: Something?

    var at: Date { Date(timeIntervalSince1970: time) }
    /// "nightly-backup" is a word for machines. A person reads "Nightly backup".
    var sender: String { Message.name(of: topic) }
    var headline: String { title?.isEmpty == false ? title! : message ?? "" }
    var rest: String { title?.isEmpty == false ? message ?? "" : "" }
    /// It rings until someone takes it.
    var isAlarm: Bool { event == "message" && priority == 5 && receipt?.closed == false && (expires.map { $0 > Date().timeIntervalSince1970 } ?? true) }

    static func name(of topic: String) -> String {
        if topic.contains(".") { return topic }
        let words = topic.replacingOccurrences(of: "[-_]+", with: " ", options: .regularExpression)
        return words.lowercased() == "github" ? "GitHub" : words.prefix(1).uppercased() + words.dropFirst()
    }

    /// Only that it is there matters, and for a receipt whether it is closed. The server may say it as a name or as an object.
    struct Something: Decodable, Equatable {
        var closed = false
        private enum Key: String, CodingKey { case acknowledged, expired, closed, cancelled }
        init(from decoder: Decoder) {
            guard let box = try? decoder.container(keyedBy: Key.self) else { return }
            closed = [.acknowledged, .expired, .closed, .cancelled].contains { key in (try? box.decode(Bool.self, forKey: key)) ?? (((try? box.decode(Int.self, forKey: key)) ?? 0) != 0) }
        }
    }
}

/// The newest state of every message, in memory only.
struct Feed: Equatable {
    private(set) var messages: [Message] = []
    /// To ask only for what is new.
    private(set) var last: String?
    /// While an alarm is open, ask again from there: another phone may have taken it, and that is a change to an old message.
    var since: String? { messages.filter(\.isAlarm).map(\.time).min().map { String(Int($0) - 1) } ?? last }

    /// A message with the same topic and sequence replaces the older one. "delete" and "clear" take it away.
    mutating func add(_ news: [Message]) {
        for m in news {
            last = m.id
            messages.removeAll { $0.id == m.id || ($0.topic == m.topic && ($0.sequenceId ?? $0.id) == (m.sequenceId ?? m.id)) }
            if m.event == "message" { messages.append(m) }
        }
        messages = Array(messages.sorted { $0.time > $1.time }.prefix(100))
    }
}

struct Topic: Codable, Equatable, Identifiable {
    enum Rule: String, CaseIterable { case always = "Always", daytime = "Daytime", silent = "Silent" }
    let topic: String
    var mute: Bool
    var quiet: [String]?
    var id: String { topic }
    var name: String { Message.name(of: topic) }
    var rule: Rule { mute ? .silent : quiet == nil ? .always : .daytime }

    /// The night on this phone. The server counts in UTC, so it gets the same hours in UTC.
    static func night(in zone: TimeZone = .current, at date: Date = Date()) -> [String] { ["22:00", "07:00"].map { shift($0, by: -zone.secondsFromGMT(for: date)) } }

    /// The quiet hours in the phone's own time, as two clock times.
    func quietHere(in zone: TimeZone = .current, at date: Date = Date()) -> [String]? { quiet?.map { Topic.shift($0, by: zone.secondsFromGMT(for: date)) } }

    mutating func follow(_ rule: Rule, night: [String] = Topic.night()) { mute = rule == .silent; quiet = rule == .daytime ? night : nil }

    private static func shift(_ clock: String, by seconds: Int) -> String {
        let part = clock.split(separator: ":").compactMap { Int($0) }
        guard part.count == 2 else { return clock }
        let minutes = ((part[0] * 60 + part[1] + seconds / 60) % 1440 + 1440) % 1440
        return String(format: "%02d:%02d", minutes / 60, minutes % 60)
    }
}

extension Server {
    private struct Batch: Decodable { let messages: [Message] }
    private struct Topics: Decodable { let topics: [Topic] }
    private struct Tap: Encodable { let id: String; var action: String? }
    private struct Fine: Decodable { let ok: Bool }

    func feed(since: String?) async throws -> [Message] { let b: Batch = try await call("feed?since=\(since?.addingPercentEncoding(withAllowedCharacters: .alphanumerics) ?? "all")"); return b.messages }
    func topics() async throws -> [Topic] { let t: Topics = try await call("topics"); return t.topics }
    func set(_ topic: Topic) async throws { let _: Fine = try await call("topics", Preference(topic)) }
    func read(_ id: String) async throws { let _: Fine = try await call("read", Tap(id: id)) }
    /// False when someone else took it, or it ended.
    func take(_ id: String) async throws -> Bool { do { let f: Fine = try await call("ack", Tap(id: id)); return f.ok } catch Problem.refused(409) { return false } }
    /// Only notes the tap on the server. It never calls the address behind a button.
    func tapped(_ button: String, of id: String) async throws { let _: Fine = try await call("act", Tap(id: id, action: button)) }

    private struct Preference: Encodable {
        let t: Topic
        init(_ t: Topic) { self.t = t }
        enum Key: String, CodingKey { case topic, mute, quiet }
        func encode(to encoder: Encoder) throws { var c = encoder.container(keyedBy: Key.self); try c.encode(t.topic, forKey: .topic); try c.encode(t.mute, forKey: .mute); try c.encode(t.quiet, forKey: .quiet) }      // null is a real answer here
    }

    /// Calls `news` for each event, until the connection ends. The content comes from `feed`, which also closes gaps.
    func listen(since: String?, news: () async -> Void) async throws {
        struct Event: Decodable { let event: String }
        if paused() { throw Problem.paused }
        var request = URLRequest(url: address("stream" + (since.map { "?since=" + ($0.addingPercentEncoding(withAllowedCharacters: .alphanumerics) ?? "") } ?? "")))
        request.timeoutInterval = 120
        let (lines, response) = try await session.bytes(for: request)
        guard (response as? HTTPURLResponse)?.statusCode == 200 else { throw Problem.refused((response as? HTTPURLResponse)?.statusCode ?? 0) }
        for try await line in lines.lines {
            if paused() { throw Problem.paused }
            if let e = try? JSONDecoder().decode(Event.self, from: Data(line.utf8)), ["message", "clear", "delete", "questions"].contains(e.event) { await news() }
        }
    }
}

/// A link that came in a message, checked before the person can open it: https, and not a machine in the private network.
enum Outside {
    static func url(_ text: String?) -> URL? {
        guard let text, let parts = URLComponents(string: text), parts.scheme?.lowercased() == "https", let host = parts.host?.lowercased(), parts.user == nil, parts.password == nil else { return nil }
        let numbers = host.allSatisfy { $0.isNumber || $0 == "." }, inside = [".local", ".localhost", ".internal", ".lan", ".home.arpa", ".ts.net"].contains { host.hasSuffix($0) }
        return numbers || inside || host.contains(":") || !host.contains(".") ? nil : parts.url
    }
}
