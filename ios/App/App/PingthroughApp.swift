import SwiftUI

@main struct PingthroughApp: App {
    @State private var model: Model
    init() { Phone.forgetIfNew(); _model = State(initialValue: Model()) }
    var body: some Scene { WindowGroup { Root(model: model) } }
}

struct Root: View {
    @Bindable var model: Model
    @Environment(\.scenePhase) private var phase
    @Environment(\.accessibilityReduceMotion) private var calm
    /// The page under a question must not be read out.
    private var covered: Bool { model.card != nil || model.arrived != nil }

    var body: some View {
        ZStack {
            Group {
                if let link = model.offered { ConfirmView(model: model, link: link) }
                else if model.link == nil { ConnectView(model: model) }
                else {
                    NavigationStack(path: $model.pages) {
                        HomeView(model: model).toolbar(.hidden, for: .navigationBar).accessibilityHidden(covered).navigationDestination(for: Model.Page.self) { page in
                            Group {
                                switch page {
                                case .texts: TextsView(model: model)
                                case .steps: StepsView()
                                case .accounts: AccountsView(model: model)
                                case .more: MoreView(model: model)
                                case .topics: TopicsView(model: model)
                                case .lockScreen: LockScreenView(model: model)
                                }
                            }
                            .toolbarBackground(.hidden, for: .navigationBar).navigationBarTitleDisplayMode(.inline)
                            .modifier(Dressed(paused: model.paused)).accessibilityHidden(covered)
                        }
                    }
                }
            }
            .accessibilityHidden(covered)
            if let code = model.arrived { ArrivedView(model: model, code: code).transition(.opacity).zIndex(1) }
            if let card = model.card { CardView(model: model, card: card).id(card.id).transition(calm ? .opacity : .move(edge: .bottom).combined(with: .opacity)).zIndex(2) }
        }
        .modifier(Dressed(paused: model.paused && model.offered == nil))
        .animation(.easeOut(duration: calm ? 0.2 : 0.45), value: model.card?.id)
        .animation(.easeOut(duration: 0.35), value: model.arrived)
        .animation(.easeOut(duration: 0.35), value: model.offered)
        .animation(.easeInOut(duration: 0.5), value: model.paused)
        .onOpenURL { model.open($0.absoluteString) }
        .alert("This link does not work", isPresented: $model.badLink) { Button("OK") {} } message: { Text("Copy the whole link from your server and try again. It ends with a long secret.") }
        .task(id: "\(phase == .active) \(model.link?.host ?? "")") { if phase == .active { await model.watch() } }
        .task(id: "\(phase == .active) \(model.hub) \(model.paused)") { if phase == .active { await model.listen() } }
    }
}
