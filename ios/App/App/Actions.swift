import AppIntents

/// iOS lets no app read texts. The person's own Shortcuts automation hands each new one to this action.
struct SendToMyServer: AppIntent {
    static let title: LocalizedStringResource = "Send to my server"
    static let description = IntentDescription("Sends a text to your own Pingthrough server, so that your agents can use the sign-in code in it. Sends nothing while Pingthrough is paused.")
    static let authenticationPolicy = IntentAuthenticationPolicy.alwaysAllowed      // a code can come while the phone is locked

    @Parameter(title: "Text", inputOptions: String.IntentInputOptions(multiline: true), inputConnectionBehavior: .connectToPreviousIntentResult) var text: String
    @Parameter(title: "Sender") var sender: String?

    static var parameterSummary: some ParameterSummary { Summary("Send \(\.$text) to my server") { \.$sender } }

    func perform() async throws -> some IntentResult & ReturnsValue<String> {
        guard let link = Phone.link else { throw Trouble.notConnected }
        do {
            let said = switch try await Outbox.send(text, from: sender ?? "", through: Server(link: link)) {
            case .kept: "It got through."
            case .duplicate: "This code was there already."
            case .heldBack: "Not kept: it is about money or identity."
            case .noCode: "Not kept: there is no sign-in code in it."
            case .empty: "There was no text to send."
            case .paused: "Paused. Nothing left this phone."
            case .failed: "It did not arrive."
            }
            return .result(value: said)
        } catch Server.Problem.removed { throw Trouble.removed } catch { throw Trouble.unreachable }
    }

    enum Trouble: Error, CustomLocalizedStringResourceConvertible {
        case notConnected, removed, unreachable
        var localizedStringResource: LocalizedStringResource {
            switch self {
            case .notConnected: "Open Pingthrough and connect it to your server first."
            case .removed: "Your server does not know this phone any more. Connect it again in Pingthrough."
            case .unreachable: "Your server did not answer, so the text did not arrive."
            }
        }
    }
}

struct Pause: AppIntent {
    static let title: LocalizedStringResource = "Pause"
    static let description = IntentDescription("Nothing leaves this phone until you resume.")
    func perform() async throws -> some IntentResult & ProvidesDialog {
        Phone.paused = true
        return .result(dialog: "Paused. Nothing leaves this phone.")
    }
}

struct Resume: AppIntent {
    static let title: LocalizedStringResource = "Resume"
    static let description = IntentDescription("Lets new texts through to your server again.")
    func perform() async throws -> some IntentResult & ProvidesDialog {
        Phone.paused = false
        return .result(dialog: "On. New texts go to your server.")
    }
}

struct Shortcuts: AppShortcutsProvider {
    static var appShortcuts: [AppShortcut] {
        AppShortcut(intent: Pause(), phrases: ["Pause \(.applicationName)"], shortTitle: "Pause", systemImageName: "pause.fill")
        AppShortcut(intent: Resume(), phrases: ["Resume \(.applicationName)"], shortTitle: "Resume", systemImageName: "play.fill")
    }
}
