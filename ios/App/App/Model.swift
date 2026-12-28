import Foundation
import Observation

/// What is true now. `refresh()` is the one thing that brings news from the server:
/// if this app ever gets push, a push only has to call it. Nothing else would change.
@MainActor @Observable final class Model {
    enum Reach { case asking, yes, no, removed }
    enum Page: Hashable { case texts, steps, accounts, more, lockScreen }

    private(set) var link = Phone.link
    private(set) var paused = Phone.paused
    private(set) var reach = Reach.asking
    private(set) var now = Server.Now()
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
    private var read: Set<String> = Set(UserDefaults.standard.stringArray(forKey: "read") ?? [])
    private var checked = Date.distantPast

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
        Phone.link = new; Phone.paused = false
        History.clear()
        (link, paused, reach, now, last, history, textsArrive, card, over, read, pages) = (new, false, .yes, .init(), nil, [], false, nil, [], [], [.texts])
        offered = nil
        try? await test()
    }

    func disconnect() {
        Phone.link = nil; Phone.paused = false; History.clear()
        (link, paused, reach, now, last, history, card, pages, textsArrive) = (nil, false, .asking, .init(), nil, [], nil, [], false)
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

    func refresh() async {
        paused = Phone.paused; history = History.all()
        if history.contains(where: { $0.kind == .text && $0.result != .failed && $0.result != .paused }) { seenText() }
        guard !paused, let server, let link else { return }
        do {
            let fresh = try await server.now()
            guard link == self.link, !paused else { return }
            now = fresh; reach = .yes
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
        lines += now.recent.map { Line(id: $0.id, at: Date(timeIntervalSinceNow: -$0.secondsAgo), what: .ended($0)) }
        return lines.sorted { $0.at > $1.at }
    }
    struct Line: Identifiable { enum What { case entry(Entry), ended(Server.Ended) }; let id: String, at: Date, what: What }

    // MARK: Questions and notices

    struct Card: Equatable, Identifiable {
        enum State: Equatable { case asking, sending(Server.Answer), sent(Server.Answer), over(String), notice }
        let id: String, text: String, from: String
        var choices: [String] = []
        var wait = 0.0
        var until = Date()
        var state: State
        var trouble: String?
    }

    var waiting: [Server.Question] { now.questions.filter { !over.contains($0.id) && $0.id != card?.id } }

    private func follow() {
        guard var c = card else { next(); return }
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

    private func next() {
        guard !paused, link != nil else { return }
        if let q = waiting.first {
            card = Card(id: q.id, text: q.text, from: q.from, choices: q.choices, wait: q.wait, until: Date(timeIntervalSinceNow: q.secondsLeft), state: .asking)
        } else if let n = now.recent.first(where: { $0.answer == nil && !read.contains($0.id) }) {
            card = Card(id: n.id, text: n.text, from: n.from, state: .notice)
        }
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
            UserDefaults.standard.set(Array(read), forKey: "read")
        }
        card = nil; next()
    }
}
