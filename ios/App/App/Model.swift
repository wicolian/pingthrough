import Foundation
import Observation

/// What is true now. `refresh()` is the one thing that brings news from the server:
/// if this app ever gets push, a push only has to call it. Nothing else would change.
@MainActor @Observable final class Model {
    enum Reach { case asking, yes, no, removed }
    enum Page: Hashable { case texts, steps, accounts, more, lockScreen, topics }

    private(set) var link = Phone.link
    private(set) var paused = Phone.paused
    private(set) var reach = Reach.asking
    private(set) var now = Server.Now()
    /// Messages of the hub. A server without it answers 404, and then the app shows only what there is.
    private(set) var feed = Feed()
    private(set) var hub = false
    private(set) var topics: [Topic] = []
    private(set) var last: (result: Server.Outcome, at: Date)?
    private(set) var history = History.all()
    /// The person's texts really come through: seen once, from Shortcuts or from an older shortcut.
    private(set) var textsArrive = UserDefaults.standard.bool(forKey: "arrived")
    /// The question or notice on the screen. A new one never takes its place under a thumb.
    private(set) var card: Card?
    var pages: [Page] = []
    /// A link that waits for the person's yes.
    var offered: Link?
    var badLink = false
    /// The big code of a test, while it is on the screen.
    var arrived: String?

    private var over: Set<String> = []
    private var read: Set<String> = Set(UserDefaults.standard.stringArray(forKey: "read") ?? []) { didSet { UserDefaults.standard.set(Array(read), forKey: "read") } }
    private var checked = Date.distantPast
    private var fed = Date.distantPast
    /// Alarms this phone is done with, and until when.
    private var hushed = UserDefaults.standard.dictionary(forKey: "hushed") as? [String: Date] ?? [:] { didSet { UserDefaults.standard.set(hushed.filter { $0.value > Date() }, forKey: "hushed") } }

    var server: Server? { link.map { Server(link: $0) } }
    var name: String { link?.name ?? "your server" }

    // MARK: The link

    func open(_ text: String) {
        if let link = Link(text) { offered = link; badLink = false } else { badLink = true }
    }

    /// Saves the link only when a Pingthrough server is really there and knows it.
    func connect(_ new: Link) async throws {
        let server = Server(link: new, paused: { false })
        let there = try await server.check()
        guard there.ok else { throw Server.Problem.refused(200) }
        let before = try? await server.now()
        Phone.link = new; Phone.paused = false
        History.clear()
        (link, paused, reach, now, last, history, textsArrive, card, over, read, pages) = (new, false, .yes, .init(), nil, [], false, nil, [], [], [.texts])
        (feed, hub, topics, fed, hushed) = (Feed(), false, [], .distantPast, [:])
        offered = nil
        read = Set((before?.recent ?? []).filter { $0.answer == nil }.map(\.id))      // old news stays in the list and does not cover the first page
        try? await test()
    }

    func disconnect() {
        Phone.link = nil; Phone.paused = false; History.clear()
        (link, paused, reach, now, last, history, card, pages, textsArrive) = (nil, false, .asking, .init(), nil, [], nil, [], false)
        (feed, hub, topics, fed, hushed) = (Feed(), false, [], .distantPast, [:])
    }

    func pause(_ on: Bool) { Phone.paused = on; paused = on; if on { card = nil } else { reach = .asking; Task { await refresh() } } }

    /// Sends a made-up code, so that the person sees the way work.
    func test() async throws {
        guard let server else { return }
        let code = String(format: "%06d", Int.random(in: 100_000...999_999))
        do {
            let result = try await server.send("\(code) is your test code", from: "Pingthrough test", app: "Pingthrough")
            guard result == .kept || result == .duplicate else { throw Server.Problem.refused(200) }
            remember(Entry(kind: .test, result: result)); arrived = "\(code.prefix(3)) \(code.suffix(3))"
        } catch {
            if case Server.Problem.unreachable = error { reach = .no }
            if case Server.Problem.removed = error { reach = .removed }
            throw error
        }
    }

    func remember(_ entry: Entry) { History.add(entry); history = History.all() }

    // MARK: News from the server

    /// Runs while the app is on the screen.
    func watch() async {
        while !Task.isCancelled {
            await refresh()
            try? await Task.sleep(for: .seconds(2))
        }
    }

