import SwiftUI

/// Four short marks: how far the setup is.
struct Marks: View {
    let done: Int
    @Environment(\.look) private var look
    var body: some View {
        HStack(spacing: 6) { ForEach(0..<4, id: \.self) { Capsule().fill(look.ink.opacity($0 < done ? 1 : 0.22)).frame(width: 22, height: 5) } }
            .padding(.leading, 28).padding(.top, 12)
            .accessibilityElement().accessibilityLabel("Step \(done) of 4")
    }
}

struct ConnectView: View {
    let model: Model
    @State private var camera = false
    @State private var pasting = false
    @State private var typed = ""
    @State private var copied = false
    @FocusState private var focused: Bool
    @Environment(\.look) private var look

    var body: some View {
        Page(tube: .empty) {
            VStack(alignment: .leading, spacing: 0) {
                Text("Your codes, on your server.").headline()
                Text(pasting ? "Copy the link that your server shows, and put it here." : "Run this there, then point your camera at the QR code it shows.").help()
                Group { if pasting { field } else { command } }.padding(.top, 20)
                if pasting {
                    Button("Continue") { model.open(typed) }.buttonStyle(.main).disabled(typed.isEmpty).padding(.top, 12)
                    Button("Use the camera instead") { pasting = false }.buttonStyle(.plainText).padding(.top, 6)
                } else {
                    Button("Open camera") { camera = true }.buttonStyle(.main).padding(.top, 12)
                    Button("Paste a link instead") { pasting = true }.buttonStyle(.plainText).padding(.top, 6)
                }
            }.words()
        }
        .overlay(alignment: .topLeading) { Marks(done: 1) }
        .fullScreenCover(isPresented: $camera) {
            CameraView(title: "Point at the QR code on your server.") { text in
                guard let link = Link(text) else { return .wrong("That is not a Pingthrough link.") }
                model.offered = link; return .finished
            }
        }
    }

    private var command: some View {
        Button {
            UIPasteboard.general.string = "pingthrough add iphone"; copied = true
            Task { try? await Task.sleep(for: .seconds(2)); copied = false }
        } label: {
            HStack {
                Text("pingthrough add iphone").font(.system(.callout, design: .monospaced).weight(.medium)).lineLimit(1).minimumScaleFactor(0.6)
                Spacer(minLength: 8)
                Image(systemName: copied ? "checkmark" : "square.on.square").font(.system(size: 17, weight: .medium)).contentTransition(.symbolEffect(.replace))
            }
            .padding(.horizontal, 18).frame(minHeight: 56).background(look.quiet, in: .rect(cornerRadius: 18, style: .continuous))
        }
        .buttonStyle(.plain).accessibilityLabel(copied ? "Copied" : "Copy the command: pingthrough add iphone")
    }

    private var field: some View {
        HStack(spacing: 8) {
            TextField("Your link", text: $typed, prompt: Text(verbatim: "https://…").foregroundStyle(look.dim)).textFieldStyle(.plain).keyboardType(.URL).textContentType(.URL)
                .textInputAutocapitalization(.never).autocorrectionDisabled().font(.system(.callout, design: .monospaced)).focused($focused).submitLabel(.continue)
                .onSubmit { model.open(typed) }.privacySensitive()
            PasteControl(types: ["public.url", "public.plain-text"]) { providers in
                Task { if let text = await providers.text() { typed = text; focused = false; model.open(text) } }
            }.frame(width: 96, height: 44)
        }
        .padding(.leading, 18).padding(.trailing, 6).frame(minHeight: 56).background(look.quiet, in: .rect(cornerRadius: 18, style: .continuous))
    }
}

struct ConfirmView: View {
    let model: Model
    let link: Link
    @State private var busy = false
    @State private var trouble: String?

    var body: some View {
        Page(tube: .on) {
            VStack(alignment: .leading, spacing: 0) {
                Text(model.link == nil || model.link == link ? "Is \(link.name) your server?" : "Change from \(model.name) to \(link.name)?").headline()
                Text(trouble ?? "This phone will send your sign-in codes to **\(link.host)**. Connect only if it is your own server and you opened this link yourself.").help()
                Button(busy ? "Connecting" : trouble == nil ? "Connect" : "Try again") {
                    busy = true; trouble = nil
                    Task { do { try await model.connect(link) } catch { trouble = words(error) }; busy = false }
                }.buttonStyle(.main).disabled(busy).padding(.top, 24)
                Button("Do not connect") { model.offered = nil }.buttonStyle(.plainText).padding(.top, 6)
            }.words()
        }
        .overlay(alignment: .topLeading) { Marks(done: 2) }
    }

    private func words(_ error: Error) -> String {
        switch error {
        case Server.Problem.removed: "\(link.name) does not know this link. It may have been removed. Run pingthrough add on your server for a new one."
        case Server.Problem.refused: "\(link.name) answered, but not like a Pingthrough server."
        default: "\(link.name) is not answering. Is your server on? If you use Tailscale, check that it is on on this phone too."
        }
    }
}

/// The bold moment: the code itself, as large as the screen lets it be.
struct ArrivedView: View {
    let model: Model
    let code: String
    @State private var tube = Tube.top
    @State private var shown = false
    @Environment(\.look) private var look
    @Environment(\.accessibilityReduceMotion) private var calm

    var body: some View {
        Page(tube: tube, top: 0.45) {
            VStack(alignment: .leading, spacing: 0) {
                Text(code).onest(94, 750, tracking: -0.055, style: .largeTitle).lineLimit(1).minimumScaleFactor(0.4).dynamicTypeSize(.large)
                    .padding(.bottom, 10).offset(y: shown || calm ? 0 : 24).opacity(shown ? 1 : 0)
                    .accessibilityLabel("Test code \(code.map(String.init).joined(separator: " "))")
                Text("It got through.").headline(30)
                Text("**\(model.name)** has this test code. Real ones go the same way.").help()
                Button(model.pages.contains(.texts) ? "Next" : "Done") { model.arrived = nil }.buttonStyle(.main).padding(.top, 24)
            }.words()
        }
        .overlay(alignment: .topLeading) { if model.pages.contains(.texts) { Marks(done: 3) } }
        .background(look.sky.ignoresSafeArea())
        .animation(.easeOut(duration: 0.45), value: tube)
        .sensoryFeedback(.success, trigger: shown)
        .task { try? await Task.sleep(for: .milliseconds(calm ? 50 : 420)); withAnimation(.easeOut(duration: 0.5)) { tube = .out; shown = true } }
    }
}
