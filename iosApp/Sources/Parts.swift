import LocalAuthentication
import PhotosUI
import Shared
import SwiftUI
import UniformTypeIdentifiers

/// "Face ID" or "Touch ID"
let biometryName: String = {
    let context = LAContext()
    _ = context.canEvaluatePolicy(.deviceOwnerAuthenticationWithBiometrics, error: nil)
    return context.biometryType == .touchID ? "Touch ID" : "Face ID"
}()

/// A screen of its own, shown over the others. What it opens stays inside it.
struct Page<Content: View>: View {
    let title: String
    @ViewBuilder let content: Content
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            content
                .navigationTitle(title)
                .navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    ToolbarItem(placement: .cancellationAction) { Button("Close", systemImage: "xmark") { dismiss() } }
                }
        }
    }
}

struct Note: View {
    let text: String
    init(_ text: String) { self.text = text }

    var body: some View { Text(text).font(.footnote).foregroundStyle(.secondary) }
}

struct Problem: View {
    let text: String
    init(_ text: String) { self.text = text }

    var body: some View { Text(text).foregroundStyle(.red) }
}

/// Asks for a name.
private struct NamePrompt: ViewModifier {
    let title: String
    @Binding var isShown: Bool
    let initial: String
    let onDone: (String) -> Void
    @State private var name = ""

    func body(content: Content) -> some View {
        content
            .alert(title, isPresented: $isShown) {
                TextField("Name", text: $name)
                Button("Cancel", role: .cancel) {}
                Button("OK") { if !name.trimmingCharacters(in: .whitespaces).isEmpty { onDone(name) } }
            }
            .onChange(of: isShown) { shown in if shown { name = initial } }
    }
}

extension View {
    func askForName(_ title: String, isShown: Binding<Bool>, initial: String = "", onDone: @escaping (String) -> Void) -> some View {
        modifier(NamePrompt(title: title, isShown: isShown, initial: initial, onDone: onDone))
    }

    func confirm(_ title: String, isShown: Binding<Bool>, action: String, explanation: String, onConfirm: @escaping () -> Void) -> some View {
        alert(title, isPresented: isShown) {
            Button("Cancel", role: .cancel) {}
            Button(action, role: .destructive, action: onConfirm)
        } message: { Text(explanation) }
    }
}

/// Opens the system's sheet for sending files to other apps, or saving them. It goes over whatever is shown, because the files can
/// be ready at any time, and a SwiftUI view cannot show a second sheet while its first is open.
@MainActor
func share(_ files: [URL]) {
    guard !files.isEmpty else { return }
    // Making it can take seconds, in which what is on top may change.
    let sheet = UIActivityViewController(activityItems: files, applicationActivities: nil)
    Task { @MainActor in
        for _ in 0..<100 {
            if let top = topmost() { return show(sheet, over: top) }
            try? await Task.sleep(for: .milliseconds(100))
        }
    }
}

/// What everything else is under. Nothing while a sheet opens or closes, because the system ignores another one until that is done.
@MainActor
private func topmost() -> UIViewController? {
    let window = UIApplication.shared.connectedScenes.compactMap { ($0 as? UIWindowScene)?.keyWindow }.first
    guard var top = window?.rootViewController else { return nil }
    while let next = top.presentedViewController {
        if next.isBeingPresented || next.isBeingDismissed { return nil }
        top = next
    }
    return top.viewIfLoaded?.window == nil ? nil : top
}

@MainActor
private func show(_ sheet: UIActivityViewController, over top: UIViewController) {
    // An iPad shows it next to something.
    sheet.popoverPresentationController?.sourceView = top.view
    sheet.popoverPresentationController?.sourceRect = CGRect(x: top.view.bounds.midX, y: top.view.bounds.midY, width: 0, height: 0)
    sheet.popoverPresentationController?.permittedArrowDirections = []
    top.present(sheet, animated: true)
}

/// A button that adds photos or files. Photos are not among the files on iOS.
struct AddMenu<Content: View>: View {
    let newFolder: (() -> Void)?
    /// The second value says that the files are copies made for the app.
    let onAdd: ([URL], Bool) -> Void
    @ViewBuilder let label: Content
    @State private var isChoosingFiles = false
    @State private var isChoosingPhotos = false
    @State private var photos: [PhotosPickerItem] = []