    /// The hub tells at once when something comes.
    func listen() async {
        while !Task.isCancelled {
            if hub, !paused, let server { try? await server.listen(since: feed.last) { self.fed = .distantPast; await self.refresh() } }
            try? await Task.sleep(for: .seconds(3))
        }
    }

    private func readFeed(_ server: Server, _ link: Link) async throws {
        guard Date().timeIntervalSince(fed) > (hub ? 10 : 60) else { return }
        do {
            let news = try await server.feed(since: feed.since)
            guard link == self.link else { return }
            feed.add(news); hub = true; fed = Date()
        } catch Server.Problem.refused { hub = false; fed = Date() }
    }

    func refresh() async {
        paused = Phone.paused; history = History.all()
        if history.contains(where: { $0.kind == .text && $0.result != .failed && $0.result != .paused }) { seenText() }
        guard !paused, let server, let link else { return }
        do {
            let fresh = try await server.now()
            guard link == self.link, !paused else { return }
            now = fresh; reach = .yes
            try await readFeed(server, link)
            if Date().timeIntervalSince(checked) > 8 {
                checked = Date()
                if let new = try await server.check().last {
                    last = (new.result, Date(timeIntervalSinceNow: -new.secondsAgo))
                    if !knows(last!.at) { seenText() }
                }
            }
        } catch {
            guard link == self.link else { return }
            switch error {
            case Server.Problem.removed: reach = .removed; card = nil
            case Server.Problem.paused, Server.Problem.refused: break
            default: reach = .no
            }
        }
        follow()
    }

    /// Whether this phone already lists the message the server saw at that time.
    private func knows(_ at: Date) -> Bool { history.contains { $0.kind != .accounts && abs($0.at.timeIntervalSince(at)) < 12 } }
    private func seenText() { textsArrive = true; UserDefaults.standard.set(true, forKey: "arrived") }

    /// Everything for the list at home, newest first.
    var recent: [Line] {
        var lines = history.map { Line(id: $0.id.uuidString, at: $0.at, what: .entry($0)) }
        if let last, !knows(last.at) { lines.append(Line(id: "last", at: last.at, what: .entry(Entry(kind: .text, result: last.result)))) }
        lines += feed.messages.map { Line(id: $0.id, at: $0.at, what: .message($0)) }
        lines += now.recent.map { Line(id: $0.id, at: Date(timeIntervalSinceNow: -$0.secondsAgo), what: .ended($0)) }
        return lines.sorted { $0.at > $1.at }
    }
    struct Line: Identifiable { enum What { case entry(Entry), ended(Server.Ended), message(Message) }; let id: String, at: Date, what: What }

    // MARK: Questions and notices

    struct Card: Equatable, Identifiable {
        enum State: Equatable { case asking, sending(Server.Answer), sent(Server.Answer), over(String), notice, message(Message), alarm(Message), taken }
        let id: String, text: String, from: String
        var choices: [String] = []
        var wait = 0.0
        var until = Date()
        var state: State
        var trouble: String?
        var arrived = Date()
        /// Nothing on it needs the person any more, so an alarm may take its place.
        var canWait: Bool { switch state { case .asking, .sending, .alarm: false; default: true } }
    }

    /// The most urgent thing wins the screen.
    var waiting: [Server.Question] { now.questions.filter { !over.contains($0.id) && $0.id != card?.id } }

    private func follow() {
        if let alarm, card?.canWait ?? true { card = Card(alarm); return }
        guard var c = card else { next(); return }
        if case .alarm(let m) = c.state, !feed.messages.contains(where: { $0.id == m.id && $0.isAlarm }) { card = nil; next(); return }     // someone else took it
        guard c.state == .asking, reach == .yes else { return }
        if let q = now.questions.first(where: { $0.id == c.id }) {
            let until = Date(timeIntervalSinceNow: q.secondsLeft)
            if abs(until.timeIntervalSince(c.until)) > 1.5 { c.until = until; card = c }
        } else {
            let ended = now.recent.first { $0.id == c.id }
            let answer = ended.flatMap { $0.by.isEmpty ? nil : $0.answer.map { a in ["yes": "Yes", "no": "No"][a] ?? ended?.choice ?? a } }
            end(answer.map { "\($0) was the answer\(ended!.by == now.device ? "" : " on \(ended!.by)")." } ?? "This question has ended. Nothing was approved.")
        }
    }

