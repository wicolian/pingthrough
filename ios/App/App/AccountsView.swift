import CoreImage.CIFilterBuiltins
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
        case .ready: .many
        case .stopped: .empty
        case .reading, .sending: .busy
        case .done: job.here > 0 ? .in : .empty
        }
    }
    /// New words come in only when the old ones are gone.
    private var stage: Int { switch job.state { case .ready: 0; case .reading: 1; case .sending: 2; case .done: 3; case .stopped: 4 } }

    /// What to do with the screenshots now. They hold the keys.
    private var after: String? {
        if let deleted { return deleted ? "The screenshots are gone. Photos still keeps them under Recently Deleted for 30 days, so empty that too." : "Photos did not delete them. Please do it there yourself: they hold your keys." }
        guard job.here > 0, job.parts.missing == 0 else { return nil }
        let n = job.photos.count
        return "Your agents on **\(model.name)** can get these codes now. " + (n == 0 ? "If you took a screenshot, delete it: it holds your keys." : n == 1 ? "The screenshot holds your keys, so delete it." : "The \(n) screenshots hold your keys, so delete them.")
    }

    /// What to look for: the app, and the QR codes it shows. The codes are drawn and hold nothing.
    private var shots: some View {
        HStack(spacing: 10) {
            card { if let logo = UIImage(named: "google-authenticator.png") { Image(uiImage: logo).resizable().scaledToFit().frame(width: 62) } }
            ForEach(0..<3, id: \.self) { _ in card { if let qr = AccountsView.sample { Image(uiImage: qr).interpolation(.none).resizable().frame(width: 56, height: 56) } } }
        }.accessibilityHidden(true)
    }
    private static let sample: UIImage? = {
        let f = CIFilter.qrCodeGenerator(); f.message = Data("https://github.com/wicolian/pingthrough".utf8); f.correctionLevel = "M"
        return f.outputImage.flatMap { CIContext().createCGImage($0, from: $0.extent) }.map { UIImage(cgImage: $0) }
    }()
    private func card(@ViewBuilder _ what: () -> some View) -> some View {
        what().frame(width: 74, height: 98).background(.white, in: .rect(cornerRadius: 14, style: .continuous)).compositingGroup().shadow(color: Color(hex: 0x123355).opacity(0.28), radius: 12, y: 11)
    }

    var body: some View {
        Page(tube: tube, top: job.state == .done ? 0.33 : 0.3, lift: job.state == .done ? 128 : 0) {
            VStack(alignment: .leading, spacing: 0) {
                if job.state == .ready {
                    shots.padding(.bottom, 24)
                    Text(over ? "Let go to drop it in." : "Drop in your authenticator.").headline()
                    Text("Export in Google Authenticator, screenshot it, drop it here. The picture never leaves this phone.").help()
                } else { AccountsWords(model: job, server: model.name, after: after) }
                buttons.padding(.top, 24)
            }.words().id(stage).transition(.asymmetric(insertion: .opacity, removal: .identity))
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
        case .reading, .sending: EmptyView()
        case .done:
            if job.parts.missing > 0 { ways(first: "Add \(job.parts.names)") }
            else if job.here == 0 { ways(first: "Choose another") }
            else if !job.photos.isEmpty, deleted == nil {
                Button(job.photos.count == 1 ? "Delete the screenshot" : "Delete \(job.photos.count) screenshots") { Task { await delete() } }.buttonStyle(.main)
                Button("Keep them") { model.pages.removeLast() }.buttonStyle(.plainText).padding(.top, 6)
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

    /// Every way in: Photos, the camera and the clipboard. Dropping a picture on the screen works too, and so does the Share sheet.
    private func ways(first: String) -> some View {
        VStack(spacing: 6) {
            Button(first) { picking = true }.buttonStyle(.main)
            HStack(spacing: 10) {
                Button("Use the camera") { camera = true }.buttonStyle(.plainText)
                PasteControl(types: ["public.image"], bare: true) { providers in Task { await job.read(await providers.pictures()); note() } }.frame(maxWidth: .infinity).frame(height: 48)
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

    private func note() { if job.state == .done, job.here > 0, model.history.first?.kind != .accounts || model.history.first?.count != job.here { model.remember(Entry(kind: .accounts, result: .kept, count: job.here)); UserDefaults.standard.set(true, forKey: "imported") } }

    /// iOS shows its own question before it deletes anything.
    private func delete() async {
        guard await PHPhotoLibrary.requestAuthorization(for: .readWrite) != .denied else { deleted = false; return }
        let photos = PHAsset.fetchAssets(withLocalIdentifiers: job.photos, options: nil)
        guard photos.count > 0 else { deleted = false; return }
        do { try await PHPhotoLibrary.shared().performChanges { PHAssetChangeRequest.deleteAssets(photos) }; deleted = photos.count == job.photos.count }
        catch PHPhotosError.userCancelled { } catch { deleted = false }
    }
}
