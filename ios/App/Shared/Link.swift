import Foundation

/// The secret address of the person's own server: https://HOST[:PORT]/p/TOKEN. Only `host` and `name` are ever shown.
struct Link: Equatable {
    let url: URL
    let host: String

    /// "atlas" for atlas.tail1234.ts.net. Any other name is shown whole, because its first part says too little.
    var name: String {
        let bare = host.split(separator: ":")[0]
        for end in [".ts.net", ".local", ".localhost"] where bare.hasSuffix(end) { return String(bare.prefix { $0 != "." }) }
        return String(bare)
    }

    /// The page that can call this phone when it is locked. See docs/protocol.md.
    var questionsPage: URL { page("/y/\(url.lastPathComponent)/") }

    private func page(_ path: String) -> URL {
        var parts = URLComponents(url: url, resolvingAgainstBaseURL: false)!
        parts.path = path
        return parts.url!
    }

    /// Reads every form of the link a person can have in hand: the setup page (/setup#TOKEN), the link itself (/p/TOKEN),
    /// the questions page (/y/TOKEN/) and pingthrough://pair?url=... Nil for anything else.
    init?(_ text: String) {
        var given = text.trimmingCharacters(in: .whitespacesAndNewlines)
        let pair = "pingthrough://pair?url="
        if given.lowercased().hasPrefix(pair) {
            guard let inner = String(given.dropFirst(pair.count)).removingPercentEncoding else { return nil }
            given = inner
        }
        // A user name in front of the host (https://github.com@evil.example) shows a name that is not the host.
        guard let parts = URLComponents(string: given), let scheme = parts.scheme?.lowercased(), let host = parts.host?.lowercased(), !host.isEmpty,
              parts.user == nil, parts.password == nil, parts.query == nil, Link.allowed(scheme, host) else { return nil }
        let token: String
        switch (parts.path, parts.fragment) {
        case ("/setup", let secret?): token = secret
        case (let path, nil) where path.hasPrefix("/p/"): token = String(path.dropFirst(3))
        case (let path, nil) where path.hasPrefix("/y/"): token = String(path.dropFirst(3).prefix { $0 != "/" })
        default: return nil
        }
        guard token.wholeMatch(of: /[A-Za-z0-9_-]{43}/) != nil else { return nil }
        self.host = host + (parts.port.map { ":\($0)" } ?? "")
        guard let url = URL(string: "\(scheme)://\(self.host)/p/\(token)") else { return nil }
        self.url = url
    }

    /// https only. The debug build also takes a server on the same Mac, for the simulator.
    private static func allowed(_ scheme: String, _ host: String) -> Bool {
        if scheme == "https" { return true }
        #if DEBUG
        return scheme == "http" && (host == "127.0.0.1" || host == "localhost" || host.hasSuffix(".localhost"))
        #else
        return false
        #endif
    }
}
