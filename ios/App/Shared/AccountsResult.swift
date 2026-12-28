import SwiftUI

/// What happened to the accounts, or what went wrong. The app and the Share sheet show the same words.
struct AccountsWords: View {
    let model: Import
    let server: String

    var body: some View {
        switch model.state {
        case .ready: EmptyView()
        case .reading: Text("Reading the picture.").headline(); Text("On this phone. The picture is not sent.").help()
        case .sending(let count): Text(count == 1 ? "Sending 1 account to \(server)." : "Sending \(count) accounts to \(server).").headline(); Text("Straight to your own server.").help()
        case .done: Text(headline).headline().contentTransition(.opacity); if let help { Text(help).help() }
        case .stopped(let trouble): Text(words(trouble).0).headline(); Text(words(trouble).1).help()
        }
    }

    private var headline: String {
        if model.parts.missing > 0 { return "\(model.parts.read) of \(model.parts.expected) codes read." }
        if model.here == 0 { return "Nothing was copied." }
        return model.here == 1 ? "1 account is on \(server)." : "\(model.here) accounts are on \(server)."
    }

    private var help: String? {
        if model.parts.missing > 0 {
            return "Your export has \(model.parts.missing == 1 ? "one more QR code" : "\(model.parts.missing) more QR codes"). In your authenticator app, tap Next and take a screenshot of \(model.parts.missing == 1 ? "it" : "each")."
        }
        if model.missed > 0 { return model.missed == 1 ? "One picture had no QR code that this phone could read." : "\(model.missed) pictures had no QR code that this phone could read." }
        return nil
    }

    private func words(_ trouble: Import.Trouble) -> (String, String) {
        switch trouble {
        case .noCode: ("No QR code in there.", "Take the screenshot again with the whole QR code in view.")
        case .notAccounts: ("That is another QR code.", "It is not from an authenticator app, so nothing was sent.")
        case .paused: ("Paused. Nothing was sent.", "Turn Pingthrough on to copy these accounts.")
        case .unreachable: ("\(server) is not answering.", "Nothing was copied. If you use Tailscale, check that it is on.")
        case .removed: ("This link was removed.", "Your server does not know this phone any more. Run pingthrough add on it, then connect again.")
        case .oldServer: ("\(server) needs an update.", "Its version of Pingthrough cannot take accounts from this app yet. Nothing was copied.")
        case .noServer: ("Connect first.", "Open Pingthrough and connect this phone to your server. Then share the screenshot again.")
        }
    }
}

struct AccountsList: View {
    let model: Import
    var body: some View {
        ForEach(model.accounts) { account in
            let part = account.name.split(separator: ": ", maxSplits: 1).map(String.init)
            let title = part.first ?? "No name", here = account.result == "added" || account.result == "already here"
            Row(symbol: here ? String(title.prefix(1)).uppercased() : "lock", kind: here ? .yellow : .soft,
                title: part.count == 2 ? "\(title), \(part[1])" : title, detail: words(account.result))
        }
    }

    private func words(_ result: String) -> String {
        switch result {
        case "added": "Copied"
        case "already here": "Was there already"
        case "held-back": "Stayed out: money or identity"
        case "not supported": "Not copied: an old kind that counts"
        case "another one with this name is here": "Not copied: another one has this name"
        default: "Not copied"
        }
    }
}
