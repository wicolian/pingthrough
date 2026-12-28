import XCTest
@testable import Pingthrough

private let token = String(repeating: "aB3_-", count: 9).prefix(43)

final class LinkTests: XCTestCase {
    func testEveryFormOfTheLinkIsTheSameLink() {
        let whole = "https://atlas.tail1234.ts.net:8443/p/\(token)"
        let forms = [whole, "  \(whole)\n", "https://atlas.tail1234.ts.net:8443/setup#\(token)", "https://ATLAS.tail1234.ts.net:8443/y/\(token)/",
                     "pingthrough://pair?url=https%3A%2F%2Fatlas.tail1234.ts.net%3A8443%2Fp%2F\(token)"]
        for form in forms { XCTAssertEqual(Link(form)?.url.absoluteString, whole, form) }
        XCTAssertEqual(Link(whole)?.name, "atlas")
        XCTAssertEqual(Link("https://codes.example.com/p/\(token)")?.name, "codes.example.com")
        XCTAssertEqual(Link(whole)?.questionsPage.absoluteString, "https://atlas.tail1234.ts.net:8443/y/\(token)/")
    }

    func testAnythingElseIsRefused() {
        let wrong = ["", "hello", "https://atlas.example/", "https://atlas.example/p/short", "https://atlas.example/p/\(token)x", "https://atlas.example/p/\(token)?to=x",
                     "http://atlas.example/p/\(token)", "https://github.com@evil.example/p/\(token)", "http://localhost.evil.example/p/\(token)",
                     "ftp://atlas.example/p/\(token)", "https://atlas.example/other/\(token)", "pingthrough://pair?url=pingthrough%3A%2F%2Fpair"]
        for text in wrong { XCTAssertNil(Link(text), text) }
    }
}

final class ExportTests: XCTestCase {
    func testOneCodeWithSeveralAccounts() {
        let code = AccountCode(export(accounts: 7))
        XCTAssertEqual(code?.accounts, 7); XCTAssertEqual(code?.parts, 1)
    }

    func testASplitExportSaysWhatIsMissing() {
        var parts = Parts()
        for part in [0, 2, 2] { parts.add(AccountCode(export(accounts: 10, part: part, of: 3, batch: -1_234_567))!) }      // the id of a batch can be negative
        XCTAssertEqual([parts.read, parts.expected, parts.missing], [2, 3, 1]); XCTAssertEqual(parts.names, "code 2")
        parts.add(AccountCode(export(accounts: 1, part: 0, of: 3, batch: 99))!)
        XCTAssertEqual(parts.missing, 3)
        parts.add(AccountCode(export(accounts: 4, part: 1, of: 3, batch: -1_234_567))!)
        XCTAssertEqual([parts.read, parts.expected], [1, 3]); XCTAssertEqual(parts.names, "codes 2 and 3")
    }

    func testAPlusThatBecameASpaceAndMissingPadding() {
        // Some scanners hand the link over without the percent signs.
        let raw = Data([0x0a, 0x04, 0x00, 0xfb, 0xef, 0xbe, 0x18, 0x01]).base64EncodedString()
        XCTAssertTrue(raw.contains("+"))
        for text in [raw, raw.replacingOccurrences(of: "+", with: " "), raw.replacingOccurrences(of: "=", with: "")] { XCTAssertEqual(AccountCode("otpauth-migration://offline?data=" + text)?.accounts, 1, text) }
    }

    func testOtherAndBrokenCodes() {
        XCTAssertEqual(AccountCode("otpauth://totp/Example:me?secret=JBSWY3DPEHPK3PXP")?.accounts, 1)
        let whole = migration(accounts: 3)
        XCTAssertNil(AccountCode("otpauth-migration://offline?data=" + whole.dropLast(9).dropFirst(1).base64EncodedString()))
        for text in ["https://example.com", "WIFI:S:home;;", "otpauth-migration://offline", "otpauth-migration://offline?data=%%%", "otpauth-migration://offline?data="] { XCTAssertNil(AccountCode(text), text) }
    }
}

final class PausedTests: XCTestCase {
    override func setUp() { Wire.reset() }