    var body: some View {
        Menu {
            Button("Add photos", systemImage: "photo.on.rectangle") { isChoosingPhotos = true }
            Button("Add files", systemImage: "doc.badge.plus") { isChoosingFiles = true }
            if let newFolder { Button("New folder", systemImage: "folder.badge.plus", action: newFolder) }
        } label: { label }
            .fileImporter(isPresented: $isChoosingFiles, allowedContentTypes: [.item], allowsMultipleSelection: true) { result in
                if case let .success(files) = result, !files.isEmpty { onAdd(files, false) }
            }
            .photosPicker(isPresented: $isChoosingPhotos, selection: $photos, preferredItemEncoding: .current)
            .onChange(of: photos) { chosen in
                guard !chosen.isEmpty else { return }
                photos = []
                // One after the other, because each is copied, and videos are large.
                Task { for photo in chosen { await add(photo) } }
            }
    }

    private func add(_ photo: PhotosPickerItem) async {
        if let copy = try? await photo.loadTransferable(type: PhotoCopy.self) { onAdd([copy.file], true) }
    }
}

extension AddMenu where Content == Label<Text, Image> {
    init(newFolder: (() -> Void)? = nil, onAdd: @escaping ([URL], Bool) -> Void) {
        self.init(newFolder: newFolder, onAdd: onAdd) { Label("Add", systemImage: "plus") }
    }
}

extension AddMenu {
    init(onAdd: @escaping ([URL], Bool) -> Void, @ViewBuilder label: () -> Content) { self.init(newFolder: nil, onAdd: onAdd, label: label) }
}

private struct PhotoCopy: Transferable {
    let file: URL

    static var transferRepresentation: some TransferRepresentation {
        FileRepresentation(importedContentType: .image, importing: { try copy($0) })
        FileRepresentation(importedContentType: .movie, importing: { try copy($0) })
    }

    /// The original disappears once this returns.
    private static func copy(_ received: ReceivedTransferredFile) throws -> PhotoCopy {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent("photos/\(UUID().uuidString)")
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        let target = directory.appendingPathComponent(received.file.lastPathComponent)
        try FileManager.default.copyItem(at: received.file, to: target)
        return PhotoCopy(file: target)
    }
}

/// A stored file's preview, or a symbol for its type.
struct FilePreview: View {
    let version: FileVersion
    var fits = false
    var size = Font.body
    @State private var image: UIImage?

    private static let images = NSCache<NSString, UIImage>()

    var body: some View {
        Group {
            if let image {
                Image(uiImage: image).resizable().aspectRatio(contentMode: fits ? .fit : .fill)
            } else {
                Image(systemName: FileCategory.companion.of(mimeType: version.mimeType).symbol)
                    .font(size)
                    .foregroundStyle(.secondary)
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
                    .background(Color(.tertiarySystemFill))
            }
        }
        .accessibilityHidden(true)
        .task(id: version.key) { await load() }
    }

    private func load() async {
        let key = version.key as NSString
        if let known = Self.images.object(forKey: key) {
            image = known
            return
        }
        image = nil
        let category = FileCategory.companion.of(mimeType: version.mimeType)
        guard category == .image || category == .video,
              let path = try? await kuthuri.explorer.previewFile(version: version),
              let loaded = await Task.detached(operation: { UIImage(contentsOfFile: path)?.preparingForDisplay() }).value,
              !Task.isCancelled
        else { return }
        Self.images.setObject(loaded, forKey: key)
        image = loaded
    }
}

extension FileCategory {
    static let choices: [(FileCategory, String)] = [
        (.image, "Images"), (.video, "Videos"), (.document, "Documents"), (.audio, "Audio"), (.other, "Other"),
    ]

    var symbol: String {
        switch self {
        case .image: return "photo"
        case .video: return "play.rectangle"
        case .audio: return "waveform"
        case .document: return "doc.text"
        default: return "doc"
        }
    }
}

/// A choice that is on or off, in a row of others.
struct Chip: View {
    let label: String
    let isOn: Bool
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            Text(label)
                .font(.subheadline)
                .foregroundStyle(isOn ? Color.onBrand : Color.primary)
                .padding(.horizontal, 14)
                .padding(.vertical, 8)
                .background(isOn ? Color.accentColor : Color(.secondarySystemGroupedBackground), in: Capsule())
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(isOn ? .isSelected : [])
    }
}
