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

/// A screen of its own, shown over the others.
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
                    ToolbarItem(placement: .cancellationAction) { Button("Close") { dismiss() } }
                }
        }
    }
}

struct EmptyMessage: View {
    let text: String

    var body: some View {
        Text(text)
            .foregroundStyle(.secondary)
            .multilineTextAlignment(.center)
            .padding(32)
            .frame(maxWidth: .infinity, maxHeight: .infinity)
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
    let window = UIApplication.shared.connectedScenes.compactMap { ($0 as? UIWindowScene)?.keyWindow }.first
    guard !files.isEmpty, var top = window?.rootViewController else { return }
    while let next = top.presentedViewController, !next.isBeingDismissed { top = next }
    let sheet = UIActivityViewController(activityItems: files, applicationActivities: nil)
    // An iPad shows it next to something.
    sheet.popoverPresentationController?.sourceView = top.view
    sheet.popoverPresentationController?.sourceRect = CGRect(x: top.view.bounds.midX, y: top.view.bounds.midY, width: 0, height: 0)
    sheet.popoverPresentationController?.permittedArrowDirections = []
    top.present(sheet, animated: true)
}

/// A button that adds photos or files. Photos are not among the files on iOS.
struct AddMenu: View {
    var newFolder: (() -> Void)?
    /// The second value says that the files are copies made for the app.
    let onAdd: ([URL], Bool) -> Void
    @State private var isChoosingFiles = false
    @State private var isChoosingPhotos = false
    @State private var photos: [PhotosPickerItem] = []

    var body: some View {
        Menu {
            Button("Add photos", systemImage: "photo.on.rectangle") { isChoosingPhotos = true }
            Button("Add files", systemImage: "doc.badge.plus") { isChoosingFiles = true }
            if let newFolder { Button("New folder", systemImage: "folder.badge.plus", action: newFolder) }
        } label: { Label("Add", systemImage: "plus") }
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
    @State private var image: UIImage?

    private static let images = NSCache<NSString, UIImage>()

    var body: some View {
        Group {
            if let image {
                Image(uiImage: image).resizable().aspectRatio(contentMode: fits ? .fit : .fill)
            } else {
                Image(systemName: FileCategory.companion.of(mimeType: version.mimeType).symbol)
                    .foregroundStyle(.secondary)
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
                    .background(Color(.secondarySystemBackground))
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
                .padding(.horizontal, 12)
                .padding(.vertical, 7)
                .background(isOn ? Color.accentColor.opacity(0.2) : Color(.secondarySystemBackground), in: Capsule())
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(isOn ? .isSelected : [])
    }
}