    /// The promise of the app: "Paused. Nothing leaves this phone."
    func testNothingLeavesThePhone() async throws {
        let before = Phone.paused; Phone.paused = true; defer { Phone.paused = before }
        let server = Server(link: Link("https://atlas.example/p/\(token)")!, session: Wire.session)
        let topic = Topic(topic: "github", mute: false)
        let calls: [(String, () async throws -> Void)] = [
            ("check", { _ = try await server.check() }), ("send", { _ = try await server.send("482913 is your code", from: "x") }), ("now", { _ = try await server.now() }),
            ("answer", { _ = try await server.answer("1", .yes) }), ("accounts", { _ = try await server.add(accounts: ["otpauth://totp/x"]) }),
            ("feed", { _ = try await server.feed(since: nil) }), ("topics", { _ = try await server.topics() }), ("set", { try await server.set(topic) }),
            ("read", { try await server.read("1") }), ("take", { _ = try await server.take("1") }), ("tapped", { try await server.tapped("a", of: "1") }),
            ("listen", { try await server.listen(since: nil) {} })]
        for (name, call) in calls {
            do { try await call(); XCTFail("\(name) went through") } catch Server.Problem.paused {} catch { XCTFail("\(name): \(error)") }
        }
        let said = try await Outbox.send("482913 is your code", from: "x", through: server)
        XCTAssertEqual(said, .paused); XCTAssertEqual(Wire.bodies.count, 0)

        Phone.paused = false      // the same call does go out when the phone is not paused, so the count above means something
        Wire.answer = #"{"result":"kept"}"#
        let sent = try await Outbox.send("482913 is your code", from: "x", through: server)
        XCTAssertEqual(sent, .kept); XCTAssertEqual(Wire.bodies.count, 1)
    }

    @MainActor func testAnImportWaitsAndIsSentLater() async {
        var paused = true
        let work = Import(); work.pace = .zero
        work.server = { Server(link: Link("https://atlas.example/p/\(token)")!, paused: { paused }, session: Wire.session) }
        await work.take([self.export(accounts: 2)])
        XCTAssertEqual(work.state, .stopped(.paused)); XCTAssertEqual(Wire.bodies.count, 0)
        paused = false; Wire.answer = #"{"accounts":{"GitHub":"added","Bank":"held-back"}}"#
        await work.send()
        XCTAssertEqual(work.state, .done); XCTAssertEqual(work.accounts.map(\.name), ["Bank", "GitHub"]); XCTAssertEqual(work.here, 1)
    }

    func testAccountsGoFiftyAtATime() async throws {
        Wire.answer = #"{"accounts":{}}"#
        _ = try await Server(link: Link("https://atlas.example/p/\(token)")!, paused: { false }, session: Wire.session).add(accounts: (1...120).map { "otpauth://totp/\($0)" })
        let sizes = Wire.bodies.map { ((try? JSONSerialization.jsonObject(with: $0)) as? [String: [String]])?["uris"]?.count }
        XCTAssertEqual(sizes, [50, 50, 20])
    }
}

final class HubTests: XCTestCase {
    private func messages(_ json: String) throws -> [Message] {
        let d = JSONDecoder(); d.keyDecodingStrategy = .convertFromSnakeCase
        return try d.decode([Message].self, from: Data(json.utf8))
    }

