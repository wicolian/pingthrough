import SwiftUI

/// What happened to the accounts, or what went wrong. The app and the Share sheet show the same words.
struct AccountsWords: View {
    let model: Import
    let server: String
    var after: String?

    var body: some View {
        switch model.state {
        case .ready: EmptyView()
        case .reading: Text("Reading your QR code.").headline(); Text("On this phone. The picture is not sent.").help()
        case .sending(let count): Text(count == 1 ? "1 account is on its way." : "\(count) accounts are on their way.").headline(); Text("Straight to \(server), your own server.").help()
        case .done: done
        case .stopped(let trouble): Text(words(trouble).0).headline(); Rich(words(trouble).1).help()
        }
    }

    /// The bold moment: how many accounts are in.
    @ViewBuilder private var done: some View {
        if model.here > 0 {
            Text("\(model.here)").onest(132, 750, tracking: -0.06, height: 0.9, style: .largeTitle).contentTransition(.numericText()).lineLimit(1).dynamicTypeSize(.large)
                .padding(.leading, -4).padding(.bottom, 24).accessibilityHidden(true)
            Text(model.parts.missing > 0 ? (model.here == 1 ? "account so far." : "accounts so far.") : (model.here == 1 ? "account is in." : "accounts are in.")).headline(30)
                .accessibilityLabel("\(model.here) " + (model.parts.missing > 0 ? "so far" : "accounts are in"))
        } else { Text("Nothing was copied.").headline() }
        if model.parts.missing > 0 {
            Text("Read \(model.parts.read) of \(model.parts.expected) codes. \(model.parts.missing == 1 ? "One more screenshot is" : "\(model.parts.missing) more screenshots are") missing: **\(model.parts.names)**. In your authenticator tap Next to see \(model.parts.missing == 1 ? "it" : "them").").help()
        } else if let after { Rich(after).help() }
        if model.missed > 0 { Text(model.missed == 1 ? "One picture had no QR code that this phone could read." : "\(model.missed) pictures had no QR code that this phone could read.").help() }
    }

    private func words(_ trouble: Import.Trouble) -> (String, String) {
        switch trouble {
        case .noCode: ("No QR code in there.", "Take the screenshot again with the whole QR code in view.")
        case .notAccounts: ("That is another QR code.", "It is not from an authenticator app, so nothing was sent.")
        case .paused: ("Paused. Nothing was sent.", "Turn Pingthrough on to copy these accounts.")
        case .unreachable: ("\(server) is not answering.", "Nothing was copied. If you use Tailscale, check that it is on.")
        case .removed: ("This link was removed.", "Your server does not know this phone any more. Run **pingthrough add iphone** there, then connect again.")
        case .oldServer: ("\(server) needs an update.", "Its version of Pingthrough cannot take accounts from this app yet. Nothing was copied.")
        case .noServer: ("Connect first.", "Open Pingthrough and connect this phone to your server. Then share the screenshot again.")
        }
    }
}

struct AccountsList: View {
    let model: Import
    var body: some View {
        ForEach(model.accounts) { account in
            let part = account.name.split(separator: ":", maxSplits: 1).map { $0.trimmingCharacters(in: .whitespaces) }
            let title = part.first ?? "No name", here = account.result == "added" || account.result == "already here"
            Row(icon: here ? .account(title) : .symbol("lock"), title: part.count == 2 ? "\(title), \(part[1])" : title, detail: words(account.result)).accessibilityElement(children: .combine)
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