    private var alarm: Message? { paused ? nil : feed.messages.first { $0.isAlarm && (hushed[$0.id] ?? .distantPast) < Date() } }

    private func next() {
        guard !paused, link != nil else { return }
        if let alarm { card = Card(alarm); return }
        if let q = waiting.first {
            card = Card(id: q.id, text: q.text, from: q.from, choices: q.choices, wait: q.wait, until: Date(timeIntervalSinceNow: q.secondsLeft), state: .asking)
        } else if arrived == nil, let n = now.recent.first(where: { $0.answer == nil && !read.contains($0.id) }) {
            card = Card(id: n.id, text: n.text, from: n.from, state: .notice)
        }
    }

    func show(_ message: Message) {
        card = Card(id: message.id, text: message.headline, from: message.sender, state: message.isAlarm ? .alarm(message) : .message(message))
        if let server { Task { try? await server.read(message.id) } }
    }

    func takeAlarm() async {
        guard let server, let id = card?.id else { return }
        card?.trouble = nil
        do {
            let mine = try await server.take(id)
            hushed[id] = .distantFuture
            guard card?.id == id else { return }
            card?.state = mine ? .taken : .over("Someone else has taken it, or it has ended.")
        } catch { card?.trouble = "No reply from \(name). It may still ring." }
    }

    /// Only on this phone. It keeps ringing for everyone else until someone takes it.
    func hush() { if let id = card?.id { hushed[id] = Date(timeIntervalSinceNow: 3600) }; card = nil; next() }

    func tap(_ button: Message.Button, of message: Message) { if let server { Task { try? await server.tapped(button.id, of: message.id) } } }

    // MARK: Who may ring

    func readTopics() async {
        guard let server, let fresh = try? await server.topics() else { return }
        topics = fresh
        // After a flight, or when summer time starts, "Daytime" must still mean this phone's day.
        for var t in fresh where daytime.contains(t.topic) && t.rule == .daytime && t.quiet != Topic.night() { t.follow(.daytime); try? await server.set(t); replace(t) }
    }
    func allow(_ topic: Topic, _ rule: Topic.Rule) async -> Bool {
        guard let server else { return false }
        var new = topic; new.follow(rule); replace(new)
        do { try await server.set(new); if rule == .daytime { daytime.insert(topic.topic) } else { daytime.remove(topic.topic) }; return true } catch { replace(topic); return false }
    }
    private func replace(_ t: Topic) { if let i = topics.firstIndex(where: { $0.topic == t.topic }) { topics[i] = t } }
    private var daytime: Set<String> {
        get { Set(UserDefaults.standard.stringArray(forKey: "daytime") ?? []) }
        set { UserDefaults.standard.set(Array(newValue), forKey: "daytime") }
    }

    func show(_ notice: Server.Ended) { card = Card(id: notice.id, text: notice.text, from: notice.from, state: .notice) }

    /// Time is up on this phone too, also when the server is out of reach.
    func timeIsUp(_ id: String) { if card?.id == id, card?.state == .asking { end("Nothing was approved.") } }

    private func end(_ why: String) { if let id = card?.id { over.insert(id) }; card?.state = .over(why) }

    func answer(_ answer: Server.Answer) async {
        guard let server, let id = card?.id, card?.state == .asking else { return }
        card?.state = .sending(answer); card?.trouble = nil
        do {
            let ok = try await server.answer(id, answer)
            guard card?.id == id else { return }
            if ok { over.insert(id); card?.state = .sent(answer) } else { end("Your answer came too late. Nothing was approved.") }
        } catch {
            guard card?.id == id else { return }
            card?.state = .asking; card?.trouble = "No reply from \(name). Your answer may not have arrived."
        }
    }

    func dismiss() {
        if card?.state == .notice {
            read.formUnion(now.recent.filter { $0.answer == nil }.map(\.id)); if let id = card?.id { read.insert(id) }
            read = read.intersection(Set(now.recent.map(\.id)).union([card?.id ?? ""]))
        }
        card = nil; next()
    }
}

extension Model.Card {
    init(_ alarm: Message) { self.init(id: alarm.id, text: alarm.headline, from: alarm.sender, state: .alarm(alarm), arrived: alarm.at) }
}