    func testANewStateReplacesTheOldOne() throws {
        var feed = Feed()
        feed.add(try messages(#"[{"id":"a","event":"message","time":10,"topic":"build","message":"Started","sequence_id":"s"},{"id":"b","event":"message","time":11,"topic":"door","message":"Someone rang"}]"#))
        feed.add(try messages(#"[{"id":"c","event":"message","time":12,"topic":"build","message":"Done","sequence_id":"s"}]"#))
        XCTAssertEqual(feed.messages.map(\.id), ["c", "b"])
        feed.add(try messages(#"[{"id":"d","event":"delete","time":13,"topic":"build","sequence_id":"s"}]"#))
        XCTAssertEqual(feed.messages.map(\.id), ["b"]); XCTAssertEqual(feed.since, "d")
    }

    func testAnOpenAlarmIsAskedForAgainUntilSomeoneHasIt() throws {
        let alarm = { (taken: Bool) in #"[{"id":"a","event":"message","time":100,"topic":"shop","message":"Down","priority":5,"receipt":{"acknowledged":\#(taken)}},{"id":"b","event":"message","time":200,"topic":"door","message":"Someone rang"}]"# }
        var feed = Feed()
        feed.add(try messages(alarm(false)))
        XCTAssertEqual(feed.messages.filter(\.isAlarm).map(\.id), ["a"]); XCTAssertEqual(feed.since, "99")
        feed.add(try messages(alarm(true)))
        XCTAssertFalse(feed.messages.contains(where: \.isAlarm)); XCTAssertEqual(feed.since, "b")
    }

    func testTheNightGoesOutInUTC() {
        let india = TimeZone(secondsFromGMT: 19800)!, newYork = TimeZone(secondsFromGMT: -18000)!
        XCTAssertEqual(Topic.night(in: india), ["16:30", "01:30"]); XCTAssertEqual(Topic.night(in: newYork), ["03:00", "12:00"])
        XCTAssertEqual(Topic(topic: "x", mute: false, quiet: ["16:30", "01:30"]).quietHere(in: india), ["22:00", "07:00"])
    }

    func testOnlySafeLinksOpen() {
        for good in ["https://example.com/report", "https://github.com/a/b?c=d"] { XCTAssertNotNil(Outside.url(good), good) }
        for bad in ["http://example.com", "https://192.168.1.1/x", "https://[::1]/", "https://router", "https://nas.local/", "https://atlas.tail1.ts.net/", "https://a@example.com", "javascript:alert(1)", "tel:123"] { XCTAssertNil(Outside.url(bad), bad) }
    }
}

// MARK: Helpers

/// A MigrationPayload with made-up accounts.
private func migration(accounts: Int, part: Int = 0, of parts: Int = 1, batch: Int = 7) -> Data {
    func varint(_ value: Int) -> [UInt8] { var v = UInt64(bitPattern: Int64(value)), out: [UInt8] = []; repeat { out.append(UInt8(v & 127) | (v > 127 ? 128 : 0)); v >>= 7 } while v > 0; return out }
    func field(_ key: Int, _ bytes: [UInt8]) -> [UInt8] { varint(key << 3 | 2) + varint(bytes.count) + bytes }
    let all = (0..<accounts).flatMap { n in field(1, field(1, [UInt8](repeating: UInt8(n), count: 20)) + field(2, Array("made-up \(n)".utf8)) + varint(4 << 3) + [1]) }
    return Data(all + varint(2 << 3) + [1] + varint(3 << 3) + varint(parts) + varint(4 << 3) + varint(part) + varint(5 << 3) + varint(batch))
}
private extension XCTestCase {
    func export(accounts: Int, part: Int = 0, of parts: Int = 1, batch: Int = 7) -> String {
        "otpauth-migration://offline?data=" + migration(accounts: accounts, part: part, of: parts, batch: batch).base64EncodedString().addingPercentEncoding(withAllowedCharacters: .alphanumerics)!
    }
}

/// Stands where the network would be, and keeps what was sent.
private final class Wire: URLProtocol {
    nonisolated(unsafe) static var bodies: [Data] = []
    nonisolated(unsafe) static var answer = "{}"
    static func reset() { bodies = []; answer = "{}" }
    static let session: URLSession = { let c = URLSessionConfiguration.ephemeral; c.protocolClasses = [Wire.self]; return URLSession(configuration: c) }()

    override class func canInit(with request: URLRequest) -> Bool { true }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
    override func startLoading() {
        var body = Data()
        if let stream = request.httpBodyStream {
            stream.open(); defer { stream.close() }
            var part = [UInt8](repeating: 0, count: 4096)
            while case let n = stream.read(&part, maxLength: part.count), n > 0 { body.append(contentsOf: part[..<n]) }
        }
        Wire.bodies.append(body)
        client?.urlProtocol(self, didReceive: HTTPURLResponse(url: request.url!, statusCode: 200, httpVersion: nil, headerFields: nil)!, cacheStoragePolicy: .notAllowed)
        client?.urlProtocol(self, didLoad: Data(Wire.answer.utf8)); client?.urlProtocolDidFinishLoading(self)
    }
    override func stopLoading() {}
}
