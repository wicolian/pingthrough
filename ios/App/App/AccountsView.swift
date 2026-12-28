import Photos
import PhotosUI
import SwiftUI

/// Drop in the QR code of an authenticator app and be done.
struct AccountsView: View {
    let model: Model
    @State private var job = Import()
    @State private var picked: [PhotosPickerItem] = []
    @State private var picking = false
    @State private var camera = false
    @State private var over = false
    @State private var deleted: Bool?
    @Environment(\.look) private var look

    private var tube: Tube {
        switch job.state {
        case .ready, .stopped: .empty
        case .reading: .on
        case .sending: .top
        case .done: job.here > 0 ? .out : .empty
        }
    }
    private var asking: Bool { job.state == .ready }

    var body: some View {
        Page(tube: tube, top: job.state == .done ? 0.36 : 0.3, lift: job.state == .done ? 40 : 0) {
            VStack(alignment: .leading, spacing: 0) {
                if asking {
                    Text(over ? "Let go. We read it here." : "Drop in your QR code.").headline()
                    Text("In your authenticator app choose Transfer accounts, then Export. Take a screenshot and pick it here.").help()
                } else { AccountsWords(model: job, server: model.name) }
                if job.state == .done, let deleted {
                    Text(deleted ? "The screenshots are gone. Photos keeps them under Recently Deleted for 30 days: empty that too." : "Photos did not delete them. Please delete them there yourself: they hold the keys.").help()
                } else if job.state == .done, job.here > 0, job.parts.missing == 0 {
                    Text(job.photos.isEmpty ? "If you took a screenshot, delete it now: it holds the keys to these accounts." : "Now delete the \(job.photos.count == 1 ? "screenshot" : "screenshots"): \(job.photos.count == 1 ? "it holds" : "they hold") the keys to these accounts.").help()
                }
                buttons.padding(.top, 24)
            }.words()
            if job.state == .done { Sheet { AccountsList(model: job) }.padding(.top, 14) }
        }
        .overlay { if over { RoundedRectangle(cornerRadius: 40, style: .continuous).strokeBorder(look.main, lineWidth: 5).ignoresSafeArea().allowsHitTesting(false) } }
        .onDrop(of: [.image], isTargeted: $over) { providers in Task { await job.read(await providers.pictures()); note() }; return true }
        .photosPicker(isPresented: $picking, selection: $picked, maxSelectionCount: 20, matching: .images, photoLibrary: .shared())
        .onChange(of: picked) { if !picked.isEmpty { Task { await take() } } }
        .fullScreenCover(isPresented: $camera) {
            CameraView(title: "Point at the QR code of your authenticator app.") { text in
                guard let code = AccountCode(text) else { return .wrong("That is not from an authenticator app.") }
                Task { await job.take([text]); note() }
                return code.parts > 1 && job.parts.missing != 1 ? .more("Read. Now show the next one.") : .finished
            }
        }
        .animation(.easeOut(duration: 0.45), value: job.state)
        .animation(.easeOut(duration: 0.2), value: over)
        .sensoryFeedback(.success, trigger: job.here) { $1 > $0 }
    }

    @ViewBuilder private var buttons: some View {
        switch job.state {
        case .ready: ways(first: "Choose screenshots")
        case .reading, .sending: ProgressView().controlSize(.large).tint(look.ink).frame(height: 60)
        case .done:
            if job.parts.missing > 0 { ways(first: job.parts.missing == 1 ? "Add the last one" : "Add the others") }
            else if job.here == 0 { ways(first: "Choose another") }
            else if !job.photos.isEmpty, deleted == nil {
                Button(job.photos.count == 1 ? "Delete the screenshot" : "Delete \(job.photos.count) screenshots") { Task { await delete() } }.buttonStyle(.main)
                Button("I will do it later") { model.pages.removeLast() }.buttonStyle(.plainText).padding(.top, 6)
            } else {
                Button("Done") { model.pages.removeLast() }.buttonStyle(.main)
                Button("Add more accounts") { picked = []; job = Import(); deleted = nil }.buttonStyle(.plainText).padding(.top, 6)
            }
        case .stopped(.paused): Button("Turn on and send") { model.pause(false); Task { await job.send(); note() } }.buttonStyle(.main)
        case .stopped(.unreachable): Button("Try again") { Task { await job.send(); note() } }.buttonStyle(.main)
        case .stopped(.removed), .stopped(.noServer): Button("Connect again") { model.disconnect() }.buttonStyle(.main)
        case .stopped(.oldServer): Button("Done") { model.pages.removeLast() }.buttonStyle(.main)
        case .stopped: ways(first: "Choose another")
        }
    }

    /// Every way in: Photos, the clipboard and the camera. Dropping a picture on the screen works too.
    private func ways(first: String) -> some View {
        VStack(spacing: 10) {
            Button(first) { picking = true }.buttonStyle(.main)
            HStack(spacing: 10) {
                PasteControl(types: ["public.image"], tall: true) { providers in Task { await job.read(await providers.pictures()); note() } }.frame(height: 56)
                Button { camera = true } label: { Label("Camera", systemImage: "camera") }.buttonStyle(.quiet)
            }
        }
    }

    private func take() async {
        let items = picked
        var pictures: [Data] = []
        for item in items { if let data = try? await item.loadTransferable(type: Data.self) { pictures.append(data) } }
        job.photos += items.compactMap(\.itemIdentifier).filter { !job.photos.contains($0) }
        await job.read(pictures)
        note(); picked = []
    }

    private func note() { if job.state == .done, job.here > 0, model.history.first?.kind != .accounts || model.history.first?.count != job.here { model.remember(Entry(kind: .accounts, result: .kept, count: job.here)) } }

    /// iOS shows its own question before it deletes anything.
    private func delete() async {
        guard await PHPhotoLibrary.requestAuthorization(for: .readWrite) != .denied else { deleted = false; return }
        let photos = PHAsset.fetchAssets(withLocalIdentifiers: job.photos, options: nil)
        guard photos.count > 0 else { deleted = false; return }
        do { try await PHPhotoLibrary.shared().performChanges { PHAssetChangeRequest.deleteAssets(photos) }; deleted = photos.count == job.photos.count }
        catch PHPhotosError.userCancelled { } catch { deleted = false }
    }
}
